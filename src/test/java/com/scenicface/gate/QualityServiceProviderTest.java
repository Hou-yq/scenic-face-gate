package com.scenicface.gate;

import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.model.QualityReport;
import com.scenicface.gate.model.QualityStage;
import com.scenicface.gate.ofiq.OfiqClient;
import com.scenicface.gate.ofiq.OfiqException;
import com.scenicface.gate.ofiq.OfiqResult;
import com.scenicface.gate.service.QualityService;
import com.scenicface.gate.support.Fixtures;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Provider switching tests for QualityService, with a mocked OfiqClient (no subprocess). */
class QualityServiceProviderTest {

    private static final byte[] IMAGE = "ofiq-image-bytes".getBytes(StandardCharsets.UTF_8);

    private final FaceAnalysis good = Fixtures.good().build();

    private static OfiqResult ofiqResult(double unified) {
        LinkedHashMap<String, Double> scalars = new LinkedHashMap<>();
        scalars.put("UnifiedQualityScore", unified);
        scalars.put("SingleFacePresent", 100.0);
        scalars.put("InterEyeDistance", 83.0);
        return new OfiqResult("1.0.3", unified, scalars, 412L);
    }

    private static QualityProperties ofiqProperties() {
        QualityProperties properties = new QualityProperties();
        properties.setProvider("ofiq");
        return properties;
    }

    @Test
    void defaultProviderIsHeuristicAndByteOverloadKeepsTheLegacyResult() {
        QualityProperties properties = new QualityProperties();
        assertThat(properties.getProvider()).isEqualTo("heuristic");
        OfiqClient client = mock(OfiqClient.class);
        QualityService service = new QualityService(properties, client);

        assertThat(service.isOfiqProvider()).isFalse();
        QualityReport report = service.assess(IMAGE, good, QualityStage.ENROLLMENT);

        assertThat(report.passed()).isTrue();
        assertThat(report.score()).isEqualTo(100.0);
        assertThat(report.policyVersion()).isEqualTo("quality-v1");
        assertThat(report.ofiq()).isNull();
        verifyNoInteractions(client);
    }

    @Test
    void legacyTwoArgAssessStaysHeuristicEvenWhenOfiqProviderIsSelected() {
        OfiqClient client = mock(OfiqClient.class);
        QualityService service = new QualityService(ofiqProperties(), client);

        QualityReport report = service.assess(good, QualityStage.ENROLLMENT);

        assertThat(report.passed()).isTrue();
        assertThat(report.score()).isEqualTo(100.0);
        assertThat(report.policyVersion()).isEqualTo("quality-v1");
        assertThat(report.ofiq()).isNull();
        verifyNoInteractions(client);
    }

    @Test
    void ofiqProviderMergesTheClientResultIntoTheReport() {
        QualityProperties properties = ofiqProperties();
        properties.setProvider(" OFIQ ");
        OfiqClient client = mock(OfiqClient.class);
        when(client.analyze(IMAGE)).thenReturn(ofiqResult(87));
        QualityService service = new QualityService(properties, client);

        QualityReport report = service.assess(IMAGE, good, QualityStage.ENROLLMENT);

        assertThat(report.passed()).isTrue();
        assertThat(report.score()).isEqualTo(87.0);
        assertThat(report.policyVersion()).isEqualTo("ofiq-1.0.3-policy-v1");
        assertThat(report.issues()).isEmpty();
        assertThat(report.ofiq()).isNotNull();
        assertThat(report.ofiq().libraryVersion()).isEqualTo("1.0.3");
        assertThat(report.ofiq().unifiedQualityScore()).isEqualTo(87.0);
        verify(client).analyze(IMAGE);
    }

    @Test
    void ofiqProviderStillRunsOfiqWhenTheHeuristicGateFails() {
        FaceAnalysis dark = Fixtures.good().brightnessMean(40.0).build();
        OfiqClient client = mock(OfiqClient.class);
        when(client.analyze(any(byte[].class))).thenReturn(ofiqResult(87));
        QualityService service = new QualityService(ofiqProperties(), client);

        QualityReport report = service.assess(IMAGE, dark, QualityStage.ENROLLMENT);

        assertThat(report.passed()).isFalse();
        assertThat(report.score()).isEqualTo(87.0);
        assertThat(report.issues()).extracting("code")
                .containsExactly(QualityService.ISSUE_TOO_DARK);
        assertThat(report.ofiq()).isNotNull();
        verify(client).analyze(any(byte[].class));
    }

    @Test
    void ofiqIntegrationFailureIsPropagatedInsteadOfFallingBackToHeuristic() {
        OfiqClient client = mock(OfiqClient.class);
        when(client.analyze(any(byte[].class))).thenThrow(new OfiqException("ofiq failed"));
        QualityService service = new QualityService(ofiqProperties(), client);

        assertThatThrownBy(() -> service.assess(IMAGE, good, QualityStage.ENROLLMENT))
                .isInstanceOf(OfiqException.class)
                .hasMessage("ofiq failed");
    }

    @Test
    void unreadableReportFollowsTheProviderPolicyWithoutCallingOfiq() {
        OfiqClient client = mock(OfiqClient.class);
        QualityService ofiqService = new QualityService(ofiqProperties(), client);

        QualityReport ofiqReport = ofiqService.assessUnreadable(QualityStage.CAPTURE);

        assertThat(ofiqReport.passed()).isFalse();
        assertThat(ofiqReport.score()).isNull();
        assertThat(ofiqReport.policyVersion()).isEqualTo("ofiq-1.0.3-policy-v1");
        assertThat(ofiqReport.issues()).extracting("code")
                .containsExactly(QualityService.ISSUE_IMAGE_UNREADABLE);
        assertThat(ofiqReport.ofiq()).isNull();
        verifyNoInteractions(client);

        QualityReport heuristicReport = new QualityService(new QualityProperties())
                .assessUnreadable(QualityStage.CAPTURE);
        assertThat(heuristicReport.policyVersion()).isEqualTo("quality-v1");
        assertThat(heuristicReport.issues()).extracting("code")
                .containsExactly(QualityService.ISSUE_IMAGE_UNREADABLE);
    }

    @Test
    void unknownProviderIsRejectedAtConstructionTime() {
        QualityProperties properties = new QualityProperties();
        properties.setProvider("magic");

        assertThatThrownBy(() -> new QualityService(properties))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("provider");
    }
}
