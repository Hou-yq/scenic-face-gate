package com.scenicface.gate.service;

import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.model.QualityIssue;
import com.scenicface.gate.model.QualityMetrics;
import com.scenicface.gate.model.QualityReport;
import com.scenicface.gate.model.QualityStage;
import com.scenicface.gate.ofiq.OfiqClient;
import com.scenicface.gate.ofiq.OfiqQualityGate;
import com.scenicface.gate.ofiq.OfiqResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Heuristic quality gate (quality-v1). It turns the raw FaceAnalysis metrics into a
 * QualityReport: a pass/fail verdict derived from the configured thresholds, a list of
 * QualityIssue findings, and a 0..100 display score.
 *
 * <p><b>Score formula (quality-v1):</b> start at 100 and subtract a fixed penalty for every
 * issue found, then clamp to [0, 100]. No issues {@code =>} 100.0. Penalties:
 * NO_FACE 60; MULTIPLE_FACES 25; IMAGE_TOO_SMALL 20; FACE_TOO_SMALL 20; FACE_TOO_LARGE 20;
 * LOW_FACE_CONFIDENCE 15; TOO_DARK 20; TOO_BRIGHT 20; LOW_CONTRAST 15; BLURRY 20.
 * IMAGE_UNREADABLE has no metrics, so its score is null. This is only a heuristic presentation
 * score (not an OFIQ score); pass/fail is decided by the issue list, never by the score.</p>
 *
 * <p>Inclusive boundaries: an issue is raised only when a metric is strictly worse than its
 * configured bound (metric &lt; min, or metric &gt; max). IMAGE_UNREADABLE is produced by
 * {@link #assessUnreadable(QualityStage)} when the engine cannot decode the bytes.</p>
 */
@Service
public class QualityService {

    public static final String ISSUE_IMAGE_UNREADABLE = "IMAGE_UNREADABLE";
    public static final String ISSUE_IMAGE_TOO_SMALL = "IMAGE_TOO_SMALL";
    public static final String ISSUE_NO_FACE = "NO_FACE";
    public static final String ISSUE_MULTIPLE_FACES = "MULTIPLE_FACES";
    public static final String ISSUE_FACE_TOO_SMALL = "FACE_TOO_SMALL";
    public static final String ISSUE_FACE_TOO_LARGE = "FACE_TOO_LARGE";
    public static final String ISSUE_LOW_FACE_CONFIDENCE = "LOW_FACE_CONFIDENCE";
    public static final String ISSUE_TOO_DARK = "TOO_DARK";
    public static final String ISSUE_TOO_BRIGHT = "TOO_BRIGHT";
    public static final String ISSUE_LOW_CONTRAST = "LOW_CONTRAST";
    public static final String ISSUE_BLURRY = "BLURRY";

    private static final Map<String, Integer> PENALTIES = Map.ofEntries(
            Map.entry(ISSUE_NO_FACE, 60),
            Map.entry(ISSUE_MULTIPLE_FACES, 25),
            Map.entry(ISSUE_IMAGE_TOO_SMALL, 20),
            Map.entry(ISSUE_FACE_TOO_SMALL, 20),
            Map.entry(ISSUE_FACE_TOO_LARGE, 20),
            Map.entry(ISSUE_LOW_FACE_CONFIDENCE, 15),
            Map.entry(ISSUE_TOO_DARK, 20),
            Map.entry(ISSUE_TOO_BRIGHT, 20),
            Map.entry(ISSUE_LOW_CONTRAST, 15),
            Map.entry(ISSUE_BLURRY, 20)
    );

    public static final String PROVIDER_HEURISTIC = "heuristic";
    public static final String PROVIDER_OFIQ = "ofiq";

    private final QualityPolicy enrollmentPolicy;
    private final QualityPolicy capturePolicy;
    private final String provider;
    private final OfiqClient ofiqClient;
    private final OfiqQualityGate ofiqGate;

    /** Unit-test friendly constructor: uses the legacy heuristic provider by default. */
    public QualityService(QualityProperties properties) {
        this(properties, new OfiqClient(properties));
    }

    @Autowired
    public QualityService(QualityProperties properties, OfiqClient ofiqClient) {
        String version = properties.getPolicyVersion();
        this.enrollmentPolicy = QualityPolicy.from(QualityStage.ENROLLMENT, version, properties.getEnrollment());
        this.capturePolicy = QualityPolicy.from(QualityStage.CAPTURE, version, properties.getCapture());
        this.provider = normalizeProvider(properties.getProvider());
        this.ofiqClient = ofiqClient;
        this.ofiqGate = new OfiqQualityGate(properties.getOfiq());
    }

    /** Normalized active quality provider: "heuristic" or "ofiq". */
    public String getProvider() {
        return provider;
    }

    public boolean isOfiqProvider() {
        return PROVIDER_OFIQ.equals(provider);
    }

    public QualityPolicy policyFor(QualityStage stage) {
        return stage == QualityStage.ENROLLMENT ? enrollmentPolicy : capturePolicy;
    }

    /**
     * Heuristic quality gate (quality-v1) for a successfully analyzed image. This legacy entry
     * point always runs the heuristic policy, even when OFIQ is the configured provider.
     */
    public QualityReport assess(FaceAnalysis analysis, QualityStage stage) {
        if (analysis == null) {
            throw new IllegalArgumentException("FaceAnalysis must not be null");
        }
        QualityPolicy p = policyFor(stage);
        List<QualityIssue> issues = new ArrayList<>();

        if (analysis.imageWidth() < p.minImageWidth() || analysis.imageHeight() < p.minImageHeight()) {
            issues.add(new QualityIssue(ISSUE_IMAGE_TOO_SMALL, "图片分辨率过低，请上传更清晰的照片"));
        }

        int faceCount = analysis.faceCount();
        if (faceCount <= 0) {
            issues.add(new QualityIssue(ISSUE_NO_FACE, "未检测到人脸，请正面面对镜头重拍"));
        } else {
            if (faceCount > p.maxFaceCount()) {
                issues.add(new QualityIssue(ISSUE_MULTIPLE_FACES, "检测到多张人脸，请确保画面中只有一人"));
            }
            Double faceWidthPx = analysis.faceWidthPx();
            Double faceWidthRatio = analysis.faceWidthRatio();
            boolean tooSmall = (faceWidthPx != null && faceWidthPx < p.minFaceWidthPx())
                    || (faceWidthRatio != null && faceWidthRatio < p.minFaceWidthRatio());
            if (tooSmall) {
                issues.add(new QualityIssue(ISSUE_FACE_TOO_SMALL, "人脸在画面中过小，请靠近镜头重拍"));
            }
            boolean tooLarge = (faceWidthPx != null && faceWidthPx > p.maxFaceWidthPx())
                    || (faceWidthRatio != null && faceWidthRatio > p.maxFaceWidthRatio());
            if (tooLarge) {
                issues.add(new QualityIssue(ISSUE_FACE_TOO_LARGE, "人脸在画面中过大，请离镜头稍远后重拍"));
            }
            Double confidence = analysis.faceConfidence();
            if (confidence != null && confidence < p.minFaceConfidence()) {
                issues.add(new QualityIssue(ISSUE_LOW_FACE_CONFIDENCE, "人脸不够清晰或角度不佳，请正对镜头重拍"));
            }
        }

        Double brightness = analysis.brightnessMean();
        if (brightness != null) {
            if (brightness < p.brightnessMin()) {
                issues.add(new QualityIssue(ISSUE_TOO_DARK, "画面过暗，请补光后重拍"));
            } else if (brightness > p.brightnessMax()) {
                issues.add(new QualityIssue(ISSUE_TOO_BRIGHT, "画面过亮，请避免逆光或强光后重拍"));
            }
        }
        Double contrast = analysis.contrastStd();
        if (contrast != null && contrast < p.minContrastStd()) {
            issues.add(new QualityIssue(ISSUE_LOW_CONTRAST, "画面对比度不足，请调整光线后重拍"));
        }
        Double sharpness = analysis.sharpnessLaplacianVar();
        if (sharpness != null && sharpness < p.minSharpnessLaplacianVar()) {
            issues.add(new QualityIssue(ISSUE_BLURRY, "画面模糊，请保持稳定并重新拍摄"));
        }

        boolean passed = issues.isEmpty();
        Double score = scoreOf(issues);
        QualityMetrics metrics = new QualityMetrics(
                analysis.imageWidth(),
                analysis.imageHeight(),
                analysis.faceCount(),
                analysis.faceConfidence(),
                analysis.faceWidthPx(),
                analysis.faceWidthRatio(),
                analysis.brightnessMean(),
                analysis.contrastStd(),
                analysis.sharpnessLaplacianVar()
        );
        return new QualityReport(passed, score, stage, p.policyVersion(), List.copyOf(issues), metrics);
    }

    /**
     * Quality gate for a successfully analyzed image, with the raw bytes available for OFIQ.
     *
     * <p>When the provider is {@code heuristic}, this is exactly the legacy heuristic report.
     * When it is {@code ofiq}, the heuristic report is computed first as a hard gate, then
     * OFIQSampleApp is run on the uploaded bytes and the two results are merged by
     * {@link OfiqQualityGate}. An OFIQ integration problem raises OfiqException (HTTP 500);
     * it never silently falls back to the heuristic report.</p>
     */
    public QualityReport assess(byte[] imageBytes, FaceAnalysis analysis, QualityStage stage) {
        QualityReport heuristic = assess(analysis, stage);
        if (!isOfiqProvider()) {
            return heuristic;
        }
        if (ofiqClient == null) {
            throw new IllegalStateException("OFIQ provider selected but no OfiqClient is configured");
        }
        OfiqResult ofiq = ofiqClient.analyze(imageBytes);
        return ofiqGate.merge(heuristic, analysis, ofiq, stage);
    }

    /**
     * Quality report for an image the engine could not decode (FaceEngineException
     * IMAGE_UNREADABLE). All metrics are null; the single issue is IMAGE_UNREADABLE.
     * OFIQ is never invoked for an unreadable image, but policyVersion follows the active
     * provider (ofiq-1.0.3-policy-v1 when OFIQ is selected, quality-v1 otherwise).
     */
    public QualityReport assessUnreadable(QualityStage stage) {
        QualityPolicy p = policyFor(stage);
        return new QualityReport(
                false,
                null,
                stage,
                reportPolicyVersion(p),
                List.of(new QualityIssue(ISSUE_IMAGE_UNREADABLE, "图片无法读取或已损坏，请重新上传 JPG/PNG 照片")),
                new QualityMetrics(null, null, null, null, null, null, null, null, null)
        );
    }

    private String reportPolicyVersion(QualityPolicy heuristicPolicy) {
        return isOfiqProvider() ? ofiqGate.policyVersion() : heuristicPolicy.policyVersion();
    }

    private static String normalizeProvider(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || PROVIDER_HEURISTIC.equals(value)) {
            return PROVIDER_HEURISTIC;
        }
        if (PROVIDER_OFIQ.equals(value)) {
            return PROVIDER_OFIQ;
        }
        throw new IllegalArgumentException("不支持的质量 provider: " + raw + "（应为 heuristic 或 ofiq）");
    }

    private static Double scoreOf(List<QualityIssue> issues) {
        if (issues.isEmpty()) {
            return 100.0;
        }
        double score = 100.0;
        for (QualityIssue issue : issues) {
            score -= PENALTIES.getOrDefault(issue.code(), 0);
        }
        return Math.max(0.0, Math.min(100.0, score));
    }
}
