package com.scenicface.gate.service;

import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.model.QualityStage;

/** Immutable thresholds for one quality stage (ENROLLMENT or CAPTURE). */
public record QualityPolicy(
        QualityStage stage,
        String policyVersion,
        int minImageWidth,
        int minImageHeight,
        int maxFaceCount,
        double minFaceWidthPx,
        double minFaceWidthRatio,
        double maxFaceWidthPx,
        double maxFaceWidthRatio,
        double minFaceConfidence,
        double brightnessMin,
        double brightnessMax,
        double minContrastStd,
        double minSharpnessLaplacianVar
) {

    public static QualityPolicy from(QualityStage stage, String policyVersion, QualityProperties.Policy p) {
        return new QualityPolicy(
                stage,
                policyVersion,
                p.getMinImageWidth(),
                p.getMinImageHeight(),
                p.getMaxFaceCount(),
                p.getMinFaceWidthPx(),
                p.getMinFaceWidthRatio(),
                p.getMaxFaceWidthPx(),
                p.getMaxFaceWidthRatio(),
                p.getMinFaceConfidence(),
                p.getBrightnessMin(),
                p.getBrightnessMax(),
                p.getMinContrastStd(),
                p.getMinSharpnessLaplacianVar()
        );
    }
}
