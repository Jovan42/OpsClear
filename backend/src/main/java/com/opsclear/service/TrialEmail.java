package com.opsclear.service;

import java.time.Instant;
import java.util.UUID;

/**
 * Everything a "trial ending" or "trial ended" email needs (ADR-0067). {@code orgId} is only there for logging,
 * because the address must never be logged.
 *
 * @param orgId          the organisation, for logs
 * @param to             the owner's email address
 * @param language       {@code en} or {@code sr}; anything else, or none, falls back to {@code en}
 * @param orgName        the organisation whose trial it is
 * @param trialEndsAt    when the trial ends or ended
 * @param lockoutEnabled the lock-out switch: {@code true} asks the owner to subscribe, {@code false} to contact
 *                       support, and the ended email doesn't say access stops
 */
public record TrialEmail(
        UUID orgId,
        String to,
        String language,
        String orgName,
        Instant trialEndsAt,
        boolean lockoutEnabled) {
}
