package com.scenicface.gate.model;

import java.time.Instant;

/**
 * Full public shape of one verification, returned by POST /api/verifications and
 * as an item of GET /api/verifications. Immutable once written.
 */
public record VerificationRecord(
        String recordId,
        Decision decision,
        ReasonCode reasonCode,
        String message,
        Mode configuredMode,
        Mode effectiveMode,
        String gateId,
        String ticketCode,
        String candidateEnrollmentId,
        Double score,
        Double secondScore,
        double acceptThreshold,
        double reviewThreshold,
        Double marginThreshold,
        QualityReport quality,
        boolean livenessChecked,
        int latencyMs,
        Instant createdAt
) {
}
