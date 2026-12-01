import { Trans, useTranslation } from 'react-i18next';
import type { OrgAccessResponse } from '../../types';
import { usePreferences } from '../../hooks/usePreferences';
import { formatDate } from '../../utils/formatDate';
import { SUPPORT_EMAIL, supportMailto } from '../../utils/support';

/**
 * The trial line above the plan picker in the org settings billing section (ADR-0067): "Free trial, ends <date>"
 * during the trial, and the end date once it has ended while the lock-out switch is off. While the switch is off
 * (Paddle isn't live) it also says to contact us to subscribe. Nothing for paid and internal orgs.
 */
export default function TrialBillingNotice({ access }: Readonly<{ access: OrgAccessResponse | null | undefined }>) {
  const { t } = useTranslation('org');
  const { prefs } = usePreferences();

  if (!access?.trialEndsAt) return null;
  const trial = access.state === 'TRIAL';
  const endedWithoutLockout = access.state === 'LOCKED' && !access.lockoutEnabled;
  if (!trial && !endedWithoutLockout) return null;

  const date = formatDate(access.trialEndsAt, prefs);
  return (
    <div
      data-testid="trial-billing-notice"
      className="mb-4 rounded-xl border border-sky-200 dark:border-sky-800 bg-sky-50 dark:bg-sky-900/20 px-5 py-4 text-sm text-sky-800 dark:text-sky-300"
    >
      <p className="font-medium">
        {trial ? t('trial.billingTrialEnds', { date }) : t('trial.billingTrialEnded', { date })}
      </p>
      {!access.lockoutEnabled && (
        <p className="mt-1">
          <Trans
            t={t}
            i18nKey="trial.billingContactUs"
            values={{ email: SUPPORT_EMAIL }}
            components={{ email: <a href={supportMailto()} className="font-medium underline hover:no-underline break-all" /> }}
          />
        </p>
      )}
    </div>
  );
}
