package com.scenicface.gate.service;

import com.scenicface.gate.model.Enrollment;
import com.scenicface.gate.model.EnrollmentStatus;

import java.time.Instant;
import java.util.List;

/** Lookup helpers for active enrollments; always applied to the in-memory state inside a lock. */
final class EnrollmentLookup {

    private EnrollmentLookup() {
    }

    /**
     * Find an ACTIVE enrollment by ticket code. The service enforces at most one ACTIVE
     * enrollment per ticket; if a hand-edited state file contains several, the newest wins.
     */
    static Enrollment findActiveByTicket(List<Enrollment> enrollments, String ticketCode) {
        if (ticketCode == null) {
            return null;
        }
        Enrollment found = null;
        for (Enrollment enrollment : enrollments) {
            if (enrollment.getStatus() != EnrollmentStatus.ACTIVE) {
                continue;
            }
            if (!ticketCode.equals(enrollment.getTicketCode())) {
                continue;
            }
            if (found == null || compareCreatedAt(enrollment, found) > 0) {
                found = enrollment;
            }
        }
        return found;
    }

    private static int compareCreatedAt(Enrollment a, Enrollment b) {
        Instant left = a.getCreatedAt();
        Instant right = b.getCreatedAt();
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return -1;
        }
        if (right == null) {
            return 1;
        }
        return left.compareTo(right);
    }
}
