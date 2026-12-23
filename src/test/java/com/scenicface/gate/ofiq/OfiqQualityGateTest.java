package com.scenicface.gate.ofiq;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.model.OfiqDetails;
import com.scenicface.gate.model.QualityIssue;
import com.scenicface.gate.model.QualityReport;
import com.scenicface.gate.model.QualityStage;
import com.scenicface.gate.service.QualityService;
import com.scenicface.gate.support.Fixtures;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Pure merge tests for the OFIQ gate; no subprocess and no Spring context. */
class OfiqQualityGateTest {

    private final QualityService heuristic = new QualityService(new QualityProperties());
    private final OfiqQualityGate gate = new OfiqQualityGate(new QualityProperties());
    private final FaceAnalysis good = Fixtures.good().build();

    private static OfiqResult ofiq(double unified, double singleFace, double interEye) {
        LinkedHashMap<String, Double> scalars = new LinkedHashMap<>();
        scalars.put("UnifiedQualityScore", unified);
        scalars.put("SingleFacePresent", singleFace);
        scalars.put("InterEyeDistance", interEye);
        return new OfiqResult("1.0.3", unified, scalars, 412L);
    }

    private static List<String> codes(QualityReport report) {
        return report.issues().stream().map(QualityIssue::code).toList();
    }

    @Test
    void goodOfiqResultPassesKeepsMetricsAndUsesUnifiedScoreAsTheDisplayScore() {
        QualityReport base = heuristic.assess(good, QualityStage.ENROLLMENT);
        assertThat(base.passed()).isTrue();

        QualityReport merged = gate.merge(base, good, ofiq(87, 100, 83), QualityStage.ENROLLMENT);

        assertThat(merged.passed()).isTrue();
        assertThat(merged.score()).isEqualTo(87.0);
        assertThat(merged.stage()).isEqualTo(QualityStage.ENROLLMENT);
        assertThat(merged.policyVersion()).isEqualTo("ofiq-1.0.3-policy-v1");
        assertThat(merged.issues()).isEmpty();
        assertThat(merged.metrics()).isEqualTo(base.metrics());
        OfiqDetails details = merged.ofiq();
        assertThat(details).isNotNull();
        assertThat(details.libraryVersion()).isEqualTo("1.0.3");
        assertThat(details.version()).isEqualTo("1.0.3");
        assertThat(details.unifiedQualityScore()).isEqualTo(87.0);
        assertThat(details.componentScores())
                .containsEntry("UnifiedQualityScore", 87.0)
                .containsEntry("SingleFacePresent", 100.0)
                .containsEntry("InterEyeDistance", 83.0);
        assertThat(details.assessmentTimeMs()).isEqualTo(412L);
        assertThat(details.failed()).isEmpty();
    }

    @Test
    void lowUnifiedScoreAddsIssueWithMeasuredValueThresholdAndRetakeHint() {
        QualityReport base = heuristic.assess(good, QualityStage.ENROLLMENT);
        QualityReport merged = gate.merge(base, good, ofiq(49, 100, 83), QualityStage.ENROLLMENT);

        assertThat(merged.passed()).isFalse();
        assertThat(merged.score()).isEqualTo(49.0);
        assertThat(codes(merged)).containsExactly(OfiqQualityGate.ISSUE_LOW_UNIFIED_QUALITY_SCORE);
        assertThat(merged.issues().get(0).message())
                .contains("实测").contains("49").contains("阈值").contains("50").contains("重拍");
        assertThat(merged.ofiq().unifiedQualityScore()).isEqualTo(49.0);
    }

