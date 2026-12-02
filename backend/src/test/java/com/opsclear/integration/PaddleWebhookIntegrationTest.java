package com.opsclear.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsclear.dto.GrantCreditRequest;
import com.opsclear.model.SubscriptionAddonModel;
import com.opsclear.model.SubscriptionTierModel;
import com.opsclear.model.UserModel;
import com.opsclear.paddle.PaddleClient;
import com.opsclear.paddle.PaddleDiscount;
import com.opsclear.paddle.PaddlePrice;
import com.opsclear.paddle.PaddleProduct;
import com.opsclear.repository.NotificationRepository;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.SubscriptionAddonRepository;
import com.opsclear.repository.SubscriptionTierRepository;
import com.opsclear.repository.UserRepository;
import com.opsclear.service.CreditService;
import com.opsclear.service.PaddleSubscriptionService;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClientException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.opsclear.generated.jooq.Tables.ORGANISATIONS;
import static com.opsclear.generated.jooq.Tables.ORG_SUBSCRIPTIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Exercises {@code POST /api/webhooks/paddle} end-to-end against the app's real
 * signature-verification and persistence code, but WITHOUT calling Paddle's real
 * API: there is no live public URL yet for Paddle's sandbox to deliver a webhook to
 * (that only exists once this branch is deployed and a notification destination is
 * configured in Paddle's dashboard — a manual step explicitly out of scope for
 * JOB-174). Instead, payloads here are self-signed in test code using the exact
 * HMAC-SHA256 scheme documented at developer.paddle.com/webhooks/signature-verification,
 * with the fixture secret wired into {@code application-test.properties}
 * ({@code paddle.webhook-secret=test-webhook-secret-fixture}). This proves the
 * verification and dispatch logic is correct; it does not prove Paddle's real
 * deliveries match this shape byte-for-byte (see PaddleWebhookService's class
 * Javadoc and the PR description for the verified-vs-assumed breakdown).
 *
 * <p>{@link PaddleClient} is mocked (JOB-180) — one test here also calls
 * {@code syncTierPriceToPaddle}/{@code syncAddonPriceToPaddle} directly to get real
 * price ids to embed in the webhook body, which used to hit Paddle's real sandbox too.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Paddle webhook endpoint")
class PaddleWebhookIntegrationTest {

    private static final String WEBHOOK_SECRET = "test-webhook-secret-fixture";
    private static final String TIMESTAMP = "1700000000";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DSLContext dsl;
    @Autowired private OrgSubscriptionRepository subscriptionRepository;
    @Autowired private OrganisationRepository organisationRepository;
    @Autowired private SubscriptionTierRepository tierRepository;
    @Autowired private SubscriptionAddonRepository addonRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PaddleSubscriptionService paddleSubscriptionService;
    @Autowired private CreditService creditService;
    @Autowired private NotificationRepository notificationRepository;
    @MockitoBean private PaddleClient paddleClient;

    @Value("${paddle.webhook-secret}")
    private String configuredSecret;

    private UUID ownerId;
    private String ownerEmail;
    private UUID orgId;
    private UUID tierId;
    private String customerId;

    // A webhook moving a subscription into PAST_DUE creates a notification (JOB-279): leave none behind, or they block
    // other classes from deleting organisations, projects and users.
    @AfterEach
    void deleteNotifications() {
        notificationRepository.deleteAll();
    }

