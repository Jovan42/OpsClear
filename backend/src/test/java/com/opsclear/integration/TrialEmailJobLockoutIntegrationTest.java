package com.opsclear.integration;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import com.opsclear.model.OrganisationModel;
import com.opsclear.model.OrganisationRole;
import com.opsclear.model.UserModel;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.UserRepository;
import com.opsclear.scheduler.TrialEmailJob;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.opsclear.integration.TrialEmailJobIntegrationTest.part;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TrialEmailJob} with the lock-out switch on (ADR-0067, JOB-447): both emails ask the owner to subscribe and
 * name no support address in the body. The reply-to is set too, so the support footer (ADR-0064) is checked end to
 * end.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "opsclear.lockout.enabled=true",
        "opsclear.mail.reply-to=" + TrialEmailJobLockoutIntegrationTest.SUPPORT})
@DisplayName("TrialEmailJob (ADR-0067), lock-out switch on")
class TrialEmailJobLockoutIntegrationTest {

    static final String SUPPORT = "help@opsclear.test";

    // In-memory SMTP on the test profile's spring.mail.port (3025), fresh for every test
    @RegisterExtension
    static final GreenMailExtension GREEN_MAIL = new GreenMailExtension(ServerSetupTest.SMTP);

    @Autowired private TrialEmailJob trialEmailJob;
    @Autowired private OrganisationRepository organisationRepository;
    @Autowired private OrgSubscriptionRepository subscriptionRepository;
    @Autowired private UserRepository userRepository;

    @BeforeEach
    void setUp() {
        subscriptionRepository.deleteAll();
        organisationRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    @DisplayName("Ending soon: asks to subscribe, with a Subscribe button and the support footer")
    void ending_shouldAskToSubscribe() throws Exception {
        owner(org("Acme", "ACM", Instant.now().plus(Duration.ofDays(2))), "ana@example.com");

        assertThat(trialEmailJob.sendTrialEmails(Instant.now())).isEqualTo(1);

        MimeMessage email = single();
        assertThat(email.getSubject()).isEqualTo("Your OpsClear trial for Acme ends soon");
        assertThat(email.getHeader("Reply-To")).containsExactly("OpsClear <" + SUPPORT + ">");
        assertThat(part(email, "text/plain"))
                .contains("Subscribe to keep your team going.")
                .endsWith("http://app.test/org/settings#billing\n\n"
                        + "Questions? Reply to this email or write to " + SUPPORT + "\n")
                .doesNotContain("support@opsclear.app");
        assertThat(part(email, "text/html"))
                .contains("border-radius:8px;\">Subscribe</a>")
                .contains("Questions? Reply to this email or write to <a href=\"mailto:" + SUPPORT + "\"");
    }

    @Test
    @DisplayName("Ended: says the data is safe and asks to subscribe to get back in")
    void ended_shouldAskToSubscribeToGetBackIn() throws Exception {
        owner(org("Acme", "ACM", Instant.now().minus(Duration.ofDays(1))), "ana@example.com");

        assertThat(trialEmailJob.sendTrialEmails(Instant.now())).isEqualTo(1);

        MimeMessage email = single();
        assertThat(email.getSubject()).isEqualTo("Your OpsClear trial for Acme has ended");
        assertThat(part(email, "text/plain"))
                .contains("Your trial has ended. Your data is safe.\n\nSubscribe to get back in.\n\n")
                .doesNotContain("keeps working")
                .doesNotContain("support@opsclear.app");
        assertThat(part(email, "text/html")).contains("border-radius:8px;\">Subscribe</a>");
    }

    private UUID org(String name, String slug, Instant trialEndsAt) {
        return organisationRepository.save(OrganisationModel.builder()
                .name(name).slug(slug).trialEndsAt(trialEndsAt).build()).getId();
    }

    private void owner(UUID orgId, String email) {
        UUID id = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(id).email(email).name("Ana").build());
        organisationRepository.saveMember(orgId, id, OrganisationRole.OWNER);
    }

    private static MimeMessage single() {
        MimeMessage[] received = GREEN_MAIL.getReceivedMessages();
        assertThat(received).hasSize(1);
        return received[0];
    }
}
