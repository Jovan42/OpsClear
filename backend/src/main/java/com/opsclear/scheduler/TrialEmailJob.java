package com.opsclear.scheduler;

import com.opsclear.model.OrgAccessState;
import com.opsclear.model.OrgOwnerContactModel;
import com.opsclear.model.OrganisationModel;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.service.EmailService;
import com.opsclear.service.OrgAccessService;
import com.opsclear.service.TrialEmail;
import io.sentry.Sentry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Daily trial emails to org owners (ADR-0067 Decision 7):
 * <ul>
 *   <li><b>ending soon:</b> state {@code TRIAL}, {@code trial_ends_at} within the next 3 days, no ending email sent
 *       yet;</li>
 *   <li><b>ended:</b> state {@code LOCKED}, {@code trial_ends_at} within the last 7 days (no mail for older trials),
 *       no ended email sent yet.</li>
 * </ul>
 * The state check leaves out internal and paid orgs. Every owner gets the email in their language preference
 * ({@code ui.locale}, ADR-0061, default en), then the org's {@code *_email_sent_at} column is set, so each email goes
 * out once. While the lock-out switch is off the texts ask owners to contact support instead of subscribing.
 *
 * <p>A failing org is logged and skipped: it can't stop the others. Its column stays empty, so the next run tries it
 * again while it still qualifies (an owner who already got it may then get it twice).
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class TrialEmailJob {

    static final Duration ENDING_WINDOW = Duration.ofDays(3);
    static final Duration ENDED_WINDOW = Duration.ofDays(7);

    private final OrganisationRepository organisationRepository;
    private final OrgAccessService orgAccessService;
    private final EmailService emailService;

    @Scheduled(cron = "0 0 7 * * *", zone = "UTC")
    public void run() {
        sendTrialEmails(Instant.now());
    }

    /** Sends the trial emails due at {@code now}. Returns how many orgs were emailed. */
    public int sendTrialEmails(Instant now) {
        boolean lockoutEnabled = orgAccessService.isLockoutEnabled();
        int ending = send(Kind.ENDING, organisationRepository.findTrialEndingEmailDue(now, now.plus(ENDING_WINDOW)),
                lockoutEnabled, now);
        int ended = send(Kind.ENDED, organisationRepository.findTrialEndedEmailDue(now.minus(ENDED_WINDOW), now),
                lockoutEnabled, now);
        log.info("Trial emails at {}: {} orgs ending soon, {} ended", now, ending, ended);
        return ending + ended;
    }

    private int send(Kind kind, List<OrganisationModel> orgs, boolean lockoutEnabled, Instant now) {
        int sent = 0;
        for (OrganisationModel org : orgs) {
            try {
                if (sendOnce(kind, org, lockoutEnabled, now)) {
                    sent++;
                }
            } catch (RuntimeException e) {
                // Only the exception class in the log: SMTP errors can contain the owner's address. Sentry gets the
                // exception, with addresses masked by SentryEventScrubber (ADR-0065).
                log.error("Failed to send the trial {} email for org {} ({})", kind, org.getId(),
                        e.getClass().getSimpleName());
                Sentry.captureException(e);
            }
        }
        return sent;
    }

    // Emails every owner and marks the org, unless its state no longer fits (internal, paid, or not yet ended)
    private boolean sendOnce(Kind kind, OrganisationModel org, boolean lockoutEnabled, Instant now) {
        if (orgAccessService.state(org.getId()) != kind.state) {
            return false;
        }
        for (OrgOwnerContactModel owner : organisationRepository.findOwnerContacts(org.getId())) {
            TrialEmail email = new TrialEmail(org.getId(), owner.getEmail(), owner.getLocale(), org.getName(),
                    org.getTrialEndsAt(), lockoutEnabled);
            if (kind == Kind.ENDING) {
                emailService.sendTrialEnding(email);
            } else {
                emailService.sendTrialEnded(email);
            }
        }
        if (kind == Kind.ENDING) {
            organisationRepository.markTrialEndingEmailSent(org.getId(), now);
        } else {
            organisationRepository.markTrialEndedEmailSent(org.getId(), now);
        }
        log.info("Trial {} email sent to the owners of org {}", kind, org.getId());
        return true;
    }

    private enum Kind {
        ENDING(OrgAccessState.TRIAL),
        ENDED(OrgAccessState.LOCKED);

        private final OrgAccessState state;

        Kind(OrgAccessState state) {
            this.state = state;
        }
    }
}
