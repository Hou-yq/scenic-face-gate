package com.scenicface.gate.model;

/** One quality-gate finding. code is an uppercase snake_case QualityIssueCode. */
public record QualityIssue(String code, String message) {
}
