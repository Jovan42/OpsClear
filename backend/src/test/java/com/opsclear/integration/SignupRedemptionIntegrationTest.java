package com.opsclear.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsclear.model.EmailSignupModel;
import com.opsclear.model.OrganisationModel;
import com.opsclear.model.UserModel;
import com.opsclear.repository.EmailSignupRepository;
import com.opsclear.repository.OrganisationRepository;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static com.opsclear.generated.jooq.Tables.EMAIL_SIGNUPS;
import static com.opsclear.generated.jooq.Tables.USERS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Sign-up codes are redeemed when the creator makes their organisation (ADR-0066, JOB-443). The default trial is set
 * to 14 days here so a redeemed {@code TRIAL} (30 days in total) is distinguishable from the default.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "opsclear.trial.days=14")
@DisplayName("Sign-up code redemption at organisation creation")
class SignupRedemptionIntegrationTest {

    private static final String EARLY_ACCESS = "early-access";
    private static final String USER_EMAIL = "Ana.Lee@Example.com";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DSLContext dsl;
    @Autowired private OrganisationRepository organisationRepository;
    @Autowired private UserRepository userRepository;
    @MockitoSpyBean private EmailSignupRepository emailSignupRepository;

    private UUID userId;

    @BeforeEach
    void setUp() {
        // TRUNCATE ... CASCADE (UserRepository.deleteAll) clears organisations and email_signups with them
        userRepository.deleteAll();
        emailSignupRepository.deleteAll();

        userId = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(userId).email(USER_EMAIL).name("Ana").build());
    }

    // A redeemed row references its org; leave none behind, or other classes can't delete organisations
    @AfterEach
    void deleteSignups() {
        emailSignupRepository.deleteAll();
    }

    @Test
    @DisplayName("create_shouldGiveA30DayTrial_andMarkTheSignupRedeemed_forATrialCode")
    void create_shouldGiveA30DayTrial_andMarkTheSignupRedeemed_forATrialCode() throws Exception {
        UUID signupId = givenSignup(EARLY_ACCESS, USER_EMAIL, "TRIAL", 0);

        createOrg("ACM").andExpect(status().isCreated())
                .andExpect(jsonPath("$.access.trialEndsAt").isNotEmpty());

        OrganisationModel org = organisationRepository.findByMember(userId).orElseThrow();
        assertTrialDays(org, 30);
        EmailSignupModel signup = findSignup(signupId);
        assertThat(signup.getRedeemedAt()).isNotNull();
        assertThat(signup.getRedeemedOrgId()).isEqualTo(org.getId());
    }

    @Test
    @DisplayName("create_shouldReturnTheRedeemedTrialEnd_inTheResponse")
    void create_shouldReturnTheRedeemedTrialEnd_inTheResponse() throws Exception {
        givenSignup(EARLY_ACCESS, USER_EMAIL, "TRIAL", 0);

        String body = createOrg("ACM").andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();

        Instant shown = Instant.parse(objectMapper.readTree(body).path("access").path("trialEndsAt").asText());
        OrganisationModel org = organisationRepository.findByMember(userId).orElseThrow();
        assertThat(shown).isEqualTo(org.getTrialEndsAt());
    }

    @Test
    @DisplayName("create_shouldMatchTheEmailCaseInsensitively")
    void create_shouldMatchTheEmailCaseInsensitively() throws Exception {
        UUID signupId = givenSignup(EARLY_ACCESS, "ana.lee@example.COM", "TRIAL", 0);

        createOrg("ACM").andExpect(status().isCreated());

        assertTrialDays(organisationRepository.findByMember(userId).orElseThrow(), 30);
        assertThat(findSignup(signupId).getRedeemedAt()).isNotNull();
    }

    @Test
    @DisplayName("create_shouldGiveTheNormalTrial_toASecondOrgByTheSameUser")
    void create_shouldGiveTheNormalTrial_toASecondOrgByTheSameUser() throws Exception {
        UUID signupId = givenSignup(EARLY_ACCESS, USER_EMAIL, "TRIAL", 0);
        createOrg("ACM").andExpect(status().isCreated());
        OrganisationModel first = organisationRepository.findByMember(userId).orElseThrow();
        Instant firstRedeemedAt = findSignup(signupId).getRedeemedAt();
        mockMvc.perform(delete(ApiPaths.organisation(first.getId())).with(caller()))
                .andExpect(status().isNoContent());

        createOrg("BCD").andExpect(status().isCreated());

        OrganisationModel second = organisationRepository.findByMember(userId).orElseThrow();
        assertThat(second.getId()).isNotEqualTo(first.getId());
        assertTrialDays(second, 14);
        EmailSignupModel signup = findSignup(signupId);
        assertThat(signup.getRedeemedOrgId()).isEqualTo(first.getId());
        assertThat(signup.getRedeemedAt()).isEqualTo(firstRedeemedAt);
    }

    @Test
    @DisplayName("create_shouldGiveTheNormalTrial_whenTheUserHasNoSignup")
    void create_shouldGiveTheNormalTrial_whenTheUserHasNoSignup() throws Exception {
        UUID otherSignupId = givenSignup(EARLY_ACCESS, "someone@example.com", "TRIAL", 0);

        createOrg("ACM").andExpect(status().isCreated());

        assertTrialDays(organisationRepository.findByMember(userId).orElseThrow(), 14);
        assertThat(findSignup(otherSignupId).getRedeemedAt()).isNull();
    }

    @Test
    @DisplayName("create_shouldGiveTheNormalTrial_andRedeemNothing_whenTheSignupHasNoCode")
    void create_shouldGiveTheNormalTrial_andRedeemNothing_whenTheSignupHasNoCode() throws Exception {
        UUID signupId = givenSignup(EARLY_ACCESS, USER_EMAIL, null, 0);

        createOrg("ACM").andExpect(status().isCreated());

        assertTrialDays(organisationRepository.findByMember(userId).orElseThrow(), 14);
        EmailSignupModel signup = findSignup(signupId);
        assertThat(signup.getRedeemedAt()).isNull();
        assertThat(signup.getRedeemedOrgId()).isNull();
    }

    @Test
    @DisplayName("create_shouldGiveTheNormalTrial_andRedeemNothing_whenTheStoredCodeIsNoLongerInTheMap")
    void create_shouldGiveTheNormalTrial_andRedeemNothing_whenTheStoredCodeIsNoLongerInTheMap() throws Exception {
        UUID signupId = givenSignup(EARLY_ACCESS, USER_EMAIL, "RETIRED", 0);

        createOrg("ACM").andExpect(status().isCreated());

        assertTrialDays(organisationRepository.findByMember(userId).orElseThrow(), 14);
        assertThat(findSignup(signupId).getRedeemedAt()).isNull();
    }

    @Test
    @DisplayName("create_shouldRedeemOnlyTheOldestUnredeemedSignupWithACode_acrossLists")
    void create_shouldRedeemOnlyTheOldestUnredeemedSignupWithACode_acrossLists() throws Exception {
        UUID noCode = givenSignup("no-code-list", USER_EMAIL, null, 3);
        UUID alreadyRedeemed = givenSignup("redeemed-list", USER_EMAIL, "TRIAL", 2);
        UUID otherOrgId = givenRedeemed(alreadyRedeemed);
        UUID oldest = givenSignup("older-list", USER_EMAIL, "TRIAL", 1);
        UUID newest = givenSignup(EARLY_ACCESS, USER_EMAIL, "TRIAL", 0);

        createOrg("ACM").andExpect(status().isCreated());

        OrganisationModel org = organisationRepository.findByMember(userId).orElseThrow();
        assertThat(findSignup(oldest).getRedeemedOrgId()).isEqualTo(org.getId());
        assertThat(findSignup(newest).getRedeemedAt()).isNull();
        assertThat(findSignup(noCode).getRedeemedAt()).isNull();
        assertThat(findSignup(alreadyRedeemed).getRedeemedOrgId()).isEqualTo(otherOrgId);
    }

    @Test
    @DisplayName("create_shouldRedeemTheCode_forASuperUserToo")
    void create_shouldRedeemTheCode_forASuperUserToo() throws Exception {
        dsl.update(USERS).set(USERS.SUPER_USER, true).where(USERS.ID.eq(userId)).execute();
        UUID signupId = givenSignup(EARLY_ACCESS, USER_EMAIL, "TRIAL", 0);

        createOrg("ACM").andExpect(status().isCreated());

        OrganisationModel org = organisationRepository.findByMember(userId).orElseThrow();
        assertTrialDays(org, 30);
        assertThat(findSignup(signupId).getRedeemedOrgId()).isEqualTo(org.getId());
    }

    @Test
    @DisplayName("create_shouldRollBackTheOrganisation_whenTheRedemptionFails")
    void create_shouldRollBackTheOrganisation_whenTheRedemptionFails() throws Exception {
        UUID signupId = givenSignup(EARLY_ACCESS, USER_EMAIL, "TRIAL", 0);
        doThrow(new IllegalStateException("redemption failed")).when(emailSignupRepository).markRedeemed(any(), any());

        createOrg("ACM").andExpect(status().isInternalServerError());

        assertThat(organisationRepository.findByMember(userId)).isEmpty();
        assertThat(organisationRepository.existsBySlugAndDeletedAtIsNull("ACM")).isFalse();
        EmailSignupModel signup = findSignup(signupId);
        assertThat(signup.getRedeemedAt()).isNull();
        assertThat(signup.getRedeemedOrgId()).isNull();
    }

    // --- helpers ---

    private RequestPostProcessor caller() {
        return jwt().jwt(j -> j.subject(userId.toString()).claim("email", USER_EMAIL).claim("name", "Ana"));
    }

    private ResultActions createOrg(String slug) throws Exception {
        return mockMvc.perform(post(ApiPaths.ORGANISATIONS).with(caller())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("name", "Brightline " + slug, "slug", slug))));
    }

    /** Stores a sign-up created {@code daysAgo} days ago and returns its ID. */
    private UUID givenSignup(String list, String email, String code, int daysAgo) {
        emailSignupRepository.upsert(EmailSignupModel.builder().list(list).email(email).code(code).build());
        UUID id = dsl.select(EMAIL_SIGNUPS.ID).from(EMAIL_SIGNUPS)
                .where(EMAIL_SIGNUPS.LIST.eq(list)).and(EMAIL_SIGNUPS.EMAIL.eq(email))
                .fetchSingle(EMAIL_SIGNUPS.ID);
        dsl.update(EMAIL_SIGNUPS)
                .set(EMAIL_SIGNUPS.CREATED_AT, OffsetDateTime.now(ZoneOffset.UTC).minusDays(daysAgo))
                .where(EMAIL_SIGNUPS.ID.eq(id))
                .execute();
        return id;
    }

    /** Marks the sign-up redeemed by another, earlier org and returns that org's ID. */
    private UUID givenRedeemed(UUID signupId) {
        UUID otherUser = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(otherUser).email("other@example.com").name("Other").build());
        UUID orgId = organisationRepository.save(OrganisationModel.builder()
                .name("Earlier").slug("ERL").createdBy(otherUser).build()).getId();
        emailSignupRepository.markRedeemed(signupId, orgId);
        return orgId;
    }

    private EmailSignupModel findSignup(UUID id) {
        return emailSignupRepository.findByListOrderByCreatedAtDesc(
                        dsl.select(EMAIL_SIGNUPS.LIST).from(EMAIL_SIGNUPS).where(EMAIL_SIGNUPS.ID.eq(id))
                                .fetchSingle(EMAIL_SIGNUPS.LIST))
                .stream().filter(s -> s.getId().equals(id)).findFirst().orElseThrow();
    }

    private static void assertTrialDays(OrganisationModel org, int days) {
        assertThat(Duration.between(org.getCreatedAt(), org.getTrialEndsAt()).toHours())
                .isBetween(days * 24L - 1, days * 24L + 1);
    }
}
