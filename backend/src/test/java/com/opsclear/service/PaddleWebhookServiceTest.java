package com.opsclear.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsclear.event.SubscriptionPastDueEvent;
import com.opsclear.exception.ForbiddenException;
import com.opsclear.model.OrgSubscriptionModel;
import com.opsclear.model.SubscriptionAddonModel;
import com.opsclear.model.SubscriptionTierModel;
import com.opsclear.paddle.PaddleClient;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.SubscriptionAddonRepository;
import com.opsclear.repository.SubscriptionTierRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PaddleWebhookService")
class PaddleWebhookServiceTest {

    private static final String SECRET = "test-webhook-secret-fixture";
    private static final String TIMESTAMP = "1700000000";

    @Mock private OrganisationRepository organisationRepository;
    @Mock private OrgSubscriptionRepository orgSubscriptionRepository;
    @Mock private SubscriptionTierRepository tierRepository;
    @Mock private SubscriptionAddonRepository addonRepository;
    @Mock private PaddleClient paddleClient;
    @Mock private CreditService creditService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private PaddleWebhookService service;
    private UUID orgId;

    @BeforeEach
    void setUp() {
        // A bare `new ObjectMapper()` doesn't match Spring Boot's autoconfigured bean
        // in two ways this test needs: no jsr310 module (Instant deserialization would
        // silently fail) and FAIL_ON_UNKNOWN_PROPERTIES left at Jackson's own default of
        // true (Spring Boot turns it off) — a real payload's resume_at field, which this
        // codebase deliberately doesn't map, would otherwise throw.
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        service = new PaddleWebhookService(
                objectMapper, organisationRepository, orgSubscriptionRepository, tierRepository, addonRepository,
                paddleClient, creditService, SECRET, eventPublisher);
        orgId = UUID.randomUUID();
    }

