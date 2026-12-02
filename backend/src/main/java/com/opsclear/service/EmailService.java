package com.opsclear.service;

import com.opsclear.exception.ErrorMessages;
import io.sentry.Sentry;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Sends transactional email from the backend over SMTP (ADR-0059): Mailpit in dev, Brevo on prod. Texts come from
 * the {@code mail/messages_*.properties} bundles (en, sr) and are put into a plain-text part and an HTML part with the
 * same light layout as the Keycloak emails.
 * No template engine.
 *
 * <p>When {@code opsclear.mail.reply-to} is set (ADR-0064), replies go to that address and every email ends with a
 * support footer naming it. When it's blank (dev, tests, CI), there's no Reply-To header and no footer. A set but
 * malformed address stops the application at startup.
 *
 * <p>Invite sending is best-effort: a failure is logged at WARN with the invite ID only and never thrown, because the
 * invite is already saved and owners/admins can always copy the link instead. The recipient's address and the
 * token are never logged, and neither is the exception message, since SMTP errors can contain the address.
 *
 * <p>Trial emails (ADR-0067) throw on failure instead, so the daily {@code TrialEmailJob} doesn't record them as sent
 * and tries again the next day. The caller logs only the exception class, for the same reason.
 */
@Service
@Slf4j
public class EmailService {

    static final String SERBIAN = "sr";
    static final String BUNDLE = "mail/messages";

    private static final Locale EN = Locale.ENGLISH;
    private static final Locale SR = Locale.forLanguageTag("sr-Latn");
    // The recipient's time zone is unknown, so dates show date and time with an explicit UTC
    private static final DateTimeFormatter EN_DATE = DateTimeFormatter.ofPattern("MMMM d, yyyy, HH:mm 'UTC'", EN);
    private static final DateTimeFormatter SR_DATE = DateTimeFormatter.ofPattern("d.M.yyyy. 'u' HH:mm 'UTC'", SR);

    private static final String FONT = "font-family:'Inter',-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,"
            + "Helvetica,Arial,sans-serif;";
    private static final String SMALL_GREY = "font-size:13px; color:#6b7280;";
    private static final String HTML_START = "<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"UTF-8\">\n"
            + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n</head>\n"
            + "<body style=\"margin:0; padding:0; background-color:#f3f4f6;\">\n"
            + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
            + " style=\"background-color:#f3f4f6;\">\n<tr>\n<td align=\"center\" style=\"padding:32px 16px;\">\n"
            + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\""
            + " style=\"max-width:560px; background-color:#ffffff; border:1px solid #e5e7eb; border-radius:12px;\">\n"
            + "<tr>\n<td style=\"padding:24px 32px 0; " + FONT
            + " font-size:18px; font-weight:700; color:#059669;\">OpsClear</td>\n</tr>\n"
            + "<tr>\n<td style=\"padding:8px 32px 32px; " + FONT
            + " font-size:15px; line-height:1.6; color:#374151;\">\n";
    private static final String HTML_END = "\n</td>\n</tr>\n</table>\n</td>\n</tr>\n</table>\n</body>\n</html>\n";

    private final JavaMailSender mailSender;
    private final MessageSource messages;
    private final String from;
    private final String fromName;
    private final String baseUrl;
    private final String replyTo;

    public EmailService(
            JavaMailSender mailSender,
            @Value("${opsclear.mail.from}") String from,
            @Value("${opsclear.mail.from-name}") String fromName,
            @Value("${opsclear.app.base-url}") String baseUrl,
            @Value("${opsclear.mail.reply-to:}") String replyTo) {
        this.mailSender = mailSender;
        this.messages = mailMessages();
        this.from = from;
        this.fromName = fromName;
        this.baseUrl = baseUrl;
        this.replyTo = replyTo.strip();
        if (hasReplyTo()) {
            requireValidAddress(this.replyTo);
        }
    }

    // A typo in SMTP_REPLY_TO would otherwise make every send fail, and sends are best-effort (only a WARN each),
    // so fail at startup instead
    private static void requireValidAddress(String address) {
        try {
            new InternetAddress(address, true);
        } catch (AddressException e) {
            throw new IllegalStateException("opsclear.mail.reply-to (SMTP_REPLY_TO) is not a valid email address", e);
        }
    }

