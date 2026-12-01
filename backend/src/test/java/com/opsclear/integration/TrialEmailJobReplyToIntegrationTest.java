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
 * {@link TrialEmailJob} with the lock-out switch off and {@code opsclear.mail.reply-to} set, as on prod before Paddle is
 * live (ADR-0067 amendment, JOB-447): the body's contact line says "reply to this email" and leaves the address to
 * the support footer (ADR-0064), so the two don't repeat each other.
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "opsclear.mail.reply-to=" + TrialEmailJobReplyToIntegrationTest.SUPPORT)
@DisplayName("TrialEmailJob (ADR-0067), lock-out switch off, reply-to set")
class TrialEmailJobReplyToIntegrationTest {

    static final String SUPPORT = "support@opsclear.test";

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
    @DisplayName("Ending soon: \"Reply to this email to keep going\", with the address only in the footer")
    void ending_shouldAskToReply() throws Exception {
        owner(org("Acme", "ACM", Instant.now().plus(Duration.ofDays(2))), "ana@example.com");

        assertThat(trialEmailJob.sendTrialEmails(Instant.now())).isEqualTo(1);

        MimeMessage email = single();
        assertThat(email.getHeader("Reply-To")).containsExactly("OpsClear <" + SUPPORT + ">");
        assertThat(part(email, "text/plain"))
                .contains("Reply to this email to keep going.\n\n")
                .endsWith("\n\nQuestions? Reply to this email or write to " + SUPPORT + "\n")
                .doesNotContain("support@opsclear.app")
                .doesNotContain("Subscribe");
        assertThat(part(email, "text/html")).contains("<p style=\"margin:0 0 24px;\">Reply to this email to keep"
                + " going.</p>");
    }

    @Test
    @DisplayName("Ended: neutral, ending with \"Questions about your plan? Reply to this email.\" and the footer")
    void ended_shouldBeNeutralAndAskToReply() throws Exception {
        owner(org("Acme", "ACM", Instant.now().minus(Duration.ofDays(1))), "ana@example.com");

        assertThat(trialEmailJob.sendTrialEmails(Instant.now())).isEqualTo(1);

        MimeMessage email = single();
        assertThat(part(email, "text/plain"))
                .startsWith("Hello,\n\nYour trial has ended. Your organisation keeps working and your data is safe.\n\n"
                        + "Questions about your plan? Reply to this email.\n\n")
                .endsWith("\n\nQuestions? Reply to this email or write to " + SUPPORT + "\n")
                .doesNotContain("keep going")
                .doesNotContain("Subscribe");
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
