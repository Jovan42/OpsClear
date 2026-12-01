package com.opsclear.service;

import com.opsclear.dto.OrgSubscriptionResponse;
import com.opsclear.dto.UpsertSubscriptionRequest;
import com.opsclear.exception.ConflictException;
import com.opsclear.exception.ErrorMessages;
import com.opsclear.exception.ForbiddenException;
import com.opsclear.exception.NotFoundException;
import com.opsclear.model.OrgSubscriptionModel;
import com.opsclear.model.OrganisationRole;
import com.opsclear.model.SubscriptionAddonModel;
import com.opsclear.model.SubscriptionTierModel;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.ProjectRepository;
import com.opsclear.repository.SubscriptionAddonRepository;
import com.opsclear.repository.SubscriptionTierRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionService {

    private final OrgSubscriptionRepository subscriptionRepository;
    private final SubscriptionTierRepository tierRepository;
    private final SubscriptionAddonRepository addonRepository;
    private final OrganisationRepository organisationRepository;
    private final ProjectRepository projectRepository;

    @Transactional(readOnly = true)
    public OrgSubscriptionResponse getSubscription(UUID orgId, UUID requesterId) {
        requireMember(orgId, requesterId);
        OrgSubscriptionModel subscription = requireSubscription(orgId);
        return buildResponse(subscription);
    }

    @Transactional
    public OrgSubscriptionResponse upsertSubscription(UUID orgId, UUID requesterId, UpsertSubscriptionRequest request) {
        requireOwner(orgId, requesterId);

        SubscriptionTierModel newTier = requireTier(request.getTierId());
        Set<UUID> addonIds = request.getAddonIds() != null ? new HashSet<>(request.getAddonIds()) : new HashSet<>();

        OrgSubscriptionModel existing = subscriptionRepository.findByOrgId(orgId).orElse(null);

        // JOB-458, ADR-0044: once billing is real, tier and add-ons only change through Paddle. The same
        // selection is a no-op so the checkout-completed save can land after the webhook (JOB-397).
        if (existing != null && !existing.isInternal() && subscriptionRepository.hasRealBilling(orgId)) {
            return currentPaidPlanResponse(existing, newTier, request.getBillingCycle(), addonIds);
        }

        if (existing == null || !existing.isInternal()) {
            validateDowngrade(orgId, newTier);
        }

        OrgSubscriptionModel result;
        if (existing == null) {
            Optional<OrgSubscriptionModel> created =
                    subscriptionRepository.create(orgId, newTier.getId(), request.getBillingCycle(), addonIds);
            if (created.isEmpty()) {
                // JOB-459: the webhook created a paid row after our read. Its plan came from Paddle's items,
                // so this save gets the same treatment as one that saw the row in the first place.
                OrgSubscriptionModel paid = requireSubscription(orgId);
                return currentPaidPlanResponse(paid, newTier, request.getBillingCycle(), addonIds);
            }
            result = created.get();
        } else {
            result = subscriptionRepository.update(
                    existing.getId(), orgId, newTier.getId(), request.getBillingCycle(), addonIds);
        }

        log.info("Subscription updated for org {}: tier={}, cycle={}",
                orgId, newTier.getId(), request.getBillingCycle());
        return buildResponse(result);
    }

    // ─── Guard methods ────────────────────────────────────────────────────────

    private OrgSubscriptionModel requireSubscription(UUID orgId) {
        return subscriptionRepository.findByOrgId(orgId)
                .orElseThrow(() -> new NotFoundException("No subscription found for this organisation"));
    }

    private SubscriptionTierModel requireTier(UUID tierId) {
        return tierRepository.findById(tierId)
                .orElseThrow(() -> new NotFoundException("Subscription tier not found"));
    }

    private void requireMember(UUID orgId, UUID userId) {
        if (organisationRepository.findMemberRole(orgId, userId).isEmpty()) {
            throw new NotFoundException("Organisation not found");
        }
    }

    private void requireOwner(UUID orgId, UUID userId) {
        OrganisationRole role = organisationRepository.findMemberRole(orgId, userId)
                .orElseThrow(() -> new NotFoundException("Organisation not found"));
        if (role != OrganisationRole.OWNER) {
            throw new ForbiddenException("Only the organisation owner can manage subscriptions");
        }
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private void validateDowngrade(UUID orgId, SubscriptionTierModel newTier) {
        int memberCount = organisationRepository.countMembers(orgId);
        if (memberCount > newTier.getMaxMembers()) {
            throw new ForbiddenException(String.format(
                    "Cannot downgrade: organisation has %d members but the selected tier allows %d",
                    memberCount, newTier.getMaxMembers()));
        }

        if (newTier.getMaxProjects() != null) {
            int projectCount = projectRepository.countActiveByOrgId(orgId);
            if (projectCount > newTier.getMaxProjects()) {
                throw new ForbiddenException(String.format(
                        "Cannot downgrade: organisation has %d active projects but the selected tier allows %d",
                        projectCount, newTier.getMaxProjects()));
            }
        }
    }

    // Real billing: the current plan unchanged is a 200 no-op, anything else has to go through Paddle.
    private OrgSubscriptionResponse currentPaidPlanResponse(
            OrgSubscriptionModel subscription, SubscriptionTierModel tier, String billingCycle, Set<UUID> addonIds) {
        if (isCurrentPlan(subscription, tier, billingCycle, addonIds)) {
            return buildResponse(subscription);
        }
        throw new ConflictException(ErrorMessages.Paddle.PAID_PLAN_CHANGE_NEEDS_PADDLE);
    }

    private static boolean isCurrentPlan(
            OrgSubscriptionModel subscription, SubscriptionTierModel tier, String billingCycle, Set<UUID> addonIds) {
        return subscription.getTierId().equals(tier.getId())
                && subscription.getBillingCycle().equals(billingCycle)
                && new HashSet<>(subscription.getAddonIds()).equals(addonIds);
    }

    private OrgSubscriptionResponse buildResponse(OrgSubscriptionModel subscription) {
        SubscriptionTierModel tier = requireTier(subscription.getTierId());
        List<SubscriptionAddonModel> addons = subscription.getAddonIds().isEmpty()
                ? List.of()
                : addonRepository.findByIds(new HashSet<>(subscription.getAddonIds()));
        return OrgSubscriptionResponse.from(subscription, tier, addons);
    }
}
