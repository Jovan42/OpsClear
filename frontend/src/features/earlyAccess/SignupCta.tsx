import type { CSSProperties } from 'react';
import { Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import keycloak from '../../auth/keycloak';
import { useSignupCtaVariant } from './useSignups';

interface SignupCtaProps {
  readonly className: string;
  readonly style?: CSSProperties;
}

/**
 * ADR-0066: a public page's Sign up button. Open: "Start your free trial", Keycloak registration.
 * Closed, or while the status loads: a "Join early access" link to /early-access.
 */
export default function SignupCta({ className, style }: SignupCtaProps) {
  const { t } = useTranslation('earlyAccess');
  const variant = useSignupCtaVariant();

  if (variant === 'register') {
    return (
      <button type="button" onClick={() => void keycloak.register()} className={className} style={style}>
        {t('cta.startFreeTrial')}
      </button>
    );
  }
  return (
    <Link to="/early-access" className={`inline-block ${className}`} style={style} data-testid="join-early-access-link">
      {t('cta.joinEarlyAccess')}
    </Link>
  );
}

/**
 * The line under a Sign up button. Closed: the trial comes at launch, so no "no credit card"
 * next to a button that can't start anything yet. Open: 30 days free, no credit card.
 */
export function SignupCtaHint({ className }: { readonly className: string }) {
  const { t } = useTranslation('earlyAccess');
  const variant = useSignupCtaVariant();
  return (
    <p className={className} data-testid="signup-cta-hint">
      {variant === 'register' ? t('cta.openHint') : t('cta.closedHint')}
    </p>
  );
}
