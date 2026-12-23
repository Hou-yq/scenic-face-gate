package com.scenicface.gate.model;

/** Machine-readable reason for a verification decision. */
public enum ReasonCode {
    MATCH,
    REVIEW_BAND,
    MARGIN_TOO_SMALL,
    NO_MATCH,
    QUALITY_REJECTED,
    TICKET_REQUIRED,
    TICKET_NOT_ENROLLED,
    TICKET_NOT_YET_VALID,
    TICKET_EXPIRED,
    TICKET_EXHAUSTED
}
