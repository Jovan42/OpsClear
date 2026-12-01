package com.opsclear.service;

import com.opsclear.config.LockoutProperties;
import com.opsclear.config.TrialProperties;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OrgAccessService (ADR-0067)")
class OrgAccessServiceTest {

    private static final TrialProperties TRIAL = new TrialProperties(30, 5, 3);

    @Mock private OrgSubscriptionRepository subscriptionRepository;
    @Mock private SubscriptionTierRepository tierRepository;
    @Mock private OrganisationRepository organisationRepository;
    @Mock private OrgInviteRepository inviteRepository;
    @Mock private ProjectRepository projectRepository;

    private UUID orgId;

    @BeforeEach
    void setUp() {
        orgId = UUID.randomUUID();
    }

    private OrgAccessService service(boolean lockoutEnabled) {
        return service(lockoutEnabled, TRIAL);
    }

    private OrgAccessService service(boolean lockoutEnabled, TrialProperties trial) {
        return new OrgAccessService(subscriptionRepository, tierRepository, organisationRepository,
                inviteRepository, projectRepository, trial, new LockoutProperties(lockoutEnabled));
    }

    private void givenOrg(boolean internal, boolean realBilling, Instant trialEndsAt) {
        when(subscriptionRepository.isInternal(orgId)).thenReturn(internal);
        if (!internal) {
            when(subscriptionRepository.hasRealBilling(orgId)).thenReturn(realBilling);
        }
        when(organisationRepository.findTrialEndsAt(orgId)).thenReturn(Optional.ofNullable(trialEndsAt));
    }

    private static Instant inDays(long days) {
        return Instant.now().plus(Duration.ofDays(days));
    }

    private void givenTier(int maxMembers, Integer maxProjects) {
        UUID tierId = UUID.randomUUID();
        when(subscriptionRepository.findByOrgId(orgId))
                .thenReturn(Optional.of(OrgSubscriptionModel.builder().orgId(orgId).tierId(tierId).build()));
        when(tierRepository.findById(tierId)).thenReturn(Optional.of(
                SubscriptionTierModel.builder().id(tierId).maxMembers(maxMembers).maxProjects(maxProjects).build()));
    }

    // --- state ---

    @Test
    @DisplayName("state: an internal org is INTERNAL, even with a running trial, without billing being checked")
    void state_shouldBeInternal_beforeTrial() {
        givenOrg(true, false, inDays(10));

        assertThat(service(true).state(orgId)).isEqualTo(OrgAccessState.INTERNAL);
        verify(subscriptionRepository, never()).hasRealBilling(any());
    }

    @Test
    @DisplayName("state: real billing beats a running trial (PAID)")
    void state_shouldBePaid_beforeTrial() {
        givenOrg(false, true, inDays(10));

        assertThat(service(true).state(orgId)).isEqualTo(OrgAccessState.PAID);
    }

    @Test
    @DisplayName("state: PAST_DUE is paid (hasRealBilling counts every status but CANCELED)")
    void state_shouldBePaid_whenPastDue() {
        // hasRealBilling is true for PAST_DUE (OrgSubscriptionRepository); the integration test checks the SQL.
        givenOrg(false, true, null);

        assertThat(service(true).state(orgId)).isEqualTo(OrgAccessState.PAID);
    }

    @Test
    @DisplayName("state: no billing and a trial end in the future is TRIAL")
    void state_shouldBeTrial_whenTrialRunning() {
        givenOrg(false, false, inDays(1));

        assertThat(service(true).state(orgId)).isEqualTo(OrgAccessState.TRIAL);
    }

    @Test
    @DisplayName("state: a trial end in the past is LOCKED (also a CANCELED subscription, which isn't real billing)")
    void state_shouldBeLocked_whenTrialOver() {
        givenOrg(false, false, inDays(-1));

        assertThat(service(true).state(orgId)).isEqualTo(OrgAccessState.LOCKED);
    }

    @Test
    @DisplayName("state: no trial at all (trial_ends_at NULL), not internal or paid, is LOCKED")
    void state_shouldBeLocked_whenNeverHadATrial() {
        givenOrg(false, false, null);

        assertThat(service(true).state(orgId)).isEqualTo(OrgAccessState.LOCKED);
    }

    @Test
    @DisplayName("state: the switch doesn't change the state, an expired trial is LOCKED with it off")
    void state_shouldBeLocked_whenSwitchOff() {
        givenOrg(false, false, inDays(-1));

        assertThat(service(false).state(orgId)).isEqualTo(OrgAccessState.LOCKED);
    }

    // --- limits ---

    @Test
    @DisplayName("limits: an internal org is unlimited")
    void limits_shouldBeUnlimited_whenInternal() {
        givenOrg(true, false, null);

        OrgLimits limits = service(true).limits(orgId);

        assertThat(limits.getMaxMembers()).isNull();
        assertThat(limits.getMaxProjects()).isNull();
    }

