package com.opsclear.service;

import com.opsclear.exception.ErrorMessages;
import io.sentry.Sentry;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
@DisplayName("EmailService")
class EmailServiceTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String TO = "invitee@example.com";
    private static final String SUPPORT = "support@opsclear.test";
    private static final Instant EXPIRES_AT = Instant.parse("2026-11-24T10:15:00Z");
    private static final Instant TRIAL_ENDS_AT = Instant.parse("2026-12-04T10:15:00Z");

    @Mock private JavaMailSender mailSender;

    private EmailService emailService;
    private UUID inviteId;

    @BeforeEach
    void setUp() {
        emailService = service("https://app.example.com", "");
        inviteId = UUID.randomUUID();
    }

    // ─── sendInvite ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("sendInvite_shouldSendEnglishEmail_whenLanguageIsEn")
    void sendInvite_shouldSendEnglishEmail_whenLanguageIsEn() throws Exception {
        MimeMessage sent = send(invite("en", "Acme Corp", "Olivia Owner"));

        assertThat(sent.getSubject()).isEqualTo("You're invited to join Acme Corp on OpsClear");
        assertThat(sent.getAllRecipients()).extracting(Object::toString).containsExactly(TO);
        InternetAddress from = (InternetAddress) sent.getFrom()[0];
        assertThat(from.getAddress()).isEqualTo("no-reply@opsclear.test");
        assertThat(from.getPersonal()).isEqualTo("OpsClear");

        String text = textPart(sent, "text/plain");
        assertThat(text)
                .contains("Olivia Owner has invited you to join Acme Corp on OpsClear.")
                .contains("https://app.example.com/invite/" + TOKEN)
                .contains("The invite expires on November 24, 2026, 10:15 UTC.")
                .contains("If you weren't expecting this invite, you can ignore this email.");

        String html = textPart(sent, "text/html");
        assertThat(html)
                .contains("Olivia Owner has invited you to join Acme Corp on OpsClear.")
                .contains("href=\"https://app.example.com/invite/" + TOKEN + "\"")
                .contains("Accept invite")
                .contains("If the button doesn't work, copy this link into your browser:")
                .contains("The invite expires on November 24, 2026, 10:15 UTC.");
        assertThat(text).doesNotContain("If the button doesn't work");
    }

    @Test
    @DisplayName("sendInvite_shouldUseBrandedLayout_whenBuildingHtml")
    void sendInvite_shouldUseBrandedLayout_whenBuildingHtml() throws Exception {
        String html = textPart(send(invite("en", "Acme Corp", "Olivia Owner")), "text/html");

        assertThat(html)
                // light grey background and centred white card
                .contains("<body style=\"margin:0; padding:0; background-color:#f3f4f6;\">")
                .contains("max-width:560px; background-color:#ffffff; border:1px solid #e5e7eb; border-radius:12px;")
                // green header, body text in the Keycloak font stack
                .contains("font-size:18px; font-weight:700; color:#059669;\">OpsClear</td>")
                .contains("font-family:'Inter',-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,"
                        + "sans-serif; font-size:15px; line-height:1.6; color:#374151;")
                // brand button
                .contains("<a href=\"https://app.example.com/invite/" + TOKEN + "\" style=\"display:inline-block;"
                        + " background-color:#059669; color:#ffffff; font-weight:600; text-decoration:none;"
                        + " padding:12px 24px; border-radius:8px;\">Accept invite</a>")
                // raw-link fallback that wraps on phones
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0 0 16px;\">If the button doesn't work,"
                        + " copy this link into your browser:<br><span style=\"word-break:break-all;\">"
                        + "https://app.example.com/invite/" + TOKEN + "</span></p>")
                // expiry and ignore lines in small grey text
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0 0 16px;\">The invite expires on")
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0;\">If you weren't expecting")
                .doesNotContain("<style")
                .doesNotContain("<img")
                .doesNotContain("#2563eb");
    }

    @Test
    @DisplayName("sendInvite_shouldSendSerbianEmail_whenLanguageIsSr")
    void sendInvite_shouldSendSerbianEmail_whenLanguageIsSr() throws Exception {
        MimeMessage sent = send(invite("sr", "Acme Corp", "Olivia Owner"));

        assertThat(sent.getSubject()).isEqualTo("Pozvani ste da se pridružite organizaciji Acme Corp na OpsClear-u");

        String text = textPart(sent, "text/plain");
        assertThat(text)
                .contains("Olivia Owner vas poziva da se pridružite organizaciji Acme Corp na OpsClear-u.")
                .contains("https://app.example.com/invite/" + TOKEN)
                .contains("Pozivnica ističe 24.11.2026. u 10:15 UTC.")
                .contains("Ako niste očekivali ovu pozivnicu, možete zanemariti ovaj email.");

        String html = textPart(sent, "text/html");
        assertThat(html)
                .contains("Prihvati pozivnicu")
                .contains("Ako dugme ne radi, kopirajte ovaj link u pregledač:")
                .contains("href=\"https://app.example.com/invite/" + TOKEN + "\"");
    }

    @Test
    @DisplayName("sendInvite_shouldFallBackToEnglish_whenLanguageIsMissing")
    void sendInvite_shouldFallBackToEnglish_whenLanguageIsMissing() throws Exception {
        MimeMessage sent = send(invite(null, "Acme Corp", "Olivia Owner"));

        assertThat(sent.getSubject()).isEqualTo("You're invited to join Acme Corp on OpsClear");
    }

    @Test
    @DisplayName("sendInvite_shouldBuildLinkWithoutDoubleSlash_whenBaseUrlEndsWithSlash")
    void sendInvite_shouldBuildLinkWithoutDoubleSlash_whenBaseUrlEndsWithSlash() throws Exception {
        emailService = service("http://localhost:5173/", "");

        MimeMessage sent = send(invite("en", "Acme Corp", "Olivia Owner"));

        assertThat(textPart(sent, "text/plain")).contains("http://localhost:5173/invite/" + TOKEN)
                .doesNotContain("5173//invite");
    }

    @Test
    @DisplayName("sendInvite_shouldEscapeNamesInHtml_whenNamesContainMarkup")
    void sendInvite_shouldEscapeNamesInHtml_whenNamesContainMarkup() throws Exception {
        MimeMessage sent = send(invite("en", "<b>Evil</b> & Co", "Mallory <script>"));

        String html = textPart(sent, "text/html");
        assertThat(html)
                .contains("Mallory &lt;script&gt; has invited you to join &lt;b&gt;Evil&lt;/b&gt; &amp; Co on OpsClear.")
                .doesNotContain("<script>")
                .doesNotContain("<b>Evil</b>")
                .contains("background-color:#059669")
                .contains("word-break:break-all;");
        assertThat(textPart(sent, "text/plain")).contains("Mallory <script> has invited you to join <b>Evil</b> & Co");
    }

    @Test
    @DisplayName("sendInvite_shouldSwallowAndLogWithoutEmailOrToken_whenSendFails")
    void sendInvite_shouldSwallowAndLogWithoutEmailOrToken_whenSendFails(CapturedOutput output) {
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        doThrow(new MailSendException("550 rejected recipient " + TO + " token " + TOKEN))
                .when(mailSender).send(any(MimeMessage.class));

        try (MockedStatic<Sentry> sentry = mockStatic(Sentry.class)) {
            assertThatCode(() -> emailService.sendInvite(invite("en", "Acme Corp", "Olivia Owner")))
                    .doesNotThrowAnyException();

            // ADR-0065: the failure reaches Sentry (SentryEventScrubber masks the address)
            sentry.verify(() -> Sentry.captureException(any(MailSendException.class)));
        }
        assertThat(output.getOut())
                .contains("WARN")
                .contains("Invite email for invite " + inviteId + " could not be sent (MailSendException)")
                .doesNotContain(TO)
                .doesNotContain(TOKEN);
    }

    @Test
    @DisplayName("sendInvite_shouldSwallowAndLog_whenMessageCannotBeBuilt")
    void sendInvite_shouldSwallowAndLog_whenMessageCannotBeBuilt(CapturedOutput output) {
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        InviteEmail noAddress = new InviteEmail(inviteId, null, "en", "Acme", "Olivia", TOKEN, EXPIRES_AT);

        assertThatCode(() -> emailService.sendInvite(noAddress)).doesNotThrowAnyException();

        verify(mailSender, never()).send(any(MimeMessage.class));
        assertThat(output.getOut())
                .contains("Invite email for invite " + inviteId + " could not be sent (IllegalArgumentException)")
                .doesNotContain(TOKEN);
    }

    @Test
    @DisplayName("sendInvite_shouldLogSuccessWithoutEmailOrToken_whenSent")
    void sendInvite_shouldLogSuccessWithoutEmailOrToken_whenSent(CapturedOutput output) throws Exception {
        send(invite("en", "Acme Corp", "Olivia Owner"));

        assertThat(output.getOut())
                .contains("Invite email sent for invite " + inviteId)
                .doesNotContain(TO)
                .doesNotContain(TOKEN);
    }

    // ─── Reply-To and support footer (ADR-0064) ───────────────────────────────

    @Test
    @DisplayName("sendInvite_shouldSetReplyTo_whenReplyToIsConfigured")
    void sendInvite_shouldSetReplyTo_whenReplyToIsConfigured() throws Exception {
        emailService = service("https://app.example.com", SUPPORT);

        MimeMessage sent = send(invite("en", "Acme Corp", "Olivia Owner"));

        assertThat(sent.getReplyTo()).hasSize(1);
        InternetAddress replyTo = (InternetAddress) sent.getReplyTo()[0];
        assertThat(replyTo.getAddress()).isEqualTo(SUPPORT);
        assertThat(replyTo.getPersonal()).isEqualTo("OpsClear");
        assertThat(sent.getHeader("Reply-To")).containsExactly("OpsClear <" + SUPPORT + ">");
        InternetAddress from = (InternetAddress) sent.getFrom()[0];
        assertThat(from.getAddress()).isEqualTo("no-reply@opsclear.test");
    }

    @Test
    @DisplayName("sendInvite_shouldTrimReplyTo_whenConfiguredWithSurroundingSpaces")
    void sendInvite_shouldTrimReplyTo_whenConfiguredWithSurroundingSpaces() throws Exception {
        emailService = service("https://app.example.com", "  " + SUPPORT + " ");

        MimeMessage sent = send(invite("en", "Acme Corp", "Olivia Owner"));

        assertThat(sent.getHeader("Reply-To")).containsExactly("OpsClear <" + SUPPORT + ">");
        assertThat(textPart(sent, "text/plain")).contains("write to " + SUPPORT + "\n");
    }

    @Test
    @DisplayName("sendInvite_shouldAddEnglishSupportFooter_whenReplyToIsConfigured")
    void sendInvite_shouldAddEnglishSupportFooter_whenReplyToIsConfigured() throws Exception {
        emailService = service("https://app.example.com", SUPPORT);

        MimeMessage sent = send(invite("en", "Acme Corp", "Olivia Owner"));

        assertThat(textPart(sent, "text/plain")).endsWith(
                "If you weren't expecting this invite, you can ignore this email.\n\n"
                        + "Questions? Reply to this email or write to " + SUPPORT + "\n");
        String html = textPart(sent, "text/html");
        assertThat(html)
                // the ignore line is no longer the last paragraph, so it keeps its bottom margin
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0 0 16px;\">If you weren't expecting")
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0;\">Questions? Reply to this email or"
                        + " write to <a href=\"mailto:" + SUPPORT + "\" style=\"color:#059669;\">" + SUPPORT
                        + "</a></p>\n</td>");
        assertThat(html.indexOf("If you weren't expecting")).isLessThan(html.indexOf("Questions?"));
    }

    @Test
    @DisplayName("sendInvite_shouldAddSerbianSupportFooter_whenReplyToIsConfigured")
    void sendInvite_shouldAddSerbianSupportFooter_whenReplyToIsConfigured() throws Exception {
        emailService = service("https://app.example.com", SUPPORT);

        MimeMessage sent = send(invite("sr", "Acme Corp", "Olivia Owner"));

        assertThat(textPart(sent, "text/plain"))
                .endsWith("\n\nImate pitanje? Odgovorite na ovaj mejl ili pišite na " + SUPPORT + "\n");
        assertThat(textPart(sent, "text/html"))
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0;\">Imate pitanje? Odgovorite na ovaj"
                        + " mejl ili pišite na <a href=\"mailto:" + SUPPORT + "\" style=\"color:#059669;\">"
                        + SUPPORT + "</a></p>")
                .doesNotContain("Questions?");
    }

    @Test
    @DisplayName("sendInvite_shouldEscapeReplyToInHtml_whenAddressContainsMarkup")
    void sendInvite_shouldEscapeReplyToInHtml_whenAddressContainsMarkup() throws Exception {
        emailService = service("https://app.example.com", "a&b@opsclear.test");

        String html = textPart(send(invite("en", "Acme Corp", "Olivia Owner")), "text/html");

        assertThat(html).contains("<a href=\"mailto:a&amp;b@opsclear.test\" style=\"color:#059669;\">"
                + "a&amp;b@opsclear.test</a>");
    }

    @Test
    @DisplayName("sendInvite_shouldSendNoReplyToAndNoFooter_whenReplyToIsBlank")
    void sendInvite_shouldSendNoReplyToAndNoFooter_whenReplyToIsBlank() throws Exception {
        emailService = service("https://app.example.com", "   ");

        assertNoReplyToAndNoFooter(send(invite("en", "Acme Corp", "Olivia Owner")));
    }

    @Test
    @DisplayName("sendInvite_shouldSendNoReplyToAndNoFooter_whenReplyToIsEmpty")
    void sendInvite_shouldSendNoReplyToAndNoFooter_whenReplyToIsEmpty() throws Exception {
        assertNoReplyToAndNoFooter(send(invite("sr", "Acme Corp", "Olivia Owner")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"support@", "support opsclear.test", "Support <support@opsclear.test", "@opsclear.test"})
    @DisplayName("constructor_shouldFail_whenReplyToIsMalformed")
    void constructor_shouldFail_whenReplyToIsMalformed(String replyTo) {
        assertThatThrownBy(() -> service("https://app.example.com", replyTo))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("opsclear.mail.reply-to (SMTP_REPLY_TO) is not a valid email address")
                .hasCauseInstanceOf(AddressException.class);
    }

    // ─── Trial emails (ADR-0067) ──────────────────────────────────────────────

    @Test
    @DisplayName("sendTrialEnding_shouldAskToSubscribe_whenLockoutIsOnInEnglish")
    void sendTrialEnding_shouldAskToSubscribe_whenLockoutIsOnInEnglish() throws Exception {
        MimeMessage sent = sendTrial(true, trial("en", true));

        assertThat(sent.getSubject()).isEqualTo("Your OpsClear trial for Acme Corp ends soon");
        assertThat(sent.getAllRecipients()).extracting(Object::toString).containsExactly(TO);
        assertThat(textPart(sent, "text/plain")).isEqualTo("Hello,\n\n"
                + "Your OpsClear trial ends on December 4, 2026, 10:15 UTC.\n\n"
                + "Subscribe to keep your team going.\n\n"
                + "Or open this link:\nhttps://app.example.com/org/settings#billing\n");
        assertThat(textPart(sent, "text/html"))
                .contains("<body style=\"margin:0; padding:0; background-color:#f3f4f6;\">")
                .contains("<p style=\"margin:0 0 16px;\">Hello,</p>"
                        + "<p style=\"margin:0 0 16px;\">Your OpsClear trial ends on December 4, 2026, 10:15 UTC.</p>"
                        + "<p style=\"margin:0 0 24px;\">Subscribe to keep your team going.</p>"
                        + "<p style=\"margin:0 0 24px;\"><a href=\"https://app.example.com/org/settings#billing\""
                        + " style=\"display:inline-block; background-color:#059669; color:#ffffff; font-weight:600;"
                        + " text-decoration:none; padding:12px 24px; border-radius:8px;\">Subscribe</a></p>"
                        + "<p style=\"font-size:13px; color:#6b7280; margin:0;\">If the button doesn't work, copy this"
                        + " link into your browser:<br><span style=\"word-break:break-all;\">"
                        + "https://app.example.com/org/settings#billing</span></p>\n</td>")
                .doesNotContain(ErrorMessages.SUPPORT_EMAIL);
    }

    @Test
    @DisplayName("sendTrialEnding_shouldAskToWriteToSupport_whenLockoutIsOffWithoutReplyTo")
    void sendTrialEnding_shouldAskToWriteToSupport_whenLockoutIsOffWithoutReplyTo() throws Exception {
        MimeMessage sent = sendTrial(true, trial("en", false));

        assertThat(textPart(sent, "text/plain"))
                .contains("Your OpsClear trial ends on December 4, 2026, 10:15 UTC.\n\n"
                        + "Write to support@opsclear.app to keep going.\n\n")
                .doesNotContain("Reply to this email")
                .doesNotContain("Subscribe");
        assertThat(textPart(sent, "text/html"))
                .contains("<p style=\"margin:0 0 24px;\">Write to <a href=\"mailto:support@opsclear.app\""
                        + " style=\"color:#059669;\">support@opsclear.app</a> to keep going.</p>")
                .contains("border-radius:8px;\">View your plan</a>")
                .doesNotContain("Subscribe");
    }

    @Test
    @DisplayName("sendTrialEnding_shouldAskToReply_whenLockoutIsOffWithReplyTo")
    void sendTrialEnding_shouldAskToReply_whenLockoutIsOffWithReplyTo() throws Exception {
        emailService = service("https://app.example.com", SUPPORT);

        MimeMessage sent = sendTrial(true, trial("en", false));

        // One contact line in the body; the footer names the address
        assertThat(textPart(sent, "text/plain")).isEqualTo("Hello,\n\n"
                + "Your OpsClear trial ends on December 4, 2026, 10:15 UTC.\n\n"
                + "Reply to this email to keep going.\n\n"
                + "Or open this link:\nhttps://app.example.com/org/settings#billing\n\n"
                + "Questions? Reply to this email or write to " + SUPPORT + "\n");
        assertThat(textPart(sent, "text/html"))
                .contains("<p style=\"margin:0 0 24px;\">Reply to this email to keep going.</p>")
                .doesNotContain(ErrorMessages.SUPPORT_EMAIL);

        MimeMessage sr = sendTrial(true, trial("sr", false));
        assertThat(textPart(sr, "text/plain"))
                .contains("ističe 4.12.2026. u 10:15 UTC.\n\n"
                        + "Odgovorite na ovaj mejl da biste nastavili sa radom.\n\n");
    }

    @Test
    @DisplayName("sendTrialEnding_shouldSendSerbian_whenLanguageIsSr")
    void sendTrialEnding_shouldSendSerbian_whenLanguageIsSr() throws Exception {
        MimeMessage on = sendTrial(true, trial("sr", true));

        assertThat(on.getSubject()).isEqualTo("Probni period organizacije Acme Corp na OpsClear-u uskoro ističe");
        assertThat(textPart(on, "text/plain")).isEqualTo("Zdravo,\n\n"
                + "Vaš probni period na OpsClear-u ističe 4.12.2026. u 10:15 UTC.\n\n"
                + "Pretplatite se da bi vaš tim nastavio sa radom.\n\n"
                + "Ili otvorite ovaj link:\nhttps://app.example.com/org/settings#billing\n");
        assertThat(textPart(on, "text/html"))
                .contains("border-radius:8px;\">Pretplatite se</a>")
                .contains("Ako dugme ne radi, kopirajte ovaj link u pregledač:");
    }

    @Test
    @DisplayName("sendTrialEnding_shouldAskToContactSupportInSerbian_whenLockoutIsOff")
    void sendTrialEnding_shouldAskToContactSupportInSerbian_whenLockoutIsOff() throws Exception {
        MimeMessage off = sendTrial(true, trial("sr", false));

        assertThat(textPart(off, "text/plain"))
                .contains("Pišite na support@opsclear.app da biste nastavili sa radom.")
                .doesNotContain("Odgovorite")
                .doesNotContain("Pretplatite se");
        assertThat(textPart(off, "text/html")).contains("border-radius:8px;\">Pogledajte svoj paket</a>");
    }

    @Test
    @DisplayName("sendTrialEnded_shouldSayDataIsSafeAndAskToSubscribe_whenLockoutIsOn")
    void sendTrialEnded_shouldSayDataIsSafeAndAskToSubscribe_whenLockoutIsOn() throws Exception {
        MimeMessage sent = sendTrial(false, trial("en", true));

        assertThat(sent.getSubject()).isEqualTo("Your OpsClear trial for Acme Corp has ended");
        assertThat(textPart(sent, "text/plain")).isEqualTo("Hello,\n\n"
                + "Your trial has ended. Your data is safe.\n\n"
                + "Subscribe to get back in.\n\n"
                + "Or open this link:\nhttps://app.example.com/org/settings#billing\n");
        assertThat(textPart(sent, "text/html"))
                .contains("<p style=\"margin:0 0 16px;\">Your trial has ended. Your data is safe.</p>"
                        + "<p style=\"margin:0 0 24px;\">Subscribe to get back in.</p>")
                .contains("border-radius:8px;\">Subscribe</a>");
    }

    @Test
    @DisplayName("sendTrialEnded_shouldBeNeutral_whenLockoutIsOffWithoutReplyTo")
    void sendTrialEnded_shouldBeNeutral_whenLockoutIsOffWithoutReplyTo() throws Exception {
        MimeMessage sent = sendTrial(false, trial("en", false));

        assertThat(textPart(sent, "text/plain")).isEqualTo("Hello,\n\n"
                + "Your trial has ended. Your organisation keeps working and your data is safe.\n\n"
                + "Questions about your plan? Write to support@opsclear.app.\n\n"
                + "Or open this link:\nhttps://app.example.com/org/settings#billing\n");
        assertThat(textPart(sent, "text/html"))
                .contains("<p style=\"margin:0 0 16px;\">Your trial has ended. Your organisation keeps working and"
                        + " your data is safe.</p><p style=\"margin:0 0 24px;\">Questions about your plan? Write to"
                        + " <a href=\"mailto:support@opsclear.app\" style=\"color:#059669;\">"
                        + "support@opsclear.app</a>.</p>")
                .contains("border-radius:8px;\">View your plan</a>")
                .doesNotContain("for now")
                .doesNotContain("keep going")
                .doesNotContain("get back in")
                .doesNotContain("Subscribe");
    }

    @Test
    @DisplayName("sendTrialEnded_shouldAskToReply_whenLockoutIsOffWithReplyTo")
    void sendTrialEnded_shouldAskToReply_whenLockoutIsOffWithReplyTo() throws Exception {
        emailService = service("https://app.example.com", SUPPORT);

        MimeMessage sent = sendTrial(false, trial("en", false));

        assertThat(textPart(sent, "text/plain")).isEqualTo("Hello,\n\n"
                + "Your trial has ended. Your organisation keeps working and your data is safe.\n\n"
                + "Questions about your plan? Reply to this email.\n\n"
                + "Or open this link:\nhttps://app.example.com/org/settings#billing\n\n"
                + "Questions? Reply to this email or write to " + SUPPORT + "\n");
        assertThat(textPart(sent, "text/html"))
                .contains("<p style=\"margin:0 0 24px;\">Questions about your plan? Reply to this email.</p>")
                .doesNotContain(ErrorMessages.SUPPORT_EMAIL);
    }

    @Test
    @DisplayName("sendTrialEnded_shouldSendSerbian_forBothSwitchValues")
    void sendTrialEnded_shouldSendSerbian_forBothSwitchValues() throws Exception {
        MimeMessage on = sendTrial(false, trial("sr", true));
        assertThat(on.getSubject()).isEqualTo("Probni period organizacije Acme Corp na OpsClear-u je istekao");
        assertThat(textPart(on, "text/plain"))
                .contains("Vaš probni period je istekao. Vaši podaci su bezbedni.\n\n"
                        + "Pretplatite se da biste ponovo pristupili.\n\n");

        MimeMessage off = sendTrial(false, trial("sr", false));
        assertThat(textPart(off, "text/plain"))
                .contains("Vaš probni period je istekao. Vaša organizacija nastavlja da radi i vaši podaci su"
                        + " bezbedni.\n\nImate pitanje o paketu? Pišite na support@opsclear.app.\n\n")
                .doesNotContain("za sada")
                .doesNotContain("nastavili sa radom")
                .doesNotContain("Pretplatite se");
        assertThat(textPart(off, "text/html")).contains("Pogledajte svoj paket</a>");
    }

    @Test
    @DisplayName("sendTrialEmails_shouldFallBackToEnglish_whenLanguageIsMissingOrUnknown")
    void sendTrialEmails_shouldFallBackToEnglish_whenLanguageIsMissingOrUnknown() throws Exception {
        assertThat(sendTrial(true, trial(null, true)).getSubject())
                .isEqualTo("Your OpsClear trial for Acme Corp ends soon");
        assertThat(sendTrial(false, trial("de", true)).getSubject())
                .isEqualTo("Your OpsClear trial for Acme Corp has ended");
    }

    @Test
    @DisplayName("sendTrialEmails_shouldAddSupportFooter_whenReplyToIsConfigured")
    void sendTrialEmails_shouldAddSupportFooter_whenReplyToIsConfigured() throws Exception {
        emailService = service("https://app.example.com/", SUPPORT);

        MimeMessage ending = sendTrial(true, trial("en", true));
        assertThat(ending.getHeader("Reply-To")).containsExactly("OpsClear <" + SUPPORT + ">");
        assertThat(textPart(ending, "text/plain")).endsWith("https://app.example.com/org/settings#billing\n\n"
                + "Questions? Reply to this email or write to " + SUPPORT + "\n");
        assertThat(textPart(ending, "text/html"))
                // the link fallback is no longer the last paragraph, so it keeps its bottom margin
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0 0 16px;\">If the button doesn't work")
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0;\">Questions? Reply to this email or"
                        + " write to <a href=\"mailto:" + SUPPORT + "\" style=\"color:#059669;\">" + SUPPORT
                        + "</a></p>\n</td>");

        MimeMessage ended = sendTrial(false, trial("sr", false));
        assertThat(textPart(ended, "text/plain"))
                .contains("Imate pitanje o paketu? Odgovorite na ovaj mejl.\n\n")
                .endsWith("\n\nImate pitanje? Odgovorite na ovaj mejl ili pišite na " + SUPPORT + "\n");
        assertThat(textPart(ended, "text/html")).contains("Imate pitanje? Odgovorite na ovaj mejl ili pišite na");
    }

    @Test
    @DisplayName("sendTrialEnding_shouldThrowWithoutAddress_whenSendFails")
    void sendTrialEnding_shouldThrowWithoutAddress_whenSendFails() {
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        MailSendException failure = new MailSendException("550 rejected " + TO);
        doThrow(failure).when(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> emailService.sendTrialEnding(trial("en", true))).isSameAs(failure);
        assertThatThrownBy(() -> emailService.sendTrialEnded(trial("en", true))).isSameAs(failure);
    }

    @Test
    @DisplayName("sendTrialEnded_shouldThrowPreparationErrorWithoutAddress_whenAddressIsMalformed")
    void sendTrialEnded_shouldThrowPreparationErrorWithoutAddress_whenAddressIsMalformed() {
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        UUID orgId = UUID.randomUUID();
        TrialEmail malformed = new TrialEmail(orgId, "owner@@bad <", "en", "Acme Corp", TRIAL_ENDS_AT, true);

        assertThatThrownBy(() -> emailService.sendTrialEnded(malformed))
                .isInstanceOf(MailPreparationException.class)
                .hasMessage("Trial email for org " + orgId + " could not be built (AddressException)");
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("sendTrialEnding_shouldLogOrgWithoutAddress_whenSent")
    void sendTrialEnding_shouldLogOrgWithoutAddress_whenSent(CapturedOutput output) throws Exception {
        TrialEmail email = trial("en", true);
        sendTrial(true, email);

        assertThat(output.getOut())
                .contains("Trial email trialEnding sent for org " + email.orgId())
                .doesNotContain(TO);
    }

    // ─── helpers ─────────────────────────────────────────────────────────────

    private static TrialEmail trial(String language, boolean lockoutEnabled) {
        return new TrialEmail(UUID.randomUUID(), TO, language, "Acme Corp", TRIAL_ENDS_AT, lockoutEnabled);
    }

    // Sends one trial email (ending or ended) and returns it
    private MimeMessage sendTrial(boolean ending, TrialEmail email) throws Exception {
        reset(mailSender);
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));

        if (ending) {
            emailService.sendTrialEnding(email);
        } else {
            emailService.sendTrialEnded(email);
        }

        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        MimeMessage message = captor.getValue();
        message.saveChanges();
        return message;
    }

    private EmailService service(String baseUrl, String replyTo) {
        return new EmailService(mailSender, "no-reply@opsclear.test", "OpsClear", baseUrl, replyTo);
    }

    private static void assertNoReplyToAndNoFooter(MimeMessage sent) throws Exception {
        assertThat(sent.getHeader("Reply-To")).isNull();
        String text = textPart(sent, "text/plain");
        String html = textPart(sent, "text/html");
        assertThat(text).doesNotContain("Questions?").doesNotContain("Imate pitanje?").doesNotContain("mailto:");
        assertThat(html).doesNotContain("Questions?").doesNotContain("Imate pitanje?").doesNotContain("mailto:")
                // the ignore line stays the last paragraph, without a bottom margin
                .contains("<p style=\"font-size:13px; color:#6b7280; margin:0;\">");
    }

    private InviteEmail invite(String language, String orgName, String inviterName) {
        return new InviteEmail(inviteId, TO, language, orgName, inviterName, TOKEN, EXPIRES_AT);
    }

    private MimeMessage send(InviteEmail email) throws Exception {
        when(mailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));

        emailService.sendInvite(email);

        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        MimeMessage message = captor.getValue();
        message.saveChanges();
        return message;
    }

    private static String textPart(MimeMessage message, String mimeType) throws Exception {
        List<String> found = new ArrayList<>();
        collect(message, mimeType, found);
        assertThat(found).as("%s parts", mimeType).hasSize(1);
        return found.get(0);
    }

    private static void collect(Part part, String mimeType, List<String> found) throws Exception {
        if (part.isMimeType(mimeType)) {
            found.add(content(part));
        } else if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart child = multipart.getBodyPart(i);
                collect(child, mimeType, found);
            }
        }
    }

    private static String content(Part part) throws IOException, jakarta.mail.MessagingException {
        return (String) part.getContent();
    }
}
