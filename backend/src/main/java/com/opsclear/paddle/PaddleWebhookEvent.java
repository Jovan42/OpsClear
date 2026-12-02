package com.opsclear.paddle;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * The envelope every Paddle webhook event shares, regardless of type: an id, a
 * type, and a {@code data} object whose shape depends on {@code eventType}. Only
 * {@code subscription.*} events are read as {@link PaddleWebhookSubscriptionData}
 * here — for any other event type, {@code data}'s fields are simply left unused.
 *
 * <p>{@code occurredAt} is when the event happened in Paddle (ISO-8601). Paddle doesn't guarantee delivery
 * order and redelivers on failure, so subscription events older than the last one applied are ignored
 * (JOB-462).
 */
public record PaddleWebhookEvent(
        @JsonProperty("event_id") String eventId,
        @JsonProperty("event_type") String eventType,
        @JsonProperty("occurred_at") Instant occurredAt,
        PaddleWebhookSubscriptionData data) {
}