    public void sendInvite(InviteEmail email) {
        try {
            boolean serbian = SERBIAN.equals(email.language());
            Locale locale = serbian ? SR : EN;
            // pathSegment joins with exactly one slash, whether or not the base URL ends with one
            String link = UriComponentsBuilder.fromUriString(baseUrl).pathSegment("invite", email.token())
                    .build().toUriString();
            String expiry = (serbian ? SR_DATE : EN_DATE).format(email.expiresAt().atZone(ZoneOffset.UTC));

            mailSender.send(message(email.to(), text("invite.subject", locale, email.orgName()),
                    inviteText(locale, email.inviterName(), email.orgName(), link, expiry),
                    inviteHtml(locale, email.inviterName(), email.orgName(), link, expiry)));
            log.info("Invite email sent for invite {}", email.inviteId());
        } catch (Exception e) {
            log.warn("Invite email for invite {} could not be sent ({})", email.inviteId(),
                    e.getClass().getSimpleName());
            // ADR-0065: email failures reach Sentry (the scrubber masks the address in the message)
            Sentry.captureException(e);
        }
    }

    /**
     * "Your trial ends on &lt;date&gt;" to one owner (ADR-0067). Unlike invites, a failure is thrown (with the org ID,
     * never the address), so the caller doesn't record the email as sent and the next daily run tries again.
     */
    public void sendTrialEnding(TrialEmail email) {
        Locale locale = locale(email.language());
        String endsAt = dateFormat(locale).format(email.trialEndsAt().atZone(ZoneOffset.UTC));
        List<Paragraph> body = List.of(
                new Paragraph("trialEnding.body", endsAt),
                email.lockoutEnabled()
                        ? new Paragraph("trialEnding.subscribe", null)
                        : contact("trialEnding.contact"));
        sendTrial(email, locale, "trialEnding", body);
    }

    /**
     * "Your trial has ended, your data is safe" to one owner (ADR-0067). While the lock-out is off it says, neutrally,
     * that the org keeps working, and ends with a question line instead of asking to subscribe. Failures are thrown,
     * like {@link #sendTrialEnding}.
     */
    public void sendTrialEnded(TrialEmail email) {
        Locale locale = locale(email.language());
        List<Paragraph> body = email.lockoutEnabled()
                ? List.of(new Paragraph("trialEnded.body", null), new Paragraph("trialEnded.subscribe", null))
                : List.of(new Paragraph("trialEnded.bodyOpen", null), contact("trialEnded.questions"));
        sendTrial(email, locale, "trialEnded", body);
    }

    private void sendTrial(TrialEmail email, Locale locale, String kind, List<Paragraph> body) {
        // The billing section of the org settings page, like the SUBSCRIPTION_PAST_DUE notification's link
        String link = UriComponentsBuilder.fromUriString(baseUrl).pathSegment("org", "settings").fragment("billing")
                .build().toUriString();
        String action = text(email.lockoutEnabled() ? "trial.subscribeAction" : "trial.viewAction", locale);
        try {
            mailSender.send(message(email.to(), text(kind + ".subject", locale, email.orgName()),
                    trialText(locale, body, link), trialHtml(locale, body, action, link)));
        } catch (MessagingException | UnsupportedEncodingException e) {
            throw new MailPreparationException("Trial email for org " + email.orgId() + " could not be built ("
                    + e.getClass().getSimpleName() + ")");
        }
        log.info("Trial email {} sent for org {}", kind, email.orgId());
    }

    private String trialText(Locale locale, List<Paragraph> body, String link) {
        List<String> paragraphs = new ArrayList<>();
        paragraphs.add(text("trial.greeting", locale));
        body.forEach(p -> paragraphs.add(text(p.key(), locale, p.arg())));
        paragraphs.add(text("trial.linkIntro", locale) + "\n" + link);
        return String.join("\n\n", paragraphs)
                + (hasReplyTo() ? "\n\n" + text("footer.support", locale, replyTo) : "") + "\n";
    }

    // Same layout as the invite email. The last body paragraph keeps the larger gap above the button.
    private String trialHtml(Locale locale, List<Paragraph> body, String action, String link) {
        String href = HtmlUtils.htmlEscape(link);
        StringBuilder html = new StringBuilder(HTML_START)
                .append("<p style=\"margin:0 0 16px;\">").append(text("trial.greeting", locale)).append("</p>");
        for (int i = 0; i < body.size(); i++) {
            Paragraph p = body.get(i);
            // The only arguments are ours (a formatted date, the support address), so nothing needs escaping
            Object arg = p.mailto() ? mailto(p.arg()) : p.arg();
            html.append("<p style=\"margin:0 0 ").append(i == body.size() - 1 ? "24px" : "16px").append(";\">")
                    .append(text(p.key(), locale, arg)).append("</p>");
        }
        return html.append(button(href, action))
                .append("<p style=\"").append(SMALL_GREY).append(" margin:").append(hasReplyTo() ? "0 0 16px" : "0")
                .append(";\">").append(text("trial.linkFallback", locale))
                .append("<br><span style=\"word-break:break-all;\">").append(href).append("</span></p>")
                .append(supportFooterHtml(locale))
                .append(HTML_END)
                .toString();
    }

