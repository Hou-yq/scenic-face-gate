package com.scenicface.gate.ofiq;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One OFIQSampleApp result row. {@code scalarScores} keeps the CSV column order and contains
 * every {@code <measure>.scalar} value keyed without the suffix (UnifiedQualityScore plus the
 * 27 quality components). Values are 0..100 (higher is better); -1 means FailureToAssess and
 * must never be used as a valid score.
 */
public record OfiqResult(
        String libraryVersion,
        double unifiedQualityScore,
        Map<String, Double> scalarScores,
        long assessmentTimeMs
) {

    public static final double FAILURE_TO_ASSESS = -1.0;

    public OfiqResult {
        scalarScores = Collections.unmodifiableMap(new LinkedHashMap<>(
                scalarScores == null ? Map.of() : scalarScores));
    }

    public static boolean isFailureToAssess(double scalar) {
        return scalar == FAILURE_TO_ASSESS;
    }

    /** A usable OFIQ scalar is a finite number in [0, 100]; -1 (and anything else) is not. */
    public static boolean isValidScalar(double scalar) {
        return Double.isFinite(scalar) && scalar >= 0.0 && scalar <= 100.0;
    }

    /** Scalar for one measure name (without the .scalar suffix), or null when absent. */
    public Double scalar(String measure) {
        return scalarScores.get(measure);
    }

    /** True when the unified score or any component scalar is not a valid 0..100 score. */
    public boolean hasFailureToAssess() {
        if (!isValidScalar(unifiedQualityScore)) {
            return true;
        }
        for (Double value : scalarScores.values()) {
            if (value == null || !isValidScalar(value)) {
                return true;
            }
        }
        return false;
    }
}
