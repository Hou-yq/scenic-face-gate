package com.scenicface.gate.model;

import java.time.Instant;

/** Public enrollment summary. Deliberately excludes embedding, consent and full quality detail. */
public record EnrollmentListItem(
        String enrollmentId,
        String ticketCode,
        EnrollmentStatus status,
        Instant createdAt,
        Instant validFrom,
        Instant validTo,
        int maxEntries,
        int entriesUsed,
        Double qualityScore,
        String modelVersion
) {
}
