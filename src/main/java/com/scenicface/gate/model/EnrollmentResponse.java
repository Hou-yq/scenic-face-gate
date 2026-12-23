package com.scenicface.gate.model;

import java.time.Instant;

/** Response for POST /api/enrollments; the same shape is used for accepted:true and accepted:false. */
public record EnrollmentResponse(
        boolean accepted,
        String enrollmentId,
        String ticketCode,
        String message,
        QualityReport quality,
        Instant validFrom,
        Instant validTo,
        int maxEntries,
        int entriesUsed,
        String modelVersion,
        Instant createdAt
) {
}
