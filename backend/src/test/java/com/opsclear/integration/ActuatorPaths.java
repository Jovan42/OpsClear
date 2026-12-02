package com.opsclear.integration;

/**
 * Actuator URLs that must stay unmapped (ADR-0065): only {@link ApiPaths#HEALTH} is exposed, with no components.
 * Kept apart from {@link ApiPaths}, which is at the file length limit.
 */
final class ActuatorPaths {

    static final String LINKS       = "/api";
    static final String INFO        = "/api/info";
    static final String ENV         = "/api/env";
    static final String HEALTH_DB   = "/api/health/db";
    static final String HEALTH_DISK = "/api/health/diskSpace";

    private ActuatorPaths() {
    }
}