    @Test
    @DisplayName("limits: a paid org gets its tier's caps")
    void limits_shouldBeTheTier_whenPaidLimitedTier() {
        givenOrg(false, true, null);
        givenTier(10, 7);

        OrgLimits limits = service(true).limits(orgId);

        assertThat(limits.getMaxMembers()).isEqualTo(10);
        assertThat(limits.getMaxProjects()).isEqualTo(7);
    }

    @Test
    @DisplayName("limits: a paid org on a tier with unlimited projects gets null maxProjects")
    void limits_shouldHaveNullProjects_whenPaidUnlimitedTier() {
        givenOrg(false, true, null);
        givenTier(50, null);

        OrgLimits limits = service(true).limits(orgId);

        assertThat(limits.getMaxMembers()).isEqualTo(50);
        assertThat(limits.getMaxProjects()).isNull();
    }

    @Test
    @DisplayName("limits: a trial org gets the trial properties")
    void limits_shouldBeTrialProperties_whenTrial() {
        givenOrg(false, false, inDays(5));

        OrgLimits limits = service(true).limits(orgId);

        assertThat(limits.getMaxMembers()).isEqualTo(5);
        assertThat(limits.getMaxProjects()).isEqualTo(3);
    }

    @Test
    @DisplayName("limits: a locked org gets the trial properties")
    void limits_shouldBeTrialProperties_whenLocked() {
        givenOrg(false, false, null);

        OrgLimits limits = service(true).limits(orgId);

        assertThat(limits.getMaxMembers()).isEqualTo(5);
        assertThat(limits.getMaxProjects()).isEqualTo(3);
    }

    // --- access ---

    @Test
    @DisplayName("access: state, trial end, limits, counts and the switch")
    void access_shouldCombineStateLimitsAndUsage() {
        Instant trialEndsAt = inDays(12);
        givenOrg(false, false, trialEndsAt);
        when(organisationRepository.countMembers(orgId)).thenReturn(2);
        when(inviteRepository.countPendingByOrgId(orgId)).thenReturn(1);
        when(projectRepository.countActiveByOrgId(orgId)).thenReturn(3);

        OrgAccessModel access = service(false).access(orgId);

        assertThat(access.getState()).isEqualTo(OrgAccessState.TRIAL);
        assertThat(access.getTrialEndsAt()).isEqualTo(trialEndsAt);
        assertThat(access.getMaxMembers()).isEqualTo(5);
        assertThat(access.getMaxProjects()).isEqualTo(3);
        assertThat(access.getMemberCount()).isEqualTo(2);
        assertThat(access.getPendingInviteCount()).isEqualTo(1);
        assertThat(access.getActiveProjectCount()).isEqualTo(3);
        assertThat(access.isLockoutEnabled()).isFalse();
    }

    @Test
    @DisplayName("access: an internal org without a trial has a null trial end and no limits")
    void access_shouldHaveNullTrialEnd_whenInternal() {
        givenOrg(true, false, null);

        OrgAccessModel access = service(true).access(orgId);

        assertThat(access.getState()).isEqualTo(OrgAccessState.INTERNAL);
        assertThat(access.getTrialEndsAt()).isNull();
        assertThat(access.getMaxMembers()).isNull();
        assertThat(access.isLockoutEnabled()).isTrue();
    }

    // --- requireMemberSlot (new invite: members + pending invites) ---

