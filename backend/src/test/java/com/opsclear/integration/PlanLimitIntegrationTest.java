package com.opsclear.integration;

import com.opsclear.model.OrgInviteModel;
import com.opsclear.model.OrganisationModel;
import com.opsclear.model.OrganisationRole;
import com.opsclear.model.ProjectMemberModel;
import com.opsclear.model.ProjectMemberRole;
import com.opsclear.model.ProjectModel;
import com.opsclear.model.ProjectStatus;
import com.opsclear.model.SubscriptionTierModel;
import com.opsclear.model.UserModel;
import com.opsclear.repository.BlockReasonRepository;
import com.opsclear.repository.FriendlyIdRepository;
import com.opsclear.repository.JobRepository;
import com.opsclear.repository.JobStatusHistoryRepository;
import com.opsclear.repository.MilestoneRepository;
import com.opsclear.repository.NotificationRepository;
import com.opsclear.repository.OrgInviteRepository;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.ProjectMemberRepository;
import com.opsclear.repository.ProjectRepository;
import com.opsclear.repository.SubscriptionTierRepository;
import com.opsclear.repository.UserRepository;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

import static com.opsclear.generated.jooq.Tables.ORG_SUBSCRIPTIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ADR-0067 member and active project caps (JOB-446): invite, resend, accept, project create and reopen, for a trial
 * org, a paid org on the 5 members / 3 projects tier, an internal org and a tier with unlimited projects. Runs with the
 * lock-out switch off (the default), so trial and locked orgs are told to contact us (ADR-0068);
 * {@link PlanLimitLockoutOnIntegrationTest} runs the same tests with the switch on.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Member and project caps (ADR-0067)")
class PlanLimitIntegrationTest {

    private static final String PLAN_MEMBERS = "Your plan allows 5 members. Upgrade to add more.";
    private static final String PLAN_PROJECTS = "Your plan allows 3 active projects. Upgrade or complete a project.";
    private static final String ORG_FULL = "This organisation is full. Ask the owner to upgrade.";
    private static final String INVITEE_EMAIL = "invitee@test.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private DSLContext dsl;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private OrgInviteRepository inviteRepository;
    @Autowired private JobStatusHistoryRepository jobStatusHistoryRepository;
    @Autowired private JobRepository jobRepository;
    @Autowired private BlockReasonRepository blockReasonRepository;
    @Autowired private MilestoneRepository milestoneRepository;
    @Autowired private ProjectMemberRepository projectMemberRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private OrgSubscriptionRepository subscriptionRepository;
    @Autowired private SubscriptionTierRepository tierRepository;
    @Autowired private OrganisationRepository organisationRepository;
    @Autowired private FriendlyIdRepository friendlyIdRepository;
    @Autowired private UserRepository userRepository;

    private UUID ownerId;
    private UUID inviteeId;
    private UUID orgId;
    private int userCounter;

    // Accepting an invite creates a notification (JOB-279): leave none behind, or they block other classes from
    // deleting organisations and users.
    @AfterEach
    void deleteNotifications() {
        notificationRepository.deleteAll();
    }

