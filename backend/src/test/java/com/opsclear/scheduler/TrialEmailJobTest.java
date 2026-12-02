package com.opsclear.scheduler;

import com.opsclear.model.OrgAccessState;
import com.opsclear.model.OrgOwnerContactModel;
import com.opsclear.model.OrganisationModel;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.service.EmailService;
import com.opsclear.service.OrgAccessService;
import com.opsclear.service.TrialEmail;
import io.sentry.Sentry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
@DisplayName("TrialEmailJob")
class TrialEmailJobTest {

    private static final Instant NOW = Instant.parse("2026-12-01T07:00:00Z");
    private static final Instant IN_3_DAYS = Instant.parse("2026-12-04T07:00:00Z");
    private static final Instant DAYS_7_AGO = Instant.parse("2026-11-24T07:00:00Z");

    @Mock private OrganisationRepository organisationRepository;
    @Mock private OrgAccessService orgAccessService;
    @Mock private EmailService emailService;

    private TrialEmailJob job;

    @BeforeEach
    void setUp() {
        job = new TrialEmailJob(organisationRepository, orgAccessService, emailService);
    }

    private static OrganisationModel org(String name, Instant trialEndsAt) {
        return OrganisationModel.builder().id(UUID.randomUUID()).name(name).trialEndsAt(trialEndsAt).build();
    }

    private static OrgOwnerContactModel owner(String email, String locale) {
        return OrgOwnerContactModel.builder().userId(UUID.randomUUID()).email(email).locale(locale).build();
    }

    private void given(List<OrganisationModel> ending, List<OrganisationModel> ended) {
        when(organisationRepository.findTrialEndingEmailDue(NOW, IN_3_DAYS)).thenReturn(ending);
        when(organisationRepository.findTrialEndedEmailDue(DAYS_7_AGO, NOW)).thenReturn(ended);
    }

    private void givenState(OrganisationModel org, OrgAccessState state) {
        when(orgAccessService.state(org.getId())).thenReturn(state);
    }