    @Test
    void thresholdsAreInclusiveAndDependOnTheStage() {
        // Exactly at both ENROLLMENT thresholds passes.
        QualityReport enrollmentBoundary = gate.merge(
                heuristic.assess(good, QualityStage.ENROLLMENT), good,
                ofiq(50, 100, 50), QualityStage.ENROLLMENT);
        assertThat(enrollmentBoundary.passed()).isTrue();

        QualityReport justBelowUnified = gate.merge(
                heuristic.assess(good, QualityStage.ENROLLMENT), good,
                ofiq(49.9, 100, 50), QualityStage.ENROLLMENT);
        assertThat(justBelowUnified.passed()).isFalse();
        assertThat(codes(justBelowUnified)).containsExactly(OfiqQualityGate.ISSUE_LOW_UNIFIED_QUALITY_SCORE);

        QualityReport justBelowInterEye = gate.merge(
                heuristic.assess(good, QualityStage.ENROLLMENT), good,
                ofiq(50, 100, 49.9), QualityStage.ENROLLMENT);
        assertThat(justBelowInterEye.passed()).isFalse();
        assertThat(codes(justBelowInterEye)).containsExactly(OfiqQualityGate.ISSUE_LOW_INTER_EYE_DISTANCE);

        // 45/45 passes CAPTURE (>=40 UQS, >=30 IED) but fails ENROLLMENT (>=50 both).
        QualityReport enrollMid = gate.merge(
                heuristic.assess(good, QualityStage.ENROLLMENT), good,
                ofiq(45, 100, 45), QualityStage.ENROLLMENT);
        assertThat(enrollMid.passed()).isFalse();
        assertThat(codes(enrollMid)).containsExactly(
                OfiqQualityGate.ISSUE_LOW_UNIFIED_QUALITY_SCORE,
                OfiqQualityGate.ISSUE_LOW_INTER_EYE_DISTANCE);

        QualityReport captureMid = gate.merge(
                heuristic.assess(good, QualityStage.CAPTURE), good,
                ofiq(45, 100, 45), QualityStage.CAPTURE);
        assertThat(captureMid.passed()).isTrue();
        assertThat(captureMid.score()).isEqualTo(45.0);
        assertThat(captureMid.issues()).isEmpty();
        assertThat(captureMid.policyVersion()).isEqualTo("ofiq-1.0.3-policy-v1");

        // InterEyeDistance: 35 fails ENROLLMENT (50) but passes CAPTURE (30).
        QualityReport enrollIed = gate.merge(
                heuristic.assess(good, QualityStage.ENROLLMENT), good,
                ofiq(60, 100, 35), QualityStage.ENROLLMENT);
        assertThat(codes(enrollIed)).containsExactly(OfiqQualityGate.ISSUE_LOW_INTER_EYE_DISTANCE);
        QualityReport captureIed = gate.merge(
                heuristic.assess(good, QualityStage.CAPTURE), good,
                ofiq(60, 100, 35), QualityStage.CAPTURE);
        assertThat(captureIed.passed()).isTrue();
    }

    @Test
    void singleFacePresentBelow100FailsAndTwoPeopleAlsoKeepsTheHeuristicMultipleFacesIssue() {
        QualityReport twoPeopleCapture = gate.merge(
                heuristic.assess(good, QualityStage.CAPTURE), good,
                ofiq(66, 2, 42), QualityStage.CAPTURE);

        assertThat(twoPeopleCapture.passed()).isFalse();
        assertThat(twoPeopleCapture.score()).isEqualTo(66.0);
        assertThat(codes(twoPeopleCapture)).containsExactly(OfiqQualityGate.ISSUE_SINGLE_FACE_PRESENT_FAILED);
        assertThat(twoPeopleCapture.issues().get(0).message())
                .contains("SingleFacePresent").contains("2").contains("重拍");

        // 99 is already a failure; exactly 100 is the only passing value.
        QualityReport below = gate.merge(
                heuristic.assess(good, QualityStage.ENROLLMENT), good,
                ofiq(87, 99, 83), QualityStage.ENROLLMENT);
        assertThat(codes(below)).containsExactly(OfiqQualityGate.ISSUE_SINGLE_FACE_PRESENT_FAILED);
        QualityReport exactly100 = gate.merge(
                heuristic.assess(good, QualityStage.ENROLLMENT), good,
                ofiq(87, 100, 83), QualityStage.ENROLLMENT);
        assertThat(exactly100.passed()).isTrue();

        // The heuristic gate is still a hard gate: its MULTIPLE_FACES coexists with the OFIQ issue.
        FaceAnalysis twoFaces = Fixtures.good().faceCount(2).build();
        QualityReport heuristicTwoFaces = heuristic.assess(twoFaces, QualityStage.CAPTURE);
        assertThat(codes(heuristicTwoFaces)).containsExactly(QualityService.ISSUE_MULTIPLE_FACES);
        QualityReport merged = gate.merge(heuristicTwoFaces, twoFaces, ofiq(66, 2, 42), QualityStage.CAPTURE);
        assertThat(merged.passed()).isFalse();
        assertThat(codes(merged)).containsExactly(
                QualityService.ISSUE_MULTIPLE_FACES, OfiqQualityGate.ISSUE_SINGLE_FACE_PRESENT_FAILED);
    }

