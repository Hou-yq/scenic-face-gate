package com.scenicface.gate;

import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.model.QualityIssue;
import com.scenicface.gate.model.QualityReport;
import com.scenicface.gate.model.QualityStage;
import com.scenicface.gate.service.QualityService;
import com.scenicface.gate.support.Fixtures;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class QualityServiceTest {

    private final QualityService service = new QualityService(new QualityProperties());

    private QualityReport enrollment(FaceAnalysis analysis) {
        return service.assess(analysis, QualityStage.ENROLLMENT);
    }

    private static List<String> codes(QualityReport report) {
        List<QualityIssue> issues = report.issues();
        for (QualityIssue issue : issues) {
            assertThat(issue.message()).isNotBlank();
        }
        return issues.stream().map(QualityIssue::code).toList();
    }

    @Test
    void goodImagePassesBothPoliciesWithScore100AndPolicyVersion() {
        QualityReport report = enrollment(Fixtures.good().build());

        assertThat(report.passed()).isTrue();
        assertThat(report.score()).isEqualTo(100.0);
        assertThat(report.stage()).isEqualTo(QualityStage.ENROLLMENT);
        assertThat(report.policyVersion()).isEqualTo("quality-v1");
        assertThat(report.issues()).isEmpty();
        assertThat(report.metrics().imageWidth()).isEqualTo(1024);
        assertThat(report.metrics().imageHeight()).isEqualTo(768);
        assertThat(report.metrics().faceCount()).isEqualTo(1);
        assertThat(report.metrics().faceConfidence()).isEqualTo(0.96);
        assertThat(report.metrics().faceWidthPx()).isEqualTo(310.0);
        assertThat(report.metrics().faceWidthRatio()).isEqualTo(0.303);
        assertThat(report.metrics().brightnessMean()).isEqualTo(122.4);
        assertThat(report.metrics().contrastStd()).isEqualTo(54.2);
        assertThat(report.metrics().sharpnessLaplacianVar()).isEqualTo(238.9);
    }

    @Test
    void flagsEveryThresholdIssueCode() {
        assertThat(codes(enrollment(Fixtures.good().imageWidth(400).build())))
                .contains(QualityService.ISSUE_IMAGE_TOO_SMALL);
        assertThat(codes(enrollment(Fixtures.good().imageHeight(400).build())))
                .contains(QualityService.ISSUE_IMAGE_TOO_SMALL);

        assertThat(codes(enrollment(Fixtures.good().faceCount(0)
                .faceConfidence(null).faceWidthPx(null).faceWidthRatio(null).build())))
                .containsExactly(QualityService.ISSUE_NO_FACE);

        assertThat(codes(enrollment(Fixtures.good().faceCount(2).build())))
                .contains(QualityService.ISSUE_MULTIPLE_FACES);

        assertThat(codes(enrollment(Fixtures.good().faceWidthPx(100.0).build())))
                .contains(QualityService.ISSUE_FACE_TOO_SMALL);
        assertThat(codes(enrollment(Fixtures.good().faceWidthRatio(0.05).build())))
                .contains(QualityService.ISSUE_FACE_TOO_SMALL);

        assertThat(codes(enrollment(Fixtures.good().faceWidthRatio(0.95).build())))
                .contains(QualityService.ISSUE_FACE_TOO_LARGE);
        assertThat(codes(enrollment(Fixtures.good().faceWidthPx(5000.0).build())))
                .contains(QualityService.ISSUE_FACE_TOO_LARGE);

        assertThat(codes(enrollment(Fixtures.good().faceConfidence(0.80).build())))
                .contains(QualityService.ISSUE_LOW_FACE_CONFIDENCE);
        assertThat(codes(enrollment(Fixtures.good().brightnessMean(40.0).build())))
                .contains(QualityService.ISSUE_TOO_DARK);
        assertThat(codes(enrollment(Fixtures.good().brightnessMean(230.0).build())))
                .contains(QualityService.ISSUE_TOO_BRIGHT);
        assertThat(codes(enrollment(Fixtures.good().contrastStd(10.0).build())))
                .contains(QualityService.ISSUE_LOW_CONTRAST);
        assertThat(codes(enrollment(Fixtures.good().sharpnessLaplacianVar(5.0).build())))
                .contains(QualityService.ISSUE_BLURRY);
    }

    @Test
    void issuesAreOnlyReportedWhenStrictlyOutsideTheBound() {
        FaceAnalysis atLimits = Fixtures.good()
                .imageWidth(480).imageHeight(480)
                .faceConfidence(0.85).faceWidthPx(120.0).faceWidthRatio(0.12)
                .brightnessMean(45.0).contrastStd(18.0).sharpnessLaplacianVar(20.0)
                .build();
        assertThat(enrollment(atLimits).passed()).isTrue();

        FaceAnalysis atMaxLimits = Fixtures.good()
                .faceConfidence(1.0).faceWidthPx(4096.0).faceWidthRatio(0.85)
                .brightnessMean(215.0).contrastStd(100.0).sharpnessLaplacianVar(999.0)
                .build();
        assertThat(enrollment(atMaxLimits).passed()).isTrue();
    }

    @Test
    void everyIssueCodeIsPresentOnFailedReports() {
        List<QualityReport> failing = List.of(
                enrollment(Fixtures.good().imageWidth(400).build()),
                enrollment(Fixtures.good().faceCount(0).faceConfidence(null).faceWidthPx(null).faceWidthRatio(null).build()),
                enrollment(Fixtures.good().faceCount(2).build()),
                enrollment(Fixtures.good().faceWidthPx(10.0).build()),
                enrollment(Fixtures.good().faceWidthRatio(0.99).build()),
                enrollment(Fixtures.good().faceConfidence(0.1).build()),
                enrollment(Fixtures.good().brightnessMean(1.0).build()),
                enrollment(Fixtures.good().brightnessMean(254.0).build()),
                enrollment(Fixtures.good().contrastStd(1.0).build()),
                enrollment(Fixtures.good().sharpnessLaplacianVar(1.0).build())
        );
        for (QualityReport report : failing) {
            assertThat(report.passed()).isFalse();
            assertThat(report.issues()).isNotEmpty();
            assertThat(report.score()).isNotNull().isBetween(0.0, 100.0);
        }
    }

    @Test
    void scoreIs100MinusFixedPenaltiesAndClampedToZero() {
        QualityReport dark = enrollment(Fixtures.good().brightnessMean(40.0).build());
        assertThat(dark.score()).isEqualTo(80.0);

        QualityReport darkAndBlurry = enrollment(Fixtures.good().brightnessMean(40.0)
                .sharpnessLaplacianVar(5.0).build());
        assertThat(codes(darkAndBlurry)).containsExactly(QualityService.ISSUE_TOO_DARK, QualityService.ISSUE_BLURRY);
        assertThat(darkAndBlurry.score()).isEqualTo(60.0);

        QualityReport none = enrollment(Fixtures.good().faceCount(0)
                .faceConfidence(null).faceWidthPx(null).faceWidthRatio(null)
                .brightnessMean(0.0).contrastStd(0.0).sharpnessLaplacianVar(0.0).build());
        assertThat(none.score()).isEqualTo(0.0);
        assertThat(none.passed()).isFalse();
    }

    @Test
    void capturePolicyIsMoreLenientThanEnrollment() {
        FaceAnalysis borderline = Fixtures.good()
                .imageWidth(400).imageHeight(400)
                .faceWidthPx(100.0).faceWidthRatio(0.25).faceConfidence(0.80)
                .brightnessMean(40.0).contrastStd(15.0).sharpnessLaplacianVar(15.0)
                .build();

        QualityReport capture = service.assess(borderline, QualityStage.CAPTURE);
        assertThat(capture.passed()).isTrue();
        assertThat(capture.stage()).isEqualTo(QualityStage.CAPTURE);
        assertThat(capture.score()).isEqualTo(100.0);

        QualityReport enroll = service.assess(borderline, QualityStage.ENROLLMENT);
        assertThat(enroll.passed()).isFalse();
        assertThat(codes(enroll)).contains(
                QualityService.ISSUE_IMAGE_TOO_SMALL,
                QualityService.ISSUE_FACE_TOO_SMALL,
                QualityService.ISSUE_LOW_FACE_CONFIDENCE,
                QualityService.ISSUE_TOO_DARK,
                QualityService.ISSUE_LOW_CONTRAST,
                QualityService.ISSUE_BLURRY
        );
    }

    @Test
    void unreadableImageReportHasNullScoreAndNullMetrics() {
        QualityReport report = service.assessUnreadable(QualityStage.CAPTURE);

        assertThat(report.passed()).isFalse();
        assertThat(report.score()).isNull();
        assertThat(report.stage()).isEqualTo(QualityStage.CAPTURE);
        assertThat(report.policyVersion()).isEqualTo("quality-v1");
        assertThat(codes(report)).containsExactly(QualityService.ISSUE_IMAGE_UNREADABLE);
        assertThat(report.metrics().imageWidth()).isNull();
        assertThat(report.metrics().imageHeight()).isNull();
        assertThat(report.metrics().faceCount()).isNull();
        assertThat(report.metrics().faceConfidence()).isNull();
        assertThat(report.metrics().faceWidthPx()).isNull();
        assertThat(report.metrics().faceWidthRatio()).isNull();
        assertThat(report.metrics().brightnessMean()).isNull();
        assertThat(report.metrics().contrastStd()).isNull();
        assertThat(report.metrics().sharpnessLaplacianVar()).isNull();
    }

    @Test
    void thresholdsAndPolicyVersionAreTakenFromProperties() {
        QualityProperties properties = new QualityProperties();
        properties.setPolicyVersion("quality-test");
        properties.getEnrollment().setBrightnessMin(50.0);
        QualityService custom = new QualityService(properties);

        QualityReport report = custom.assess(Fixtures.good().brightnessMean(46.0).build(), QualityStage.ENROLLMENT);
        assertThat(report.passed()).isFalse();
        assertThat(codes(report)).contains(QualityService.ISSUE_TOO_DARK);
        assertThat(report.policyVersion()).isEqualTo("quality-test");
        assertThat(custom.policyFor(QualityStage.ENROLLMENT).brightnessMin()).isEqualTo(50.0);
        // The capture policy default is independent from the enrollment override.
        assertThat(custom.policyFor(QualityStage.CAPTURE).brightnessMin()).isEqualTo(35.0);
    }
}
