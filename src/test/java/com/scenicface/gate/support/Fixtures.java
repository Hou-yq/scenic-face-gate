package com.scenicface.gate.support;

import com.scenicface.gate.face.FaceAnalysis;

/** Test data builders that produce analyses passing both quality policies by default. */
public final class Fixtures {

    public static final String MODEL_VERSION = "yunet-2023mar+sface-2021dec";

    private Fixtures() {
    }

    public static AnalysisBuilder good() {
        return new AnalysisBuilder();
    }

    /**
     * Two-dimensional unit vector whose cosine similarity with the default [1, 0] query is c.
     * Used to hit PASS / REVIEW_BAND / NO_MATCH / margin branches deterministically.
     */
    public static float[] embeddingForCosine(double c) {
        if (c < -1.0 || c > 1.0) {
            throw new IllegalArgumentException("cosine must be in [-1, 1]");
        }
        return new float[]{(float) c, (float) Math.sqrt(Math.max(0.0, 1.0 - c * c))};
    }

    public static final class AnalysisBuilder {

        private int imageWidth = 1024;
        private int imageHeight = 768;
        private int faceCount = 1;
        private Double faceConfidence = 0.96;
        private Double faceWidthPx = 310.0;
        private Double faceWidthRatio = 0.303;
        private Double brightnessMean = 122.4;
        private Double contrastStd = 54.2;
        private Double sharpnessLaplacianVar = 238.9;
        private float[] embedding = embeddingForCosine(1.0);

        public AnalysisBuilder imageWidth(int value) {
            this.imageWidth = value;
            return this;
        }

        public AnalysisBuilder imageHeight(int value) {
            this.imageHeight = value;
            return this;
        }

        public AnalysisBuilder faceCount(int value) {
            this.faceCount = value;
            return this;
        }

        public AnalysisBuilder faceConfidence(Double value) {
            this.faceConfidence = value;
            return this;
        }

        public AnalysisBuilder faceWidthPx(Double value) {
            this.faceWidthPx = value;
            return this;
        }

        public AnalysisBuilder faceWidthRatio(Double value) {
            this.faceWidthRatio = value;
            return this;
        }

        public AnalysisBuilder brightnessMean(Double value) {
            this.brightnessMean = value;
            return this;
        }

        public AnalysisBuilder contrastStd(Double value) {
            this.contrastStd = value;
            return this;
        }

        public AnalysisBuilder sharpnessLaplacianVar(Double value) {
            this.sharpnessLaplacianVar = value;
            return this;
        }

        public AnalysisBuilder embedding(float[] value) {
            this.embedding = value;
            return this;
        }

        public FaceAnalysis build() {
            return new FaceAnalysis(imageWidth, imageHeight, faceCount, faceConfidence, faceWidthPx,
                    faceWidthRatio, brightnessMean, contrastStd, sharpnessLaplacianVar, embedding);
        }
    }
}
