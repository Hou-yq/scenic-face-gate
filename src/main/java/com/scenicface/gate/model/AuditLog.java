package com.scenicface.gate.model;

import java.time.Instant;

/** One configuration-change audit entry. */
public record AuditLog(String id, Instant at, AuditAction action, String message) {
}