    @Test
    @DisplayName("Queries the next 3 days for ending and the last 7 days for ended, and sends nothing when none is due")
    void sendTrialEmails_shouldQueryWindows_andSendNothingWhenNoneDue() {
        given(List.of(), List.of());

        assertThat(job.sendTrialEmails(NOW)).isZero();

        verify(organisationRepository).findTrialEndingEmailDue(NOW, IN_3_DAYS);
        verify(organisationRepository).findTrialEndedEmailDue(DAYS_7_AGO, NOW);
        verify(emailService, never()).sendTrialEnding(any());
        verify(emailService, never()).sendTrialEnded(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Ending: emails every owner in their language with the lock-out switch, then marks the org")
    void sendTrialEmails_shouldEmailEveryOwnerAndMark_whenTrialEndsSoon(boolean lockoutEnabled) {
        Instant endsAt = Instant.parse("2026-12-03T12:00:00Z");
        OrganisationModel acme = org("Acme", endsAt);
        given(List.of(acme), List.of());
        givenState(acme, OrgAccessState.TRIAL);
        when(orgAccessService.isLockoutEnabled()).thenReturn(lockoutEnabled);
        when(organisationRepository.findOwnerContacts(acme.getId()))
                .thenReturn(List.of(owner("ana@example.com", "sr"), owner("olga@example.com", null)));

        assertThat(job.sendTrialEmails(NOW)).isEqualTo(1);

        ArgumentCaptor<TrialEmail> captor = ArgumentCaptor.forClass(TrialEmail.class);
        verify(emailService, times(2)).sendTrialEnding(captor.capture());
        assertThat(captor.getAllValues()).containsExactly(
                new TrialEmail(acme.getId(), "ana@example.com", "sr", "Acme", endsAt, lockoutEnabled),
                new TrialEmail(acme.getId(), "olga@example.com", null, "Acme", endsAt, lockoutEnabled));
        verify(organisationRepository).markTrialEndingEmailSent(acme.getId(), NOW);
        verify(organisationRepository, never()).markTrialEndedEmailSent(any(), any());
        verify(emailService, never()).sendTrialEnded(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("Ended: emails every owner with the lock-out switch, then marks the org")
    void sendTrialEmails_shouldEmailEveryOwnerAndMark_whenTrialEnded(boolean lockoutEnabled) {
        Instant endedAt = Instant.parse("2026-11-30T12:00:00Z");
        OrganisationModel acme = org("Acme", endedAt);
        given(List.of(), List.of(acme));
        givenState(acme, OrgAccessState.LOCKED);
        when(orgAccessService.isLockoutEnabled()).thenReturn(lockoutEnabled);
        when(organisationRepository.findOwnerContacts(acme.getId()))
                .thenReturn(List.of(owner("ana@example.com", "en")));

        assertThat(job.sendTrialEmails(NOW)).isEqualTo(1);

        verify(emailService).sendTrialEnded(
                new TrialEmail(acme.getId(), "ana@example.com", "en", "Acme", endedAt, lockoutEnabled));
        verify(organisationRepository).markTrialEndedEmailSent(acme.getId(), NOW);
        verify(organisationRepository, never()).markTrialEndingEmailSent(any(), any());
        verify(emailService, never()).sendTrialEnding(any());
    }

    @ParameterizedTest
    @EnumSource(value = OrgAccessState.class, names = {"INTERNAL", "PAID", "LOCKED"})
    @DisplayName("Ending: no email and no mark unless the org is in TRIAL")
    void sendTrialEmails_shouldSkipEnding_whenNotInTrial(OrgAccessState state) {
        OrganisationModel acme = org("Acme", Instant.parse("2026-12-03T12:00:00Z"));
        given(List.of(acme), List.of());
        givenState(acme, state);

        assertThat(job.sendTrialEmails(NOW)).isZero();

        verify(organisationRepository, never()).findOwnerContacts(any());
        verify(organisationRepository, never()).markTrialEndingEmailSent(any(), any());
        verify(emailService, never()).sendTrialEnding(any());
    }

    @ParameterizedTest
    @EnumSource(value = OrgAccessState.class, names = {"INTERNAL", "PAID", "TRIAL"})
    @DisplayName("Ended: no email and no mark unless the org is LOCKED")
    void sendTrialEmails_shouldSkipEnded_whenNotLocked(OrgAccessState state) {
        OrganisationModel acme = org("Acme", Instant.parse("2026-11-30T12:00:00Z"));
        given(List.of(), List.of(acme));
        givenState(acme, state);

        assertThat(job.sendTrialEmails(NOW)).isZero();

        verify(organisationRepository, never()).findOwnerContacts(any());
        verify(organisationRepository, never()).markTrialEndedEmailSent(any(), any());
        verify(emailService, never()).sendTrialEnded(any());
    }

    @Test
    @DisplayName("A failing org is logged without the address and not marked; the orgs around it are still emailed")
    void sendTrialEmails_shouldIsolateFailingOrg(CapturedOutput output) {
        OrganisationModel before = org("Before", Instant.parse("2026-12-02T12:00:00Z"));
        OrganisationModel failing = org("Failing", Instant.parse("2026-12-03T12:00:00Z"));
        OrganisationModel after = org("After", Instant.parse("2026-11-30T12:00:00Z"));
        given(List.of(before, failing), List.of(after));
        givenState(before, OrgAccessState.TRIAL);
        givenState(failing, OrgAccessState.TRIAL);
        givenState(after, OrgAccessState.LOCKED);
        when(organisationRepository.findOwnerContacts(any())).thenReturn(List.of(owner("ana@example.com", "en")));
        // lenient: the other orgs call the same method with other arguments
        lenient().doThrow(new MailSendException("550 rejected ana@example.com")).when(emailService)
                .sendTrialEnding(argThat(email -> email.orgId().equals(failing.getId())));

        try (MockedStatic<Sentry> sentry = mockStatic(Sentry.class)) {
            assertThat(job.sendTrialEmails(NOW)).isEqualTo(2);

            sentry.verify(() -> Sentry.captureException(any(MailSendException.class)));
        }

        verify(organisationRepository).markTrialEndingEmailSent(before.getId(), NOW);
        verify(organisationRepository, never()).markTrialEndingEmailSent(eq(failing.getId()), any());
        verify(organisationRepository).markTrialEndedEmailSent(after.getId(), NOW);
        assertThat(output.getOut())
                .contains("ERROR")
                .contains("Failed to send the trial ENDING email for org " + failing.getId()
                        + " (MailSendException)")
                .contains("Trial emails at " + NOW + ": 1 orgs ending soon, 1 ended")
                .doesNotContain("ana@example.com");
    }

    @Test
    @DisplayName("An org without owners is marked without sending anything")
    void sendTrialEmails_shouldMarkOrgWithoutOwners() {
        OrganisationModel acme = org("Acme", Instant.parse("2026-12-03T12:00:00Z"));
        given(List.of(acme), List.of());
        givenState(acme, OrgAccessState.TRIAL);
        when(organisationRepository.findOwnerContacts(acme.getId())).thenReturn(List.of());

        assertThat(job.sendTrialEmails(NOW)).isEqualTo(1);

        verify(emailService, never()).sendTrialEnding(any());
        verify(organisationRepository).markTrialEndingEmailSent(acme.getId(), NOW);
    }

    @Test
    @DisplayName("run() checks the windows around the current time")
    void run_shouldUseCurrentTime() {
        when(organisationRepository.findTrialEndingEmailDue(any(), any())).thenReturn(List.of());
        when(organisationRepository.findTrialEndedEmailDue(any(), any())).thenReturn(List.of());
        Instant before = Instant.now();

        job.run();

        ArgumentCaptor<Instant> from = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> until = ArgumentCaptor.forClass(Instant.class);
        verify(organisationRepository).findTrialEndingEmailDue(from.capture(), until.capture());
        assertThat(from.getValue()).isBetween(before, Instant.now());
        assertThat(until.getValue()).isEqualTo(from.getValue().plus(TrialEmailJob.ENDING_WINDOW));
        verify(organisationRepository).findTrialEndedEmailDue(from.getValue().minus(TrialEmailJob.ENDED_WINDOW),
                from.getValue());
    }
}
