package com.scenicface.gate.model;

/** Response for DELETE /api/enrollments/{enrollmentId}. deleted is always true on 200. */
public record EnrollmentDeleteResponse(boolean deleted, String enrollmentId) {
}
