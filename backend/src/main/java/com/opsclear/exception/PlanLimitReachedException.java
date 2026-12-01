package com.opsclear.exception;

// The organisation is at its member or active project cap, on a trial or a paid tier (ADR-0067).
// Mapped to 403 PlanLimitReached.
public class PlanLimitReachedException extends RuntimeException {

    public PlanLimitReachedException(String message) {
        super(message);
    }
}
