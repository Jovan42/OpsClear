package com.opsclear.integration;

import com.opsclear.model.OrganisationModel;
import com.opsclear.model.OrganisationRole;
import com.opsclear.model.ProjectMemberModel;
import com.opsclear.model.ProjectMemberRole;
import com.opsclear.model.ProjectModel;
import com.opsclear.model.UserModel;
import com.opsclear.repository.JobRepository;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.ProjectMemberRepository;
import com.opsclear.repository.ProjectRepository;
import com.opsclear.repository.SubscriptionAddonRepository;
import com.opsclear.repository.SubscriptionTierRepository;
import com.opsclear.repository.UserRepository;
import org.jooq.DSLContext;

import static com.opsclear.generated.jooq.Tables.ORG_SUBSCRIPTIONS;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Add-on gating — dashboard endpoint")
class AddonGatingIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private DSLContext dsl;
    @Autowired private OrgSubscriptionRepository subscriptionRepository;
    @Autowired private OrganisationRepository organisationRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private ProjectMemberRepository projectMemberRepository;
    @Autowired private JobRepository jobRepository;
    @Autowired private SubscriptionTierRepository tierRepository;
    @Autowired private SubscriptionAddonRepository addonRepository;
    @Autowired private UserRepository userRepository;

    private UUID ownerId;
    private UUID orgId;
    private UUID projectId;
    private UUID tierId;
    private UUID dashboardAddonId;
    private UUID notesAddonId;

    @BeforeEach
    void setUp() {
        projectMemberRepository.deleteAll();
        jobRepository.deleteAll();
        projectRepository.deleteAll();
        subscriptionRepository.deleteAll();
        organisationRepository.deleteAll();
        userRepository.deleteAll();

        ownerId = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(ownerId).email("owner@test.com").name("Owner").build());

        OrganisationModel org = organisationRepository.save(
                OrganisationModel.builder().name("Test Org").slug("TST").createdBy(ownerId).build());
        orgId = org.getId();
        organisationRepository.saveMember(orgId, ownerId, OrganisationRole.OWNER);

        ProjectModel project = projectRepository.save(
                ProjectModel.builder().name("Test Project").ownerId(ownerId).organisationId(orgId).build());
        projectId = project.getId();
        projectMemberRepository.save(ProjectMemberModel.builder()
                .projectId(projectId).userId(ownerId).role(ProjectMemberRole.OWNER).build());

        tierId = tierRepository.findAll().getFirst().getId();
        dashboardAddonId = addonRepository.findAll().stream()
                .filter(a -> a.getKey().equals("DASHBOARD")).findFirst().orElseThrow().getId();
        notesAddonId = addonRepository.findAll().stream()
                .filter(a -> a.getKey().equals("NOTES")).findFirst().orElseThrow().getId();
    }

    @Test
    @DisplayName("Should return 200 when DASHBOARD add-on is active and billing is real")
    void dashboardGet_shouldReturn200_whenAddonActive() throws Exception {
        subscriptionRepository.create(orgId, tierId, "MONTHLY", Set.of(dashboardAddonId));
        markRealBilling();

        mockMvc.perform(get(ApiPaths.dashboard(projectId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", "owner@test.com"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should return 403 when DASHBOARD add-on is not in subscription")
    void dashboardGet_shouldReturn403_whenAddonNotActive() throws Exception {
        subscriptionRepository.create(orgId, tierId, "MONTHLY", Set.of(notesAddonId));
        markRealBilling();

        mockMvc.perform(get(ApiPaths.dashboard(projectId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", "owner@test.com"))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("ADR-0067: should return 200 for a trial org with no subscription (every add-on in the trial)")
    void dashboardGet_shouldReturn200_whenTrial() throws Exception {
        organisationRepository.updateTrialEndsAt(orgId, Instant.now().plus(Duration.ofDays(10)));

        mockMvc.perform(get(ApiPaths.dashboard(projectId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", "owner@test.com"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("ADR-0067 amendment: with the lock-out switch off, an org whose trial ended keeps every add-on")
    void dashboardGet_shouldReturn200_whenTrialEndedAndSwitchOff() throws Exception {
        organisationRepository.updateTrialEndsAt(orgId, Instant.now().minus(Duration.ofDays(1)));

        mockMvc.perform(get(ApiPaths.dashboard(projectId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", "owner@test.com"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should return 403 for a PAST_DUE paid org without the add-on")
    void dashboardGet_shouldReturn403_whenPastDueWithoutAddon() throws Exception {
        subscriptionRepository.create(orgId, tierId, "MONTHLY", Set.of(notesAddonId));
        subscriptionRepository.updateFromPaddleWebhook(orgId, "sub_test_" + orgId, "PAST_DUE", null, null, null);
        organisationRepository.updateTrialEndsAt(orgId, Instant.now().plus(Duration.ofDays(10)));

        mockMvc.perform(get(ApiPaths.dashboard(projectId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", "owner@test.com"))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Should return 200 when org is internal (bypasses add-on check)")
    void dashboardGet_shouldReturn200_whenOrgIsInternal() throws Exception {
        subscriptionRepository.create(orgId, tierId, "MONTHLY", Set.of());
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.IS_INTERNAL, true)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();

        mockMvc.perform(get(ApiPaths.dashboard(projectId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", "owner@test.com"))))
                .andExpect(status().isOk());
    }

    private void markRealBilling() {
        subscriptionRepository.updateFromPaddleWebhook(orgId, "sub_test_" + orgId, "ACTIVE", null, null, null);
    }
}
