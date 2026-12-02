package com.opsclear.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.opsclear.model.OrgSubscriptionModel;
import com.opsclear.model.SubscriptionTierModel;
import com.opsclear.model.UserModel;
import com.opsclear.paddle.PaddleClient;
import com.opsclear.paddle.PaddlePrice;
import com.opsclear.paddle.PaddleProduct;
import com.opsclear.paddle.PaddleSubscription;
import com.opsclear.repository.OrgSubscriptionRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.SubscriptionTierRepository;
import com.opsclear.repository.UserRepository;
import com.opsclear.service.PaddleSubscriptionService;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static com.opsclear.generated.jooq.Tables.ORGANISATIONS;
import static com.opsclear.generated.jooq.Tables.ORG_SUBSCRIPTIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * JOB-459: Paddle changes a subscription's items as soon as a downgrade is requested (only billing waits), and
 * sends {@code subscription.updated} with the lower items. If that webhook ran between the Paddle call and the
 * commit of the local pending downgrade, it would find nothing pending and sync the lower plan as active right
 * away. The downgrade request holds the row lock across the Paddle call, so the webhook waits for the commit and
 * then keeps the higher plan until the period rolls over.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Paddle downgrade request racing its own subscription.updated webhook")
class PaddleDowngradeWebhookRaceIntegrationTest {

    private static final String WEBHOOK_SECRET = "test-webhook-secret-fixture";
    private static final String TIMESTAMP = "1700000000";
    private static final String PADDLE_SUBSCRIPTION_ID = "sub_downgrade_race_01";
    private static final Instant PERIOD_START = Instant.parse("2026-11-01T00:00:00Z");
    private static final long WEBHOOK_WAIT_MILLIS = 1500;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private DSLContext dsl;
    @Autowired private OrgSubscriptionRepository subscriptionRepository;
    @Autowired private OrganisationRepository organisationRepository;
    @Autowired private SubscriptionTierRepository tierRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PaddleSubscriptionService paddleSubscriptionService;
    @MockitoBean private PaddleClient paddleClient;

    private UUID ownerId;
    private UUID orgId;
    private String customerId;
    private SubscriptionTierModel expensiveTier;
    private SubscriptionTierModel cheapTier;