    // Most tests exercise the "org already has an org_subscriptions row" path — the
    // org resolves via organisations.paddle_customer_id, and that row is found so
    // handle() takes the UPDATE branch instead of resolving items and creating one.
    private UUID givenOrgResolvesToExistingSubscription() {
        UUID subscriptionId = UUID.randomUUID();
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.of(
                OrgSubscriptionModel.builder().id(subscriptionId).orgId(orgId).build()));
        return subscriptionId;
    }

    // --- signature verification ---

    @Test
    @DisplayName("handle rejects a request with no Paddle-Signature header")
    void handle_shouldReject_whenSignatureHeaderMissing() {
        String body = subscriptionEventBody("subscription.created", "active");

        assertThatThrownBy(() -> service.handle(null, body))
                .isInstanceOf(ForbiddenException.class);
        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle rejects a request whose signature doesn't match the body")
    void handle_shouldReject_whenSignatureDoesNotMatchBody() {
        String body = subscriptionEventBody("subscription.created", "active");
        String wrongHash = hmacSha256Hex(TIMESTAMP + ":" + "{\"different\":\"payload\"}", SECRET);
        String header = "ts=" + TIMESTAMP + ";h1=" + wrongHash;

        assertThatThrownBy(() -> service.handle(header, body))
                .isInstanceOf(ForbiddenException.class);
        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle rejects a request signed with the wrong secret")
    void handle_shouldReject_whenSignedWithWrongSecret() {
        String body = subscriptionEventBody("subscription.created", "active");
        String header = signatureHeader(body, "some-other-secret");

        assertThatThrownBy(() -> service.handle(header, body))
                .isInstanceOf(ForbiddenException.class);
        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle rejects cleanly (403), instead of crashing (500), when the configured webhook secret "
            + "is empty — e.g. PADDLE_WEBHOOK_SECRET unset, which application.properties defaults to \"\"")
    void handle_shouldRejectCleanly_whenConfiguredSecretIsEmpty() {
        PaddleWebhookService serviceWithEmptySecret = new PaddleWebhookService(
                new ObjectMapper().findAndRegisterModules(), organisationRepository, orgSubscriptionRepository,
                tierRepository, addonRepository, paddleClient, creditService, "", eventPublisher);
        String body = subscriptionEventBody("subscription.created", "active");
        String header = signatureHeader(body, SECRET);

        assertThatThrownBy(() -> serviceWithEmptySecret.handle(header, body))
                .isInstanceOf(ForbiddenException.class);
        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle rejects a header missing the ts component")
    void handle_shouldReject_whenHeaderMissingTimestamp() {
        String body = subscriptionEventBody("subscription.created", "active");
        String hash = hmacSha256Hex(TIMESTAMP + ":" + body, SECRET);

        assertThatThrownBy(() -> service.handle("h1=" + hash, body))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("handle rejects a header missing the h1 component")
    void handle_shouldReject_whenHeaderMissingHash() {
        String body = subscriptionEventBody("subscription.created", "active");

        assertThatThrownBy(() -> service.handle("ts=" + TIMESTAMP, body))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    @DisplayName("handle accepts a signature header containing a malformed extra segment")
    void handle_shouldAccept_whenHeaderHasMalformedSegment() {
        String body = subscriptionEventBody("subscription.created", "active");
        String header = "not-a-key-value-pair;" + signatureHeader(body, SECRET);
        UUID subscriptionId = givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null)).thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null);
    }

    @Test
    @DisplayName("handle accepts a signature header containing an unrecognized but well-formed key=value segment")
    void handle_shouldAccept_whenHeaderHasUnrecognizedKeyValueSegment() {
        String body = subscriptionEventBody("subscription.created", "active");
        String header = "foo=bar;" + signatureHeader(body, SECRET);
        givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null)).thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null);
    }

    @Test
    @DisplayName("handle rejects a body that isn't valid JSON, even with a valid signature")
    void handle_shouldReject_whenBodyNotValidJson() {
        String body = "not-json";
        String header = signatureHeader(body, SECRET);

        assertThatThrownBy(() -> service.handle(header, body))
                .isInstanceOf(ForbiddenException.class);
    }

    // --- subscription status sync ---

    @ParameterizedTest(name = "Paddle status \"{0}\" maps to local status \"{1}\"")
    @CsvSource({
        "active,ACTIVE",
        "trialing,ACTIVE",
        "past_due,PAST_DUE",
        "canceled,CANCELED",
        "paused,CANCELED"
    })
    @DisplayName("handle maps each known Paddle subscription status to the correct local status")
    void handle_shouldMapPaddleStatus_toLocalStatus(String paddleStatus, String localStatus) {
        String body = subscriptionEventBody("subscription.updated", paddleStatus);
        String header = signatureHeader(body, SECRET);
        givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", localStatus, null, null, null))
                .thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", localStatus, null, null, null);
    }

    @Test
    @DisplayName("handle ignores an unrecognized Paddle subscription status without throwing")
    void handle_shouldIgnore_whenSubscriptionStatusUnrecognized() {
        String body = subscriptionEventBody("subscription.updated", "some_future_status");
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle logs and no-ops when no organisation matches the event's customer id")
    void handle_shouldNoOp_whenNoMatchingOrg() {
        String body = subscriptionEventBody("subscription.created", "active");
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.empty());

        service.handle(header, body);

        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
        verify(orgSubscriptionRepository, never()).createFromPaddleWebhook(
                any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle logs a warning when the org resolves but its org_subscriptions row disappeared "
            + "(defensive — updateFromPaddleWebhook affects 0 rows)")
    void handle_shouldWarn_whenUpdateAffectsNoRows() {
        String body = subscriptionEventBody("subscription.created", "active");
        String header = signatureHeader(body, SECRET);
        givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null)).thenReturn(0);

        service.handle(header, body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null);
    }

    @Test
    @DisplayName("handle is idempotent across redelivery of the same event")
    void handle_shouldBeIdempotent_onRedelivery() {
        String body = subscriptionEventBody("subscription.created", "active");
        String header = signatureHeader(body, SECRET);
        givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null)).thenReturn(1);

        service.handle(header, body);
        service.handle(header, body);

        verify(orgSubscriptionRepository, times(2))
                .updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null);
    }

    // --- scheduled cancellation (JOB-197) ---

    @Test
    @DisplayName("handle persists the scheduled cancellation date when scheduled_change.action is cancel")
    void handle_shouldPersistScheduledCancellation_whenActionIsCancel() {
        Instant effectiveAt = Instant.parse("2024-10-12T07:20:50.52Z");
        String body = subscriptionEventBodyWithScheduledChange("subscription.updated", "active", "cancel", effectiveAt);
        String header = signatureHeader(body, SECRET);
        givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(eq(orgId), eq("sub_123"), eq("ACTIVE"), eq(effectiveAt), any(), isNull()))
                .thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", effectiveAt, null, null);
    }

    @Test
    @DisplayName("handle clears the scheduled cancellation date when scheduled_change is null")
    void handle_shouldClearScheduledCancellation_whenScheduledChangeIsNull() {
        String body = subscriptionEventBody("subscription.updated", "active");
        String header = signatureHeader(body, SECRET);
        givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null)).thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(eq(orgId), eq("sub_123"), eq("ACTIVE"), isNull(), any(), isNull());
    }

    @Test
    @DisplayName("handle ignores a scheduled_change whose action isn't cancel")
    void handle_shouldIgnoreScheduledChange_whenActionIsNotCancel() {
        Instant effectiveAt = Instant.parse("2024-10-12T07:20:50.52Z");
        String body = subscriptionEventBodyWithScheduledChange("subscription.updated", "paused", "pause", effectiveAt);
        String header = signatureHeader(body, SECRET);
        givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "CANCELED", null, null, null)).thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(eq(orgId), eq("sub_123"), eq("CANCELED"), isNull(), any(), isNull());
    }

    // --- current billing period / pending downgrade rollover (JOB-198) ---

    @Test
    @DisplayName("handle passes current_billing_period.starts_at through to updateFromPaddleWebhook")
    void handle_shouldPersistCurrentPeriodStartsAt_whenPresent() {
        Instant periodStart = Instant.parse("2026-08-01T00:00:00Z");
        String body = subscriptionEventBodyWithPeriod("subscription.updated", "active", periodStart);
        String header = signatureHeader(body, SECRET);
        givenOrgResolvesToExistingSubscription();
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, periodStart, null))
                .thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, periodStart, null);
        verify(orgSubscriptionRepository, never()).applyPendingDowngrade(any());
    }

    @Test
    @DisplayName("handle applies a pending downgrade once the webhook reports the period has actually rolled over")
    void handle_shouldApplyPendingDowngrade_whenPeriodRolledOver() {
        UUID subscriptionId = UUID.randomUUID();
        Instant previousPeriodStart = Instant.parse("2026-07-01T00:00:00Z");
        Instant newPeriodStart = Instant.parse("2026-08-01T00:00:00Z");
        OrgSubscriptionModel subscription = OrgSubscriptionModel.builder()
                .id(subscriptionId).orgId(orgId)
                .paddleCurrentPeriodStartsAt(previousPeriodStart).pendingTierId(UUID.randomUUID()).build();

        String body = subscriptionEventBodyWithPeriod("subscription.updated", "active", newPeriodStart);
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.of(subscription));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, newPeriodStart, null))
                .thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).applyPendingDowngrade(subscriptionId);
    }

    @Test
    @DisplayName("handle applies a pending downgrade when the org has no previously-known period start at all "
            + "(e.g. its first webhook since JOB-198 shipped)")
    void handle_shouldApplyPendingDowngrade_whenNoPreviousPeriodKnown() {
        UUID subscriptionId = UUID.randomUUID();
        Instant newPeriodStart = Instant.parse("2026-08-01T00:00:00Z");
        OrgSubscriptionModel subscription = OrgSubscriptionModel.builder()
                .id(subscriptionId).orgId(orgId)
                .paddleCurrentPeriodStartsAt(null).pendingTierId(UUID.randomUUID()).build();

        String body = subscriptionEventBodyWithPeriod("subscription.updated", "active", newPeriodStart);
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.of(subscription));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, newPeriodStart, null))
                .thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository).applyPendingDowngrade(subscriptionId);
    }

    @Test
    @DisplayName("handle does not apply a pending downgrade when the period has not actually rolled over")
    void handle_shouldNotApplyPendingDowngrade_whenPeriodUnchanged() {
        UUID subscriptionId = UUID.randomUUID();
        Instant periodStart = Instant.parse("2026-08-01T00:00:00Z");
        OrgSubscriptionModel subscription = OrgSubscriptionModel.builder()
                .id(subscriptionId).orgId(orgId)
                .paddleCurrentPeriodStartsAt(periodStart).pendingTierId(UUID.randomUUID()).build();

        String body = subscriptionEventBodyWithPeriod("subscription.updated", "active", periodStart);
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.of(subscription));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, periodStart, null))
                .thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository, never()).applyPendingDowngrade(any());
    }

    @Test
    @DisplayName("handle does not apply a pending downgrade when the period rolled over but nothing is pending")
    void handle_shouldNotApplyPendingDowngrade_whenNothingPending() {
        UUID subscriptionId = UUID.randomUUID();
        Instant previousPeriodStart = Instant.parse("2026-07-01T00:00:00Z");
        Instant newPeriodStart = Instant.parse("2026-08-01T00:00:00Z");
        OrgSubscriptionModel subscription = OrgSubscriptionModel.builder()
                .id(subscriptionId).orgId(orgId)
                .paddleCurrentPeriodStartsAt(previousPeriodStart).pendingTierId(null).build();

        String body = subscriptionEventBodyWithPeriod("subscription.updated", "active", newPeriodStart);
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.of(subscription));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, newPeriodStart, null))
                .thenReturn(1);

        service.handle(header, body);

        verify(orgSubscriptionRepository, never()).applyPendingDowngrade(any());
    }

    // --- first-ever webhook creates the org_subscriptions row (JOB-200) ---

    @Test
    @DisplayName("handle creates the org_subscriptions row from Paddle's own item price ids when the org has "
            + "none yet — never trusting a client-staged selection")
    void handle_shouldCreateSubscriptionRow_onFirstWebhook_whenOrgHasNoRowYet() {
        UUID tierId = UUID.randomUUID();
        UUID addonId = UUID.randomUUID();
        SubscriptionTierModel tier = SubscriptionTierModel.builder()
                .id(tierId).paddlePriceIdMonthly("pri_tier_monthly").paddlePriceIdAnnual("pri_tier_annual").build();
        SubscriptionAddonModel addon = SubscriptionAddonModel.builder().id(addonId).build();

        String body = subscriptionEventBodyWithItems(
                "subscription.created", "active", List.of("pri_tier_monthly", "pri_addon"));
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.empty());
        when(tierRepository.findByPaddlePriceId("pri_tier_monthly")).thenReturn(Optional.of(tier));
        when(tierRepository.findByPaddlePriceId("pri_addon")).thenReturn(Optional.empty());
        when(addonRepository.findByPaddlePriceId("pri_addon")).thenReturn(Optional.of(addon));

        service.handle(header, body);

        verify(orgSubscriptionRepository).createFromPaddleWebhook(
                orgId, tierId, "MONTHLY", Set.of(addonId), "sub_123", "ACTIVE", null, null, null);
        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle resolves ANNUAL billing cycle when the item price id matches the tier's annual price")
    void handle_shouldResolveAnnualBillingCycle_whenPriceIdMatchesTiersAnnualColumn() {
        UUID tierId = UUID.randomUUID();
        SubscriptionTierModel tier = SubscriptionTierModel.builder()
                .id(tierId).paddlePriceIdMonthly("pri_tier_monthly").paddlePriceIdAnnual("pri_tier_annual").build();

        String body = subscriptionEventBodyWithItems("subscription.created", "active", List.of("pri_tier_annual"));
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.empty());
        when(tierRepository.findByPaddlePriceId("pri_tier_annual")).thenReturn(Optional.of(tier));

        service.handle(header, body);

        verify(orgSubscriptionRepository).createFromPaddleWebhook(
                orgId, tierId, "ANNUAL", Set.of(), "sub_123", "ACTIVE", null, null, null);
    }

    @Test
    @DisplayName("handle ignores a first-ever webhook with no items to resolve a plan from")
    void handle_shouldIgnore_whenFirstWebhookHasNoItems() {
        String body = subscriptionEventBody("subscription.created", "active");
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.empty());

        service.handle(header, body);

        verify(orgSubscriptionRepository, never()).createFromPaddleWebhook(
                any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle ignores a first-ever webhook whose items don't resolve to any known tier")
    void handle_shouldIgnore_whenFirstWebhookItemsDontResolveToATier() {
        String body = subscriptionEventBodyWithItems("subscription.created", "active", List.of("pri_unknown"));
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.empty());
        when(tierRepository.findByPaddlePriceId("pri_unknown")).thenReturn(Optional.empty());
        when(addonRepository.findByPaddlePriceId("pri_unknown")).thenReturn(Optional.empty());

        service.handle(header, body);

        verify(orgSubscriptionRepository, never()).createFromPaddleWebhook(
                any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle still creates the first row when an add-on price is unknown, keeping only the resolved "
            + "items")
    void handle_shouldCreateRowWithResolvedItemsOnly_whenFirstWebhookHasAnUnknownAddonPrice() {
        UUID tierId = UUID.randomUUID();
        SubscriptionTierModel tier = SubscriptionTierModel.builder()
                .id(tierId).paddlePriceIdMonthly("pri_tier_monthly").paddlePriceIdAnnual("pri_tier_annual").build();

        String body = subscriptionEventBodyWithItems(
                "subscription.created", "active", List.of("pri_tier_monthly", "pri_unknown"));
        String header = signatureHeader(body, SECRET);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.empty());
        when(tierRepository.findByPaddlePriceId("pri_tier_monthly")).thenReturn(Optional.of(tier));
        when(tierRepository.findByPaddlePriceId("pri_unknown")).thenReturn(Optional.empty());
        when(addonRepository.findByPaddlePriceId("pri_unknown")).thenReturn(Optional.empty());

        service.handle(header, body);

        verify(orgSubscriptionRepository).createFromPaddleWebhook(
                orgId, tierId, "MONTHLY", Set.of(), "sub_123", "ACTIVE", null, null, null);
    }

    // --- existing row: plan re-sync from Paddle's items (JOB-459) ---

    private static final Instant PERIOD_START = Instant.parse("2026-08-01T00:00:00Z");
    private static final Instant PREVIOUS_PERIOD_START = Instant.parse("2026-07-01T00:00:00Z");

    private SubscriptionTierModel givenTierWithPrices(UUID tierId) {
        SubscriptionTierModel tier = SubscriptionTierModel.builder()
                .id(tierId).paddlePriceIdMonthly("pri_tier_monthly").paddlePriceIdAnnual("pri_tier_annual").build();
        when(tierRepository.findByPaddlePriceId(any())).thenAnswer(inv ->
                List.of("pri_tier_monthly", "pri_tier_annual").contains(inv.<String>getArgument(0))
                        ? Optional.of(tier) : Optional.empty());
        return tier;
    }

    private OrgSubscriptionModel givenExistingRow(UUID pendingTierId, Instant knownPeriodStart) {
        OrgSubscriptionModel subscription = OrgSubscriptionModel.builder()
                .id(UUID.randomUUID()).orgId(orgId).subscriptionStatus("ACTIVE")
                .paddleCurrentPeriodStartsAt(knownPeriodStart).pendingTierId(pendingTierId).build();
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.of(subscription));
        return subscription;
    }

    @Test
    @DisplayName("handle re-syncs tier, billing cycle and add-ons from Paddle's items on an existing row, after the "
            + "status write")
    void handle_shouldSyncPlanFromItems_whenRowExists() {
        UUID tierId = UUID.randomUUID();
        UUID addonId = UUID.randomUUID();
        givenTierWithPrices(tierId);
        when(addonRepository.findByPaddlePriceId("pri_addon"))
                .thenReturn(Optional.of(SubscriptionAddonModel.builder().id(addonId).build()));
        OrgSubscriptionModel subscription = givenExistingRow(null, PERIOD_START);
        String body = subscriptionEventBodyWithItemsAndPeriod(
                "subscription.activated", "active", List.of("pri_tier_monthly", "pri_addon"), PERIOD_START);
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, PERIOD_START, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        InOrder inOrder = inOrder(orgSubscriptionRepository);
        inOrder.verify(orgSubscriptionRepository)
                .updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, PERIOD_START, null);
        inOrder.verify(orgSubscriptionRepository)
                .updatePlanFromPaddleWebhook(subscription.getId(), tierId, "MONTHLY", Set.of(addonId));
    }

    @Test
    @DisplayName("handle re-syncs an ANNUAL billing cycle on an existing row when the tier's annual price matches")
    void handle_shouldSyncAnnualCycle_whenRowExistsAndAnnualPriceMatches() {
        UUID tierId = UUID.randomUUID();
        givenTierWithPrices(tierId);
        OrgSubscriptionModel subscription = givenExistingRow(null, null);
        String body = subscriptionEventBodyWithItems("subscription.updated", "active", List.of("pri_tier_annual"));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository)
                .updatePlanFromPaddleWebhook(subscription.getId(), tierId, "ANNUAL", Set.of());
    }

    @Test
    @DisplayName("handle keeps the active plan while a scheduled downgrade waits for the period to roll over, even "
            + "though Paddle already lists the lower items")
    void handle_shouldKeepActivePlan_whenDowngradePendingInSamePeriod() {
        givenExistingRow(UUID.randomUUID(), PERIOD_START);
        String body = subscriptionEventBodyWithItemsAndPeriod(
                "subscription.updated", "active", List.of("pri_tier_monthly"), PERIOD_START);
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, PERIOD_START, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository, never()).applyPendingDowngrade(any());
        verify(orgSubscriptionRepository, never()).updatePlanFromPaddleWebhook(any(), any(), any(), any());
        verify(tierRepository, never()).findByPaddlePriceId(any());
    }

    @Test
    @DisplayName("handle keeps the active plan during a scheduled downgrade when the event carries no period "
            + "(paused/canceled), since that's never a rollover")
    void handle_shouldKeepActivePlan_whenDowngradePendingAndEventHasNoPeriod() {
        givenExistingRow(UUID.randomUUID(), PERIOD_START);
        String body = subscriptionEventBodyWithItems("subscription.canceled", "canceled", List.of("pri_tier_monthly"));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "CANCELED", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository, never()).applyPendingDowngrade(any());
        verify(orgSubscriptionRepository, never()).updatePlanFromPaddleWebhook(any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle applies a pending downgrade at rollover and then syncs Paddle's items")
    void handle_shouldApplyPendingDowngradeThenSyncItems_whenPeriodRolledOver() {
        UUID tierId = UUID.randomUUID();
        givenTierWithPrices(tierId);
        OrgSubscriptionModel subscription = givenExistingRow(tierId, PREVIOUS_PERIOD_START);
        String body = subscriptionEventBodyWithItemsAndPeriod(
                "subscription.updated", "active", List.of("pri_tier_monthly"), PERIOD_START);
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, PERIOD_START, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        InOrder inOrder = inOrder(orgSubscriptionRepository);
        inOrder.verify(orgSubscriptionRepository).applyPendingDowngrade(subscription.getId());
        inOrder.verify(orgSubscriptionRepository)
                .updatePlanFromPaddleWebhook(subscription.getId(), tierId, "MONTHLY", Set.of());
    }

    @Test
    @DisplayName("handle keeps the plan on an existing row when the event has no items")
    void handle_shouldKeepPlan_whenRowExistsAndEventHasNoItems() {
        givenExistingRow(null, null);
        String body = subscriptionEventBody("subscription.updated", "active");
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository, never()).updatePlanFromPaddleWebhook(any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle keeps the plan on an existing row when the items list is empty")
    void handle_shouldKeepPlan_whenRowExistsAndItemsEmpty() {
        givenExistingRow(null, null);
        String body = subscriptionEventBodyWithItems("subscription.updated", "active", List.of());
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository, never()).updatePlanFromPaddleWebhook(any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle keeps the current tier on an existing row when no item resolves to a known tier")
    void handle_shouldKeepPlan_whenRowExistsAndNoItemResolvesToATier() {
        when(tierRepository.findByPaddlePriceId("pri_addon")).thenReturn(Optional.empty());
        when(addonRepository.findByPaddlePriceId("pri_addon"))
                .thenReturn(Optional.of(SubscriptionAddonModel.builder().id(UUID.randomUUID()).build()));
        givenExistingRow(null, null);
        String body = subscriptionEventBodyWithItems("subscription.updated", "active", List.of("pri_addon"));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository, never()).updatePlanFromPaddleWebhook(any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle keeps the plan (and its add-ons) on an existing row when one item's price is unknown")
    void handle_shouldKeepPlan_whenRowExistsAndAnAddonPriceIsUnknown() {
        givenTierWithPrices(UUID.randomUUID());
        when(addonRepository.findByPaddlePriceId("pri_unknown")).thenReturn(Optional.empty());
        givenExistingRow(null, null);
        String body = subscriptionEventBodyWithItems(
                "subscription.updated", "active", List.of("pri_tier_monthly", "pri_unknown"));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository, never()).updatePlanFromPaddleWebhook(any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle doesn't sync the plan when the status update affected no rows")
    void handle_shouldNotSyncPlan_whenUpdateAffectsNoRows() {
        givenExistingRow(null, null);
        String body = subscriptionEventBodyWithItems("subscription.updated", "active", List.of("pri_tier_monthly"));
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null))
                .thenReturn(0);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository, never()).updatePlanFromPaddleWebhook(any(), any(), any(), any());
    }

    // --- SUBSCRIPTION_PAST_DUE notification (ADR-0051, JOB-279) ---

    private void givenOrgResolvesToSubscriptionWithStatus(String status) {
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.of(
                OrgSubscriptionModel.builder().id(UUID.randomUUID()).orgId(orgId).subscriptionStatus(status).build()));
    }

    @Test
    @DisplayName("handle publishes SubscriptionPastDueEvent when an ACTIVE subscription enters PAST_DUE")
    void handle_shouldPublishPastDue_onTransitionIntoPastDue() {
        String body = subscriptionEventBody("subscription.past_due", "past_due");
        givenOrgResolvesToSubscriptionWithStatus("ACTIVE");
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "PAST_DUE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(eventPublisher).publishEvent(new SubscriptionPastDueEvent(orgId));
    }

    @Test
    @DisplayName("handle doesn't publish again for a webhook while the subscription is already PAST_DUE")
    void handle_shouldNotPublishPastDue_whenAlreadyPastDue() {
        String body = subscriptionEventBody("subscription.past_due", "past_due");
        givenOrgResolvesToSubscriptionWithStatus("PAST_DUE");
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "PAST_DUE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("handle doesn't publish when a PAST_DUE subscription recovers to ACTIVE")
    void handle_shouldNotPublishPastDue_whenLeavingPastDue() {
        String body = subscriptionEventBody("subscription.updated", "active");
        givenOrgResolvesToSubscriptionWithStatus("PAST_DUE");
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("handle doesn't publish when the PAST_DUE update affected no rows")
    void handle_shouldNotPublishPastDue_whenUpdateAffectsNoRows() {
        String body = subscriptionEventBody("subscription.past_due", "past_due");
        givenOrgResolvesToSubscriptionWithStatus("ACTIVE");
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "PAST_DUE", null, null, null))
                .thenReturn(0);

        service.handle(signatureHeader(body, SECRET), body);

        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("handle publishes SubscriptionPastDueEvent when the first webhook creates a PAST_DUE row")
    void handle_shouldPublishPastDue_whenFirstWebhookCreatesPastDueRow() {
        UUID tierId = UUID.randomUUID();
        SubscriptionTierModel tier = SubscriptionTierModel.builder()
                .id(tierId).paddlePriceIdMonthly("pri_tier_monthly").paddlePriceIdAnnual("pri_tier_annual").build();
        String body = subscriptionEventBodyWithItems("subscription.past_due", "past_due", List.of("pri_tier_monthly"));
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.empty());
        when(tierRepository.findByPaddlePriceId("pri_tier_monthly")).thenReturn(Optional.of(tier));

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository).createFromPaddleWebhook(
                orgId, tierId, "MONTHLY", Set.of(), "sub_123", "PAST_DUE", null, null, null);
        verify(eventPublisher).publishEvent(new SubscriptionPastDueEvent(orgId));
    }

    @Test
    @DisplayName("handle doesn't publish when a PAST_DUE first webhook is ignored (no items)")
    void handle_shouldNotPublishPastDue_whenFirstWebhookIgnored() {
        String body = subscriptionEventBody("subscription.past_due", "past_due");
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.empty());

        service.handle(signatureHeader(body, SECRET), body);

        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    // --- non-subscription events ---

    @Test
    @DisplayName("handle ignores transaction.payment_failed without mutating subscription status")
    void handle_shouldIgnore_transactionPaymentFailed() {
        String body = "{\"event_id\":\"evt_1\",\"event_type\":\"transaction.payment_failed\","
                + "\"data\":{\"id\":\"txn_123\"}}";
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("handle ignores transaction.completed with no discount_id — nothing to detach, and it never "
            + "mutates subscription status either way")
    void handle_shouldIgnore_transactionCompletedWithNoDiscount() {
        String body = "{\"event_id\":\"evt_2\",\"event_type\":\"transaction.completed\","
                + "\"data\":{\"id\":\"txn_456\",\"subscription_id\":\"sub_123\"}}";
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(paddleClient, never()).removeDiscountFromSubscription(any());
        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
        verify(creditService, never()).consumeCredit(any(), any());
    }

    @Test
    @DisplayName("handle detaches the discount from the subscription and debits the consumed credit once a "
            + "transaction.completed event reports it was actually consumed (JOB-180 — Paddle applies a "
            + "discount to every transaction in the same billing period otherwise, not just the first)")
    void handle_shouldDetachDiscount_whenTransactionCompletedUsedOne() {
        String body = "{\"event_id\":\"evt_2\",\"event_type\":\"transaction.completed\","
                + "\"data\":{\"id\":\"txn_456\",\"subscription_id\":\"sub_123\",\"discount_id\":\"dsc_789\"}}";
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(paddleClient).removeDiscountFromSubscription("sub_123");
        verify(creditService).consumeCredit("dsc_789", null);
    }

    @Test
    @DisplayName("handle parses the transaction's own totals.discount into whole currency units for consumeCredit")
    void handle_shouldParseAppliedDiscountAmount_fromTransactionTotals() {
        String body = "{\"event_id\":\"evt_2\",\"event_type\":\"transaction.completed\","
                + "\"data\":{\"id\":\"txn_456\",\"subscription_id\":\"sub_123\",\"discount_id\":\"dsc_789\","
                + "\"details\":{\"totals\":{\"total\":\"0\",\"discount\":\"800\",\"currency_code\":\"EUR\"}}}}";
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(creditService).consumeCredit("dsc_789", 8);
    }

    @Test
    @DisplayName("handle treats a present-but-null totals.discount as unknown (null)")
    void handle_shouldTreatNullTotalsDiscount_asUnknown() {
        String body = "{\"event_id\":\"evt_2\",\"event_type\":\"transaction.completed\","
                + "\"data\":{\"id\":\"txn_456\",\"subscription_id\":\"sub_123\",\"discount_id\":\"dsc_789\","
                + "\"details\":{\"totals\":{\"total\":\"0\",\"discount\":null,\"currency_code\":\"EUR\"}}}}";
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(creditService).consumeCredit("dsc_789", null);
    }

    @Test
    @DisplayName("handle treats an unparseable totals.discount as unknown (null), not a thrown exception")
    void handle_shouldTreatUnparseableAppliedDiscountAmount_asNull() {
        String body = "{\"event_id\":\"evt_2\",\"event_type\":\"transaction.completed\","
                + "\"data\":{\"id\":\"txn_456\",\"subscription_id\":\"sub_123\",\"discount_id\":\"dsc_789\","
                + "\"details\":{\"totals\":{\"total\":\"0\",\"discount\":\"not-a-number\",\"currency_code\":\"EUR\"}}}}";
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(creditService).consumeCredit("dsc_789", null);
    }

    @Test
    @DisplayName("handle ignores a transaction.completed event that has a discount_id but no subscription_id "
            + "(a non-subscription transaction) — nothing to detach it from")
    void handle_shouldIgnore_transactionCompletedWithNoSubscriptionId() {
        String body = "{\"event_id\":\"evt_2\",\"event_type\":\"transaction.completed\","
                + "\"data\":{\"id\":\"txn_456\",\"discount_id\":\"dsc_789\"}}";
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(paddleClient, never()).removeDiscountFromSubscription(any());
        verify(creditService, never()).consumeCredit(any(), any());
    }

    @Test
    @DisplayName("handle ignores a completely unrecognized event type")
    void handle_shouldIgnore_unrecognizedEventType() {
        String body = "{\"event_id\":\"evt_3\",\"event_type\":\"some.future.event\",\"data\":{}}";
        String header = signatureHeader(body, SECRET);

        service.handle(header, body);

        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
    }

    // --- stale events (JOB-462) ---

    private static final Instant EVENT_TIME = Instant.parse("2026-08-10T09:00:00Z");

    @Test
    @DisplayName("handle skips a subscription event that occurred before the last applied one: no status, period, "
            + "rollover, plan or past-due notification")
    void handle_shouldSkipWholeEvent_whenOlderThanLastAppliedEvent() {
        Instant previousPeriodStart = Instant.parse("2026-07-01T00:00:00Z");
        Instant newPeriodStart = Instant.parse("2026-08-01T00:00:00Z");
        givenExistingSubscription(OrgSubscriptionModel.builder()
                .id(UUID.randomUUID()).orgId(orgId).subscriptionStatus("ACTIVE")
                .paddleCurrentPeriodStartsAt(previousPeriodStart).pendingTierId(UUID.randomUUID())
                .paddleLastEventOccurredAt(EVENT_TIME.plusSeconds(1)).build());
        String body = withOccurredAt(subscriptionEventBodyWithItemsAndPeriod(
                "subscription.updated", "past_due", List.of("pri_tier_monthly"), newPeriodStart), EVENT_TIME);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository, never()).updateFromPaddleWebhook(any(), any(), any(), any(), any(), any());
        verify(orgSubscriptionRepository, never()).applyPendingDowngrade(any());
        verify(orgSubscriptionRepository, never()).updatePlanFromPaddleWebhook(any(), any(), any(), any());
        verify(tierRepository, never()).findByPaddlePriceId(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("handle applies a subscription event newer than the last applied one and passes its occurred_at on")
    void handle_shouldApplyAndStoreOccurredAt_whenNewerThanLastAppliedEvent() {
        givenExistingSubscription(OrgSubscriptionModel.builder().id(UUID.randomUUID()).orgId(orgId)
                .paddleLastEventOccurredAt(EVENT_TIME.minusNanos(1000)).build());
        String body = withOccurredAt(subscriptionEventBody("subscription.updated", "active"), EVENT_TIME);
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, EVENT_TIME))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, EVENT_TIME);
    }

    @Test
    @DisplayName("handle applies a redelivery with the same occurred_at as the last applied event")
    void handle_shouldApply_whenOccurredAtEqualsLastAppliedEvent() {
        givenExistingSubscription(OrgSubscriptionModel.builder().id(UUID.randomUUID()).orgId(orgId)
                .paddleLastEventOccurredAt(EVENT_TIME).build());
        String body = withOccurredAt(subscriptionEventBody("subscription.updated", "active"), EVENT_TIME);
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, EVENT_TIME))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, EVENT_TIME);
    }

    @Test
    @DisplayName("handle applies an event when the row has no last applied event time yet")
    void handle_shouldApply_whenNoLastAppliedEventStored() {
        givenOrgResolvesToExistingSubscription();
        String body = withOccurredAt(subscriptionEventBody("subscription.updated", "active"), EVENT_TIME);
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, EVENT_TIME))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, EVENT_TIME);
    }

    @Test
    @DisplayName("handle applies an event without occurred_at, since there's nothing to compare")
    void handle_shouldApply_whenEventHasNoOccurredAt() {
        givenExistingSubscription(OrgSubscriptionModel.builder().id(UUID.randomUUID()).orgId(orgId)
                .paddleLastEventOccurredAt(EVENT_TIME).build());
        String body = subscriptionEventBody("subscription.updated", "active");
        when(orgSubscriptionRepository.updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null))
                .thenReturn(1);

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository).updateFromPaddleWebhook(orgId, "sub_123", "ACTIVE", null, null, null);
    }

    @Test
    @DisplayName("handle stores the first-ever event's occurred_at on the row it creates")
    void handle_shouldStoreOccurredAt_whenCreatingTheFirstRow() {
        UUID tierId = UUID.randomUUID();
        SubscriptionTierModel tier = SubscriptionTierModel.builder()
                .id(tierId).paddlePriceIdMonthly("pri_tier_monthly").paddlePriceIdAnnual("pri_tier_annual").build();
        String body = withOccurredAt(subscriptionEventBodyWithItems(
                "subscription.created", "active", List.of("pri_tier_monthly")), EVENT_TIME);
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.empty());
        when(tierRepository.findByPaddlePriceId("pri_tier_monthly")).thenReturn(Optional.of(tier));

        service.handle(signatureHeader(body, SECRET), body);

        verify(orgSubscriptionRepository).createFromPaddleWebhook(
                orgId, tierId, "MONTHLY", Set.of(), "sub_123", "ACTIVE", null, null, EVENT_TIME);
    }

    private void givenExistingSubscription(OrgSubscriptionModel subscription) {
        when(organisationRepository.findIdByPaddleCustomerId("ctm_123")).thenReturn(Optional.of(orgId));
        when(orgSubscriptionRepository.findByOrgIdForUpdate(orgId)).thenReturn(Optional.of(subscription));
    }

    // --- helpers ---

    private static String withOccurredAt(String body, Instant occurredAt) {
        return body.replaceFirst("\"data\":", "\"occurred_at\":\"" + occurredAt + "\",\"data\":");
    }

    private static String subscriptionEventBody(String eventType, String status) {
        return "{\"event_id\":\"evt_1\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"sub_123\",\"customer_id\":\"ctm_123\",\"status\":\"" + status
                + "\",\"scheduled_change\":null}}";
    }

    private static String subscriptionEventBodyWithPeriod(String eventType, String status, Instant periodStartsAt) {
        return "{\"event_id\":\"evt_1\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"sub_123\",\"customer_id\":\"ctm_123\",\"status\":\"" + status
                + "\",\"scheduled_change\":null,\"current_billing_period\":{\"starts_at\":\""
                + periodStartsAt + "\"}}}";
    }

    private static String subscriptionEventBodyWithScheduledChange(
            String eventType, String status, String scheduledAction, Instant effectiveAt) {
        return "{\"event_id\":\"evt_1\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"sub_123\",\"customer_id\":\"ctm_123\",\"status\":\"" + status + "\","
                + "\"scheduled_change\":{\"action\":\"" + scheduledAction + "\",\"effective_at\":\""
                + effectiveAt + "\",\"resume_at\":null}}}";
    }

    private static String subscriptionEventBodyWithItems(String eventType, String status, List<String> priceIds) {
        String items = priceIds.stream()
                .map(priceId -> "{\"price\":{\"id\":\"" + priceId + "\"}}")
                .collect(Collectors.joining(","));
        return "{\"event_id\":\"evt_1\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"sub_123\",\"customer_id\":\"ctm_123\",\"status\":\"" + status
                + "\",\"scheduled_change\":null,\"items\":[" + items + "]}}";
    }

    private static String subscriptionEventBodyWithItemsAndPeriod(
            String eventType, String status, List<String> priceIds, Instant periodStartsAt) {
        String items = priceIds.stream()
                .map(priceId -> "{\"price\":{\"id\":\"" + priceId + "\"}}")
                .collect(Collectors.joining(","));
        return "{\"event_id\":\"evt_1\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"sub_123\",\"customer_id\":\"ctm_123\",\"status\":\"" + status
                + "\",\"scheduled_change\":null,\"items\":[" + items + "],"
                + "\"current_billing_period\":{\"starts_at\":\"" + periodStartsAt + "\"}}}";
    }

    private static String signatureHeader(String body, String secret) {
        String hash = hmacSha256Hex(TIMESTAMP + ":" + body, secret);
        return "ts=" + TIMESTAMP + ";h1=" + hash;
    }

    private static String hmacSha256Hex(String payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
