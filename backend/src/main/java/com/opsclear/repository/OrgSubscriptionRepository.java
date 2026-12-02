package com.opsclear.repository;

import com.opsclear.generated.jooq.tables.records.OrgSubscriptionsRecord;
import com.opsclear.model.OrgSubscriptionModel;
import lombok.RequiredArgsConstructor;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.opsclear.generated.jooq.Tables.ORG_SUBSCRIPTION_ADDONS;
import static com.opsclear.generated.jooq.Tables.ORG_SUBSCRIPTION_PENDING_ADDONS;
import static com.opsclear.generated.jooq.Tables.ORG_SUBSCRIPTIONS;
import static com.opsclear.generated.jooq.Tables.SUBSCRIPTION_ADDONS;

@Repository
@RequiredArgsConstructor
public class OrgSubscriptionRepository {

    private final DSLContext dsl;

    public Optional<OrgSubscriptionModel> findByOrgId(UUID orgId) {
        return dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchOptional()
                .map(this::toModel);
    }

    // JOB-459: row lock held until the caller's transaction ends. The webhook takes it before it reads the
    // pending downgrade, and a downgrade request takes it before calling Paddle, so a webhook for the downgrade
    // waits until the pending fields are committed instead of syncing Paddle's lower items as the active plan.
    public Optional<OrgSubscriptionModel> findByOrgIdForUpdate(UUID orgId) {
        return dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .forUpdate()
                .fetchOptional()
                .map(this::toModel);
    }

    // Atomic on org_id (JOB-397): right after checkout the Paddle webhook can create
    // the row between the caller's findByOrgId and this insert. On conflict only the
    // columns this write owns (tier, cycle, add-ons) change, same as update(); the
    // webhook-synced Paddle id and status are left alone.
    // JOB-459: a row the webhook created with real billing owns its plan (synced from Paddle's items), so the
    // conflict update is skipped and this returns empty; the caller decides what that means.
    public Optional<OrgSubscriptionModel> create(UUID orgId, UUID tierId, String billingCycle, Set<UUID> addonIds) {
        Optional<UUID> subscriptionId = dsl.insertInto(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.ORG_ID, orgId)
                .set(ORG_SUBSCRIPTIONS.TIER_ID, tierId)
                .set(ORG_SUBSCRIPTIONS.BILLING_CYCLE, billingCycle)
                .set(ORG_SUBSCRIPTIONS.CREATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .onConflict(ORG_SUBSCRIPTIONS.ORG_ID)
                .doUpdate()
                .set(ORG_SUBSCRIPTIONS.TIER_ID, tierId)
                .set(ORG_SUBSCRIPTIONS.BILLING_CYCLE, billingCycle)
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .where(DSL.not(realBilling()))
                .returning(ORG_SUBSCRIPTIONS.ID)
                .fetchOptional()
                .map(OrgSubscriptionsRecord::getId);
        if (subscriptionId.isEmpty()) {
            return Optional.empty();
        }

        replaceAddons(subscriptionId.get(), addonIds);
        return findByOrgId(orgId);
    }

    public OrgSubscriptionModel update(
            UUID subscriptionId, UUID orgId, UUID tierId, String billingCycle, Set<UUID> addonIds) {
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.TIER_ID, tierId)
                .set(ORG_SUBSCRIPTIONS.BILLING_CYCLE, billingCycle)
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ID.eq(subscriptionId))
                .execute();

