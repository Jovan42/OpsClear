import { Link } from 'react-router-dom';
import { Trans, useTranslation } from 'react-i18next';
import { useAuth } from '../../auth/AuthContext';
import { SUPPORT_EMAIL, supportMailto } from '../../utils/support';
import { useCurrentOrg } from './OrgContext';
import { useOrgSubscription } from './useSubscription';
import { hadPaidSubscription, isOrgOwner, trialBanner, type TrialBanner as TrialBannerState } from './trialAccess';

const LINK_CLASS = 'font-medium underline hover:no-underline';

/** The banner for a given state; exported for the unit tests. */
export function TrialBannerView({ banner }: Readonly<{ banner: TrialBannerState }>) {
  const { t } = useTranslation('org');
  const email = <a href={supportMailto()} className={`${LINK_CLASS} break-all`} />;

  let content;
  if (banner.kind === 'trial') {
    content = (
      <>
        <span className="font-medium">{t('trial.bannerOwner', { count: banner.days })}</span>
        {' · '}
        {banner.contactUs ? (
          <Trans t={t} i18nKey="trial.bannerContactUs" values={{ email: SUPPORT_EMAIL }} components={{ email }} />
        ) : (
          <Link to="/org/settings#billing" className={LINK_CLASS}>
            {t('trial.bannerSubscribe')}
          </Link>
        )}
      </>
    );
  } else if (banner.kind === 'trialEndingSoon') {
    content = t('trial.bannerEndingSoon', { count: banner.days });
  } else {
    const key = banner.kind === 'subscriptionEnded' ? 'trial.bannerSubscriptionEnded' : 'trial.bannerEnded';
    content = <Trans t={t} i18nKey={key} values={{ email: SUPPORT_EMAIL }} components={{ email }} />;
  }

  const ended = banner.kind === 'trialEnded' || banner.kind === 'subscriptionEnded';
  return (
    <div
      data-testid="trial-banner"
      className={`shrink-0 border-b px-4 py-2 text-sm text-center ${
        ended
          ? 'bg-amber-50 dark:bg-amber-900/20 border-amber-200 dark:border-amber-800 text-amber-800 dark:text-amber-300'
          : 'bg-sky-50 dark:bg-sky-900/20 border-sky-200 dark:border-sky-800 text-sky-800 dark:text-sky-300'
      }`}
    >
      {content}
    </div>
  );
}

/**
 * The trial countdown (ADR-0067, Decision 8) in the app layout: the Owner for the whole trial, admins and members in
 * the last 3 days, and everyone once a trial (or a cancelled subscription) has ended while the lock-out switch is off. Nothing for paid and internal
 * orgs. See `trialBanner` for the rules.
 */
export default function TrialBanner() {
  const { userId } = useAuth();
  const { org } = useCurrentOrg();
  // Read here, not from OrgContext (which syncs it a render later): a locked org that paid before must not flash
  // "Your trial has ended" before "Your subscription has ended". Same query key, so no extra request.
  const { data: subscription, isLoading: subscriptionLoading } = useOrgSubscription(org?.id ?? null);
  if (org?.access?.state === 'LOCKED' && (subscriptionLoading || subscription === undefined)) return null;
  const banner = trialBanner(org?.access, isOrgOwner(org, userId), new Date(), hadPaidSubscription(subscription));
  return banner ? <TrialBannerView banner={banner} /> : null;
}