    @Test
    void failureToAssessMakesScoreNullAndAddsNotAssessableIssue() {
        QualityReport base = heuristic.assess(good, QualityStage.ENROLLMENT);
        QualityReport merged = gate.merge(base, good, ofiq(-1, -1, -1), QualityStage.ENROLLMENT);

        assertThat(merged.passed()).isFalse();
        assertThat(merged.score()).isNull();
        assertThat(codes(merged)).containsExactly(OfiqQualityGate.ISSUE_NOT_ASSESSABLE);
        assertThat(merged.issues().get(0).message()).contains("FailureToAssess");
        assertThat(merged.ofiq().unifiedQualityScore()).isNull();
        assertThat(merged.ofiq().failed())
                .containsExactly("UnifiedQualityScore", "SingleFacePresent", "InterEyeDistance");
        assertThat(merged.ofiq().componentScores().values()).allSatisfy(v -> assertThat(v).isEqualTo(-1.0));
    }

    @Test
    void heuristicIssuesAndMetricsSurviveButTheScoreComesFromOfiq() {
        FaceAnalysis dark = Fixtures.good().brightnessMean(40.0).build();
        QualityReport base = heuristic.assess(dark, QualityStage.ENROLLMENT);
        assertThat(base.passed()).isFalse();
        assertThat(base.score()).isEqualTo(80.0);
        assertThat(codes(base)).containsExactly(QualityService.ISSUE_TOO_DARK);

        QualityReport merged = gate.merge(base, dark, ofiq(87, 100, 83), QualityStage.ENROLLMENT);

        assertThat(merged.passed()).isFalse();
        assertThat(merged.score()).isEqualTo(87.0);
        assertThat(merged.policyVersion()).isEqualTo("ofiq-1.0.3-policy-v1");
        assertThat(merged.issues()).isEqualTo(base.issues());
        assertThat(merged.metrics()).isEqualTo(base.metrics());
    }

    @Test
    void thresholdsAndPolicyVersionComeFromConfiguration() {
        QualityProperties custom = new QualityProperties();
        custom.getOfiq().setEnrollmentMinUnifiedScore(90);
        custom.getOfiq().setEnrollmentMinInterEyeDistance(90);
        custom.getOfiq().setPolicyVersion("ofiq-test-policy");
        OfiqQualityGate customGate = new OfiqQualityGate(custom);

        QualityReport merged = customGate.merge(
                heuristic.assess(good, QualityStage.ENROLLMENT), good,
                ofiq(87, 100, 83), QualityStage.ENROLLMENT);

        assertThat(merged.passed()).isFalse();
        assertThat(merged.policyVersion()).isEqualTo("ofiq-test-policy");
        assertThat(codes(merged)).containsExactly(
                OfiqQualityGate.ISSUE_LOW_UNIFIED_QUALITY_SCORE,
                OfiqQualityGate.ISSUE_LOW_INTER_EYE_DISTANCE);
        // The capture threshold is independent from the enrollment override.
        assertThat(customGate.minUnifiedScore(QualityStage.CAPTURE)).isEqualTo(40.0);
        assertThat(customGate.minInterEyeDistance(QualityStage.CAPTURE)).isEqualTo(30.0);
    }

    @Test
    void ofiqDetailsSerializeAndAreOmittedOnHeuristicReports() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        QualityReport heuristicReport = heuristic.assess(good, QualityStage.ENROLLMENT);
        assertThat(mapper.writeValueAsString(heuristicReport)).doesNotContain("ofiq");

        QualityReport merged = gate.merge(heuristicReport, good,
                ofiq(87, 100, 83), QualityStage.ENROLLMENT);
        JsonNode json = mapper.readTree(mapper.writeValueAsString(merged));
        JsonNode details = json.path("ofiq");

        assertThat(details.path("version").asText()).isEqualTo("1.0.3");
        assertThat(details.path("libraryVersion").asText()).isEqualTo("1.0.3");
        assertThat(details.path("unifiedQualityScore").asDouble()).isEqualTo(87.0);
        assertThat(details.path("componentScores").path("SingleFacePresent").asDouble()).isEqualTo(100.0);
        assertThat(details.path("componentScores").path("InterEyeDistance").asDouble()).isEqualTo(83.0);
        assertThat(details.path("assessmentTimeMs").asLong()).isEqualTo(412L);
        assertThat(details.path("failed").isArray()).isTrue();
        assertThat(details.path("failed").size()).isZero();
    }
}