    // The contact line while the lock-out is off (ADR-0067 amendment). With a Reply-To, "reply to this email": the
    // support footer right below already names the address. Without one, replies would go to the no-reply sender, so
    // it names the support address instead.
    private Paragraph contact(String key) {
        return hasReplyTo() ? new Paragraph(key + ".reply", null)
                : new Paragraph(key + ".write", ErrorMessages.SUPPORT_EMAIL, true);
    }

    private MimeMessage message(String to, String subject, String plainText, String html)
            throws MessagingException, UnsupportedEncodingException {
        MimeMessage message = mailSender.createMimeMessage();
        MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
        helper.setFrom(from, fromName);
        if (hasReplyTo()) {
            // Same display name as From, like Keycloak's replyToDisplayName
            helper.setReplyTo(replyTo, fromName);
        }
        helper.setTo(to);
        helper.setSubject(subject);
        helper.setText(plainText, html);
        return message;
    }

    private String inviteText(Locale locale, String inviter, String org, String link, String expiry) {
        return String.join("\n\n",
                text("invite.greeting", locale),
                text("invite.body", locale, inviter, org),
                text("invite.linkIntro", locale) + "\n" + link,
                text("invite.expiry", locale, expiry),
                text("invite.ignore", locale))
                + (hasReplyTo() ? "\n\n" + text("footer.support", locale, replyTo) : "") + "\n";
    }

    // Same light layout, colours, spacing and font stack as the Keycloak emails (ADR-0059, amended 2026-11-17):
    // keycloak/themes/opsclear/email/html/template.ftl and email-verification.ftl. Inline styles and tables only,
    // because email clients ignore <style> blocks.
    private String inviteHtml(Locale locale, String inviter, String org, String link, String expiry) {
        String href = HtmlUtils.htmlEscape(link);
        return HTML_START
                + "<p style=\"margin:0 0 16px;\">" + html("invite.greeting", locale) + "</p>"
                + "<p style=\"margin:0 0 24px;\">" + html("invite.body", locale, inviter, org) + "</p>"
                + button(href, html("invite.action", locale))
                + "<p style=\"" + SMALL_GREY + " margin:0 0 16px;\">" + html("invite.linkFallback", locale)
                + "<br><span style=\"word-break:break-all;\">" + href + "</span></p>"
                + "<p style=\"" + SMALL_GREY + " margin:0 0 16px;\">" + html("invite.expiry", locale, expiry) + "</p>"
                + "<p style=\"" + SMALL_GREY + " margin:" + (hasReplyTo() ? "0 0 16px" : "0") + ";\">"
                + html("invite.ignore", locale) + "</p>"
                + supportFooterHtml(locale)
                + HTML_END;
    }

    // Last small grey paragraph of the card, with the reply-to address as a mailto: link (ADR-0064)
    private String supportFooterHtml(Locale locale) {
        if (!hasReplyTo()) {
            return "";
        }
        return "<p style=\"" + SMALL_GREY + " margin:0;\">"
                + messages.getMessage("footer.support", new Object[] {mailto(replyTo)}, locale) + "</p>";
    }

    // The green call-to-action button, a link styled inline
    private static String button(String href, String label) {
        return "<p style=\"margin:0 0 24px;\"><a href=\"" + href + "\" style=\"display:inline-block;"
                + " background-color:#059669; color:#ffffff; font-weight:600; text-decoration:none; padding:12px 24px;"
                + " border-radius:8px;\">" + label + "</a></p>";
    }

    private static String mailto(String address) {
        String escaped = HtmlUtils.htmlEscape(address);
        return "<a href=\"mailto:" + escaped + "\" style=\"color:#059669;\">" + escaped + "</a>";
    }

    private boolean hasReplyTo() {
        return !replyTo.isEmpty();
    }

    // en unless the language is sr
    private static Locale locale(String language) {
        return SERBIAN.equals(language) ? SR : EN;
    }

    private static DateTimeFormatter dateFormat(Locale locale) {
        return SR.equals(locale) ? SR_DATE : EN_DATE;
    }

    private String text(String key, Locale locale, Object... args) {
        return messages.getMessage(key, args, locale);
    }

    // The bundle texts are ours and contain no markup; the arguments (org and inviter names) are user input.
    private String html(String key, Locale locale, String... args) {
        Object[] escaped = Arrays.stream(args).map(HtmlUtils::htmlEscape).toArray();
        return messages.getMessage(key, escaped, locale);
    }

    private static MessageSource mailMessages() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename(BUNDLE);
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        // Apostrophes are always written as '' in the bundles, with or without arguments.
        source.setAlwaysUseMessageFormat(true);
        return source;
    }

    // One body paragraph of a trial email: a bundle key, its only argument (or null for none), and whether the
    // argument is an address shown as a mailto: link in the HTML part
    private record Paragraph(String key, String arg, boolean mailto) {
        Paragraph(String key, String arg) {
            this(key, arg, false);
        }
    }
}
