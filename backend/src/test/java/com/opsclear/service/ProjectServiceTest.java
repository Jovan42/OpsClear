package com.opsclear.service;

import com.opsclear.dto.CreateProjectRequest;
import com.opsclear.aop.AddonCode;
import com.opsclear.dto.UpdateProjectRequest;
import com.opsclear.dto.UpdateProjectSettingsRequest;
import com.opsclear.exception.BadRequestException;
import com.opsclear.exception.ConflictException;
import com.opsclear.exception.ForbiddenException;
import com.opsclear.exception.NotFoundException;
import com.opsclear.exception.PlanLimitReachedException;
import com.opsclear.model.JobSection;
import com.opsclear.model.ProjectMemberModel;
import com.opsclear.model.ProjectMemberRole;
import com.opsclear.model.ProjectModel;
import com.opsclear.model.ProjectStatus;
import com.opsclear.model.UserModel;
import com.opsclear.exception.ErrorMessages;
import com.opsclear.model.OrganisationModel;
import com.opsclear.repository.BlockReasonRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.ProjectLinkRepository;
import com.opsclear.repository.ProjectMemberRepository;
import com.opsclear.repository.ProjectRepository;
import com.opsclear.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProjectServiceTest {

    @Mock
    private ProjectRepository projectRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private ProjectMemberRepository projectMemberRepository;

    @Mock
    private BlockReasonRepository blockReasonRepository;

    @Mock
    private OrganisationRepository organisationRepository;

    @Mock
    private ProjectLinkRepository projectLinkRepository;

    @Mock
    private FriendlyIdService friendlyIdService;

    @Mock
    private AddonAccessChecker addonAccessChecker;

    @Mock
    private OrgAccessService orgAccessService;

    private ProjectService projectService;

    private UserModel testOwner;
    private UUID ownerId;
    private UUID orgId;

    @BeforeEach
    void setUp() {
        projectService = new ProjectService(projectRepository, userRepository, projectMemberRepository,
                blockReasonRepository, organisationRepository, projectLinkRepository, friendlyIdService,
                addonAccessChecker, orgAccessService);
        ownerId = UUID.randomUUID();
        testOwner = UserModel.builder()
                .id(ownerId)
                .email("owner@example.com")
                .name("Test Owner")
                .build();
        orgId = UUID.randomUUID();
        OrganisationModel org = OrganisationModel.builder()
                .id(orgId).name("Test Org").slug("TST").createdBy(ownerId).build();
        // Default: all callers belong to an org. Individual tests override for "no org" scenarios.
        // lenient() — the getDirectory tests below use findMemberRole instead, never touching this stub.
        lenient().when(organisationRepository.findByMember(any())).thenReturn(Optional.of(org));
    }

    @Test
    @DisplayName("Should create project and add creator as OWNER member")
    void create_shouldCreateProjectAndAddOwnerMembership() {
        CreateProjectRequest request = CreateProjectRequest.builder()
                .name("Acme Corp")
                .description("Main project")
                .build();

        ProjectModel saved = ProjectModel.builder()
                .id(UUID.randomUUID())
                .name("Acme Corp")
                .description("Main project")
                .ownerId(ownerId)
                .build();

        when(userRepository.findById(ownerId)).thenReturn(Optional.of(testOwner));
        when(projectRepository.save(any(ProjectModel.class))).thenReturn(saved);
        when(projectMemberRepository.save(any(ProjectMemberModel.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ProjectModel result = projectService.create(request, ownerId);

        assertThat(result.getName()).isEqualTo("Acme Corp");
        assertThat(result.getOwnerId()).isEqualTo(ownerId);

        ArgumentCaptor<ProjectMemberModel> memberCaptor = ArgumentCaptor.forClass(ProjectMemberModel.class);
        verify(projectMemberRepository).save(memberCaptor.capture());
        assertThat(memberCaptor.getValue().getRole()).isEqualTo(ProjectMemberRole.OWNER);
        assertThat(memberCaptor.getValue().getUserId()).isEqualTo(ownerId);
        verify(orgAccessService).requireProjectSlot(orgId);
    }

    @Test
    @DisplayName("create_shouldThrowPlanLimitReachedAndSaveNothing_whenNoActiveProjectSlot")
    void create_shouldThrowPlanLimitReachedAndSaveNothing_whenNoActiveProjectSlot() {
        CreateProjectRequest request = CreateProjectRequest.builder().name("Acme Corp").build();
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(testOwner));
        doThrow(new PlanLimitReachedException("full")).when(orgAccessService).requireProjectSlot(orgId);

        assertThatThrownBy(() -> projectService.create(request, ownerId))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("full");
        verify(projectRepository, never()).save(any());
        verifyNoInteractions(friendlyIdService, projectMemberRepository);
    }

    @Test
    @DisplayName("Should seed block reasons when provided at project creation")
    void create_shouldSeedBlockReasons_whenProvided() {
        CreateProjectRequest request = CreateProjectRequest.builder()
                .name("Acme Corp")
                .blockReasons(List.of("Waiting on client", "Missing spec"))
                .build();

        ProjectModel saved = ProjectModel.builder()
                .id(UUID.randomUUID())
                .name("Acme Corp")
                .ownerId(ownerId)
                .build();

        when(userRepository.findById(ownerId)).thenReturn(Optional.of(testOwner));
        when(projectRepository.save(any(ProjectModel.class))).thenReturn(saved);
        when(projectMemberRepository.save(any(ProjectMemberModel.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        projectService.create(request, ownerId);

        verify(blockReasonRepository, times(2)).findOrCreate(any(UUID.class), any(String.class));
    }

    @Test
    @DisplayName("Should not call blockReasonRepository when no block reasons provided")
    void create_shouldNotSeedBlockReasons_whenNoneProvided() {
        CreateProjectRequest request = CreateProjectRequest.builder()
                .name("Acme Corp")
                .build();

        ProjectModel saved = ProjectModel.builder()
                .id(UUID.randomUUID())
                .name("Acme Corp")
                .ownerId(ownerId)
                .build();

        when(userRepository.findById(ownerId)).thenReturn(Optional.of(testOwner));
        when(projectRepository.save(any(ProjectModel.class))).thenReturn(saved);
        when(projectMemberRepository.save(any(ProjectMemberModel.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        projectService.create(request, ownerId);

        verify(blockReasonRepository, never()).findOrCreate(any(UUID.class), any(String.class));
    }

    @Test
    @DisplayName("create_shouldThrowConflictException_whenNameAlreadyExistsForSameOwner")
    void create_shouldThrow_whenNameAlreadyExistsForSameOwner() {
        CreateProjectRequest request = CreateProjectRequest.builder()
                .name("Acme Corp")
                .build();

        when(userRepository.findById(ownerId)).thenReturn(Optional.of(testOwner));
        when(projectRepository.existsByNameAndOwnerIdAndDeletedAtIsNull("Acme Corp", ownerId)).thenReturn(true);

        assertThatThrownBy(() -> projectService.create(request, ownerId))
                .isInstanceOf(ConflictException.class)
                .hasMessage("A project with this name already exists");
    }

    @Test
    @DisplayName("Should throw NotFoundException when user does not exist")
    void create_shouldThrow_whenUserNotFound() {
        CreateProjectRequest request = CreateProjectRequest.builder()
                .name("Acme Corp")
                .build();

        when(userRepository.findById(ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.create(request, ownerId))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("User not found");
    }

    @Test
    @DisplayName("Should return active projects where user is a member")
    void getProjectsForMember_shouldReturnProjects() {
        ProjectModel project = ProjectModel.builder()
                .id(UUID.randomUUID())
                .name("Acme Corp")
                .ownerId(ownerId)
                .ownerName(testOwner.getName())
                .status(ProjectStatus.ACTIVE)
                .build();

        when(projectRepository.findByMemberIdAndStatusAndDeletedAtIsNull(ownerId, ProjectStatus.ACTIVE))
                .thenReturn(List.of(project));

        List<ProjectModel> result = projectService.getProjectsForMember(ownerId, ProjectStatus.ACTIVE);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().getName()).isEqualTo("Acme Corp");
    }

    @Test
    @DisplayName("Should return project by ID for a member")
    void getById_shouldReturnProject_forMember() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId)
                .name("Acme Corp")
                .ownerId(ownerId)
                .ownerName(testOwner.getName())
                .build();

        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId)
                .userId(ownerId)
                .role(ProjectMemberRole.MEMBER)
                .build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId))
                .thenReturn(Optional.of(membership));

        ProjectModel result = projectService.getById(projectId, ownerId);

        assertThat(result.getId()).isEqualTo(projectId);
        assertThat(result.getName()).isEqualTo("Acme Corp");
    }

    @Test
    @DisplayName("Should throw NotFoundException when project not found")
    void getById_shouldThrow_whenNotFound() {
        UUID projectId = UUID.randomUUID();
        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.getById(projectId, ownerId))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Project not found");
    }

    @Test
    @DisplayName("Should throw ForbiddenException when requester is not a member")
    void getById_shouldThrow_whenNotMember() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder().id(projectId).name("Acme Corp").ownerId(ownerId).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.getById(projectId, ownerId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("You are not a member of this project");
    }

    @Test
    @DisplayName("Should update project name and description for OWNER")
    void update_shouldUpdateProject_forOwner() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId)
                .name("Old Name")
                .description("Old desc")
                .ownerId(ownerId)
                .ownerName(testOwner.getName())
                .build();

        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId)
                .userId(ownerId)
                .role(ProjectMemberRole.OWNER)
                .build();

        UpdateProjectRequest request = UpdateProjectRequest.builder()
                .name("New Name")
                .description("New desc")
                .build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId))
                .thenReturn(Optional.of(membership));
        when(projectRepository.save(any(ProjectModel.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        ProjectModel result = projectService.update(projectId, request, ownerId);

        assertThat(result.getName()).isEqualTo("New Name");
        assertThat(result.getDescription()).isEqualTo("New desc");
    }

    @Test
    @DisplayName("update_shouldThrowConflictException_whenNameTakenByAnotherActiveProject")
    void update_shouldThrow_whenNameTakenByAnotherActiveProject() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId).name("Old Name").ownerId(ownerId).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(ownerId).role(ProjectMemberRole.OWNER).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId))
                .thenReturn(Optional.of(membership));
        when(projectRepository.existsByNameAndOwnerIdAndIdNotAndDeletedAtIsNull("Taken Name", ownerId, projectId))
                .thenReturn(true);

        UpdateProjectRequest request = UpdateProjectRequest.builder().name("Taken Name").build();
        assertThatThrownBy(() -> projectService.update(projectId, request, ownerId))
                .isInstanceOf(ConflictException.class)
                .hasMessage("A project with this name already exists");
    }

    @Test
    @DisplayName("Should throw ForbiddenException when MEMBER tries to update project")
    void update_shouldThrow_whenMemberRole() {
        UUID projectId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder().id(projectId).name("Acme").ownerId(ownerId).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(memberId).role(ProjectMemberRole.MEMBER).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, memberId))
                .thenReturn(Optional.of(membership));

        UpdateProjectRequest request = UpdateProjectRequest.builder().name("x").build();
        assertThatThrownBy(() -> projectService.update(projectId, request, memberId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("Insufficient permissions: OWNER or ADMIN role required");
    }

    @Test
    @DisplayName("Should throw NotFoundException when project is not found on update")
    void update_shouldThrow_whenProjectNotFound() {
        UUID projectId = UUID.randomUUID();
        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.empty());

        UpdateProjectRequest request = UpdateProjectRequest.builder().name("x").build();
        assertThatThrownBy(() -> projectService.update(projectId, request, ownerId))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Project not found");
    }

    @Test
    @DisplayName("Should throw ForbiddenException when non-member tries to update project")
    void update_shouldThrow_whenNotMember() {
        UUID projectId = UUID.randomUUID();
        UUID outsiderId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder().id(projectId).name("Acme").ownerId(ownerId).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, outsiderId))
                .thenReturn(Optional.empty());

        UpdateProjectRequest request = UpdateProjectRequest.builder().name("x").build();
        assertThatThrownBy(() -> projectService.update(projectId, request, outsiderId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("You are not a member of this project");
    }

    @Test
    @DisplayName("Should soft delete project for OWNER")
    void softDelete_shouldSetDeletedAt_forOwner() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId)
                .name("Acme Corp")
                .ownerId(ownerId)
                .ownerName(testOwner.getName())
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId)
                .userId(ownerId)
                .role(ProjectMemberRole.OWNER)
                .build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId))
                .thenReturn(Optional.of(membership));
        when(projectRepository.save(any(ProjectModel.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        projectService.softDelete(projectId, ownerId);

        ArgumentCaptor<ProjectModel> captor = ArgumentCaptor.forClass(ProjectModel.class);
        verify(projectRepository).save(captor.capture());
        assertThat(captor.getValue().isDeleted()).isTrue();
        assertThat(captor.getValue().getDeletedAt()).isNotNull();
    }

    @Test
    @DisplayName("Should throw ForbiddenException when ADMIN tries to delete project")
    void softDelete_shouldThrow_whenAdminRole() {
        UUID projectId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder().id(projectId).name("Acme").ownerId(ownerId).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(adminId).role(ProjectMemberRole.ADMIN).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, adminId))
                .thenReturn(Optional.of(membership));

        assertThatThrownBy(() -> projectService.softDelete(projectId, adminId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("Insufficient permissions: OWNER role required");
    }

    @Test
    @DisplayName("Should throw ForbiddenException when non-member tries to delete project")
    void softDelete_shouldThrow_whenNotMember() {
        UUID projectId = UUID.randomUUID();
        UUID outsiderId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder().id(projectId).name("Acme").ownerId(ownerId).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, outsiderId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.softDelete(projectId, outsiderId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("You are not a member of this project");
    }

    @Test
    @DisplayName("Should throw NotFoundException when soft deleting non-existent project")
    void softDelete_shouldThrow_whenNotFound() {
        UUID projectId = UUID.randomUUID();
        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.softDelete(projectId, ownerId))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Project not found");
    }

    // --- updateStatus ---

    @Test
    @DisplayName("updateStatus_shouldCompleteProject_whenNoOpenJobs")
    void updateStatus_shouldCompleteProject_whenNoOpenJobs() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId).name("Acme").ownerId(ownerId).status(ProjectStatus.ACTIVE).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(ownerId).role(ProjectMemberRole.OWNER).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId)).thenReturn(Optional.of(membership));
        when(projectRepository.countOpenJobsByProjectId(projectId)).thenReturn(0);
        when(projectRepository.save(any(ProjectModel.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ProjectModel result = projectService.updateStatus(projectId, ProjectStatus.COMPLETED, ownerId);

        assertThat(result.getStatus()).isEqualTo(ProjectStatus.COMPLETED);
        ArgumentCaptor<ProjectModel> captor = ArgumentCaptor.forClass(ProjectModel.class);
        verify(projectRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(ProjectStatus.COMPLETED);
        verifyNoInteractions(orgAccessService);
    }

    @Test
    @DisplayName("updateStatus_shouldThrowConflictException_whenProjectHasOpenJobs")
    void updateStatus_shouldThrowConflict_whenProjectHasOpenJobs() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId).name("Acme").ownerId(ownerId).status(ProjectStatus.ACTIVE).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(ownerId).role(ProjectMemberRole.OWNER).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId)).thenReturn(Optional.of(membership));
        when(projectRepository.countOpenJobsByProjectId(projectId)).thenReturn(3);

        assertThatThrownBy(() -> projectService.updateStatus(projectId, ProjectStatus.COMPLETED, ownerId))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("3 job(s)");
    }

    @Test
    @DisplayName("updateStatus_shouldReactivateProject_whenSettingActive")
    void updateStatus_shouldReactivateProject_whenSettingActive() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId).name("Acme").ownerId(ownerId).organisationId(orgId)
                .status(ProjectStatus.COMPLETED).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(ownerId).role(ProjectMemberRole.OWNER).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId)).thenReturn(Optional.of(membership));
        when(projectRepository.save(any(ProjectModel.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ProjectModel result = projectService.updateStatus(projectId, ProjectStatus.ACTIVE, ownerId);

        assertThat(result.getStatus()).isEqualTo(ProjectStatus.ACTIVE);
        verify(projectRepository, never()).countOpenJobsByProjectId(any());
        verify(orgAccessService).requireProjectSlot(orgId);
    }

    // ADR-0067: reopening a completed project takes an active project slot
    @Test
    @DisplayName("updateStatus_shouldThrowPlanLimitReachedAndKeepCompleted_whenReopeningWithNoActiveProjectSlot")
    void updateStatus_shouldThrowPlanLimitReachedAndKeepCompleted_whenReopeningWithNoActiveProjectSlot() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId).name("Acme").ownerId(ownerId).organisationId(orgId)
                .status(ProjectStatus.COMPLETED).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(ownerId).role(ProjectMemberRole.OWNER).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId)).thenReturn(Optional.of(membership));
        doThrow(new PlanLimitReachedException("full")).when(orgAccessService).requireProjectSlot(orgId);

        assertThatThrownBy(() -> projectService.updateStatus(projectId, ProjectStatus.ACTIVE, ownerId))
                .isInstanceOf(PlanLimitReachedException.class)
                .hasMessage("full");
        verify(projectRepository, never()).save(any());
        assertThat(project.getStatus()).isEqualTo(ProjectStatus.COMPLETED);
    }

    @Test
    @DisplayName("updateStatus_shouldNotCheckProjectSlot_whenActiveProjectSetActiveAgain")
    void updateStatus_shouldNotCheckProjectSlot_whenActiveProjectSetActiveAgain() {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId).name("Acme").ownerId(ownerId).organisationId(orgId)
                .status(ProjectStatus.ACTIVE).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(ownerId).role(ProjectMemberRole.OWNER).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, ownerId)).thenReturn(Optional.of(membership));
        when(projectRepository.save(any(ProjectModel.class))).thenAnswer(invocation -> invocation.getArgument(0));

        ProjectModel result = projectService.updateStatus(projectId, ProjectStatus.ACTIVE, ownerId);

        assertThat(result.getStatus()).isEqualTo(ProjectStatus.ACTIVE);
        verifyNoInteractions(orgAccessService);
    }

    @Test
    @DisplayName("updateStatus_shouldThrowForbiddenException_whenRequesterIsAdmin")
    void updateStatus_shouldThrowForbidden_whenAdmin() {
        UUID projectId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder().id(projectId).name("Acme").ownerId(ownerId).build();
        ProjectMemberModel membership = ProjectMemberModel.builder()
                .projectId(projectId).userId(adminId).role(ProjectMemberRole.ADMIN).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, adminId)).thenReturn(Optional.of(membership));

        assertThatThrownBy(() -> projectService.updateStatus(projectId, ProjectStatus.COMPLETED, adminId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("Insufficient permissions: OWNER role required");
    }

    @Test
    @DisplayName("updateStatus_shouldThrowForbiddenException_whenRequesterIsNotMember")
    void updateStatus_shouldThrowForbidden_whenNotMember() {
        UUID projectId = UUID.randomUUID();
        UUID outsiderId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder().id(projectId).name("Acme").ownerId(ownerId).build();

        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, outsiderId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.updateStatus(projectId, ProjectStatus.COMPLETED, outsiderId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("You are not a member of this project");
    }

    @Test
    @DisplayName("updateStatus_shouldThrowNotFoundException_whenProjectNotFound")
    void updateStatus_shouldThrowNotFound_whenProjectNotFound() {
        UUID projectId = UUID.randomUUID();
        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.updateStatus(projectId, ProjectStatus.COMPLETED, ownerId))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Project not found");
    }

    // --- Org membership enforcement ---

    @Test
    @DisplayName("create_shouldThrowForbiddenException_whenCallerHasNoOrg")
    void create_shouldThrow_whenCallerHasNoOrg() {
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.empty());

        CreateProjectRequest request = CreateProjectRequest.builder().name("Test").build();
        assertThatThrownBy(() -> projectService.create(request, ownerId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Organisation.NOT_IN_ORG);
    }

    @Test
    @DisplayName("getProjectsForMember_shouldThrowForbiddenException_whenCallerHasNoOrg")
    void getProjectsForMember_shouldThrow_whenCallerHasNoOrg() {
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.getProjectsForMember(ownerId, null))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Organisation.NOT_IN_ORG);
    }

    @Test
    @DisplayName("getById_shouldThrowForbiddenException_whenCallerHasNoOrg")
    void getById_shouldThrow_whenCallerHasNoOrg() {
        UUID projectId = UUID.randomUUID();
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.getById(projectId, ownerId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Organisation.NOT_IN_ORG);
    }

    @Test
    @DisplayName("update_shouldThrowForbiddenException_whenCallerHasNoOrg")
    void update_shouldThrow_whenCallerHasNoOrg() {
        UUID projectId = UUID.randomUUID();
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.empty());

        UpdateProjectRequest request = UpdateProjectRequest.builder().name("x").build();
        assertThatThrownBy(() -> projectService.update(projectId, request, ownerId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Organisation.NOT_IN_ORG);
    }

    @Test
    @DisplayName("softDelete_shouldThrowForbiddenException_whenCallerHasNoOrg")
    void softDelete_shouldThrow_whenCallerHasNoOrg() {
        UUID projectId = UUID.randomUUID();
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.softDelete(projectId, ownerId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Organisation.NOT_IN_ORG);
    }

    @Test
    @DisplayName("updateStatus_shouldThrowForbiddenException_whenCallerHasNoOrg")
    void updateStatus_shouldThrow_whenCallerHasNoOrg() {
        UUID projectId = UUID.randomUUID();
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.updateStatus(projectId, ProjectStatus.COMPLETED, ownerId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Organisation.NOT_IN_ORG);
    }

    @Test
    @DisplayName("getDirectory_shouldReturnDirectory_whenCallerIsOwnerOrAdmin")
    void getDirectory_shouldReturnDirectory_whenCallerIsOwnerOrAdmin() {
        UUID orgId = UUID.randomUUID();
        List<com.opsclear.model.ProjectDirectoryEntryModel> directory = List.of(
                com.opsclear.model.ProjectDirectoryEntryModel.builder()
                        .id(UUID.randomUUID())
                        .friendlyId("PRJ-001")
                        .name("Orphaned project")
                        .ownerId(ownerId)
                        .ownerName("Test Owner")
                        .status(ProjectStatus.ACTIVE)
                        .memberCount(0)
                        .build());
        when(organisationRepository.findMemberRole(orgId, ownerId))
                .thenReturn(Optional.of(com.opsclear.model.OrganisationRole.OWNER));
        when(projectRepository.findDirectoryByOrgId(orgId)).thenReturn(directory);

        List<com.opsclear.model.ProjectDirectoryEntryModel> result = projectService.getDirectory(orgId, ownerId);

        assertThat(result).isEqualTo(directory);
    }

    @Test
    @DisplayName("getDirectory_shouldThrowForbiddenException_whenCallerIsPlainMember")
    void getDirectory_shouldThrow_whenCallerIsPlainMember() {
        UUID orgId = UUID.randomUUID();
        when(organisationRepository.findMemberRole(orgId, ownerId))
                .thenReturn(Optional.of(com.opsclear.model.OrganisationRole.MEMBER));

        assertThatThrownBy(() -> projectService.getDirectory(orgId, ownerId))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Organisation.INSUFFICIENT_PERMISSIONS_OWNER_OR_ADMIN);
    }

    @Test
    @DisplayName("getDirectory_shouldThrowNotFoundException_whenOrgDoesNotExist")
    void getDirectory_shouldThrow_whenOrgDoesNotExist() {
        UUID orgId = UUID.randomUUID();
        when(organisationRepository.findMemberRole(orgId, ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.getDirectory(orgId, ownerId))
                .isInstanceOf(NotFoundException.class)
                .hasMessage(ErrorMessages.Organisation.NOT_FOUND);
    }

    // --- updateSettings (ADR-0052, JOB-285) ---

    private static final UUID SETTINGS_ORG_ID = UUID.randomUUID();

    private UUID givenSettingsProject(boolean gateOn, ProjectStatus status) {
        return givenSettingsProject(gateOn, status, List.of());
    }

    private UUID givenSettingsProject(boolean gateOn, ProjectStatus status, List<JobSection> hidden) {
        UUID projectId = UUID.randomUUID();
        ProjectModel project = ProjectModel.builder()
                .id(projectId).name("Acme").ownerId(ownerId).organisationId(SETTINGS_ORG_ID)
                .status(status).requireCompletionApproval(gateOn).hiddenJobSections(new ArrayList<>(hidden))
                .build();
        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.of(project));
        return projectId;
    }

    private void givenSettingsCaller(UUID projectId, UUID userId, ProjectMemberRole role) {
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, userId)).thenReturn(Optional.of(
                ProjectMemberModel.builder().projectId(projectId).userId(userId).role(role).build()));
    }

    private void givenSaveReturnsArgument() {
        when(projectRepository.save(any(ProjectModel.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private static UpdateProjectSettingsRequest gate(Boolean value) {
        return UpdateProjectSettingsRequest.builder().requireCompletionApproval(value).build();
    }

    @Test
    @DisplayName("updateSettings: Owner turns the gate on when the org has the APPROVALS add-on")
    void updateSettings_shouldEnableGate_whenOwnerAndAddonActive() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        when(addonAccessChecker.isAddonUsableForWrites(SETTINGS_ORG_ID, AddonCode.APPROVALS)).thenReturn(true);
        givenSaveReturnsArgument();

        ProjectModel result = projectService.updateSettings(projectId, ownerId, gate(true));

        assertThat(result.isRequireCompletionApproval()).isTrue();
        ArgumentCaptor<ProjectModel> captor = ArgumentCaptor.forClass(ProjectModel.class);
        verify(projectRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(projectId);
        assertThat(captor.getValue().isRequireCompletionApproval()).isTrue();
    }

    @Test
    @DisplayName("updateSettings: Admin turns the gate on when the org has the APPROVALS add-on")
    void updateSettings_shouldEnableGate_whenAdmin() {
        UUID adminId = UUID.randomUUID();
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, adminId, ProjectMemberRole.ADMIN);
        when(addonAccessChecker.isAddonUsableForWrites(SETTINGS_ORG_ID, AddonCode.APPROVALS)).thenReturn(true);
        givenSaveReturnsArgument();

        ProjectModel result = projectService.updateSettings(projectId, adminId, gate(true));

        assertThat(result.isRequireCompletionApproval()).isTrue();
        verify(projectRepository).save(any(ProjectModel.class));
    }

    @Test
    @DisplayName("updateSettings: Admin turns the gate off without the add-on being checked")
    void updateSettings_shouldDisableGate_withoutAddonCheck() {
        UUID adminId = UUID.randomUUID();
        UUID projectId = givenSettingsProject(true, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, adminId, ProjectMemberRole.ADMIN);
        givenSaveReturnsArgument();

        ProjectModel result = projectService.updateSettings(projectId, adminId, gate(false));

        assertThat(result.isRequireCompletionApproval()).isFalse();
        ArgumentCaptor<ProjectModel> captor = ArgumentCaptor.forClass(ProjectModel.class);
        verify(projectRepository).save(captor.capture());
        assertThat(captor.getValue().isRequireCompletionApproval()).isFalse();
        verifyNoInteractions(addonAccessChecker);
    }

    @Test
    @DisplayName("updateSettings: Member gets 403 and nothing is saved")
    void updateSettings_shouldThrowForbidden_whenMember() {
        UUID memberId = UUID.randomUUID();
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, memberId, ProjectMemberRole.MEMBER);

        assertThatThrownBy(() -> projectService.updateSettings(projectId, memberId, gate(true)))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Member.INSUFFICIENT_PERMISSIONS_OWNER_OR_ADMIN);
        verify(projectRepository, never()).save(any());
        verifyNoInteractions(addonAccessChecker);
    }

    @Test
    @DisplayName("updateSettings: a caller who is not a project member gets 403")
    void updateSettings_shouldThrowForbidden_whenNotAMember() {
        UUID outsiderId = UUID.randomUUID();
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        when(projectMemberRepository.findByProjectIdAndUserId(projectId, outsiderId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.updateSettings(projectId, outsiderId, gate(true)))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Member.NOT_A_MEMBER);
        verify(projectRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateSettings: turning the gate on without a usable APPROVALS add-on (missing or past due) gets 403")
    void updateSettings_shouldThrowForbidden_whenEnablingWithoutAddon() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        when(addonAccessChecker.isAddonUsableForWrites(SETTINGS_ORG_ID, AddonCode.APPROVALS)).thenReturn(false);

        assertThatThrownBy(() -> projectService.updateSettings(projectId, ownerId, gate(true)))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Project.COMPLETION_GATE_REQUIRES_APPROVALS_ADDON);
        verify(projectRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateSettings: a completed project gets 409 and nothing is saved")
    void updateSettings_shouldThrowConflict_whenProjectCompleted() {
        UUID projectId = givenSettingsProject(true, ProjectStatus.COMPLETED);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);

        assertThatThrownBy(() -> projectService.updateSettings(projectId, ownerId, gate(false)))
                .isInstanceOf(ConflictException.class)
                .hasMessage(ErrorMessages.Project.COMPLETED_NO_MUTATIONS);
        verify(projectRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateSettings: a missing project gets 404")
    void updateSettings_shouldThrowNotFound_whenProjectMissing() {
        UUID projectId = UUID.randomUUID();
        when(projectRepository.findByIdAndDeletedAtIsNull(projectId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.updateSettings(projectId, ownerId, gate(true)))
                .isInstanceOf(NotFoundException.class)
                .hasMessage(ErrorMessages.Project.NOT_FOUND);
    }

    @Test
    @DisplayName("updateSettings: a caller outside any organisation gets 403")
    void updateSettings_shouldThrowForbidden_whenNotInOrg() {
        UUID projectId = UUID.randomUUID();
        when(organisationRepository.findByMember(ownerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> projectService.updateSettings(projectId, ownerId, gate(true)))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Organisation.NOT_IN_ORG);
        verify(projectRepository, never()).findByIdAndDeletedAtIsNull(any());
    }

    @Test
    @DisplayName("updateSettings: an empty body (null field) changes nothing and returns the project")
    void updateSettings_shouldLeaveSettingUnchanged_whenFieldNull() {
        UUID projectId = givenSettingsProject(true, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);

        ProjectModel result = projectService.updateSettings(projectId, ownerId, gate(null));

        assertThat(result.getId()).isEqualTo(projectId);
        assertThat(result.isRequireCompletionApproval()).isTrue();
        verify(projectRepository, never()).save(any());
        verifyNoInteractions(addonAccessChecker);
    }

    @Test
    @DisplayName("updateSettings: re-sending the current value is a no-op, so an on gate stays on without the add-on")
    void updateSettings_shouldNotCheckAddon_whenGateAlreadyOn() {
        UUID projectId = givenSettingsProject(true, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);

        ProjectModel result = projectService.updateSettings(projectId, ownerId, gate(true));

        assertThat(result.isRequireCompletionApproval()).isTrue();
        verify(projectRepository, never()).save(any());
        verifyNoInteractions(addonAccessChecker);
    }

    // --- updateSettings: hiddenJobSections (ADR-0053, JOB-300) ---

    private static UpdateProjectSettingsRequest sections(JobSection... values) {
        return UpdateProjectSettingsRequest.builder().hiddenJobSections(Arrays.asList(values)).build();
    }

    private ProjectModel capturedSave() {
        ArgumentCaptor<ProjectModel> captor = ArgumentCaptor.forClass(ProjectModel.class);
        verify(projectRepository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("updateSettings: Owner hides sections, stored in enum order, without any add-on check")
    void updateSettings_shouldSetHiddenSections_whenOwner() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        givenSaveReturnsArgument();

        ProjectModel result = projectService.updateSettings(projectId, ownerId,
                sections(JobSection.LINKS, JobSection.NOTES));

        assertThat(result.getHiddenJobSections()).containsExactly(JobSection.NOTES, JobSection.LINKS);
        ProjectModel saved = capturedSave();
        assertThat(saved.getId()).isEqualTo(projectId);
        assertThat(saved.getHiddenJobSections()).containsExactly(JobSection.NOTES, JobSection.LINKS);
        assertThat(saved.isRequireCompletionApproval()).isFalse();
        verifyNoInteractions(addonAccessChecker);
    }

    @Test
    @DisplayName("updateSettings: Admin can hide sections")
    void updateSettings_shouldSetHiddenSections_whenAdmin() {
        UUID adminId = UUID.randomUUID();
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, adminId, ProjectMemberRole.ADMIN);
        givenSaveReturnsArgument();

        ProjectModel result = projectService.updateSettings(projectId, adminId, sections(JobSection.STATUS_HISTORY));

        assertThat(result.getHiddenJobSections()).containsExactly(JobSection.STATUS_HISTORY);
        assertThat(capturedSave().getHiddenJobSections()).containsExactly(JobSection.STATUS_HISTORY);
    }

    @Test
    @DisplayName("updateSettings: an empty list clears every hidden section")
    void updateSettings_shouldClearHiddenSections_whenEmptyList() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE,
                List.of(JobSection.NOTES, JobSection.APPROVALS));
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        givenSaveReturnsArgument();

        ProjectModel result = projectService.updateSettings(projectId, ownerId, sections());

        assertThat(result.getHiddenJobSections()).isEmpty();
        assertThat(capturedSave().getHiddenJobSections()).isEmpty();
    }

    @Test
    @DisplayName("updateSettings: duplicate sections are stored once")
    void updateSettings_shouldDeduplicateHiddenSections() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        givenSaveReturnsArgument();

        projectService.updateSettings(projectId, ownerId,
                sections(JobSection.NOTES, JobSection.LINKS, JobSection.NOTES, JobSection.LINKS));

        assertThat(capturedSave().getHiddenJobSections()).containsExactly(JobSection.NOTES, JobSection.LINKS);
    }

    @Test
    @DisplayName("updateSettings: a null (unknown) section gets 400 and nothing is saved")
    void updateSettings_shouldThrowBadRequest_whenSectionUnknown() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);

        assertThatThrownBy(() -> projectService.updateSettings(projectId, ownerId,
                sections(JobSection.NOTES, null)))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(ErrorMessages.Project.UNKNOWN_JOB_SECTION);
        verify(projectRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateSettings: an invalid section rejects the whole request, so the gate isn't changed either")
    void updateSettings_shouldNotChangeGate_whenSectionUnknown() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        UpdateProjectSettingsRequest request = UpdateProjectSettingsRequest.builder()
                .requireCompletionApproval(true).hiddenJobSections(Arrays.asList((JobSection) null)).build();

        assertThatThrownBy(() -> projectService.updateSettings(projectId, ownerId, request))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(ErrorMessages.Project.UNKNOWN_JOB_SECTION);
        verify(projectRepository, never()).save(any());
        verifyNoInteractions(addonAccessChecker);
    }

    @Test
    @DisplayName("updateSettings: Member gets 403 when hiding sections")
    void updateSettings_shouldThrowForbidden_whenMemberHidesSections() {
        UUID memberId = UUID.randomUUID();
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, memberId, ProjectMemberRole.MEMBER);

        assertThatThrownBy(() -> projectService.updateSettings(projectId, memberId, sections(JobSection.NOTES)))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Member.INSUFFICIENT_PERMISSIONS_OWNER_OR_ADMIN);
        verify(projectRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateSettings: a completed project gets 409 when hiding sections")
    void updateSettings_shouldThrowConflict_whenCompletedProjectHidesSections() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.COMPLETED);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);

        assertThatThrownBy(() -> projectService.updateSettings(projectId, ownerId, sections(JobSection.NOTES)))
                .isInstanceOf(ConflictException.class)
                .hasMessage(ErrorMessages.Project.COMPLETED_NO_MUTATIONS);
        verify(projectRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateSettings: an absent hiddenJobSections leaves the stored sections unchanged")
    void updateSettings_shouldLeaveHiddenSections_whenFieldAbsent() {
        UUID projectId = givenSettingsProject(true, ProjectStatus.ACTIVE, List.of(JobSection.LINKS));
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        givenSaveReturnsArgument();

        ProjectModel result = projectService.updateSettings(projectId, ownerId, gate(false));

        assertThat(result.isRequireCompletionApproval()).isFalse();
        assertThat(result.getHiddenJobSections()).containsExactly(JobSection.LINKS);
        ProjectModel saved = capturedSave();
        assertThat(saved.isRequireCompletionApproval()).isFalse();
        assertThat(saved.getHiddenJobSections()).containsExactly(JobSection.LINKS);
    }

    @Test
    @DisplayName("updateSettings: changing only hiddenJobSections leaves the gate unchanged and skips the add-on check")
    void updateSettings_shouldLeaveGate_whenOnlySectionsSent() {
        UUID projectId = givenSettingsProject(true, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        givenSaveReturnsArgument();

        ProjectModel result = projectService.updateSettings(projectId, ownerId, sections(JobSection.APPROVALS));

        assertThat(result.isRequireCompletionApproval()).isTrue();
        ProjectModel saved = capturedSave();
        assertThat(saved.isRequireCompletionApproval()).isTrue();
        assertThat(saved.getHiddenJobSections()).containsExactly(JobSection.APPROVALS);
        verifyNoInteractions(addonAccessChecker);
    }

    @Test
    @DisplayName("updateSettings: gate and sections are both applied in one save when both change")
    void updateSettings_shouldUpdateBoth_whenBothChange() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        when(addonAccessChecker.isAddonUsableForWrites(SETTINGS_ORG_ID, AddonCode.APPROVALS)).thenReturn(true);
        givenSaveReturnsArgument();
        UpdateProjectSettingsRequest request = UpdateProjectSettingsRequest.builder()
                .requireCompletionApproval(true).hiddenJobSections(List.of(JobSection.RELATIONSHIPS)).build();

        projectService.updateSettings(projectId, ownerId, request);

        ProjectModel saved = capturedSave();
        assertThat(saved.isRequireCompletionApproval()).isTrue();
        assertThat(saved.getHiddenJobSections()).containsExactly(JobSection.RELATIONSHIPS);
    }

    @Test
    @DisplayName("updateSettings: the add-on check still guards the gate when sections change in the same request")
    void updateSettings_shouldThrowForbidden_whenEnablingGateWithoutAddonAlongsideSections() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE);
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);
        when(addonAccessChecker.isAddonUsableForWrites(SETTINGS_ORG_ID, AddonCode.APPROVALS)).thenReturn(false);
        UpdateProjectSettingsRequest request = UpdateProjectSettingsRequest.builder()
                .requireCompletionApproval(true).hiddenJobSections(List.of(JobSection.NOTES)).build();

        assertThatThrownBy(() -> projectService.updateSettings(projectId, ownerId, request))
                .isInstanceOf(ForbiddenException.class)
                .hasMessage(ErrorMessages.Project.COMPLETION_GATE_REQUIRES_APPROVALS_ADDON);
        verify(projectRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateSettings: the same set of sections in another order, with duplicates, is a no-op")
    void updateSettings_shouldNotSave_whenSectionsUnchanged() {
        UUID projectId = givenSettingsProject(false, ProjectStatus.ACTIVE,
                List.of(JobSection.NOTES, JobSection.LINKS));
        givenSettingsCaller(projectId, ownerId, ProjectMemberRole.OWNER);

        ProjectModel result = projectService.updateSettings(projectId, ownerId,
                sections(JobSection.LINKS, JobSection.NOTES, JobSection.LINKS));

        assertThat(result.getHiddenJobSections()).containsExactly(JobSection.NOTES, JobSection.LINKS);
        verify(projectRepository, never()).save(any());
    }
}
