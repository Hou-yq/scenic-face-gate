package com.scenicface.gate.model;

/**
 * Snapshot of the raw quality metrics supplied by the face engine.
 * Fields may be null when no face was found or the image could not be decoded.
 */
public record QualityMetrics(
        Integer imageWidth,
        Integer imageHeight,
        Integer faceCount,
        Double faceConfidence,
        Double faceWidthPx,
        Double faceWidthRatio,
        Double brightnessMean,
        Double contrastStd,
        Double sharpnessLaplacianVar
) {
}
