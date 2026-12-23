package com.scenicface.gate.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Heuristic quality-gate thresholds, bound from app.quality.* in application.yml.
 * ENROLLMENT is stricter than CAPTURE. Every value can be overridden by the environment
 * (for example APP_QUALITY_ENROLLMENT_MIN_IMAGE_WIDTH=640).
 */
@ConfigurationProperties(prefix = "app.quality")
public class QualityProperties {

    private String policyVersion = "quality-v1";
    private Policy enrollment = Policy.enrollmentDefaults();
    private Policy capture = Policy.captureDefaults();

    public String getPolicyVersion() {
        return policyVersion;
    }

    public void setPolicyVersion(String policyVersion) {
        this.policyVersion = policyVersion;
    }

    public Policy getEnrollment() {
        return enrollment;
    }

    public void setEnrollment(Policy enrollment) {
        this.enrollment = enrollment;
    }

    public Policy getCapture() {
        return capture;
    }

    public void setCapture(Policy capture) {
        this.capture = capture;
    }

    /** One quality policy (a set of thresholds) for a single stage. */
    public static class Policy {

        private int minImageWidth;
        private int minImageHeight;
        private int maxFaceCount;
        private double minFaceWidthPx;
        private double minFaceWidthRatio;
        private double maxFaceWidthPx;
        private double maxFaceWidthRatio;
        private double minFaceConfidence;
        private double brightnessMin;
        private double brightnessMax;
        private double minContrastStd;
        private double minSharpnessLaplacianVar;

        static Policy enrollmentDefaults() {
            Policy p = new Policy();
            p.minImageWidth = 480;
            p.minImageHeight = 480;
            p.maxFaceCount = 1;
            p.minFaceWidthPx = 120;
            p.minFaceWidthRatio = 0.12;
            p.maxFaceWidthPx = 4096;
            p.maxFaceWidthRatio = 0.85;
            p.minFaceConfidence = 0.85;
            p.brightnessMin = 45;
            p.brightnessMax = 215;
            p.minContrastStd = 18;
            p.minSharpnessLaplacianVar = 20;
            return p;
        }

        static Policy captureDefaults() {
            Policy p = new Policy();
            p.minImageWidth = 320;
            p.minImageHeight = 320;
            p.maxFaceCount = 1;
            p.minFaceWidthPx = 60;
            p.minFaceWidthRatio = 0.08;
            p.maxFaceWidthPx = 4096;
            p.maxFaceWidthRatio = 0.90;
            p.minFaceConfidence = 0.75;
            p.brightnessMin = 35;
            p.brightnessMax = 225;
            p.minContrastStd = 12;
            p.minSharpnessLaplacianVar = 10;
            return p;
        }

        public int getMinImageWidth() {
            return minImageWidth;
        }

        public void setMinImageWidth(int minImageWidth) {
            this.minImageWidth = minImageWidth;
        }

        public int getMinImageHeight() {
            return minImageHeight;
        }

        public void setMinImageHeight(int minImageHeight) {
            this.minImageHeight = minImageHeight;
        }

        public int getMaxFaceCount() {
            return maxFaceCount;
        }

        public void setMaxFaceCount(int maxFaceCount) {
            this.maxFaceCount = maxFaceCount;
        }

        public double getMinFaceWidthPx() {
            return minFaceWidthPx;
        }

        public void setMinFaceWidthPx(double minFaceWidthPx) {
            this.minFaceWidthPx = minFaceWidthPx;
        }

        public double getMinFaceWidthRatio() {
            return minFaceWidthRatio;
        }

        public void setMinFaceWidthRatio(double minFaceWidthRatio) {
            this.minFaceWidthRatio = minFaceWidthRatio;
        }

        public double getMaxFaceWidthPx() {
            return maxFaceWidthPx;
        }

        public void setMaxFaceWidthPx(double maxFaceWidthPx) {
            this.maxFaceWidthPx = maxFaceWidthPx;
        }

        public double getMaxFaceWidthRatio() {
            return maxFaceWidthRatio;
        }

        public void setMaxFaceWidthRatio(double maxFaceWidthRatio) {
            this.maxFaceWidthRatio = maxFaceWidthRatio;
        }

        public double getMinFaceConfidence() {
            return minFaceConfidence;
        }

        public void setMinFaceConfidence(double minFaceConfidence) {
            this.minFaceConfidence = minFaceConfidence;
        }

        public double getBrightnessMin() {
            return brightnessMin;
        }

        public void setBrightnessMin(double brightnessMin) {
            this.brightnessMin = brightnessMin;
        }

        public double getBrightnessMax() {
            return brightnessMax;
        }

        public void setBrightnessMax(double brightnessMax) {
            this.brightnessMax = brightnessMax;
        }

        public double getMinContrastStd() {
            return minContrastStd;
        }

        public void setMinContrastStd(double minContrastStd) {
            this.minContrastStd = minContrastStd;
        }

        public double getMinSharpnessLaplacianVar() {
            return minSharpnessLaplacianVar;
        }

        public void setMinSharpnessLaplacianVar(double minSharpnessLaplacianVar) {
            this.minSharpnessLaplacianVar = minSharpnessLaplacianVar;
        }
    }
}
