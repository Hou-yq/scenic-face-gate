package com.scenicface.gate.model;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * Quality-gate result. With the heuristic provider (or the legacy entry point), score is the
 * 0..100 heuristic display score (not an OFIQ score) and ofiq is null. With the OFIQ provider,
 * score is UnifiedQualityScore.scalar (null when not assessable), the policyVersion is the OFIQ
 * policy, and ofiq carries the OFIQ details. passed == false iff issues is non-empty. score is
 * null when the image cannot be evaluated.
 */
public record QualityReport(
        boolean passed,
        Double score,
        QualityStage stage,
        String policyVersion,
        List<QualityIssue> issues,
        QualityMetrics metrics,
        @JsonInclude(JsonInclude.Include.NON_NULL) OfiqDetails ofiq
) {

    /** Backwards-compatible 6-field constructor (heuristic reports have no OFIQ details). */
    public QualityReport(boolean passed, Double score, QualityStage stage, String policyVersion,
                         List<QualityIssue> issues, QualityMetrics metrics) {
        this(passed, score, stage, policyVersion, issues, metrics, null);
    }
}