    @Test
    @DisplayName("requireMemberSlot(invite): passes one under the trial cap (members + pending invites)")
    void requireMemberSlot_shouldPass_whenInviteOneUnderTrialCap() {
        givenOrg(false, false, inDays(5));
        givenMembers(3, 1);

        assertThatCode(() -> service(false).requireMemberSlot(orgId, true)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("requireMemberSlot(invite): a pending invite fills the trial cap; switch on says subscribe")
    void requireMemberSlot_shouldThrowTrialMessage_whenPendingInviteFillsTrialCap() {
        givenOrg(false, false, inDays(5));
        givenMembers(4, 1);

        assertThatThrownBy(() -> service(true).requireMemberSlot(orgId, true))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your trial allows 5 members. Subscribe to add more.");
    }

    @Test
    @DisplayName("requireMemberSlot(invite): members alone at the cap block too")
    void requireMemberSlot_shouldThrow_whenMembersAloneAtCap() {
        givenOrg(false, false, inDays(5));
        givenMembers(5, 0);

        assertThatThrownBy(() -> service(false).requireMemberSlot(orgId, true))
                .isInstanceOf(PlanLimitReachedException.class);
    }

    @Test
    @DisplayName("requireMemberSlot(invite): trial, switch off, says contact us, cap from the trial properties")
    void requireMemberSlot_shouldSayContactUs_whenTrialAndSwitchOff() {
        givenOrg(false, false, inDays(5));
        givenMembers(6, 1);

        assertThatThrownBy(() -> service(false, new TrialProperties(30, 7, 4)).requireMemberSlot(orgId, true))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your trial allows 7 members. Contact us at support@opsclear.app to add more.");
    }

    @Test
    @DisplayName("requireMemberSlot(invite): a locked org with the switch off gets the trial caps and contact us")
    void requireMemberSlot_shouldSayContactUs_whenLockedAndSwitchOff() {
        givenOrg(false, false, inDays(-1));
        givenMembers(5, 0);

        assertThatThrownBy(() -> service(false).requireMemberSlot(orgId, true))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your trial allows 5 members. Contact us at support@opsclear.app to add more.");
    }

    @Test
    @DisplayName("requireMemberSlot(invite): a locked org with the switch on says subscribe")
    void requireMemberSlot_shouldSaySubscribe_whenLockedAndSwitchOn() {
        givenOrg(false, false, inDays(-1));
        givenMembers(5, 0);

        assertThatThrownBy(() -> service(true).requireMemberSlot(orgId, true))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your trial allows 5 members. Subscribe to add more.");
    }

    @Test
    @DisplayName("requireMemberSlot(invite): a paid org at its tier's cap gets the plan message, switch off too")
    void requireMemberSlot_shouldThrowPlanMessage_whenPaidAtTierCap() {
        givenOrg(false, true, null);
        givenTier(10, 3);
        givenMembers(8, 2);

        assertThatThrownBy(() -> service(false).requireMemberSlot(orgId, true))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your plan allows 10 members. Upgrade to add more.");
    }

    @Test
    @DisplayName("requireMemberSlot(invite): a paid org one under its tier's cap passes")
    void requireMemberSlot_shouldPass_whenPaidOneUnderTierCap() {
        givenOrg(false, true, null);
        givenTier(10, 3);
        givenMembers(8, 1);

        assertThatCode(() -> service(false).requireMemberSlot(orgId, true)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("requireMemberSlot: an internal org is never limited and nothing is counted")
    void requireMemberSlot_shouldNeverLimit_whenInternal() {
        givenOrg(true, false, null);

        assertThatCode(() -> service(false).requireMemberSlot(orgId, true)).doesNotThrowAnyException();
        assertThatCode(() -> service(false).requireMemberSlot(orgId, false)).doesNotThrowAnyException();
        assertThatCode(() -> service(false).requireMemberSlotForResend(orgId)).doesNotThrowAnyException();
        verify(organisationRepository, never()).countMembers(any());
        verify(inviteRepository, never()).countPendingByOrgId(any());
    }

    // --- requireMemberSlot (accept: members only) ---

    @Test
    @DisplayName("requireMemberSlot(accept): only members count, pending invites aren't looked at")
    void requireMemberSlot_shouldIgnorePendingInvites_whenAccepting() {
        givenOrg(false, false, inDays(5));
        when(organisationRepository.countMembers(orgId)).thenReturn(4);

        assertThatCode(() -> service(false).requireMemberSlot(orgId, false)).doesNotThrowAnyException();
        verify(inviteRepository, never()).countPendingByOrgId(any());
    }

    @Test
    @DisplayName("requireMemberSlot(accept): a paid org at the cap says ask the owner to upgrade, switch off too")
    void requireMemberSlot_shouldThrowOrgFull_whenAcceptingAtCap() {
        givenOrg(false, true, null);
        givenTier(5, 3);
        when(organisationRepository.countMembers(orgId)).thenReturn(5);

        assertThatThrownBy(() -> service(false).requireMemberSlot(orgId, false))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("This organisation is full. Ask the owner to upgrade.");
    }

    @Test
    @DisplayName("requireMemberSlot(accept): a trial org at the cap, switch off, says ask the owner to contact us")
    void requireMemberSlot_shouldSayAskOwnerToContactUs_whenAcceptingTrialAndSwitchOff() {
        givenOrg(false, false, inDays(5));
        when(organisationRepository.countMembers(orgId)).thenReturn(5);

        assertThatThrownBy(() -> service(false).requireMemberSlot(orgId, false))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("This organisation is full. Ask the owner to contact us.");
    }

    @Test
    @DisplayName("requireMemberSlot(accept): a trial org at the cap, switch on, says ask the owner to upgrade")
    void requireMemberSlot_shouldSayAskOwnerToUpgrade_whenAcceptingTrialAndSwitchOn() {
        givenOrg(false, false, inDays(5));
        when(organisationRepository.countMembers(orgId)).thenReturn(5);

        assertThatThrownBy(() -> service(true).requireMemberSlot(orgId, false))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("This organisation is full. Ask the owner to upgrade.");
    }

    // --- requireMemberSlotForResend (the invite already holds a pending slot) ---

    @Test
    @DisplayName("requireMemberSlotForResend: 4 members + the resent invite fill the cap exactly, which passes")
    void requireMemberSlotForResend_shouldPass_whenResentInviteIsTheLastSlot() {
        givenOrg(false, false, inDays(5));
        givenMembers(4, 1);

        assertThatCode(() -> service(false).requireMemberSlotForResend(orgId)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("requireMemberSlotForResend: over the cap (5 members + 1 pending) blocks; switch off says contact us")
    void requireMemberSlotForResend_shouldThrow_whenOverCap() {
        givenOrg(false, false, inDays(5));
        givenMembers(5, 1);

        assertThatThrownBy(() -> service(false).requireMemberSlotForResend(orgId))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your trial allows 5 members. Contact us at support@opsclear.app to add more.");
    }

    @Test
    @DisplayName("requireMemberSlotForResend: other pending invites count (4 members + 2 pending is over)")
    void requireMemberSlotForResend_shouldThrow_whenOtherPendingInvitesFillCap() {
        givenOrg(false, true, null);
        givenTier(5, 3);
        givenMembers(4, 2);

        assertThatThrownBy(() -> service(false).requireMemberSlotForResend(orgId))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your plan allows 5 members. Upgrade to add more.");
    }

    // --- requireProjectSlot ---

    @Test
    @DisplayName("requireProjectSlot: passes one under the trial cap")
    void requireProjectSlot_shouldPass_whenOneUnderTrialCap() {
        givenOrg(false, false, inDays(5));
        when(projectRepository.countActiveByOrgId(orgId)).thenReturn(2);

        assertThatCode(() -> service(false).requireProjectSlot(orgId)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("requireProjectSlot: active projects at the trial cap block; switch on says upgrade")
    void requireProjectSlot_shouldThrowTrialMessage_whenAtTrialCap() {
        givenOrg(false, false, inDays(5));
        when(projectRepository.countActiveByOrgId(orgId)).thenReturn(3);

        assertThatThrownBy(() -> service(true).requireProjectSlot(orgId))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your trial allows 3 active projects. Upgrade or complete a project.");
    }

    @Test
    @DisplayName("requireProjectSlot: trial at the cap, switch off, says contact us, cap from the trial properties")
    void requireProjectSlot_shouldSayContactUs_whenTrialAndSwitchOff() {
        givenOrg(false, false, inDays(5));
        when(projectRepository.countActiveByOrgId(orgId)).thenReturn(4);

        assertThatThrownBy(() -> service(false, new TrialProperties(30, 7, 4)).requireProjectSlot(orgId))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your trial allows 4 active projects. Complete a project, or contact us at "
                        + "support@opsclear.app for more.");
    }

    @Test
    @DisplayName("requireProjectSlot: a paid org at its tier's cap gets the plan message, even with the switch off")
    void requireProjectSlot_shouldThrowPlanMessage_whenPaidAtTierCap() {
        givenOrg(false, true, null);
        givenTier(5, 5);
        when(projectRepository.countActiveByOrgId(orgId)).thenReturn(5);

        assertThatThrownBy(() -> service(false).requireProjectSlot(orgId))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("Your plan allows 5 active projects. Upgrade or complete a project.");
    }

    @Test
    @DisplayName("requireProjectSlot: a tier with unlimited projects is never limited and nothing is counted")
    void requireProjectSlot_shouldNeverLimit_whenTierHasUnlimitedProjects() {
        givenOrg(false, true, null);
        givenTier(5, null);

        assertThatCode(() -> service(false).requireProjectSlot(orgId)).doesNotThrowAnyException();
        verify(projectRepository, never()).countActiveByOrgId(any());
    }

    @Test
    @DisplayName("requireProjectSlot: an internal org is never limited and nothing is counted")
    void requireProjectSlot_shouldNeverLimit_whenInternal() {
        givenOrg(true, false, null);

        assertThatCode(() -> service(false).requireProjectSlot(orgId)).doesNotThrowAnyException();
        verify(projectRepository, never()).countActiveByOrgId(any());
    }

    private void givenMembers(int members, int pendingInvites) {
        when(organisationRepository.countMembers(orgId)).thenReturn(members);
        when(inviteRepository.countPendingByOrgId(orgId)).thenReturn(pendingInvites);
    }

    // --- switch ---

    @Test
    @DisplayName("isLockoutEnabled reflects the property")
    void isLockoutEnabled_shouldReflectProperty() {
        assertThat(service(true).isLockoutEnabled()).isTrue();
        assertThat(service(false).isLockoutEnabled()).isFalse();
    }
}