        replaceAddons(subscriptionId, addonIds);
        return findByOrgId(orgId).orElseThrow();
    }

    // The org's very first successful checkout — no org_subscriptions row exists
    // yet (paddle_customer_id lives on organisations precisely so nothing here
    // needs to exist before payment succeeds, JOB-200). tierId/addonIds are
    // resolved by the caller from Paddle's own subscription items, never trusted
    // from the client — this is the only source of truth for what was actually
    // paid for.
    public OrgSubscriptionModel createFromPaddleWebhook(
            UUID orgId, UUID tierId, String billingCycle, Set<UUID> addonIds,
            String paddleSubscriptionId, String subscriptionStatus,
            Instant scheduledCancellationAt, Instant currentPeriodStartsAt, Instant eventOccurredAt) {
        UUID subscriptionId = dsl.insertInto(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.ORG_ID, orgId)
                .set(ORG_SUBSCRIPTIONS.TIER_ID, tierId)
                .set(ORG_SUBSCRIPTIONS.BILLING_CYCLE, billingCycle)
                .set(ORG_SUBSCRIPTIONS.PADDLE_SUBSCRIPTION_ID, paddleSubscriptionId)
                .set(ORG_SUBSCRIPTIONS.SUBSCRIPTION_STATUS, subscriptionStatus)
                .set(ORG_SUBSCRIPTIONS.PADDLE_SCHEDULED_CANCELLATION_AT,
                        scheduledCancellationAt != null ? scheduledCancellationAt.atOffset(ZoneOffset.UTC) : null)
                .set(ORG_SUBSCRIPTIONS.PADDLE_CURRENT_PERIOD_STARTS_AT,
                        currentPeriodStartsAt != null ? currentPeriodStartsAt.atOffset(ZoneOffset.UTC) : null)
                .set(ORG_SUBSCRIPTIONS.PADDLE_LAST_EVENT_OCCURRED_AT,
                        eventOccurredAt != null ? eventOccurredAt.atOffset(ZoneOffset.UTC) : null)
                .set(ORG_SUBSCRIPTIONS.CREATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .returning(ORG_SUBSCRIPTIONS.ID)
                .fetchSingle()
                .getId();

        replaceAddons(subscriptionId, addonIds);
        return findByOrgId(orgId).orElseThrow();
    }

    // Written immediately rather than waiting on a webhook round-trip — same
    // reasoning as PaddleSubscriptionService.updateSubscriptionItems persisting
    // tier/addon selection immediately: this is the resume endpoint's own
    // authoritative action, not something to infer from Paddle's async event stream.
    public OrgSubscriptionModel clearScheduledCancellation(UUID subscriptionId, UUID orgId) {
        dsl.update(ORG_SUBSCRIPTIONS)
                .setNull(ORG_SUBSCRIPTIONS.PADDLE_SCHEDULED_CANCELLATION_AT)
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ID.eq(subscriptionId))
                .execute();
        return findByOrgId(orgId).orElseThrow();
    }

    // JOB-198: a downgrade is deferred — Paddle's own items change immediately
    // (verified live against sandbox, no proration mode holds them back), but this
    // app's feature access has always been driven by these local tables, not
    // Paddle's item list, so the active tier/addons stay untouched here. The
    // desired plan is parked as "pending" until the webhook confirms the period has
    // actually rolled over (see applyPendingDowngrade).
    public OrgSubscriptionModel schedulePendingDowngrade(
            UUID subscriptionId, UUID orgId, UUID pendingTierId, Set<UUID> pendingAddonIds,
            Instant effectiveAt) {
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PENDING_TIER_ID, pendingTierId)
                .set(ORG_SUBSCRIPTIONS.PADDLE_PENDING_DOWNGRADE_EFFECTIVE_AT,
                        effectiveAt != null ? effectiveAt.atOffset(ZoneOffset.UTC) : null)
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ID.eq(subscriptionId))
                .execute();
        replacePendingAddons(subscriptionId, pendingAddonIds);
        return findByOrgId(orgId).orElseThrow();
    }

    // The customer changed their mind before the pending downgrade took effect —
    // reverts to keeping the currently active tier/addons indefinitely, same as if
    // no downgrade had ever been scheduled. The caller is responsible for resetting
    // Paddle's own items back to the active set first (do_not_bill, no billing
    // impact) — this only clears our own local pending state.
    public OrgSubscriptionModel clearPendingDowngrade(UUID subscriptionId, UUID orgId) {
        dsl.update(ORG_SUBSCRIPTIONS)
                .setNull(ORG_SUBSCRIPTIONS.PENDING_TIER_ID)
                .setNull(ORG_SUBSCRIPTIONS.PADDLE_PENDING_DOWNGRADE_EFFECTIVE_AT)
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ID.eq(subscriptionId))
                .execute();
        replacePendingAddons(subscriptionId, Set.of());
        return findByOrgId(orgId).orElseThrow();
    }

    // Promotes the pending tier/addons to active and clears the pending fields —
    // called once the webhook confirms the billing period actually rolled over.
    public void applyPendingDowngrade(UUID subscriptionId) {
        OrgSubscriptionsRecord record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ID.eq(subscriptionId))
                .fetchOne();
        if (record == null || record.getPendingTierId() == null) {
            return;
        }

        List<UUID> pendingAddonIds = fetchPendingAddonIds(subscriptionId);
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.TIER_ID, record.getPendingTierId())
                .setNull(ORG_SUBSCRIPTIONS.PENDING_TIER_ID)
                .setNull(ORG_SUBSCRIPTIONS.PADDLE_PENDING_DOWNGRADE_EFFECTIVE_AT)
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ID.eq(subscriptionId))
                .execute();
        replaceAddons(subscriptionId, new HashSet<>(pendingAddonIds));
        replacePendingAddons(subscriptionId, Set.of());
    }

    // Keyed by orgId — the caller resolves it first via
    // organisations.paddle_customer_id (JOB-200), since paddle_customer_id no
    // longer lives on this table. Returns rows-affected so the caller can detect
    // "no matching org" (0) without an exception — that's a legitimate,
    // non-retriable outcome for a webhook (e.g. sandbox noise), not an error.
    //
    // scheduledCancellationAt is always overwritten, including to null — a webhook
    // with no scheduled_change means any previous one no longer applies (e.g. Paddle
    // resumed the subscription via its own customer portal), so this must clear a
    // stale value, not just skip setting a new one. currentPeriodStartsAt is only
    // overwritten when the webhook actually carries one (paused/canceled events omit
    // it per Paddle's docs) — a missing value here isn't "no period", just "this
    // event type doesn't report it", so it must not clobber the last known one.
    //
    // JOB-462: eventOccurredAt (Paddle's occurred_at) is stored so the caller can skip an older event delivered
    // later. Like currentPeriodStartsAt, a missing value leaves the stored one alone.
    public int updateFromPaddleWebhook(
            UUID orgId, String paddleSubscriptionId, String subscriptionStatus,
            Instant scheduledCancellationAt, Instant currentPeriodStartsAt, Instant eventOccurredAt) {
        var update = dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PADDLE_SUBSCRIPTION_ID, paddleSubscriptionId)
                .set(ORG_SUBSCRIPTIONS.SUBSCRIPTION_STATUS, subscriptionStatus)
                .set(ORG_SUBSCRIPTIONS.PADDLE_SCHEDULED_CANCELLATION_AT,
                        scheduledCancellationAt != null ? scheduledCancellationAt.atOffset(ZoneOffset.UTC) : null);
        if (currentPeriodStartsAt != null) {
            update = update.set(ORG_SUBSCRIPTIONS.PADDLE_CURRENT_PERIOD_STARTS_AT,
                    currentPeriodStartsAt.atOffset(ZoneOffset.UTC));
        }
        if (eventOccurredAt != null) {
            update = update.set(ORG_SUBSCRIPTIONS.PADDLE_LAST_EVENT_OCCURRED_AT,
                    eventOccurredAt.atOffset(ZoneOffset.UTC));
        }
        return update
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();
    }

    // JOB-459: the plan Paddle actually bills, resolved by the caller from the webhook's item price ids. Called
    // in the same transaction as updateFromPaddleWebhook. A plain overwrite, so a redelivered event gives the
    // same state.
    public void updatePlanFromPaddleWebhook(UUID subscriptionId, UUID tierId, String billingCycle, Set<UUID> addonIds) {
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.TIER_ID, tierId)
                .set(ORG_SUBSCRIPTIONS.BILLING_CYCLE, billingCycle)
                .set(ORG_SUBSCRIPTIONS.UPDATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ID.eq(subscriptionId))
                .execute();
        replaceAddons(subscriptionId, addonIds);
    }

    // Empty when there's no subscription row at all, or when subscription_status is
    // itself null (org hasn't completed its first Paddle checkout yet) — both cases
    // are treated identically by callers as "no restriction applies".
    public Optional<String> findSubscriptionStatus(UUID orgId) {
        return dsl.select(ORG_SUBSCRIPTIONS.SUBSCRIPTION_STATUS)
                .from(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchOptional(ORG_SUBSCRIPTIONS.SUBSCRIPTION_STATUS);
    }

    public boolean isInternal(UUID orgId) {
        return dsl.fetchExists(
                dsl.selectOne()
                        .from(ORG_SUBSCRIPTIONS)
                        .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                        .and(ORG_SUBSCRIPTIONS.IS_INTERNAL.isTrue()));
    }

    // Mirrors the frontend's hasRealPaddleBilling(): a real, currently-billed
    // subscription exists once Paddle has confirmed one via webhook and it hasn't
    // been canceled — as opposed to just a staged tier_id/addons selection.
    public boolean hasRealBilling(UUID orgId) {
        return dsl.fetchExists(
                dsl.selectOne()
                        .from(ORG_SUBSCRIPTIONS)
                        .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                        .and(realBilling()));
    }

    private static Condition realBilling() {
        return ORG_SUBSCRIPTIONS.PADDLE_SUBSCRIPTION_ID.isNotNull()
                .and(ORG_SUBSCRIPTIONS.SUBSCRIPTION_STATUS.isNotNull())
                .and(ORG_SUBSCRIPTIONS.SUBSCRIPTION_STATUS.ne("CANCELED"));
    }

    public boolean hasAddon(UUID orgId, String addonKey) {
        return dsl.fetchExists(
                dsl.selectOne()
                        .from(ORG_SUBSCRIPTIONS)
                        .join(ORG_SUBSCRIPTION_ADDONS)
                        .on(ORG_SUBSCRIPTION_ADDONS.ORG_SUBSCRIPTION_ID.eq(ORG_SUBSCRIPTIONS.ID))
                        .join(SUBSCRIPTION_ADDONS)
                        .on(SUBSCRIPTION_ADDONS.ID.eq(ORG_SUBSCRIPTION_ADDONS.ADDON_ID))
                        .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                        .and(SUBSCRIPTION_ADDONS.KEY.eq(addonKey)));
    }

    public void deleteAll() {
        dsl.deleteFrom(ORG_SUBSCRIPTION_PENDING_ADDONS).execute();
        dsl.deleteFrom(ORG_SUBSCRIPTION_ADDONS).execute();
        dsl.deleteFrom(ORG_SUBSCRIPTIONS).execute();
    }

    private void replaceAddons(UUID subscriptionId, Set<UUID> addonIds) {
        dsl.deleteFrom(ORG_SUBSCRIPTION_ADDONS)
                .where(ORG_SUBSCRIPTION_ADDONS.ORG_SUBSCRIPTION_ID.eq(subscriptionId))
                .execute();
        for (UUID addonId : addonIds) {
            dsl.insertInto(ORG_SUBSCRIPTION_ADDONS)
                    .set(ORG_SUBSCRIPTION_ADDONS.ORG_SUBSCRIPTION_ID, subscriptionId)
                    .set(ORG_SUBSCRIPTION_ADDONS.ADDON_ID, addonId)
                    .execute();
        }
    }

    private void replacePendingAddons(UUID subscriptionId, Set<UUID> addonIds) {
        dsl.deleteFrom(ORG_SUBSCRIPTION_PENDING_ADDONS)
                .where(ORG_SUBSCRIPTION_PENDING_ADDONS.ORG_SUBSCRIPTION_ID.eq(subscriptionId))
                .execute();
        for (UUID addonId : addonIds) {
            dsl.insertInto(ORG_SUBSCRIPTION_PENDING_ADDONS)
                    .set(ORG_SUBSCRIPTION_PENDING_ADDONS.ORG_SUBSCRIPTION_ID, subscriptionId)
                    .set(ORG_SUBSCRIPTION_PENDING_ADDONS.ADDON_ID, addonId)
                    .execute();
        }
    }

    private List<UUID> fetchAddonIds(UUID subscriptionId) {
        return dsl.select(ORG_SUBSCRIPTION_ADDONS.ADDON_ID)
                .from(ORG_SUBSCRIPTION_ADDONS)
                .where(ORG_SUBSCRIPTION_ADDONS.ORG_SUBSCRIPTION_ID.eq(subscriptionId))
                .fetch(ORG_SUBSCRIPTION_ADDONS.ADDON_ID);
    }

    private List<UUID> fetchPendingAddonIds(UUID subscriptionId) {
        return dsl.select(ORG_SUBSCRIPTION_PENDING_ADDONS.ADDON_ID)
                .from(ORG_SUBSCRIPTION_PENDING_ADDONS)
                .where(ORG_SUBSCRIPTION_PENDING_ADDONS.ORG_SUBSCRIPTION_ID.eq(subscriptionId))
                .fetch(ORG_SUBSCRIPTION_PENDING_ADDONS.ADDON_ID);
    }

    private OrgSubscriptionModel toModel(OrgSubscriptionsRecord r) {
        return OrgSubscriptionModel.builder()
                .id(r.getId())
                .orgId(r.getOrgId())
                .tierId(r.getTierId())
                .billingCycle(r.getBillingCycle())
                .isInternal(r.getIsInternal())
                .createdAt(toInstant(r.getCreatedAt()))
                .updatedAt(toInstant(r.getUpdatedAt()))
                .addonIds(fetchAddonIds(r.getId()))
                .paddleSubscriptionId(r.getPaddleSubscriptionId())
                .subscriptionStatus(r.getSubscriptionStatus())
                .paddleScheduledCancellationAt(r.getPaddleScheduledCancellationAt() == null
                        ? null : r.getPaddleScheduledCancellationAt().toInstant())
                .paddleCurrentPeriodStartsAt(r.getPaddleCurrentPeriodStartsAt() == null
                        ? null : r.getPaddleCurrentPeriodStartsAt().toInstant())
                .pendingTierId(r.getPendingTierId())
                .pendingAddonIds(fetchPendingAddonIds(r.getId()))
                .paddlePendingDowngradeEffectiveAt(r.getPaddlePendingDowngradeEffectiveAt() == null
                        ? null : r.getPaddlePendingDowngradeEffectiveAt().toInstant())
                .paddleLastEventOccurredAt(r.getPaddleLastEventOccurredAt() == null
                        ? null : r.getPaddleLastEventOccurredAt().toInstant())
                .build();
    }

    private static Instant toInstant(LocalDateTime ldt) {
        return ldt.toInstant(ZoneOffset.UTC);
    }
}