    @BeforeEach
    void setUp() throws Exception {
        subscriptionRepository.deleteAll();
        organisationRepository.deleteAll();
        userRepository.deleteAll();

        ownerId = UUID.randomUUID();
        userRepository.save(UserModel.builder().id(ownerId).email("owner@example.com").name("Owner").build());

        String response = mockMvc.perform(post(ApiPaths.ORGANISATIONS)
                        .with(jwt().jwt(j -> j.subject(ownerId.toString())
                                .claim("email", "owner@example.com").claim("name", "Owner")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Brightline", "slug", "BRL"))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        orgId = UUID.fromString(objectMapper.readTree(response).get("id").asText());

        customerId = "ctm_" + UUID.randomUUID();
        dsl.update(ORGANISATIONS)
                .set(ORGANISATIONS.PADDLE_CUSTOMER_ID, customerId)
                .where(ORGANISATIONS.ID.eq(orgId))
                .execute();

        when(paddleClient.createProduct(any()))
                .thenAnswer(inv -> new PaddleProduct("pro_" + UUID.randomUUID(), inv.getArgument(0)));
        when(paddleClient.createPrice(any(), any(), any(), any(), any()))
                .thenAnswer(inv -> new PaddlePrice("pri_" + UUID.randomUUID(), "active"));
        List<SubscriptionTierModel> tiers = tierRepository.findAll();
        expensiveTier = paddleSubscriptionService.syncTierPriceToPaddle(tiers.stream()
                .max(Comparator.comparingInt(SubscriptionTierModel::getPriceMonthly)).orElseThrow());
        cheapTier = paddleSubscriptionService.syncTierPriceToPaddle(tiers.stream()
                .min(Comparator.comparingInt(SubscriptionTierModel::getPriceMonthly)).orElseThrow());

        subscriptionRepository.createFromPaddleWebhook(orgId, expensiveTier.getId(), "MONTHLY", Set.of(),
                PADDLE_SUBSCRIPTION_ID, "ACTIVE", null, PERIOD_START, null);
    }

    @Test
    @DisplayName("updateSubscriptionItems_shouldKeepHigherPlan_whenDowngradeWebhookArrivesBeforeTheLocalCommit")
    void updateSubscriptionItems_shouldKeepHigherPlan_whenDowngradeWebhookArrivesBeforeTheLocalCommit()
            throws Exception {
        String webhookBody = subscriptionUpdatedBody(cheapTier.getPaddlePriceIdMonthly());
        AtomicBoolean webhookFinishedBeforeCommit = new AtomicBoolean(false);
        AtomicReference<CompletableFuture<Integer>> webhook = new AtomicReference<>();
        // Paddle has accepted the downgrade; its webhook arrives while our transaction is still open.
        when(paddleClient.updateSubscriptionItems(eq(PADDLE_SUBSCRIPTION_ID), any(), eq("full_next_billing_period")))
                .thenAnswer(invocation -> {
                    CompletableFuture<Integer> delivery = CompletableFuture.supplyAsync(() -> postWebhook(webhookBody));
                    webhook.set(delivery);
                    try {
                        delivery.get(WEBHOOK_WAIT_MILLIS, TimeUnit.MILLISECONDS);
                        webhookFinishedBeforeCommit.set(true);
                    } catch (TimeoutException expected) {
                        // Blocked on the row lock, as it should be.
                    }
                    return new PaddleSubscription(PADDLE_SUBSCRIPTION_ID, "active", customerId,
                            Instant.parse("2026-12-01T00:00:00Z"));
                });

        mockMvc.perform(put(ApiPaths.paddleSubscription(orgId))
                        .with(jwt().jwt(j -> j.subject(ownerId.toString()).claim("email", "owner@example.com")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("tierId", cheapTier.getId(), "addonIds", List.of()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paddleSubscriptionId").value(PADDLE_SUBSCRIPTION_ID));

        assertThat(webhook.get().get(10, TimeUnit.SECONDS)).isEqualTo(200);
        assertThat(webhookFinishedBeforeCommit).isFalse();
        OrgSubscriptionModel saved = subscriptionRepository.findByOrgId(orgId).orElseThrow();
        assertThat(saved.getTierId()).isEqualTo(expensiveTier.getId());
        assertThat(saved.getPendingTierId()).isEqualTo(cheapTier.getId());
        assertThat(saved.getSubscriptionStatus()).isEqualTo("ACTIVE");
        assertThat(dsl.select(ORG_SUBSCRIPTIONS.PADDLE_CURRENT_PERIOD_STARTS_AT).from(ORG_SUBSCRIPTIONS)
                .where(ORG_SUBSCRIPTIONS.ORG_ID.eq(orgId)).fetchSingle().value1())
                .isEqualTo(PERIOD_START.atOffset(ZoneOffset.UTC));
    }

    private int postWebhook(String body) {
        try {
            return mockMvc.perform(post(ApiPaths.WEBHOOKS_PADDLE)
                            .header("Paddle-Signature", signatureHeader(body))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andReturn().getResponse().getStatus();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String subscriptionUpdatedBody(String priceId) {
        return "{\"event_id\":\"evt_" + UUID.randomUUID() + "\",\"event_type\":\"subscription.updated\","
                + "\"data\":{\"id\":\"" + PADDLE_SUBSCRIPTION_ID + "\",\"customer_id\":\"" + customerId + "\","
                + "\"status\":\"active\",\"items\":[{\"price\":{\"id\":\"" + priceId + "\"}}],"
                + "\"current_billing_period\":{\"starts_at\":\"" + PERIOD_START + "\"}}}";
    }

    private static String signatureHeader(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] hash = mac.doFinal((TIMESTAMP + ":" + body).getBytes(StandardCharsets.UTF_8));
            return "ts=" + TIMESTAMP + ";h1=" + HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