    @BeforeEach
    void setUp() throws Exception {
        subscriptionRepository.deleteAll();
        organisationRepository.deleteAll();
        userRepository.deleteAll();

        ownerId = UUID.randomUUID();
        ownerEmail = "owner-" + UUID.randomUUID() + "@example.com";
        userRepository.save(UserModel.builder().id(ownerId).email(ownerEmail).name("Owner").build());

        String response = mockMvc.perform(post(ApiPaths.ORGANISATIONS)
                        .with(jwt().jwt(j -> j.subject(ownerId.toString())
                                .claim("email", ownerEmail).claim("name", "Owner")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Acme Corp", "slug", "ACM"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        orgId = UUID.fromString(objectMapper.readTree(response).get("id").asText());

        tierId = tierRepository.findAll().getFirst().getId();

        mockMvc.perform(put(ApiPaths.orgSubscription(orgId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", ownerEmail)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("tierId", tierId, "billingCycle", "MONTHLY", "addonIds", List.of()))))
                .andExpect(status().isOk());

        customerId = "ctm_" + UUID.randomUUID();
        dsl.update(ORGANISATIONS)
                .set(ORGANISATIONS.PADDLE_CUSTOMER_ID, customerId)
                .where(ORGANISATIONS.ID.eq(orgId))
                .execute();

        when(paddleClient.createProduct(any()))
                .thenAnswer(inv -> new PaddleProduct("pro_" + UUID.randomUUID(), inv.getArgument(0)));
        when(paddleClient.createPrice(any(), any(), any(), any(), any()))
                .thenAnswer(inv -> new PaddlePrice("pri_" + UUID.randomUUID(), "active"));
    }

    @Test
    @DisplayName("configured test fixture secret matches what this test class signs with")
    void fixtureSecret_shouldMatch_configuredWebhookSecret() {
        assertThat(configuredSecret).isEqualTo(WEBHOOK_SECRET);
    }

    @Test
    @DisplayName("subscription.created with status=active sets ACTIVE and stores the Paddle subscription id")
    void webhook_shouldActivateSubscription_onSubscriptionCreated() throws Exception {
        String subscriptionId = "sub_" + UUID.randomUUID();
        String body = subscriptionEventBody("subscription.created", subscriptionId, "active");

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
    }

    @Test
    @DisplayName("JOB-200: a first-ever subscription.created webhook creates the org_subscriptions row by "
            + "resolving Paddle's own item price ids back to our tier/add-on catalog — nothing here is trusted "
            + "from a client")
    void webhook_shouldCreateSubscriptionRow_onFirstEverEvent_whenOrgHasNoRowYet() throws Exception {
        // setUp() already staged a row via the free picker (needed so other tests in
        // this class exercise the UPDATE path) — undo that specifically for this
        // test, which exercises the CREATE path for an org with no row at all yet.
        dsl.deleteFrom(ORG_SUBSCRIPTIONS).where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).execute();

        SubscriptionTierModel tier =
                paddleSubscriptionService.syncTierPriceToPaddle(tierRepository.findById(tierId).orElseThrow());
        SubscriptionAddonModel addon =
                paddleSubscriptionService.syncAddonPriceToPaddle(addonRepository.findAll().getFirst());
        String subscriptionId = "sub_" + UUID.randomUUID();
        String body = "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"subscription.created\","
                + "\"data\":{\"id\":\"" + subscriptionId + "\",\"customer_id\":\"" + customerId + "\","
                + "\"status\":\"active\",\"items\":[{\"price\":{\"id\":\"" + tier.getPaddlePriceIdMonthly()
                + "\"}},{\"price\":{\"id\":\"" + addon.getPaddlePriceIdMonthly() + "\"}}]}}";

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        var record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchSingle();
        assertThat(record.getTierId()).isEqualTo(tierId);
        assertThat(record.getBillingCycle()).isEqualTo("MONTHLY");
        assertThat(record.getPaddleSubscriptionId()).isEqualTo(subscriptionId);
        assertThat(record.getSubscriptionStatus()).isEqualTo("ACTIVE");

        var subscription = subscriptionRepository.findByOrgId(orgId).orElseThrow();
        assertThat(subscription.getAddonIds()).containsExactly(addon.getId());
    }

    @Test
    @DisplayName("JOB-200: a first-ever webhook with no items is ignored — nothing to resolve a plan from")
    void webhook_shouldIgnore_whenFirstEverEventHasNoItems() throws Exception {
        dsl.deleteFrom(ORG_SUBSCRIPTIONS).where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).execute();
        String body = subscriptionEventBody("subscription.created", "sub_" + UUID.randomUUID(), "active");

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertThat(dsl.selectFrom(ORG_SUBSCRIPTIONS).where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).fetchOptional())
                .isEmpty();
    }

    @Test
    @DisplayName("JOB-200: a first-ever webhook whose items don't resolve to any known tier is ignored")
    void webhook_shouldIgnore_whenFirstEverEventItemsDontResolveToATier() throws Exception {
        dsl.deleteFrom(ORG_SUBSCRIPTIONS).where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).execute();
        String body = "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"subscription.created\","
                + "\"data\":{\"id\":\"sub_" + UUID.randomUUID() + "\",\"customer_id\":\"" + customerId + "\","
                + "\"status\":\"active\",\"items\":[{\"price\":{\"id\":\"pri_not_in_our_catalog\"}}]}}";

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertThat(dsl.selectFrom(ORG_SUBSCRIPTIONS).where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).fetchOptional())
                .isEmpty();
    }

    @Test
    @DisplayName("subscription.updated with status=past_due sets PAST_DUE")
    void webhook_shouldSetPastDue_onSubscriptionPastDue() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = subscriptionEventBody("subscription.updated", subscriptionId, "past_due");

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "PAST_DUE");
    }

    @Test
    @DisplayName("subscription.canceled sets CANCELED")
    void webhook_shouldSetCanceled_onSubscriptionCanceled() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = subscriptionEventBody("subscription.canceled", subscriptionId, "canceled");

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "CANCELED");
    }

    @Test
    @DisplayName("subscription.updated with a scheduled cancel persists the scheduled cancellation date")
    void webhook_shouldPersistScheduledCancellation_whenScheduledChangeIsCancel() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = subscriptionEventBodyWithScheduledChange(
                "subscription.updated", subscriptionId, "active", "cancel", "2024-10-12T07:20:50.52Z");

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertPersistedScheduledCancellation(subscriptionId, Instant.parse("2024-10-12T07:20:50.52Z"));
    }

    @Test
    @DisplayName("subscription.updated with no scheduled change clears a previously scheduled cancellation")
    void webhook_shouldClearScheduledCancellation_whenScheduledChangeIsNull() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String scheduled = subscriptionEventBodyWithScheduledChange(
                "subscription.updated", subscriptionId, "active", "cancel", "2024-10-12T07:20:50.52Z");
        postWebhook(scheduled, signatureHeader(scheduled, WEBHOOK_SECRET)).andExpect(status().isOk());
        assertPersistedScheduledCancellation(subscriptionId, Instant.parse("2024-10-12T07:20:50.52Z"));

        String resumed = subscriptionEventBody("subscription.updated", subscriptionId, "active");
        postWebhook(resumed, signatureHeader(resumed, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedScheduledCancellation(subscriptionId, null);
    }

    @Test
    @DisplayName("subscription.updated with a scheduled change that isn't a cancel (e.g. pause) doesn't persist "
            + "a scheduled cancellation")
    void webhook_shouldIgnoreScheduledCancellation_whenScheduledChangeIsNotCancel() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = subscriptionEventBodyWithScheduledChange(
                "subscription.updated", subscriptionId, "active", "pause", "2024-10-12T07:20:50.52Z");

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertPersistedScheduledCancellation(subscriptionId, null);
    }

    @Test
    @DisplayName("transaction.payment_failed is accepted with 200 but does not mutate subscription status")
    void webhook_shouldAcceptButIgnore_transactionPaymentFailed() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = "{\"event_id\":\"evt_txn_failed\",\"event_type\":\"transaction.payment_failed\","
                + "\"data\":{\"id\":\"txn_1\"}}";

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
    }

    @Test
    @DisplayName("a request with an invalid signature is rejected and does not mutate state")
    void webhook_shouldReject_whenSignatureInvalid() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = subscriptionEventBody("subscription.canceled", subscriptionId, "canceled");
        String badHeader = "ts=" + TIMESTAMP + ";h1=" + "0".repeat(64);

        postWebhook(body, badHeader)
                .andExpect(status().isForbidden());

        assertPersistedStatus(subscriptionId, "ACTIVE");
    }

    @Test
    @DisplayName("a signature header missing the ts component is rejected")
    void webhook_shouldReject_whenHeaderMissingTimestamp() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = subscriptionEventBody("subscription.canceled", subscriptionId, "canceled");
        String hash = hmacSha256Hex(TIMESTAMP + ":" + body, WEBHOOK_SECRET);

        postWebhook(body, "h1=" + hash)
                .andExpect(status().isForbidden());

        assertPersistedStatus(subscriptionId, "ACTIVE");
    }

    @Test
    @DisplayName("a signature header missing the h1 component is rejected")
    void webhook_shouldReject_whenHeaderMissingHash() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = subscriptionEventBody("subscription.canceled", subscriptionId, "canceled");

        postWebhook(body, "ts=" + TIMESTAMP)
                .andExpect(status().isForbidden());

        assertPersistedStatus(subscriptionId, "ACTIVE");
    }

    @Test
    @DisplayName("a request with a missing signature header is rejected")
    void webhook_shouldReject_whenSignatureHeaderMissing() throws Exception {
        String body = subscriptionEventBody("subscription.canceled", "sub_x", "canceled");

        mockMvc.perform(post(ApiPaths.WEBHOOKS_PADDLE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("an event referencing an unknown customer id is accepted but does not error")
    void webhook_shouldAcceptButNoOp_whenNoMatchingOrgForCustomerId() throws Exception {
        String body = "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"subscription.created\","
                + "\"data\":{\"id\":\"sub_orphan\",\"customer_id\":\"ctm_no_such_customer\",\"status\":\"active\"}}";

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        var record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchSingle();
        assertThat(record.getPaddleSubscriptionId()).isNull();
    }

    @Test
    @DisplayName("an unrecognized subscription status is accepted but does not mutate state")
    void webhook_shouldAcceptButIgnore_whenSubscriptionStatusUnrecognized() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String body = subscriptionEventBody("subscription.updated", subscriptionId, "some_future_status");

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
    }

    @Test
    @DisplayName("a signature header with a malformed extra segment is still accepted")
    void webhook_shouldAccept_whenSignatureHeaderHasMalformedSegment() throws Exception {
        String subscriptionId = "sub_" + UUID.randomUUID();
        String body = subscriptionEventBody("subscription.created", subscriptionId, "active");
        String header = "not-a-key-value-pair;" + signatureHeader(body, WEBHOOK_SECRET);

        postWebhook(body, header)
                .andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
    }

    @Test
    @DisplayName("a body that isn't valid JSON is rejected even with a validly-computed signature")
    void webhook_shouldReject_whenBodyIsNotValidJson() throws Exception {
        String body = "not-json";

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("subscription.updated with current_billing_period persists its starts_at")
    void webhook_shouldPersistCurrentPeriodStartsAt_whenPresent() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        Instant periodStart = Instant.parse("2026-08-01T00:00:00Z");
        String body = subscriptionEventBodyWithPeriod("subscription.updated", subscriptionId, "active", periodStart);

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        var record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchSingle();
        assertThat(record.getPaddleCurrentPeriodStartsAt().toInstant()).isEqualTo(periodStart);
    }

    @Test
    @DisplayName("JOB-198: a pending downgrade is applied once the webhook reports the period has rolled over")
    void webhook_shouldApplyPendingDowngrade_whenPeriodRollsOver() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        UUID pendingTierId = tierRepository.findAll().get(1).getId();
        Instant previousPeriodStart = Instant.parse("2026-07-01T00:00:00Z");
        Instant newPeriodStart = Instant.parse("2026-08-01T00:00:00Z");

        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PENDING_TIER_ID, pendingTierId)
                .set(ORG_SUBSCRIPTIONS.PADDLE_CURRENT_PERIOD_STARTS_AT, previousPeriodStart.atOffset(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();

        String body = subscriptionEventBodyWithPeriod("subscription.updated", subscriptionId, "active", newPeriodStart);
        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        var record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchSingle();
        assertThat(record.getTierId()).isEqualTo(pendingTierId);
        assertThat(record.getPendingTierId()).isNull();
        assertThat(record.getPaddleCurrentPeriodStartsAt().toInstant()).isEqualTo(newPeriodStart);
    }

    @Test
    @DisplayName("JOB-198: a pending downgrade is left untouched when the period has not rolled over yet")
    void webhook_shouldNotApplyPendingDowngrade_whenPeriodUnchanged() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        UUID originalTierId = tierId;
        UUID pendingTierId = tierRepository.findAll().get(1).getId();
        Instant periodStart = Instant.parse("2026-08-01T00:00:00Z");

        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PENDING_TIER_ID, pendingTierId)
                .set(ORG_SUBSCRIPTIONS.PADDLE_CURRENT_PERIOD_STARTS_AT, periodStart.atOffset(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();

        String body = subscriptionEventBodyWithPeriod("subscription.updated", subscriptionId, "active", periodStart);
        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        var record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchSingle();
        assertThat(record.getTierId()).isEqualTo(originalTierId);
        assertThat(record.getPendingTierId()).isEqualTo(pendingTierId);
    }

    @Test
    @DisplayName("redelivering the same event is idempotent — same end state, no error")
    void webhook_shouldBeIdempotent_onRedelivery() throws Exception {
        String subscriptionId = "sub_" + UUID.randomUUID();
        String body = subscriptionEventBody("subscription.created", subscriptionId, "active");
        String header = signatureHeader(body, WEBHOOK_SECRET);

        postWebhook(body, header).andExpect(status().isOk());
        postWebhook(body, header).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
    }

    @Test
    @DisplayName("transaction.completed with a discount detaches it from the subscription")
    void webhook_shouldDetachDiscount_whenTransactionCompletedUsedOne() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String discountId = "dsc_" + UUID.randomUUID();

        String body = transactionCompletedEventBody(subscriptionId, discountId);
        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        verify(paddleClient).removeDiscountFromSubscription(subscriptionId);
    }

    @Test
    @DisplayName("transaction.completed with no discount is a no-op")
    void webhook_shouldIgnore_transactionCompletedWithNoDiscount() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");

        String body = transactionCompletedEventBody(subscriptionId, null);
        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        verify(paddleClient, never()).removeDiscountFromSubscription(any());
    }

    @Test
    @DisplayName("transaction.completed for a consumed credit discount debits the org's displayed credit balance")
    void webhook_shouldDebitCreditBalance_whenTransactionCompletedConsumesItsDiscount() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        String discountId = "dsc_" + UUID.randomUUID();
        when(paddleClient.createOneTimeDiscount(any(), any(), any())).thenReturn(new PaddleDiscount(discountId));

        creditService.grant(ownerId, GrantCreditRequest.builder()
                .orgId(orgId).amount(9).reason("Test grant").build());
        assertThat(creditService.getBalance(orgId, ownerId)).isEqualTo(9);

        String body = transactionCompletedEventBody(subscriptionId, discountId);
        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertThat(creditService.getBalance(orgId, ownerId)).isEqualTo(0);
    }

    @Test
    @DisplayName("transaction.completed that only partially consumes a discount re-syncs the leftover instead of "
            + "losing it — Paddle's flat discount is all-or-nothing per transaction (confirmed via real sandbox "
            + "data), so the difference must be re-attached as a fresh discount rather than dropped")
    void webhook_shouldCarryForwardRemainder_whenTransactionCompletedOnlyPartiallyConsumesTheDiscount()
            throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        when(paddleClient.createOneTimeDiscount(any(), any(), any()))
                .thenAnswer(inv -> new PaddleDiscount("dsc_" + UUID.randomUUID()));

        creditService.grant(ownerId, GrantCreditRequest.builder()
                .orgId(orgId).amount(15).reason("Test grant").build());
        assertThat(creditService.getBalance(orgId, ownerId)).isEqualTo(15);

        ArgumentCaptor<String> discountIdCaptor = ArgumentCaptor.forClass(String.class);
        verify(paddleClient).attachDiscountToSubscription(eq(subscriptionId), discountIdCaptor.capture());
        String discountId = discountIdCaptor.getValue();

        // Only 8 EUR (800 minor units) of the 15 EUR discount was actually applied —
        // the transaction's own totals.discount, exactly like a real Paddle payload.
        String body = transactionCompletedEventBody(subscriptionId, discountId, "800");
        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertThat(creditService.getBalance(orgId, ownerId)).isEqualTo(7);
        verify(paddleClient, times(2)).createOneTimeDiscount(any(), any(), any());
        verify(paddleClient, times(2)).attachDiscountToSubscription(eq(subscriptionId), any());
    }

    @Test
    @DisplayName("transaction.completed still debits the full amount even when re-syncing the leftover to "
            + "Paddle fails — the debit reflects that the old discount really was consumed, independent of "
            + "whether the leftover could be re-attached")
    void webhook_shouldStillDebitFullAmount_whenCarryForwardPaddleCallFails() throws Exception {
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        when(paddleClient.createOneTimeDiscount(any(), any(), any()))
                .thenReturn(new PaddleDiscount("dsc_initial"))
                .thenThrow(new RestClientException("Paddle is unreachable"));

        creditService.grant(ownerId, GrantCreditRequest.builder()
                .orgId(orgId).amount(15).reason("Test grant").build());
        assertThat(creditService.getBalance(orgId, ownerId)).isEqualTo(15);

        String body = transactionCompletedEventBody(subscriptionId, "dsc_initial", "800");
        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET))
                .andExpect(status().isOk());

        assertThat(creditService.getBalance(orgId, ownerId)).isEqualTo(0);
    }

    // --- existing row: plan re-sync from Paddle's items (JOB-459) ---

    @Test
    @DisplayName("JOB-459: re-subscribing to a different plan with the webhook first gives the row the paid plan, "
            + "and the save after checkout gets 200")
    void webhook_shouldSyncPaidPlan_whenCanceledOrgResubscribesToADifferentPlan_andWebhookArrivesFirst()
            throws Exception {
        givenExistingPaddleSubscription("CANCELED");
        SubscriptionTierModel newTier = syncedTier(tierRepository.findAll().get(1));
        SubscriptionAddonModel addon = syncedAddon();
        String newSubscriptionId = "sub_" + UUID.randomUUID();
        String body = subscriptionEventBodyWithItems("subscription.created", newSubscriptionId, "active",
                List.of(newTier.getPaddlePriceIdAnnual(), addon.getPaddlePriceIdAnnual()), PERIOD_START);

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(newSubscriptionId, "ACTIVE");
        assertPersistedPlan(newTier.getId(), "ANNUAL", Set.of(addon.getId()));

        putSubscription(newTier.getId(), "ANNUAL", List.of(addon.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tier.id").value(newTier.getId().toString()))
                .andExpect(jsonPath("$.billingCycle").value("ANNUAL"))
                .andExpect(jsonPath("$.addons[0].id").value(addon.getId().toString()))
                .andExpect(jsonPath("$.subscriptionStatus").value("ACTIVE"));
        assertPersistedPlan(newTier.getId(), "ANNUAL", Set.of(addon.getId()));
    }

    @Test
    @DisplayName("JOB-459: paying for a cheaper plan than the saved one leaves the org on the cheaper plan, not the "
            + "saved one")
    void webhook_shouldSyncCheaperPaidPlan_whenOrgSavedAnExpensivePlanButPaidForACheaperOne() throws Exception {
        SubscriptionTierModel expensive = syncedTier(mostExpensiveTier());
        SubscriptionTierModel cheap = syncedTier(cheapestTier());
        SubscriptionAddonModel addon = syncedAddon();
        putSubscription(expensive.getId(), "MONTHLY", List.of(addon.getId())).andExpect(status().isOk());
        String subscriptionId = "sub_" + UUID.randomUUID();
        String body = subscriptionEventBodyWithItems("subscription.created", subscriptionId, "active",
                List.of(cheap.getPaddlePriceIdMonthly()), PERIOD_START);

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
        assertPersistedPlan(cheap.getId(), "MONTHLY", Set.of());

        putSubscription(cheap.getId(), "MONTHLY", List.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tier.id").value(cheap.getId().toString()));
        putSubscription(expensive.getId(), "MONTHLY", List.of(addon.getId()))
                .andExpect(status().isConflict());
        assertPersistedPlan(cheap.getId(), "MONTHLY", Set.of());
    }

    @Test
    @DisplayName("JOB-459: a scheduled downgrade keeps the higher plan while Paddle already lists the lower items, "
            + "and drops it when the period rolls over")
    void webhook_shouldKeepHigherPlanUntilRollover_whenDowngradeScheduled() throws Exception {
        SubscriptionTierModel expensive = syncedTier(mostExpensiveTier());
        SubscriptionTierModel cheap = syncedTier(cheapestTier());
        SubscriptionAddonModel addon = syncedAddon();
        String subscriptionId = givenPaidPlan(expensive.getId(), Set.of(addon.getId()), PERIOD_START);
        UUID rowId = subscriptionRepository.findByOrgId(orgId).orElseThrow().getId();
        subscriptionRepository.schedulePendingDowngrade(
                rowId, orgId, cheap.getId(), Set.of(), Instant.parse("2026-09-01T00:00:00Z"));
        List<String> lowerItems = List.of(cheap.getPaddlePriceIdMonthly());

        String samePeriod = subscriptionEventBodyWithItems(
                "subscription.updated", subscriptionId, "active", lowerItems, PERIOD_START);
        postWebhook(samePeriod, signatureHeader(samePeriod, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedPlan(expensive.getId(), "MONTHLY", Set.of(addon.getId()));
        assertThat(subscriptionRepository.findByOrgId(orgId).orElseThrow().getPendingTierId())
                .isEqualTo(cheap.getId());

        String rolledOver = subscriptionEventBodyWithItems(
                "subscription.updated", subscriptionId, "active", lowerItems, NEXT_PERIOD_START);
        postWebhook(rolledOver, signatureHeader(rolledOver, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedPlan(cheap.getId(), "MONTHLY", Set.of());
        var subscription = subscriptionRepository.findByOrgId(orgId).orElseThrow();
        assertThat(subscription.getPendingTierId()).isNull();
        assertThat(subscription.getPendingAddonIds()).isEmpty();
        assertThat(subscription.getPaddleCurrentPeriodStartsAt()).isEqualTo(NEXT_PERIOD_START);
    }

    @Test
    @DisplayName("JOB-459: a price id outside the catalog never changes or clears the plan, but status still syncs")
    void webhook_shouldKeepPlan_whenItemsContainAnUnknownPrice() throws Exception {
        SubscriptionTierModel tier = syncedTier(tierRepository.findById(tierId).orElseThrow());
        SubscriptionTierModel otherTier = syncedTier(tierRepository.findAll().get(1));
        SubscriptionAddonModel addon = syncedAddon();
        String subscriptionId = givenPaidPlan(tier.getId(), Set.of(addon.getId()), PERIOD_START);

        String unknownOnly = subscriptionEventBodyWithItems(
                "subscription.updated", subscriptionId, "past_due", List.of("pri_not_in_our_catalog"), PERIOD_START);
        postWebhook(unknownOnly, signatureHeader(unknownOnly, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "PAST_DUE");
        assertPersistedPlan(tier.getId(), "MONTHLY", Set.of(addon.getId()));

        String tierPlusUnknown = subscriptionEventBodyWithItems("subscription.updated", subscriptionId, "active",
                List.of(otherTier.getPaddlePriceIdAnnual(), "pri_not_in_our_catalog"), PERIOD_START);
        postWebhook(tierPlusUnknown, signatureHeader(tierPlusUnknown, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
        assertPersistedPlan(tier.getId(), "MONTHLY", Set.of(addon.getId()));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("JOB-459: an empty items list keeps the plan quietly (no unknown-price warning), and status still "
            + "syncs")
    void webhook_shouldKeepPlanWithoutWarning_whenItemsListIsEmpty(CapturedOutput output) throws Exception {
        SubscriptionAddonModel addon = syncedAddon();
        String subscriptionId = givenPaidPlan(tierId, Set.of(addon.getId()), PERIOD_START);
        String body = subscriptionEventBodyWithItems(
                "subscription.updated", subscriptionId, "past_due", List.of(), PERIOD_START);

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "PAST_DUE");
        assertPersistedPlan(tierId, "MONTHLY", Set.of(addon.getId()));
        // The empty list is "no items", not "unknown price": it must not reach the price lookup's warning.
        assertThat(output.getAll()).doesNotContain("didn't all resolve to a known tier/add-on for org " + orgId);
    }

    @Test
    @DisplayName("JOB-459: redelivering an event that changes the plan gives the same state")
    void webhook_shouldBeIdempotent_whenPlanChangingEventIsRedelivered() throws Exception {
        String subscriptionId = givenPaidPlan(tierId, Set.of(), PERIOD_START);
        SubscriptionTierModel otherTier = syncedTier(tierRepository.findAll().get(1));
        SubscriptionAddonModel addon = syncedAddon();
        String body = subscriptionEventBodyWithItems("subscription.updated", subscriptionId, "active",
                List.of(otherTier.getPaddlePriceIdMonthly(), addon.getPaddlePriceIdMonthly()), PERIOD_START);
        String header = signatureHeader(body, WEBHOOK_SECRET);

        postWebhook(body, header).andExpect(status().isOk());
        postWebhook(body, header).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
        assertPersistedPlan(otherTier.getId(), "MONTHLY", Set.of(addon.getId()));
    }

    @Test
    @DisplayName("JOB-462: the downgrade's own subscription.updated arriving after the downgrade was cancelled (and "
            + "after Paddle's revert event) is ignored, so the org keeps the plan Paddle bills")
    void webhook_shouldIgnoreStaleDowngradeEvent_whenItArrivesAfterTheDowngradeWasCancelled() throws Exception {
        SubscriptionTierModel expensive = syncedTier(mostExpensiveTier());
        SubscriptionTierModel cheap = syncedTier(cheapestTier());
        SubscriptionAddonModel addon = syncedAddon();
        String subscriptionId = givenPaidPlan(expensive.getId(), Set.of(addon.getId()), PERIOD_START);
        UUID rowId = subscriptionRepository.findByOrgId(orgId).orElseThrow().getId();
        subscriptionRepository.schedulePendingDowngrade(
                rowId, orgId, cheap.getId(), Set.of(), Instant.parse("2026-09-01T00:00:00Z"));
        String downgradeEvent = subscriptionEventBodyWithItems("subscription.updated", subscriptionId, "active",
                List.of(cheap.getPaddlePriceIdMonthly()), PERIOD_START, EVENT_TIME);

        mockMvc.perform(post(ApiPaths.paddleSubscriptionCancelPendingDowngrade(orgId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", ownerEmail))))
                .andExpect(status().isOk());
        String revertEvent = subscriptionEventBodyWithItems("subscription.updated", subscriptionId, "active",
                List.of(expensive.getPaddlePriceIdMonthly(), addon.getPaddlePriceIdMonthly()), PERIOD_START,
                LATER_EVENT_TIME);
        postWebhook(revertEvent, signatureHeader(revertEvent, WEBHOOK_SECRET)).andExpect(status().isOk());

        postWebhook(downgradeEvent, signatureHeader(downgradeEvent, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedPlan(expensive.getId(), "MONTHLY", Set.of(addon.getId()));
        assertPersistedLastEventTime(LATER_EVENT_TIME);
    }

    @Test
    @DisplayName("JOB-462: an event older than the last one applied is skipped entirely: status, period, plan and the "
            + "pending-downgrade rollover all stay")
    void webhook_shouldSkipWholeEvent_whenOlderThanLastAppliedEvent() throws Exception {
        SubscriptionTierModel tier = syncedTier(tierRepository.findById(tierId).orElseThrow());
        SubscriptionTierModel otherTier = syncedTier(tierRepository.findAll().get(1));
        String subscriptionId = givenPaidPlan(tier.getId(), Set.of(), PERIOD_START);
        UUID pendingTierId = otherTier.getId();
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PENDING_TIER_ID, pendingTierId)
                .set(ORG_SUBSCRIPTIONS.PADDLE_LAST_EVENT_OCCURRED_AT, LATER_EVENT_TIME.atOffset(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();
        String stale = subscriptionEventBodyWithItems("subscription.updated", "sub_" + UUID.randomUUID(),
                "past_due", List.of(otherTier.getPaddlePriceIdAnnual()), NEXT_PERIOD_START, EVENT_TIME);

        postWebhook(stale, signatureHeader(stale, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
        assertPersistedPlan(tier.getId(), "MONTHLY", Set.of());
        var subscription = subscriptionRepository.findByOrgId(orgId).orElseThrow();
        assertThat(subscription.getPaddleCurrentPeriodStartsAt()).isEqualTo(PERIOD_START);
        assertThat(subscription.getPendingTierId()).isEqualTo(pendingTierId);
        assertPersistedLastEventTime(LATER_EVENT_TIME);
    }

    @Test
    @DisplayName("JOB-462: an event newer than the last one applied syncs status and plan and stores its occurred_at")
    void webhook_shouldApplyAndStoreOccurredAt_whenNewerThanLastAppliedEvent() throws Exception {
        String subscriptionId = givenPaidPlan(tierId, Set.of(), PERIOD_START);
        SubscriptionTierModel otherTier = syncedTier(tierRepository.findAll().get(1));
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PADDLE_LAST_EVENT_OCCURRED_AT, EVENT_TIME.atOffset(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();
        String newer = subscriptionEventBodyWithItems("subscription.updated", subscriptionId, "past_due",
                List.of(otherTier.getPaddlePriceIdMonthly()), PERIOD_START, LATER_EVENT_TIME);

        postWebhook(newer, signatureHeader(newer, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "PAST_DUE");
        assertPersistedPlan(otherTier.getId(), "MONTHLY", Set.of());
        assertPersistedLastEventTime(LATER_EVENT_TIME);
    }

    @Test
    @DisplayName("JOB-462: a redelivery of the last applied event (same occurred_at) applies again and gives the same "
            + "state")
    void webhook_shouldApplyAgain_whenSameEventIsRedelivered() throws Exception {
        String subscriptionId = givenPaidPlan(tierId, Set.of(), PERIOD_START);
        SubscriptionTierModel otherTier = syncedTier(tierRepository.findAll().get(1));
        String body = subscriptionEventBodyWithItems("subscription.updated", subscriptionId, "active",
                List.of(otherTier.getPaddlePriceIdMonthly()), PERIOD_START, EVENT_TIME);
        String header = signatureHeader(body, WEBHOOK_SECRET);
        postWebhook(body, header).andExpect(status().isOk());
        // Something outside the webhook changed the plan since; the redelivery puts Paddle's plan back.
        UUID rowId = subscriptionRepository.findByOrgId(orgId).orElseThrow().getId();
        subscriptionRepository.update(rowId, orgId, tierId, "ANNUAL", Set.of());

        postWebhook(body, header).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
        assertPersistedPlan(otherTier.getId(), "MONTHLY", Set.of());
        assertPersistedLastEventTime(EVENT_TIME);
    }

    @Test
    @DisplayName("JOB-462: the first-ever event that creates the row stores its occurred_at, so an older event "
            + "after it is skipped")
    void webhook_shouldStoreOccurredAt_whenFirstEverEventCreatesTheRow() throws Exception {
        dsl.deleteFrom(ORG_SUBSCRIPTIONS).where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).execute();
        SubscriptionTierModel tier = syncedTier(tierRepository.findById(tierId).orElseThrow());
        SubscriptionTierModel otherTier = syncedTier(tierRepository.findAll().get(1));
        String subscriptionId = "sub_" + UUID.randomUUID();
        String created = subscriptionEventBodyWithItems("subscription.created", subscriptionId, "active",
                List.of(tier.getPaddlePriceIdMonthly()), PERIOD_START, LATER_EVENT_TIME);

        postWebhook(created, signatureHeader(created, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedLastEventTime(LATER_EVENT_TIME);

        String older = subscriptionEventBodyWithItems("subscription.updated", subscriptionId, "canceled",
                List.of(otherTier.getPaddlePriceIdMonthly()), PERIOD_START, EVENT_TIME);
        postWebhook(older, signatureHeader(older, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "ACTIVE");
        assertPersistedPlan(tier.getId(), "MONTHLY", Set.of());
    }

    @Test
    @DisplayName("JOB-462: an event without occurred_at still applies and keeps the stored event time")
    void webhook_shouldApplyAndKeepStoredTime_whenEventHasNoOccurredAt() throws Exception {
        String subscriptionId = givenPaidPlan(tierId, Set.of(), PERIOD_START);
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PADDLE_LAST_EVENT_OCCURRED_AT, EVENT_TIME.atOffset(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();
        String body = subscriptionEventBody("subscription.updated", subscriptionId, "past_due");

        postWebhook(body, signatureHeader(body, WEBHOOK_SECRET)).andExpect(status().isOk());

        assertPersistedStatus(subscriptionId, "PAST_DUE");
        assertPersistedLastEventTime(EVENT_TIME);
    }

    // --- helpers ---

    private static final Instant EVENT_TIME = Instant.parse("2026-08-10T09:00:00.123456Z");
    private static final Instant LATER_EVENT_TIME = Instant.parse("2026-08-10T09:05:00.654321Z");

    private void assertPersistedLastEventTime(Instant expected) {
        var record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchSingle();
        assertThat(record.getPaddleLastEventOccurredAt().toInstant()).isEqualTo(expected);
    }

    private String subscriptionEventBodyWithItems(String eventType, String subscriptionId, String status,
            List<String> priceIds, Instant periodStartsAt, Instant occurredAt) {
        String body = subscriptionEventBodyWithItems(eventType, subscriptionId, status, priceIds, periodStartsAt);
        return body.replaceFirst("\"data\":", "\"occurred_at\":\"" + occurredAt + "\",\"data\":");
    }

    private static final Instant PERIOD_START = Instant.parse("2026-08-01T00:00:00Z");
    private static final Instant NEXT_PERIOD_START = Instant.parse("2026-09-01T00:00:00Z");

    private SubscriptionTierModel syncedTier(SubscriptionTierModel tier) {
        return paddleSubscriptionService.syncTierPriceToPaddle(tier);
    }

    private SubscriptionAddonModel syncedAddon() {
        return paddleSubscriptionService.syncAddonPriceToPaddle(addonRepository.findAll().stream()
                .filter(SubscriptionAddonModel::isAvailable).findFirst().orElseThrow());
    }

    private SubscriptionTierModel mostExpensiveTier() {
        return tierRepository.findAll().stream()
                .max(Comparator.comparingInt(SubscriptionTierModel::getPriceMonthly)).orElseThrow();
    }

    private SubscriptionTierModel cheapestTier() {
        return tierRepository.findAll().stream()
                .min(Comparator.comparingInt(SubscriptionTierModel::getPriceMonthly)).orElseThrow();
    }

    // An org already on real billing: plan written directly, then the Paddle id, status and period.
    private String givenPaidPlan(UUID planTierId, Set<UUID> addonIds, Instant periodStart) {
        UUID rowId = subscriptionRepository.findByOrgId(orgId).orElseThrow().getId();
        subscriptionRepository.update(rowId, orgId, planTierId, "MONTHLY", addonIds);
        String subscriptionId = givenExistingPaddleSubscription("ACTIVE");
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PADDLE_CURRENT_PERIOD_STARTS_AT, periodStart.atOffset(ZoneOffset.UTC))
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();
        return subscriptionId;
    }

    private org.springframework.test.web.servlet.ResultActions putSubscription(
            UUID planTierId, String billingCycle, List<UUID> addonIds) throws Exception {
        return mockMvc.perform(put(ApiPaths.orgSubscription(orgId))
                .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", ownerEmail)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(
                        Map.of("tierId", planTierId, "billingCycle", billingCycle, "addonIds", addonIds))));
    }

    private void assertPersistedPlan(UUID expectedTierId, String expectedCycle, Set<UUID> expectedAddonIds) {
        var subscription = subscriptionRepository.findByOrgId(orgId).orElseThrow();
        assertThat(subscription.getTierId()).isEqualTo(expectedTierId);
        assertThat(subscription.getBillingCycle()).isEqualTo(expectedCycle);
        assertThat(subscription.getAddonIds()).containsExactlyInAnyOrderElementsOf(expectedAddonIds);
    }

    private String subscriptionEventBodyWithItems(
            String eventType, String subscriptionId, String status, List<String> priceIds, Instant periodStartsAt) {
        String items = priceIds.stream()
                .map(priceId -> "{\"price\":{\"id\":\"" + priceId + "\"}}")
                .collect(Collectors.joining(","));
        return "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"" + subscriptionId + "\",\"customer_id\":\"" + customerId + "\","
                + "\"status\":\"" + status + "\",\"items\":[" + items + "],"
                + "\"current_billing_period\":{\"starts_at\":\"" + periodStartsAt + "\"}}}";
    }

    private String givenExistingPaddleSubscription(String status) {
        String subscriptionId = "sub_" + UUID.randomUUID();
        dsl.update(ORG_SUBSCRIPTIONS)
                .set(ORG_SUBSCRIPTIONS.PADDLE_SUBSCRIPTION_ID, subscriptionId)
                .set(ORG_SUBSCRIPTIONS.SUBSCRIPTION_STATUS, status)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .execute();
        return subscriptionId;
    }

    private void assertPersistedStatus(String expectedSubscriptionId, String expectedStatus) {
        var record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchSingle();
        assertThat(record.getPaddleSubscriptionId()).isEqualTo(expectedSubscriptionId);
        assertThat(record.getSubscriptionStatus()).isEqualTo(expectedStatus);
    }

    private void assertPersistedScheduledCancellation(String expectedSubscriptionId, Instant expectedEffectiveAt) {
        var record = dsl.selectFrom(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId))
                .fetchSingle();
        assertThat(record.getPaddleSubscriptionId()).isEqualTo(expectedSubscriptionId);
        if (expectedEffectiveAt == null) {
            assertThat(record.getPaddleScheduledCancellationAt()).isNull();
        } else {
            assertThat(record.getPaddleScheduledCancellationAt().toInstant()).isEqualTo(expectedEffectiveAt);
        }
    }

    private org.springframework.test.web.servlet.ResultActions postWebhook(String body, String signatureHeader)
            throws Exception {
        return mockMvc.perform(post(ApiPaths.WEBHOOKS_PADDLE)
                .header("Paddle-Signature", signatureHeader)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String subscriptionEventBody(String eventType, String subscriptionId, String status) {
        return "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"" + subscriptionId + "\",\"customer_id\":\"" + customerId + "\","
                + "\"status\":\"" + status + "\"}}";
    }

    private String subscriptionEventBodyWithPeriod(
            String eventType, String subscriptionId, String status, Instant periodStartsAt) {
        return "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"" + subscriptionId + "\",\"customer_id\":\"" + customerId + "\","
                + "\"status\":\"" + status + "\",\"current_billing_period\":{\"starts_at\":\""
                + periodStartsAt + "\"}}}";
    }

    private String subscriptionEventBodyWithScheduledChange(
            String eventType, String subscriptionId, String status, String scheduledAction, String effectiveAt) {
        return "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"" + eventType + "\","
                + "\"data\":{\"id\":\"" + subscriptionId + "\",\"customer_id\":\"" + customerId + "\","
                + "\"status\":\"" + status + "\",\"scheduled_change\":{\"action\":\"" + scheduledAction
                + "\",\"effective_at\":\"" + effectiveAt + "\",\"resume_at\":null}}}";
    }

    private String transactionCompletedEventBody(String subscriptionId, String discountId) {
        return transactionCompletedEventBody(subscriptionId, discountId, null);
    }

    private String transactionCompletedEventBody(
            String subscriptionId, String discountId, String appliedDiscountMinorUnits) {
        String discountField = discountId == null ? "null" : "\"" + discountId + "\"";
        String detailsField = appliedDiscountMinorUnits == null ? "" : ",\"details\":{\"totals\":{\"total\":\"0\","
                + "\"discount\":\"" + appliedDiscountMinorUnits + "\",\"currency_code\":\"EUR\"}}";
        return "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"transaction.completed\","
                + "\"data\":{\"id\":\"txn_" + UUID.randomUUID() + "\",\"subscription_id\":\"" + subscriptionId
                + "\",\"discount_id\":" + discountField + detailsField + "}}";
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
