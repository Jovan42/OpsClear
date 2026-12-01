import type { OrgAccessResponse } from '../../types';
import SubscriptionSection from './SubscriptionSection';
import TrialBillingNotice from './TrialBillingNotice';
import { canStartCheckout } from './trialAccess';

interface Props {
  orgId: string;
  access: OrgAccessResponse | null | undefined;
  paidBefore?: boolean;
}

/**
 * The plan part of the org settings billing section: the trial notice, then the plan picker and checkout when the
 * org may start one. A trial or locked org with the lock-out switch off gets only the notice, which says to contact
 * us (ADR-0068: Paddle isn't live). Paid and internal orgs, and everyone once the switch is on, get the picker.
 */
export default function OrgBillingPlan({ orgId, access, paidBefore }: Readonly<Props>) {
  return (
    <>
      <TrialBillingNotice access={access} paidBefore={paidBefore} />
      {canStartCheckout(access) && <SubscriptionSection orgId={orgId} />}
    </>
  );
}
