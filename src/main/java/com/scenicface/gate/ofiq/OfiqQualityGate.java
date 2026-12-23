package com.scenicface.gate.ofiq;

import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.model.OfiqDetails;
import com.scenicface.gate.model.QualityIssue;
import com.scenicface.gate.model.QualityReport;
import com.scenicface.gate.model.QualityStage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Merges the existing heuristic hard gate with one OFIQ result into the public QualityReport.
 *
 * <p>Heuristic issues are preserved (the old pixel-size / face-count / brightness / sharpness
 * checks stay as a hard gate), and OFIQ adds at most these issue codes:</p>
 * <ul>
 *   <li>{@code OFIQ_NOT_ASSESSABLE}: the unified score or any scalar is -1 (FailureToAssess)</li>
 *   <li>{@code OFIQ_LOW_UNIFIED_QUALITY_SCORE}: UQS.scalar &lt; the stage threshold</li>
 *   <li>{@code OFIQ_LOW_INTER_EYE_DISTANCE}: InterEyeDistance.scalar &lt; the stage threshold</li>
 *   <li>{@code OFIQ_SINGLE_FACE_PRESENT_FAILED}: SingleFacePresent.scalar &lt; 100</li>
 * </ul>
 *
 * <p>When OFIQ produced a usable unified score, {@code score} becomes that UQS scalar (0..100),
 * otherwise it is null. {@code metrics} and the heuristic issue list are copied unchanged;
 * {@code policyVersion} becomes the configured OFIQ policy. passed == heuristic.passed AND no
 * new OFIQ issue. Boundary values equal to the threshold pass (strictly less is a failure).</p>
 */
public final class OfiqQualityGate {

    public static final String ISSUE_LOW_UNIFIED_QUALITY_SCORE = "OFIQ_LOW_UNIFIED_QUALITY_SCORE";
    public static final String ISSUE_LOW_INTER_EYE_DISTANCE = "OFIQ_LOW_INTER_EYE_DISTANCE";
    public static final String ISSUE_NOT_ASSESSABLE = "OFIQ_NOT_ASSESSABLE";
    public static final String ISSUE_SINGLE_FACE_PRESENT_FAILED = "OFIQ_SINGLE_FACE_PRESENT_FAILED";

    public static final String UNIFIED_QUALITY_SCORE = OfiqClient.UNIFIED_QUALITY_SCORE;
    public static final String SINGLE_FACE_PRESENT = OfiqClient.SINGLE_FACE_PRESENT;
    public static final String INTER_EYE_DISTANCE = OfiqClient.INTER_EYE_DISTANCE;

    /** SingleFacePresent.scalar must be exactly 100 (no second detected face). */
    public static final double SINGLE_FACE_PRESENT_REQUIRED_SCORE = 100.0;

    private final double enrollmentMinUnifiedScore;
    private final double captureMinUnifiedScore;
    private final double enrollmentMinInterEyeDistance;
    private final double captureMinInterEyeDistance;
    private final String policyVersion;

    public OfiqQualityGate(QualityProperties.Ofiq ofiq) {
        this.enrollmentMinUnifiedScore = ofiq.getEnrollmentMinUnifiedScore();
        this.captureMinUnifiedScore = ofiq.getCaptureMinUnifiedScore();
        this.enrollmentMinInterEyeDistance = ofiq.getEnrollmentMinInterEyeDistance();
        this.captureMinInterEyeDistance = ofiq.getCaptureMinInterEyeDistance();
        this.policyVersion = ofiq.getPolicyVersion();
    }

    public OfiqQualityGate(QualityProperties properties) {
        this(properties.getOfiq());
    }

    public String policyVersion() {
        return policyVersion;
    }

    public double minUnifiedScore(QualityStage stage) {
        return stage == QualityStage.ENROLLMENT ? enrollmentMinUnifiedScore : captureMinUnifiedScore;
    }

    public double minInterEyeDistance(QualityStage stage) {
        return stage == QualityStage.ENROLLMENT ? enrollmentMinInterEyeDistance : captureMinInterEyeDistance;
    }

