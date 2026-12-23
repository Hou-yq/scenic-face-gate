package com.scenicface.gate.model;

import java.time.Instant;

/** Response for GET /api/health. livenessChecked is always false in v0.1. */
public record HealthResponse(
        String status,
        String service,
        String version,
        String engine,
        String modelVersion,
        boolean livenessChecked,
        Instant time
) {
}
