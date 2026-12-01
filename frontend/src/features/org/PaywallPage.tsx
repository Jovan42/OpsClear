import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { Trans, useTranslation } from 'react-i18next';
import { useAuth } from '../../auth/AuthContext';
import keycloak from '../../auth/keycloak';
import Button from '../../components/Button';
import { usePageTitle } from '../../hooks/usePageTitle';
import SubscriptionSection from './SubscriptionSection';
import { useMyOrg } from './useOrganisation';
import { isOrgOwner } from './trialAccess';

/** After a checkout, the org is reloaded this often until Paddle's webhook has unlocked it. */
const UNLOCK_POLL_MS = 2000;
/** Stops polling after this long; the page still updates on the next org load. */
const UNLOCK_POLL_TIMEOUT_MS = 120_000;

interface PaywallViewProps {
  orgId: string;
  ownerName: string | null;
  isOwner: boolean;
  onCheckoutCompleted?: () => void;
}

/** The paywall for a given viewer; exported for the unit tests. */
export function PaywallView({ orgId, ownerName, isOwner, onCheckoutCompleted }: Readonly<PaywallViewProps>) {
  const { t } = useTranslation('org');
  usePageTitle(isOwner ? t('trial.paywallOwnerTitle') : t('trial.paywallMemberTitle'));

  if (isOwner) {
    return (
      <div className="max-w-4xl mx-auto px-4 py-8 sm:py-10" data-testid="paywall-owner">
        <div className="mb-8">
          <h1 className="text-2xl font-bold text-gray-900 dark:text-gray-100">{t('trial.paywallOwnerTitle')}</h1>
          <p className="mt-2 text-gray-500 dark:text-gray-400">{t('trial.paywallOwnerText')}</p>
        </div>
        <SubscriptionSection orgId={orgId} onCheckoutCompleted={onCheckoutCompleted} />
      </div>
    );
  }

  return (
    <div className="flex items-center justify-center min-h-[60vh]" data-testid="paywall-member">
      <div className="text-center max-w-sm px-4">
        <h1 className="text-xl font-semibold text-gray-900 dark:text-gray-100 mb-2">{t('trial.paywallMemberTitle')}</h1>
        <p className="text-gray-600 dark:text-gray-300">
          {ownerName ? (
            <Trans
              t={t}
              i18nKey="trial.paywallMemberAskOwner"
              values={{ name: ownerName }}
              components={{ b: <span className="font-medium text-gray-900 dark:text-gray-100" /> }}
            />
          ) : (
            t('trial.paywallMemberAskOwnerNoName')
          )}
        </p>
        <p className="mt-2 text-sm text-gray-500 dark:text-gray-400">{t('trial.paywallMemberSafe')}</p>
        <div className="mt-6 flex flex-col sm:flex-row items-center justify-center gap-3">
          <Button variant="secondary" onClick={() => void keycloak.logout()}>
            {t('trial.paywallLogOut')}
          </Button>
          <Link to="/settings" className="text-sm font-medium hover:underline" style={{ color: 'var(--brand)' }}>
            {t('trial.paywallAccountSettings')}
          </Link>
        </div>
      </div>
    </div>
  );
}

/**
 * Shown instead of every app page except personal settings while the org is locked and the lock-out switch is on
 * (ADR-0067, Decision 6; `OrgRequiredRoute`). The Owner gets the plan picker and Paddle checkout (the org settings
 * `SubscriptionSection`), everyone else is told to ask the Owner. After a checkout the org is polled until Paddle's
 * webhook has unlocked it; then `OrgRequiredRoute` renders the page that was asked for.
 */
export default function PaywallPage() {
  const { userId } = useAuth();
  const [awaitingUnlock, setAwaitingUnlock] = useState(false);
  const { data: org } = useMyOrg(awaitingUnlock ? UNLOCK_POLL_MS : false);

  useEffect(() => {
    if (!awaitingUnlock) return;
    const timeout = setTimeout(() => setAwaitingUnlock(false), UNLOCK_POLL_TIMEOUT_MS);
    return () => clearTimeout(timeout);
  }, [awaitingUnlock]);

  if (!org) return null;
  return (
    <PaywallView
      orgId={org.id}
      ownerName={org.createdByName}
      isOwner={isOrgOwner(org, userId)}
      onCheckoutCompleted={() => setAwaitingUnlock(true)}
    />
  );
}
