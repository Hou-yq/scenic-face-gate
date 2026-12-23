package com.scenicface.gate.model;

/** The five global matching thresholds. */
public record Thresholds(
        double oneToOneAccept,
        double oneToOneReview,
        double oneToNAccept,
        double oneToNReview,
        double oneToNMargin
) {
    /** Contract initial values (uncalibrated placeholders). */
    public static Thresholds defaults() {
        return new Thresholds(0.40, 0.30, 0.50, 0.35, 0.08);
    }
}
