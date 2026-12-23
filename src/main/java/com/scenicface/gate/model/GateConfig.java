package com.scenicface.gate.model;

import java.time.Instant;

/** Global configuration snapshot; version increments on every successful PUT. */
public record GateConfig(
        Mode mode,
        Thresholds thresholds,
        long version,
        Instant updatedAt,
        String updatedBy
) {
}
