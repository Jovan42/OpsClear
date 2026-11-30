package com.opsclear.service;

import com.opsclear.config.TrialProperties;
import com.opsclear.dto.CreateOrganisationRequest;
import com.opsclear.dto.UpdateOrganisationRequest;
import com.opsclear.exception.ConflictException;
import com.opsclear.exception.ForbiddenException;
import com.opsclear.exception.NotFoundException;
import com.opsclear.model.EmailSignupModel;
import com.opsclear.model.OrganisationModel;
import com.opsclear.model.OrganisationRole;
import com.opsclear.model.UserModel;
import com.opsclear.repository.EmailSignupRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OrganisationService")
class OrganisationServiceTest {

    @Mock private OrganisationRepository organisationRepository;
    @Mock private UserRepository userRepository;
    @Mock private FriendlyIdService friendlyIdService;
    @Mock private EmailSignupRepository emailSignupRepository;

    private static final TrialProperties TRIAL = new TrialProperties(30, 5, 3);

    private OrganisationService organisationService;

    private UUID ownerId;
    private UUID memberId;
    private UUID orgId;
    private UserModel owner;
    private OrganisationModel org;

    @BeforeEach
    void setUp() {
        organisationService = service(TRIAL, true);

        ownerId = UUID.randomUUID();
        memberId = UUID.randomUUID();
        orgId = UUID.randomUUID();

        owner = UserModel.builder().id(ownerId).email("owner@example.com").name("Owner").build();

        org = OrganisationModel.builder()
                .id(orgId)
                .name("Acme Corp")
                .slug("ACM")
                .createdBy(ownerId)
                .createdByName("Owner")
                .createdAt(Instant.now())
                .build();
    }

    private OrganisationService service(TrialProperties trial, boolean signupOpen) {
        return new OrganisationService(organisationRepository, userRepository, friendlyIdService, trial,
                emailSignupRepository, signupOpen);
    }

    // --- create ---

    @Test
    @DisplayName("create_shouldCreateOrg_andAddCallerAsOwner")
    void create_shouldCreateOrg_andAddCallerAsOwner() {
        CreateOrganisationRequest request = new CreateOrganisationRequest("Acme Corp", "acm");

        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.existsBySlugAndDeletedAtIsNull("acm")).thenReturn(false);
        when(organisationRepository.save(any())).thenReturn(org);

        OrganisationModel result = organisationService.create(request, ownerId);

        assertThat(result.getName()).isEqualTo("Acme Corp");
        assertThat(result.getSlug()).isEqualTo("ACM");

        ArgumentCaptor<OrganisationModel> captor = ArgumentCaptor.forClass(OrganisationModel.class);
        verify(organisationRepository).save(captor.capture());
        assertThat(captor.getValue().getCreatedBy()).isEqualTo(ownerId);

