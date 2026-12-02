import { Trans, useTranslation } from 'react-i18next';
import type { OrgAccessResponse } from '../../types';
import { usePreferences } from '../../hooks/usePreferences';
import { formatDate } from '../../utils/formatDate';
import { SUPPORT_EMAIL, supportMailto } from '../../utils/support';

interface Props {
  access: OrgAccessResponse | null | undefined;
  /** The org paid before and its cancelled subscription has run out (`hadPaidSubscription`). */
  paidBefore?: boolean;
}

/**
 * The trial line at the top of the org settings billing section (ADR-0067): "Free trial, ends <date>" during the
 * trial, and once a trial (or a cancelled subscription) has ended while the lock-out switch is off, that it ended.
 * While the switch is off (Paddle isn't live, ADR-0068) it also says to contact us to subscribe: the plan picker and
 * checkout are hidden then (`canStartCheckout`). Nothing for paid and internal orgs.
 */
export default function TrialBillingNotice({ access, paidBefore = false }: Readonly<Props>) {
  const { t } = useTranslation('org');
  const { prefs } = usePreferences();

  if (!access) return null;
  const trial = access.state === 'TRIAL';
  const endedWithoutLockout = access.state === 'LOCKED' && !access.lockoutEnabled;
  if (!trial && !endedWithoutLockout) return null;

  const date = access.trialEndsAt ? formatDate(access.trialEndsAt, prefs) : null;
  let title: string | null = null;
  if (trial && date) title = t('trial.billingTrialEnds', { date });
  else if (!trial && paidBefore) title = t('trial.billingSubscriptionEnded');
  else if (!trial && date) title = t('trial.billingTrialEnded', { date });

  return (
    <div
      data-testid="trial-billing-notice"
      className="mb-4 rounded-xl border border-sky-200 dark:border-sky-800 bg-sky-50 dark:bg-sky-900/20 px-5 py-4 text-sm text-sky-800 dark:text-sky-300"
    >
      {title && <p className="font-medium">{title}</p>}
      {!access.lockoutEnabled && (
        <p className={title ? 'mt-1' : undefined}>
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
