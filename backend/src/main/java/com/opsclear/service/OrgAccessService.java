package com.opsclear.service;

import com.opsclear.config.LockoutProperties;
import com.opsclear.config.TrialProperties;
import com.opsclear.exception.ErrorMessages;
import com.opsclear.exception.PlanLimitReachedException;
import com.opsclear.model.OrgAccessModel;
import com.opsclear.model.OrgAccessState;
import com.opsclear.model.OrgLimits;
import com.opsclear.model.OrgSubscriptionModel;
import com.opsclear.model.SubscriptionTierModel;
import com.opsclear.repository.OrgInviteRepository;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.ProjectRepository;
import com.opsclear.repository.SubscriptionTierRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The one place that answers "what can this org do right now" (ADR-0067): its access state, its member and project
 * limits, and whether the lock-out switch is on. {@link AddonAccessChecker} and the lock-out interceptor build on it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OrgAccessService {

    private final OrgSubscriptionRepository subscriptionRepository;
    private final SubscriptionTierRepository tierRepository;
    private final OrganisationRepository organisationRepository;
    private final OrgInviteRepository inviteRepository;
    private final ProjectRepository projectRepository;
    private final TrialProperties trialProperties;
    private final LockoutProperties lockoutProperties;

    /**
     * {@code INTERNAL}, then {@code PAID} (real billing, {@code PAST_DUE} included), then {@code TRIAL}
     * ({@code trial_ends_at} in the future), else {@code LOCKED}. So a confirmed Paddle subscription ends the trial at
     * once, and an org that never had a trial ({@code trial_ends_at} NULL) is locked unless it's internal or paid.
     */
    @Transactional(readOnly = true)
    public OrgAccessState state(UUID orgId) {
        return stateFor(orgId, organisationRepository.findTrialEndsAt(orgId));
    }

    /** Internal: unlimited. Paid: the subscription tier's caps. Trial and locked: the trial properties. */
    @Transactional(readOnly = true)
    public OrgLimits limits(UUID orgId) {
        return limitsFor(orgId, state(orgId));
    }

    /** State, trial end, limits and current usage, for {@code access} in the organisation response. */
    @Transactional(readOnly = true)
    public OrgAccessModel access(UUID orgId) {
        Optional<Instant> trialEndsAt = organisationRepository.findTrialEndsAt(orgId);
        OrgAccessState state = stateFor(orgId, trialEndsAt);
        OrgLimits limits = limitsFor(orgId, state);
        return OrgAccessModel.builder()
                .state(state)
                .trialEndsAt(trialEndsAt.orElse(null))
                .maxMembers(limits.getMaxMembers())
                .maxProjects(limits.getMaxProjects())
                .memberCount(organisationRepository.countMembers(orgId))
                .pendingInviteCount(inviteRepository.countPendingByOrgId(orgId))
                .activeProjectCount(projectRepository.countActiveByOrgId(orgId))
                .lockoutEnabled(lockoutProperties.enabled())
                .build();
    }

    /**
     * The lock-out switch. While {@code false}, a {@code LOCKED} org gets no 402 and keeps add-on access; while
     * {@code true}, every non-allowlisted API call from a {@code LOCKED} org gets 402 {@code OrgLocked}.
     */
    public boolean isLockoutEnabled() {
        return lockoutProperties.enabled();
    }

    // --- Cap guards (ADR-0067) ---
    // They count, then the caller inserts, with no lock: two requests at the same moment can both pass and go one over
    // the cap. That's accepted for a commercial limit, so there's no lock on purpose.

    /**
     * Throws {@link PlanLimitReachedException} (403 {@code PlanLimitReached}) when the org has no member slot left.
     * With {@code countPendingInvites} (a new invite), members plus pending invites must be under {@code maxMembers}.
     * Without it (accepting an invite, which is itself the slot), only members count, and the message speaks to the
     * invitee. Internal orgs and tiers without a member cap are never limited.
     */
    @Transactional(readOnly = true)
    public void requireMemberSlot(UUID orgId, boolean countPendingInvites) {
        requireMembersUnderCap(orgId, countPendingInvites ? MemberSlotCheck.NEW_INVITE : MemberSlotCheck.JOIN);
    }

    /**
     * The member check for resending a pending invite: that invite already holds one of the pending slots, so this
     * only throws when the org is over its cap (for example after the cap shrank), never just at it.
     */
    @Transactional(readOnly = true)
    public void requireMemberSlotForResend(UUID orgId) {
        requireMembersUnderCap(orgId, MemberSlotCheck.RESEND);
    }

    /**
     * Throws {@link PlanLimitReachedException} when active projects are at {@code maxProjects}. Completed and deleted
     * projects don't count; internal orgs and tiers without a project cap are never limited.
     */
    @Transactional(readOnly = true)
    public void requireProjectSlot(UUID orgId) {
        OrgAccessState state = state(orgId);
        Integer maxProjects = limitsFor(orgId, state).getMaxProjects();
        if (maxProjects != null && projectRepository.countActiveByOrgId(orgId) >= maxProjects) {
            String template = state == OrgAccessState.PAID ? ErrorMessages.PlanLimit.PLAN_PROJECTS
                    : contactUs(state) ? ErrorMessages.PlanLimit.TRIAL_PROJECTS_CONTACT_US
                    : ErrorMessages.PlanLimit.TRIAL_PROJECTS;
            throw new PlanLimitReachedException(String.format(template, maxProjects));
        }
    }

    private void requireMembersUnderCap(UUID orgId, MemberSlotCheck check) {
        OrgAccessState state = state(orgId);
        Integer maxMembers = limitsFor(orgId, state).getMaxMembers();
        if (maxMembers == null) {
            return;
        }
        int used = organisationRepository.countMembers(orgId);
        if (check != MemberSlotCheck.JOIN) {
            used += inviteRepository.countPendingByOrgId(orgId);
        }
        if (check == MemberSlotCheck.RESEND) {
            used--;
        }
        if (used >= maxMembers) {
            throw new PlanLimitReachedException(memberLimitMessage(check, state, maxMembers));
        }
    }

    private String memberLimitMessage(MemberSlotCheck check, OrgAccessState state, int maxMembers) {
        if (check == MemberSlotCheck.JOIN) {
            return contactUs(state) ? ErrorMessages.PlanLimit.ORG_FULL_CONTACT_US : ErrorMessages.PlanLimit.ORG_FULL;
        }
        String template = state == OrgAccessState.PAID ? ErrorMessages.PlanLimit.PLAN_MEMBERS
                : contactUs(state) ? ErrorMessages.PlanLimit.TRIAL_MEMBERS_CONTACT_US
                : ErrorMessages.PlanLimit.TRIAL_MEMBERS;
        return String.format(template, maxMembers);
    }

    // While lock-out is off nobody can pay yet (ADR-0068), so trial and locked orgs are told to contact us instead of
    // to subscribe or upgrade. Paid orgs can always upgrade. Internal orgs never reach a limit message.
    private boolean contactUs(OrgAccessState state) {
        return state != OrgAccessState.PAID && !lockoutProperties.enabled();
    }

    /** What a member slot is checked for: a new invite, a resent pending invite, or an invite being accepted. */
    private enum MemberSlotCheck { NEW_INVITE, RESEND, JOIN }

    private OrgAccessState stateFor(UUID orgId, Optional<Instant> trialEndsAt) {
        if (subscriptionRepository.isInternal(orgId)) {
            return OrgAccessState.INTERNAL;
        }
        if (subscriptionRepository.hasRealBilling(orgId)) {
            return OrgAccessState.PAID;
        }
        Instant now = Instant.now();
        if (trialEndsAt.filter(end -> end.isAfter(now)).isPresent()) {
            return OrgAccessState.TRIAL;
        }
        return OrgAccessState.LOCKED;
    }

    private OrgLimits limitsFor(UUID orgId, OrgAccessState state) {
        return switch (state) {
            case INTERNAL -> OrgLimits.unlimited();
            case PAID -> tierLimits(orgId);
            case TRIAL, LOCKED -> new OrgLimits(trialProperties.maxMembers(), trialProperties.maxProjects());
        };
    }

    // A PAID org always has a subscription row, and tier_id is NOT NULL with a foreign key.
    private OrgLimits tierLimits(UUID orgId) {
        OrgSubscriptionModel subscription = subscriptionRepository.findByOrgId(orgId).orElseThrow();
        SubscriptionTierModel tier = tierRepository.findById(subscription.getTierId()).orElseThrow();
        return new OrgLimits(tier.getMaxMembers(), tier.getMaxProjects());
    }
}