    @BeforeEach
    void setUp() {
        notificationRepository.deleteAll();
        inviteRepository.deleteAll();
        jobStatusHistoryRepository.deleteAll();
        jobRepository.deleteAll();
        blockReasonRepository.deleteAll();
        milestoneRepository.deleteAll();
        projectMemberRepository.deleteAll();
        projectRepository.deleteAll();
        subscriptionRepository.deleteAll();
        organisationRepository.deleteAll();
        userRepository.deleteAll();

        ownerId = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(ownerId).email("owner@test.com").name("Owner").build());
        inviteeId = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(inviteeId).email(INVITEE_EMAIL).name("Invitee").build());
    }

    // --- Trial org ---

    @Test
    @DisplayName("Trial: an invite under the cap is created, and that pending invite then fills the cap")
    void trial_invite_shouldCountPendingInvite() throws Exception {
        givenTrialOrg();
        givenMembers(3);

        sendInvite("first@test.com").andExpect(status().isCreated());
        assertThat(inviteRepository.countPendingByOrgId(orgId)).isEqualTo(1);

        expectPlanLimit(sendInvite("second@test.com"), trialMembers());
        assertThat(inviteRepository.countPendingByOrgId(orgId)).isEqualTo(1);
        assertThat(inviteRepository.existsPendingByEmailAndOrgId("second@test.com", orgId)).isFalse();
    }

    @Test
    @DisplayName("Trial: members alone at the cap block an invite")
    void trial_invite_shouldBlockWhenMembersAtCap() throws Exception {
        givenTrialOrg();
        givenMembers(4);

        expectPlanLimit(sendInvite("new@test.com"), trialMembers());
        assertThat(inviteRepository.countPendingByOrgId(orgId)).isZero();
    }

    @Test
    @DisplayName("Trial: resending the invite that holds the last slot works; once over the cap it's blocked")
    void trial_resend_shouldBlockOnlyOverCap() throws Exception {
        givenTrialOrg();
        givenMembers(3);
        OrgInviteModel invite = givenPendingInvite(INVITEE_EMAIL);

        resend(invite).andExpect(status().isOk());
        Instant sentAt = inviteRepository.findById(invite.getId()).orElseThrow().getLastSentAt();
        assertThat(sentAt).isAfter(invite.getLastSentAt());

        inviteRepository.updateLastSentAt(invite.getId(), Instant.now().minus(Duration.ofMinutes(10)));
        Instant before = inviteRepository.findById(invite.getId()).orElseThrow().getLastSentAt();
        givenMembers(1);

        expectPlanLimit(resend(invite), trialMembers());
        assertThat(inviteRepository.findById(invite.getId()).orElseThrow().getLastSentAt()).isEqualTo(before);
    }

    @Test
    @DisplayName("Trial: accept with members at the cap is blocked and the invite stays valid until a slot frees")
    void trial_accept_shouldBlockAndKeepInvite() throws Exception {
        givenTrialOrg();
        UUID leaver = givenMembers(4);
        OrgInviteModel invite = givenPendingInvite(INVITEE_EMAIL);

        expectPlanLimit(accept(invite), trialOrgFull());
        assertThat(organisationRepository.existsMember(orgId, inviteeId)).isFalse();
        assertThat(inviteRepository.findById(invite.getId()).orElseThrow().isPending()).isTrue();
        mockMvc.perform(get(ApiPaths.publicInvite(invite.getToken())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));

        organisationRepository.deleteMember(orgId, leaver);

        accept(invite).andExpect(status().isOk());
        assertThat(organisationRepository.existsMember(orgId, inviteeId)).isTrue();
        assertThat(organisationRepository.countMembers(orgId)).isEqualTo(5);
    }

    @Test
    @DisplayName("Trial: project create at the cap is blocked; completing a project frees the slot")
    void trial_createProject_shouldBlockUntilProjectCompleted() throws Exception {
        givenTrialOrg();
        UUID first = givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);

        expectPlanLimit(createProject("Fourth"), trialProjects());
        assertThat(projectRepository.countActiveByOrgId(orgId)).isEqualTo(3);

        setStatus(first, ProjectStatus.COMPLETED).andExpect(status().isOk());

        createProject("Fourth").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(projectRepository.countActiveByOrgId(orgId)).isEqualTo(3);
    }

    @Test
    @DisplayName("Trial: reopening a completed project at the cap is blocked; under the cap it reopens")
    void trial_reopen_shouldBlockAtCap() throws Exception {
        givenTrialOrg();
        UUID active = givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        UUID completed = givenProject(ProjectStatus.COMPLETED);

        expectPlanLimit(setStatus(completed, ProjectStatus.ACTIVE), trialProjects());
        assertThat(projectRepository.findByIdAndDeletedAtIsNull(completed).orElseThrow().getStatus())
                .isEqualTo(ProjectStatus.COMPLETED);

        setStatus(active, ProjectStatus.COMPLETED).andExpect(status().isOk());

        setStatus(completed, ProjectStatus.ACTIVE).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(projectRepository.findByIdAndDeletedAtIsNull(completed).orElseThrow().getStatus())
                .isEqualTo(ProjectStatus.ACTIVE);
    }

    @Test
    @DisplayName("Trial: an active project set to ACTIVE again at the cap isn't a reopen and passes")
    void trial_activeToActive_shouldPassAtCap() throws Exception {
        givenTrialOrg();
        UUID active = givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);

        setStatus(active, ProjectStatus.ACTIVE).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    @DisplayName("Trial: a completed project set to COMPLETED again at the cap isn't a reopen and passes")
    void trial_completedToCompleted_shouldPassAtCap() throws Exception {
        givenTrialOrg();
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        UUID completed = givenProject(ProjectStatus.COMPLETED);

        setStatus(completed, ProjectStatus.COMPLETED).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    @DisplayName("Expired trial, switch off: not blocked, and the trial caps and contact-us message apply")
    void locked_invite_shouldUseTrialCaps() throws Exception {
        givenOrg(Instant.now().minus(Duration.ofDays(1)));
        givenMembers(4);

        expectPlanLimit(sendInvite("new@test.com"), trialMembers());
    }

    // --- Paid org on the 5 members / 3 projects tier ---

    @Test
    @DisplayName("Paid 5/3: an invite under the cap is created, and that pending invite then fills the cap")
    void paid_invite_shouldCountPendingInvite() throws Exception {
        givenPaidOrg(tier(5, 3));
        givenMembers(3);

        sendInvite("first@test.com").andExpect(status().isCreated());

        expectPlanLimit(sendInvite("second@test.com"), PLAN_MEMBERS);
        assertThat(inviteRepository.countPendingByOrgId(orgId)).isEqualTo(1);
    }

    @Test
    @DisplayName("Paid 5/3: resend over the cap is blocked and nothing is sent")
    void paid_resend_shouldBlockOverCap() throws Exception {
        givenPaidOrg(tier(5, 3));
        givenMembers(4);
        OrgInviteModel invite = givenPendingInvite(INVITEE_EMAIL);

        expectPlanLimit(resend(invite), PLAN_MEMBERS);
        assertThat(inviteRepository.findById(invite.getId()).orElseThrow().getLastSentAt())
                .isEqualTo(invite.getLastSentAt());
    }

    @Test
    @DisplayName("Paid 5/3: accept with members at the cap is blocked and the invite stays valid")
    void paid_accept_shouldBlockAndKeepInvite() throws Exception {
        givenPaidOrg(tier(5, 3));
        givenMembers(4);
        OrgInviteModel invite = givenPendingInvite(INVITEE_EMAIL);

        expectPlanLimit(accept(invite), ORG_FULL);
        assertThat(organisationRepository.existsMember(orgId, inviteeId)).isFalse();
        assertThat(inviteRepository.findById(invite.getId()).orElseThrow().isPending()).isTrue();
    }

    @Test
    @DisplayName("Paid 5/3: project create at the cap is blocked; a completed project doesn't count")
    void paid_createProject_shouldBlockAtCap() throws Exception {
        givenPaidOrg(tier(5, 3));
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.COMPLETED);

        createProject("Third").andExpect(status().isCreated());

        expectPlanLimit(createProject("Fourth"), PLAN_PROJECTS);
        assertThat(projectRepository.countActiveByOrgId(orgId)).isEqualTo(3);
    }

    @Test
    @DisplayName("Paid 5/3: reopening a completed project at the cap is blocked")
    void paid_reopen_shouldBlockAtCap() throws Exception {
        givenPaidOrg(tier(5, 3));
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        UUID completed = givenProject(ProjectStatus.COMPLETED);

        expectPlanLimit(setStatus(completed, ProjectStatus.ACTIVE), PLAN_PROJECTS);
        assertThat(projectRepository.findByIdAndDeletedAtIsNull(completed).orElseThrow().getStatus())
                .isEqualTo(ProjectStatus.COMPLETED);
    }

    // --- Internal org and unlimited projects ---

    @Test
    @DisplayName("Internal: never limited, for invite, resend, accept, project create and reopen")
    void internal_shouldNeverBeLimited() throws Exception {
        givenTrialOrg();
        subscriptionRepository.create(orgId, tier(5, 3).getId(), "MONTHLY", Set.of());
        dsl.update(ORG_SUBSCRIPTIONS).set(ORG_SUBSCRIPTIONS.IS_INTERNAL, true)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).execute();
        givenMembers(4);
        OrgInviteModel invite = givenPendingInvite(INVITEE_EMAIL);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        UUID completed = givenProject(ProjectStatus.COMPLETED);

        sendInvite("new@test.com").andExpect(status().isCreated());
        resend(invite).andExpect(status().isOk());
        accept(invite).andExpect(status().isOk());
        createProject("Fourth").andExpect(status().isCreated());
        setStatus(completed, ProjectStatus.ACTIVE).andExpect(status().isOk());

        assertThat(organisationRepository.countMembers(orgId)).isEqualTo(6);
        assertThat(projectRepository.countActiveByOrgId(orgId)).isEqualTo(5);
    }

    @Test
    @DisplayName("Paid 5/unlimited: projects are never limited, members still are")
    void unlimitedProjects_shouldLimitOnlyMembers() throws Exception {
        givenPaidOrg(tier(5, null));
        givenMembers(4);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        givenProject(ProjectStatus.ACTIVE);
        UUID completed = givenProject(ProjectStatus.COMPLETED);

        createProject("Fourth").andExpect(status().isCreated());
        setStatus(completed, ProjectStatus.ACTIVE).andExpect(status().isOk());
        assertThat(projectRepository.countActiveByOrgId(orgId)).isEqualTo(5);

        expectPlanLimit(sendInvite("new@test.com"), PLAN_MEMBERS);
    }

    // --- Trial and locked messages, switch off (overridden for the switch on) ---

    protected String trialMembers() {
        return "Your trial allows 5 members. Contact us at support@opsclear.app to add more.";
    }

    protected String trialProjects() {
        return "Your trial allows 3 active projects. Complete a project, or contact us at support@opsclear.app "
                + "for more.";
    }

    protected String trialOrgFull() {
        return "This organisation is full. Ask the owner to contact us.";
    }

    // --- Helpers ---

    private RequestPostProcessor owner() {
        return jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", "owner@test.com").claim("name", "Owner"));
    }

    private RequestPostProcessor invitee() {
        return jwt().jwt(j -> j.subject(inviteeId.toString()).claim("email", INVITEE_EMAIL).claim("name", "Invitee"));
    }

    private void givenTrialOrg() {
        givenOrg(Instant.now().plus(Duration.ofDays(20)));
    }

    protected void givenOrg(Instant trialEndsAt) {
        orgId = organisationRepository.save(OrganisationModel.builder()
                .name("Acme").slug("ACM").createdBy(ownerId).trialEndsAt(trialEndsAt).build()).getId();
        organisationRepository.saveMember(orgId, ownerId, OrganisationRole.OWNER);
        friendlyIdRepository.seedForOrg(orgId);
    }

    private void givenPaidOrg(SubscriptionTierModel tier) {
        givenOrg(null);
        subscriptionRepository.create(orgId, tier.getId(), "MONTHLY", Set.of());
        subscriptionRepository.updateFromPaddleWebhook(orgId, "sub_test_" + orgId, "ACTIVE", null, null, null);
    }

    private SubscriptionTierModel tier(int maxMembers, Integer maxProjects) {
        return tierRepository.findAll().stream()
                .filter(t -> t.getMaxMembers() == maxMembers)
                .filter(t -> maxProjects == null ? t.getMaxProjects() == null : maxProjects.equals(t.getMaxProjects()))
                .findFirst().orElseThrow();
    }

    /** Adds members besides the owner and returns the last one. */
    protected UUID givenMembers(int count) {
        UUID last = null;
        for (int i = 0; i < count; i++) {
            last = UUID.randomUUID();
            userCounter++;
            userRepository.save(UserModel.builder().id(last)
                    .email("member" + userCounter + "@test.com").name("Member " + userCounter).build());
            organisationRepository.saveMember(orgId, last, OrganisationRole.MEMBER);
        }
        return last;
    }

    // Last sent outside the resend cooldown, truncated like Postgres stores it
    private OrgInviteModel givenPendingInvite(String email) {
        return inviteRepository.save(OrgInviteModel.builder().organisationId(orgId).email(email)
                .invitedBy(ownerId).token("tok-" + UUID.randomUUID())
                .expiresAt(Instant.now().plus(Duration.ofDays(7)))
                .lastSentAt(Instant.now().minus(Duration.ofMinutes(10)).truncatedTo(ChronoUnit.MICROS))
                .build());
    }

    private UUID givenProject(ProjectStatus status) {
        UUID projectId = projectRepository.save(ProjectModel.builder().name("Project " + UUID.randomUUID())
                .ownerId(ownerId).organisationId(orgId).status(status).build()).getId();
        projectMemberRepository.save(ProjectMemberModel.builder()
                .projectId(projectId).userId(ownerId).role(ProjectMemberRole.OWNER).build());
        return projectId;
    }

    protected ResultActions sendInvite(String email) throws Exception {
        return mockMvc.perform(post(ApiPaths.orgInvites(orgId)).with(owner())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\": \"" + email + "\"}"));
    }

    private ResultActions resend(OrgInviteModel invite) throws Exception {
        return mockMvc.perform(post(ApiPaths.resendInvite(orgId, invite.getId())).with(owner()));
    }

    private ResultActions accept(OrgInviteModel invite) throws Exception {
        return mockMvc.perform(post(ApiPaths.acceptInvite(invite.getToken())).with(invitee()));
    }

    private ResultActions createProject(String name) throws Exception {
        return mockMvc.perform(post(ApiPaths.PROJECTS).with(owner())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"" + name + "\"}"));
    }

    private ResultActions setStatus(UUID projectId, ProjectStatus status) throws Exception {
        return mockMvc.perform(patch(ApiPaths.projectStatus(projectId)).with(owner())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\": \"" + status + "\"}"));
    }

    private static void expectPlanLimit(ResultActions result, String message) throws Exception {
        result.andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("PlanLimitReached"))
                .andExpect(jsonPath("$.message").value(message));
    }
}