        verify(organisationRepository).saveMember(orgId, ownerId, OrganisationRole.OWNER);
        verify(friendlyIdService).seedForOrg(orgId);
    }

    @Test
    @DisplayName("create_shouldStartATrialOfTheConfiguredDays (ADR-0067)")
    void create_shouldStartATrialOfTheConfiguredDays() {
        organisationService = service(new TrialProperties(14, 5, 3), true);
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.save(any())).thenReturn(org);

        Instant before = Instant.now();
        organisationService.create(new CreateOrganisationRequest("Acme Corp", "acm"), ownerId);
        Instant after = Instant.now();

        ArgumentCaptor<OrganisationModel> captor = ArgumentCaptor.forClass(OrganisationModel.class);
        verify(organisationRepository).save(captor.capture());
        assertThat(captor.getValue().getTrialEndsAt())
                .isBetween(before.plus(Duration.ofDays(14)), after.plus(Duration.ofDays(14)));
    }

    @Test
    @DisplayName("create_shouldRedeemTheCreatorsSignupCode_andSetTheTrialFromItsBenefit (ADR-0066)")
    void create_shouldRedeemTheCreatorsSignupCode_andSetTheTrialFromItsBenefit() {
        organisationService = service(new TrialProperties(14, 5, 3), true);
        UUID signupId = UUID.randomUUID();
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.save(any())).thenReturn(org);
        when(emailSignupRepository.findOldestUnredeemedWithCode("owner@example.com"))
                .thenReturn(Optional.of(EmailSignupModel.builder().id(signupId).code("TRIAL").build()));

        OrganisationModel result =
                organisationService.create(new CreateOrganisationRequest("Acme Corp", "acm"), ownerId);

        Instant expected = org.getCreatedAt().plus(Duration.ofDays(30));
        assertThat(result.getTrialEndsAt()).isEqualTo(expected);
        verify(organisationRepository).updateTrialEndsAt(orgId, expected);
        verify(emailSignupRepository).markRedeemed(signupId, orgId);
    }

    @Test
    @DisplayName("create_shouldKeepTheDefaultTrial_whenTheCreatorHasNoSignupWithACode")
    void create_shouldKeepTheDefaultTrial_whenTheCreatorHasNoSignupWithACode() {
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.save(any())).thenReturn(org);
        when(emailSignupRepository.findOldestUnredeemedWithCode("owner@example.com")).thenReturn(Optional.empty());

        organisationService.create(new CreateOrganisationRequest("Acme Corp", "acm"), ownerId);

        verify(organisationRepository, never()).updateTrialEndsAt(any(), any());
        verify(emailSignupRepository, never()).markRedeemed(any(), any());
    }

    @Test
    @DisplayName("create_shouldRedeemNothing_whenTheStoredCodeIsNoLongerInTheMap")
    void create_shouldRedeemNothing_whenTheStoredCodeIsNoLongerInTheMap() {
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.save(any())).thenReturn(org);
        when(emailSignupRepository.findOldestUnredeemedWithCode("owner@example.com"))
                .thenReturn(Optional.of(EmailSignupModel.builder().id(UUID.randomUUID()).code("RETIRED").build()));

        organisationService.create(new CreateOrganisationRequest("Acme Corp", "acm"), ownerId);

        verify(organisationRepository, never()).updateTrialEndsAt(any(), any());
        verify(emailSignupRepository, never()).markRedeemed(any(), any());
    }

    @Test
    @DisplayName("create_shouldThrowNotFoundException_whenUserDoesNotExist")
    void create_shouldThrowNotFoundException_whenUserDoesNotExist() {
        when(userRepository.findById(ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> organisationService.create(
                new CreateOrganisationRequest("Acme", "ACM"), ownerId))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("create_shouldThrowConflictException_whenCallerAlreadyBelongsToAnOrganisation")
    void create_shouldThrowConflictException_whenCallerAlreadyBelongsToAnOrganisation() {
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.of(org));

        assertThatThrownBy(() -> organisationService.create(
                new CreateOrganisationRequest("Second Corp", "SEC"), ownerId))
                .isInstanceOf(ConflictException.class);

        verify(organisationRepository, never()).save(any());
    }

    @Test
    @DisplayName("create_shouldThrowConflictException_whenSlugAlreadyExists")
    void create_shouldThrowConflictException_whenSlugAlreadyExists() {
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.existsBySlugAndDeletedAtIsNull("ACM")).thenReturn(true);

        assertThatThrownBy(() -> organisationService.create(
                new CreateOrganisationRequest("Acme", "ACM"), ownerId))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("create_shouldThrowConflictException_whenSaveRacesPastTheAvailabilityCheck")
    void create_shouldThrowConflictException_whenSaveRacesPastTheAvailabilityCheck() {
        // JOB-238: requireSlugAvailable() passing doesn't guarantee the INSERT still
        // will — a concurrent request for the same slug can win the race. The DB's
        // partial unique index (V039) is the real guard; this asserts that violation is
        // translated into the same clean 409 instead of surfacing as a raw 500.
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.existsBySlugAndDeletedAtIsNull("ACM")).thenReturn(false);
        when(organisationRepository.save(any()))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate key"));

        assertThatThrownBy(() -> organisationService.create(
                new CreateOrganisationRequest("Acme", "ACM"), ownerId))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("create_shouldThrowForbiddenException_whenSignupClosedAndCallerIsNotSuperUser")
    void create_shouldThrowForbiddenException_whenSignupClosedAndCallerIsNotSuperUser() {
        OrganisationService closed =
                service(TRIAL, false);
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));

        assertThatThrownBy(() -> closed.create(new CreateOrganisationRequest("Acme", "ACM"), ownerId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("Sign-up is closed until launch");

        verify(organisationRepository, never()).save(any());
    }

    @Test
    @DisplayName("create_shouldCreateOrg_whenSignupClosedAndCallerIsSuperUser")
    void create_shouldCreateOrg_whenSignupClosedAndCallerIsSuperUser() {
        OrganisationService closed =
                service(TRIAL, false);
        owner.setSuperUser(true);
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));
        when(organisationRepository.existsBySlugAndDeletedAtIsNull("ACM")).thenReturn(false);
        when(organisationRepository.save(any())).thenReturn(org);

        assertThat(closed.create(new CreateOrganisationRequest("Acme", "ACM"), ownerId)).isSameAs(org);

        verify(organisationRepository).saveMember(orgId, ownerId, OrganisationRole.OWNER);
    }

    @Test
    @DisplayName("isSignupOpen_shouldReflectTheSetting")
    void isSignupOpen_shouldReflectTheSetting() {
        assertThat(organisationService.isSignupOpen()).isTrue();
        assertThat(service(TRIAL, false)
                .isSignupOpen()).isFalse();
    }

    // --- getById ---

    @Test
    @DisplayName("getById_shouldReturnOrg_whenCallerIsMember")
    void getById_shouldReturnOrg_whenCallerIsMember() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, ownerId)).thenReturn(Optional.of(OrganisationRole.OWNER));

        OrganisationModel result = organisationService.getById(orgId, ownerId);

        assertThat(result.getId()).isEqualTo(orgId);
    }

    @Test
    @DisplayName("getById_shouldThrowNotFoundException_whenOrgDoesNotExist")
    void getById_shouldThrowNotFoundException_whenOrgDoesNotExist() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> organisationService.getById(orgId, ownerId))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("getById_shouldThrowForbiddenException_whenCallerIsNotMember")
    void getById_shouldThrowForbiddenException_whenCallerIsNotMember() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> organisationService.getById(orgId, ownerId))
                .isInstanceOf(ForbiddenException.class);
    }

    // --- update ---

    @Test
    @DisplayName("update_shouldUpdateNameAndSlug_whenCallerIsOwner")
    void update_shouldUpdateNameAndSlug_whenCallerIsOwner() {
        UpdateOrganisationRequest request = new UpdateOrganisationRequest("New Name", "NEW");
        OrganisationModel updated = OrganisationModel.builder()
                .id(orgId).name("New Name").slug("NEW").createdBy(ownerId).createdAt(Instant.now()).build();

        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, ownerId)).thenReturn(Optional.of(OrganisationRole.OWNER));
        when(organisationRepository.existsBySlugAndIdNotAndDeletedAtIsNull("NEW", orgId)).thenReturn(false);
        when(organisationRepository.save(any())).thenReturn(updated);

        OrganisationModel result = organisationService.update(orgId, request, ownerId);

        assertThat(result.getName()).isEqualTo("New Name");
        assertThat(result.getSlug()).isEqualTo("NEW");
    }

    @Test
    @DisplayName("update_shouldThrowForbiddenException_whenCallerIsNotOwner")
    void update_shouldThrowForbiddenException_whenCallerIsNotOwner() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, memberId)).thenReturn(Optional.of(OrganisationRole.MEMBER));

        assertThatThrownBy(() -> organisationService.update(
                orgId, new UpdateOrganisationRequest("X", "XX"), memberId))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("update_shouldThrowConflictException_whenSlugTakenByAnotherOrg")
    void update_shouldThrowConflictException_whenSlugTakenByAnotherOrg() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, ownerId)).thenReturn(Optional.of(OrganisationRole.OWNER));
        when(organisationRepository.existsBySlugAndIdNotAndDeletedAtIsNull("XYZ", orgId)).thenReturn(true);

        assertThatThrownBy(() -> organisationService.update(
                orgId, new UpdateOrganisationRequest("X", "XYZ"), ownerId))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("update_shouldThrowConflictException_whenSaveRacesPastTheAvailabilityCheck")
    void update_shouldThrowConflictException_whenSaveRacesPastTheAvailabilityCheck() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, ownerId)).thenReturn(Optional.of(OrganisationRole.OWNER));
        when(organisationRepository.existsBySlugAndIdNotAndDeletedAtIsNull("XYZ", orgId)).thenReturn(false);
        when(organisationRepository.save(any()))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("duplicate key"));

        assertThatThrownBy(() -> organisationService.update(
                orgId, new UpdateOrganisationRequest("X", "XYZ"), ownerId))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    @DisplayName("update_shouldThrowForbiddenException_whenCallerIsNotMember")
    void update_shouldThrowForbiddenException_whenCallerIsNotMember() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, memberId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> organisationService.update(
                orgId, new UpdateOrganisationRequest("X", "XX"), memberId))
                .isInstanceOf(ForbiddenException.class);
    }

    // --- getMyOrganisation ---

    @Test
    @DisplayName("getMyOrganisation_shouldReturnOrg_whenCallerIsMember")
    void getMyOrganisation_shouldReturnOrg_whenCallerIsMember() {
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.of(org));

        var result = organisationService.getMyOrganisation(ownerId);

        assertThat(result).isPresent();
        assertThat(result.get().getId()).isEqualTo(orgId);
    }

    @Test
    @DisplayName("getMyOrganisation_shouldReturnEmpty_whenCallerHasNoOrg")
    void getMyOrganisation_shouldReturnEmpty_whenCallerHasNoOrg() {
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.empty());

        var result = organisationService.getMyOrganisation(ownerId);

        assertThat(result).isEmpty();
    }

    // --- softDelete ---

    @Test
    @DisplayName("softDelete_shouldMarkDeleted_whenCallerIsOwner")
    void softDelete_shouldMarkDeleted_whenCallerIsOwner() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, ownerId)).thenReturn(Optional.of(OrganisationRole.OWNER));
        when(organisationRepository.save(any())).thenReturn(org);

        organisationService.softDelete(orgId, ownerId);

        ArgumentCaptor<OrganisationModel> captor = ArgumentCaptor.forClass(OrganisationModel.class);
        verify(organisationRepository).save(captor.capture());
        assertThat(captor.getValue().getDeletedAt()).isNotNull();
    }

    @Test
    @DisplayName("softDelete_shouldThrowForbiddenException_whenCallerIsNotOwner")
    void softDelete_shouldThrowForbiddenException_whenCallerIsNotOwner() {
        when(organisationRepository.findByIdAndDeletedAtIsNull(orgId)).thenReturn(Optional.of(org));
        when(organisationRepository.findMemberRole(orgId, memberId)).thenReturn(Optional.of(OrganisationRole.ADMIN));

        assertThatThrownBy(() -> organisationService.softDelete(orgId, memberId))
                .isInstanceOf(ForbiddenException.class);
    }
}
