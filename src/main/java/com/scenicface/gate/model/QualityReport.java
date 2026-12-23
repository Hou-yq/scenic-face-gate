package com.scenicface.gate.model;

import java.util.List;

/**
 * Heuristic quality-gate result. score is a 0..100 display heuristic (not an OFIQ score).
 * passed == false iff issues is non-empty. score is null only when the image cannot be evaluated.
 */
public record QualityReport(
        boolean passed,
        Double score,
        QualityStage stage,
        String policyVersion,
        List<QualityIssue> issues,
        QualityMetrics metrics
) {
}