    public QualityReport merge(QualityReport heuristic, FaceAnalysis analysis, OfiqResult ofiq, QualityStage stage) {
        if (heuristic == null) {
            throw new IllegalArgumentException("heuristic QualityReport must not be null");
        }
        if (ofiq == null) {
            throw new IllegalArgumentException("OfiqResult must not be null");
        }
        if (stage == null) {
            throw new IllegalArgumentException("QualityStage must not be null");
        }

        List<QualityIssue> ofiqIssues = new ArrayList<>();
        double unified = ofiq.unifiedQualityScore();
        Double singleFacePresent = ofiq.scalar(SINGLE_FACE_PRESENT);
        Double interEyeDistance = ofiq.scalar(INTER_EYE_DISTANCE);

        boolean notAssessable = !OfiqResult.isValidScalar(unified)
                || singleFacePresent == null || !OfiqResult.isValidScalar(singleFacePresent)
                || interEyeDistance == null || !OfiqResult.isValidScalar(interEyeDistance);
        for (Double value : ofiq.scalarScores().values()) {
            if (value == null || !OfiqResult.isValidScalar(value)) {
                notAssessable = true;
                break;
            }
        }

        boolean unifiedValid = OfiqResult.isValidScalar(unified);
        double minUnified = minUnifiedScore(stage);
        if (unifiedValid && unified < minUnified) {
            ofiqIssues.add(new QualityIssue(ISSUE_LOW_UNIFIED_QUALITY_SCORE,
                    "OFIQ 统一质量分偏低：实测 " + number(unified) + "，低于阈值 " + number(minUnified)
                            + "，请改善光线、清晰度和姿态后重拍"));
        }

        double minInterEye = minInterEyeDistance(stage);
        if (interEyeDistance != null && OfiqResult.isValidScalar(interEyeDistance)
                && interEyeDistance < minInterEye) {
            ofiqIssues.add(new QualityIssue(ISSUE_LOW_INTER_EYE_DISTANCE,
                    "OFIQ 两眼间距质量分偏低：实测 " + number(interEyeDistance) + "，低于阈值 " + number(minInterEye)
                            + "，请靠近镜头或提高分辨率后重拍"));
        }

        if (singleFacePresent != null && OfiqResult.isValidScalar(singleFacePresent)
                && singleFacePresent < SINGLE_FACE_PRESENT_REQUIRED_SCORE) {
            ofiqIssues.add(new QualityIssue(ISSUE_SINGLE_FACE_PRESENT_FAILED,
                    "OFIQ 单脸检查未通过（SingleFacePresent 实测 " + number(singleFacePresent)
                            + "，要求 100）：画面中检测到多张人脸，请确保画面中只有一人后重拍"));
        }

        if (notAssessable) {
            ofiqIssues.add(new QualityIssue(ISSUE_NOT_ASSESSABLE,
                    "OFIQ 质量评估未能完成（FailureToAssess），请重新拍摄清晰、正面的人脸照片"));
        }

        List<QualityIssue> issues = new ArrayList<>(heuristic.issues());
        issues.addAll(ofiqIssues);
        boolean passed = heuristic.passed() && ofiqIssues.isEmpty();
        Double score = OfiqResult.isValidScalar(unified) ? unified : null;
        QualityReport merged = new QualityReport(
                passed,
                score,
                stage,
                policyVersion,
                List.copyOf(issues),
                heuristic.metrics(),
                buildDetails(ofiq)
        );
        return merged;
    }

    private static OfiqDetails buildDetails(OfiqResult ofiq) {
        Map<String, Double> componentScores = new LinkedHashMap<>(ofiq.scalarScores());
        List<String> failed = new ArrayList<>();
        for (Map.Entry<String, Double> entry : componentScores.entrySet()) {
            if (entry.getValue() == null || !OfiqResult.isValidScalar(entry.getValue())) {
                failed.add(entry.getKey());
            }
        }
        Double unified = OfiqResult.isValidScalar(ofiq.unifiedQualityScore()) ? ofiq.unifiedQualityScore() : null;
        return new OfiqDetails(ofiq.libraryVersion(), unified, componentScores, ofiq.assessmentTimeMs(), failed);
    }

    /** Render a score without a trailing .0 ("50" not "50.0") for readable Chinese messages. */
    private static String number(double value) {
        if (value == Math.rint(value)) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }
}
