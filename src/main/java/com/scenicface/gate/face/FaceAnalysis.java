package com.scenicface.gate.face;

/**
 * 引擎分析结果。字段命名与 HTTP quality.metrics 对应。
 * 无脸时：faceCount=0，faceConfidence/faceWidthPx/faceWidthRatio/embedding 为 null，
 * 但 brightnessMean/contrastStd/sharpnessLaplacianVar 仍应有值（整图统计）。
 */
public record FaceAnalysis(
        int imageWidth,
        int imageHeight,
        int faceCount,
        Double faceConfidence,
        Double faceWidthPx,
        Double faceWidthRatio,
        Double brightnessMean,
        Double contrastStd,
        Double sharpnessLaplacianVar,
        float[] embedding
) {
}
