package com.opsclear.integration;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import com.opsclear.model.OrganisationModel;
import com.opsclear.model.OrganisationRole;
import com.opsclear.model.SubscriptionTierModel;
import com.opsclear.model.UserModel;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.SubscriptionTierRepository;
import com.opsclear.repository.UserRepository;
import com.opsclear.scheduler.TrialEmailJob;
import io.sentry.Sentry;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.opsclear.generated.jooq.Tables.ORGANISATIONS;
import static com.opsclear.generated.jooq.Tables.ORG_SUBSCRIPTIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockStatic;

/**
 * {@link TrialEmailJob} against the real database and an in-memory SMTP server (ADR-0067, JOB-447), with the
 * lock-out switch off (the default): which orgs get which email, once, to every owner in their language, with the
 * "contact us" texts. {@link TrialEmailJobLockoutIntegrationTest} covers the switch on.
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("TrialEmailJob (ADR-0067), lock-out switch off")
class TrialEmailJobIntegrationTest {

    // No reply-to in the test profile, so the contact lines name the support address instead of "reply"
    private static final String CONTACT_EN = "Write to support@opsclear.app to keep going.";
    private static final String CONTACT_SR = "Pišite na support@opsclear.app da biste nastavili sa radom.";

    // In-memory SMTP on the test profile's spring.mail.port (3025), fresh for every test
    @RegisterExtension
    static final GreenMailExtension GREEN_MAIL = new GreenMailExtension(ServerSetupTest.SMTP);

    @Autowired private TrialEmailJob trialEmailJob;
    @Autowired private DSLContext dsl;
    @Autowired private OrganisationRepository organisationRepository;
    @Autowired private OrgSubscriptionRepository subscriptionRepository;
    @Autowired private SubscriptionTierRepository tierRepository;
    @Autowired private UserRepository userRepository;

    private Instant now;

    @BeforeEach
    void setUp() {
        subscriptionRepository.deleteAll();
        organisationRepository.deleteAll();
        userRepository.deleteAll();
        // Whole microseconds, as stored in TIMESTAMPTZ, so the sent-at columns compare equal
        now = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    @Test
    @DisplayName("Ending soon: every owner gets it once, in their language with en fallback; members get nothing")
    void ending_shouldEmailEveryOwnerOnceInTheirLanguage() throws Exception {
        UUID orgId = org("Acme", "ACM", now.plus(Duration.ofDays(2)));
        member(orgId, "ana@example.com", OrganisationRole.OWNER, "sr");
        member(orgId, "olga@example.com", OrganisationRole.OWNER, null);
        member(orgId, "eve@example.com", OrganisationRole.OWNER, "de");
        member(orgId, "max@example.com", OrganisationRole.ADMIN, "en");
        member(orgId, "mia@example.com", OrganisationRole.MEMBER, "en");

        assertThat(trialEmailJob.sendTrialEmails(now)).isEqualTo(1);

        Map<String, MimeMessage> emails = received(3);
        assertThat(emails).containsOnlyKeys("ana@example.com", "olga@example.com", "eve@example.com");
        assertThat(emails.get("ana@example.com").getSubject())
                .isEqualTo("Probni period organizacije Acme na OpsClear-u uskoro ističe");
        assertThat(part(emails.get("ana@example.com"), "text/plain"))
                .contains("Vaš probni period na OpsClear-u ističe ")
                .contains(CONTACT_SR)
                .doesNotContain("Pretplatite se");
        for (String english : List.of("olga@example.com", "eve@example.com")) {
            MimeMessage email = emails.get(english);
            assertThat(email.getSubject()).isEqualTo("Your OpsClear trial for Acme ends soon");
            assertThat(part(email, "text/plain"))
                    .contains("Your OpsClear trial ends on ")
                    .contains(CONTACT_EN)
                    .contains("http://app.test/org/settings#billing")
                    .doesNotContain("Subscribe");
            assertThat(part(email, "text/html")).contains("View your plan</a>");
        }
        assertThat(endingSentAt(orgId)).isEqualTo(now);
        assertThat(endedSentAt(orgId)).isNull();

        // The second run sends nothing
        assertThat(trialEmailJob.sendTrialEmails(now.plus(Duration.ofHours(1)))).isZero();
        assertThat(GREEN_MAIL.getReceivedMessages()).hasSize(3);
        assertThat(endingSentAt(orgId)).isEqualTo(now);
    }

    @Test
    @DisplayName("Ended: the owner gets it once, neutral: the org keeps working, the data is safe, no Subscribe")
    void ended_shouldEmailOwnerOnceWithoutClaimingAccessStops() throws Exception {
        UUID orgId = org("Acme", "ACM", now.minus(Duration.ofDays(1)));
        member(orgId, "ana@example.com", OrganisationRole.OWNER, "en");
        // The ending email went out earlier; the ended one is tracked separately
        organisationRepository.markTrialEndingEmailSent(orgId, now.minus(Duration.ofDays(3)));

        assertThat(trialEmailJob.sendTrialEmails(now)).isEqualTo(1);

        MimeMessage email = received(1).get("ana@example.com");
        assertThat(email.getSubject()).isEqualTo("Your OpsClear trial for Acme has ended");
        assertThat(part(email, "text/plain"))
                .contains("Your trial has ended. Your organisation keeps working and your data is safe.\n\n"
                        + "Questions about your plan? Write to support@opsclear.app.\n\n")
                .doesNotContain("Reply to this email")
                .doesNotContain("for now")
                .doesNotContain("keep going")
                .doesNotContain("Subscribe")
                .doesNotContain("get back in");
        assertThat(endedSentAt(orgId)).isEqualTo(now);

        assertThat(trialEmailJob.sendTrialEmails(now.plus(Duration.ofDays(1)))).isZero();
        assertThat(GREEN_MAIL.getReceivedMessages()).hasSize(1);
    }

    @Test
    @DisplayName("Ended in Serbian: the owner with the sr preference gets the Serbian text")
    void ended_shouldUseSerbian_whenOwnerPrefersSr() throws Exception {
        UUID orgId = org("Acme", "ACM", now.minus(Duration.ofHours(2)));
        member(orgId, "ana@example.com", OrganisationRole.OWNER, "sr");

        assertThat(trialEmailJob.sendTrialEmails(now)).isEqualTo(1);

        MimeMessage email = received(1).get("ana@example.com");
        assertThat(email.getSubject()).isEqualTo("Probni period organizacije Acme na OpsClear-u je istekao");
        assertThat(part(email, "text/plain"))
                .contains("Vaš probni period je istekao. Vaša organizacija nastavlja da radi i vaši podaci su"
                        + " bezbedni.\n\nImate pitanje o paketu? Pišite na support@opsclear.app.\n\n")
                .doesNotContain("za sada");
    }

    @Test
    @DisplayName("No email for internal or paid orgs, even with a trial date in either window")
    void shouldSkipInternalAndPaidOrgs() throws Exception {
        UUID internalEnding = org("Internal", "INT", now.plus(Duration.ofDays(1)));
        UUID internalEnded = org("Internal Two", "IN2", now.minus(Duration.ofDays(1)));
        UUID paidEnding = org("Paid", "PAY", now.plus(Duration.ofDays(1)));
        UUID paidEnded = org("Paid Two", "PA2", now.minus(Duration.ofDays(1)));
        for (UUID orgId : List.of(internalEnding, internalEnded, paidEnding, paidEnded)) {
            member(orgId, "owner-" + orgId + "@example.com", OrganisationRole.OWNER, "en");
        }
        internal(internalEnding);
        internal(internalEnded);
        paid(paidEnding);
        paid(paidEnded);

        assertThat(trialEmailJob.sendTrialEmails(now)).isZero();

        assertThat(GREEN_MAIL.getReceivedMessages()).isEmpty();
        for (UUID orgId : List.of(internalEnding, internalEnded, paidEnding, paidEnded)) {
            assertThat(endingSentAt(orgId)).isNull();
            assertThat(endedSentAt(orgId)).isNull();
        }
    }

    @Test
    @DisplayName("Windows: nothing for a trial over 3 days away, ended over 7 days ago, without a trial, or deleted")
    void shouldSkipOrgsOutsideTheWindows() throws Exception {
        UUID farAway = org("Far", "FAR", now.plus(Duration.ofDays(3)).plusSeconds(60));
        UUID longEnded = org("Old", "OLD", now.minus(Duration.ofDays(7)).minusSeconds(60));
        UUID noTrial = org("None", "NON", null);
        UUID deleted = org("Gone", "GON", now.plus(Duration.ofDays(1)));
        dsl.update(ORGANISATIONS).set(ORGANISATIONS.DELETED_AT, now.atOffset(ZoneOffset.UTC)
                .toLocalDateTime()).where(ORGANISATIONS.ID.eq(deleted)).execute();
        UUID edgeEnding = org("Edge", "EDG", now.plus(Duration.ofDays(3)).minusSeconds(60));
        UUID edgeEnded = org("Edge Two", "ED2", now.minus(Duration.ofDays(7)).plusSeconds(60));
        for (UUID orgId : List.of(farAway, longEnded, noTrial, deleted, edgeEnding, edgeEnded)) {
            member(orgId, "owner-" + orgId + "@example.com", OrganisationRole.OWNER, "en");
        }

        assertThat(trialEmailJob.sendTrialEmails(now)).isEqualTo(2);

        assertThat(received(2)).containsOnlyKeys("owner-" + edgeEnding + "@example.com",
                "owner-" + edgeEnded + "@example.com");
        for (UUID orgId : List.of(farAway, longEnded, noTrial, deleted)) {
            assertThat(endingSentAt(orgId)).isNull();
            assertThat(endedSentAt(orgId)).isNull();
        }
        assertThat(endingSentAt(edgeEnding)).isEqualTo(now);
        assertThat(endedSentAt(edgeEnded)).isEqualTo(now);
    }

    @Test
    @DisplayName("An org whose email fails isn't marked and is retried next run; the other orgs are still emailed")
    void failingOrg_shouldNotStopOthers_andBeRetried() throws Exception {
        UUID failing = org("Broken", "BRK", now.plus(Duration.ofDays(1)));
        UUID fine = org("Fine", "FIN", now.plus(Duration.ofDays(2)));
        UUID ended = org("Ended", "END", now.minus(Duration.ofDays(1)));
        // A malformed stored address can't be put on a message, so this org's send throws
        UUID brokenOwner = member(failing, "broken@@example <", OrganisationRole.OWNER, "en");
        member(fine, "fine@example.com", OrganisationRole.OWNER, "en");
        member(ended, "ended@example.com", OrganisationRole.OWNER, "en");

        try (MockedStatic<Sentry> sentry = mockStatic(Sentry.class)) {
            assertThat(trialEmailJob.sendTrialEmails(now)).isEqualTo(2);

            // ADR-0065: the failed send reaches Sentry
            sentry.verify(() -> Sentry.captureException(any(RuntimeException.class)));
        }

        assertThat(received(2)).containsOnlyKeys("fine@example.com", "ended@example.com");
        assertThat(endingSentAt(failing)).isNull();
        assertThat(endingSentAt(fine)).isEqualTo(now);
        assertThat(endedSentAt(ended)).isEqualTo(now);

        // Fixed by the next run: only the failed org is emailed
        userRepository.save(UserModel.builder().id(brokenOwner).email("fixed@example.com").name("Fixed").build());
        assertThat(trialEmailJob.sendTrialEmails(now.plus(Duration.ofDays(1)).minusSeconds(60))).isEqualTo(1);
        assertThat(GREEN_MAIL.getReceivedMessages()).hasSize(3);
        assertThat(GREEN_MAIL.getReceivedMessages()[2].getAllRecipients()[0].toString())
                .isEqualTo("fixed@example.com");
        assertThat(endingSentAt(failing)).isNotNull();
    }

    @Test
    @DisplayName("run() (the 07:00 UTC schedule) sends what is due at the current time")
    void run_shouldSendWhatIsDueNow() throws Exception {
        UUID orgId = org("Acme", "ACM", now.plus(Duration.ofDays(1)));
        member(orgId, "ana@example.com", OrganisationRole.OWNER, "en");

        trialEmailJob.run();

        assertThat(received(1)).containsOnlyKeys("ana@example.com");
        assertThat(endingSentAt(orgId)).isBetween(now, Instant.now());
    }

    // ─── helpers ─────────────────────────────────────────────────────────────

    private UUID org(String name, String slug, Instant trialEndsAt) {
        return organisationRepository.save(OrganisationModel.builder()
                .name(name).slug(slug).trialEndsAt(trialEndsAt).build()).getId();
    }

    private UUID member(UUID orgId, String email, OrganisationRole role, String locale) {
        UUID id = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(id).email(email).name(email).build());
        if (locale != null) {
            userRepository.updatePreferences(id, "{\"ui\": {\"locale\": \"" + locale + "\", \"theme\": \"dark\"}}");
        }
        organisationRepository.saveMember(orgId, id, role);
        return id;
    }

    private void internal(UUID orgId) {
        subscriptionRepository.create(orgId, anyTier().getId(), "MONTHLY", Set.of());
        dsl.update(ORG_SUBSCRIPTIONS).set(ORG_SUBSCRIPTIONS.IS_INTERNAL, true)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).execute();
    }

    private void paid(UUID orgId) {
        subscriptionRepository.create(orgId, anyTier().getId(), "MONTHLY", Set.of());
        subscriptionRepository.updateFromPaddleWebhook(orgId, "sub_test_" + orgId, "ACTIVE", null, null, null);
    }

    private SubscriptionTierModel anyTier() {
        return tierRepository.findAll().get(0);
    }

    private Instant endingSentAt(UUID orgId) {
        return toInstant(dsl.select(ORGANISATIONS.TRIAL_ENDING_EMAIL_SENT_AT).from(ORGANISATIONS)
                .where(ORGANISATIONS.ID.eq(orgId)).fetchSingle().value1());
    }

    private Instant endedSentAt(UUID orgId) {
        return toInstant(dsl.select(ORGANISATIONS.TRIAL_ENDED_EMAIL_SENT_AT).from(ORGANISATIONS)
                .where(ORGANISATIONS.ID.eq(orgId)).fetchSingle().value1());
    }

    private static Instant toInstant(OffsetDateTime value) {
        return value != null ? value.toInstant() : null;
    }

    // The job sends synchronously, so the messages are there when it returns; keyed by recipient
    static Map<String, MimeMessage> received(int expected) throws Exception {
        MimeMessage[] messages = GREEN_MAIL.getReceivedMessages();
        assertThat(messages).hasSize(expected);
        return Arrays.stream(messages).collect(Collectors.toMap(TrialEmailJobIntegrationTest::recipient, m -> m));
    }

    private static String recipient(MimeMessage message) {
        try {
            return message.getAllRecipients()[0].toString();
        } catch (jakarta.mail.MessagingException e) {
            throw new IllegalStateException(e);
        }
    }

    static String part(Part message, String mimeType) throws Exception {
        List<String> found = new ArrayList<>();
        collectParts(message, mimeType, found);
        assertThat(found).as("%s parts", mimeType).hasSize(1);
        return found.get(0).replace("\r\n", "\n");
    }

    private static void collectParts(Part part, String mimeType, List<String> found) throws Exception {
        if (part.isMimeType(mimeType)) {
            found.add((String) part.getContent());
        } else if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                collectParts(multipart.getBodyPart(i), mimeType, found);
            }
        }
    }
}
