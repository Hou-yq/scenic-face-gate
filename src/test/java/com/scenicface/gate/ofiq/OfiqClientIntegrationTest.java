package com.scenicface.gate.ofiq;

import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.model.QualityReport;
import com.scenicface.gate.model.QualityStage;
import com.scenicface.gate.service.QualityService;
import com.scenicface.gate.support.Fixtures;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Optional real OFIQ 1.0.3 smoke test (two subprocess runs, about 6s each). It is skipped by
 * default so the normal test suite does not depend on the local OFIQ installation.
 * Enable it with -Dofiq.integration=true (or OFIQ_INTEGRATION=true).
 */
class OfiqClientIntegrationTest {

    private static final Path OFIQ_HOME = Path.of("ofiq");
    private static final Path EXE = OFIQ_HOME.resolve("win64").resolve("OFIQSampleApp.exe");

    private static boolean integrationEnabled() {
        return Boolean.getBoolean("ofiq.integration")
                || "true".equalsIgnoreCase(System.getenv("OFIQ_INTEGRATION"));
    }

    @Test
    void obama1PassesAndTwoPeopleFailsTheSingleFaceGate() throws IOException {
        assumeTrue(Files.isRegularFile(EXE),
                "OFIQSampleApp.exe not found under ofiq/win64; skipping the real OFIQ test");
        assumeTrue(integrationEnabled(),
                "set -Dofiq.integration=true or OFIQ_INTEGRATION=true to run the real OFIQ test");

        QualityProperties properties = new QualityProperties();
        properties.setProvider("ofiq");
        OfiqClient client = new OfiqClient(properties);

        OfiqResult obama1 = client.analyze(Files.readAllBytes(Path.of("sample-data", "obama1.jpg")));
        assertThat(obama1.libraryVersion()).isEqualTo("1.0.3");
        assertThat(obama1.unifiedQualityScore()).isEqualTo(87.0);
        assertThat(obama1.scalar("SingleFacePresent")).isEqualTo(100.0);
        assertThat(obama1.scalar("InterEyeDistance")).isEqualTo(83.0);
        assertThat(obama1.assessmentTimeMs()).isPositive();
        assertThat(obama1.scalarScores()).hasSize(28);
        assertThat(obama1.hasFailureToAssess()).isFalse();

        OfiqResult twoPeople = client.analyze(Files.readAllBytes(Path.of("sample-data", "two_people.jpg")));
        assertThat(twoPeople.libraryVersion()).isEqualTo("1.0.3");
        assertThat(twoPeople.unifiedQualityScore()).isEqualTo(66.0);
        assertThat(twoPeople.scalar("SingleFacePresent")).isEqualTo(2.0);
        assertThat(twoPeople.scalar("InterEyeDistance")).isEqualTo(42.0);
        assertThat(twoPeople.hasFailureToAssess()).isFalse();

        // Merge each real result with a synthetic clean heuristic report (no extra OFIQ run).
        QualityService heuristic = new QualityService(new QualityProperties());
        OfiqQualityGate gate = new OfiqQualityGate(properties);
        QualityReport base = heuristic.assess(Fixtures.good().build(), QualityStage.ENROLLMENT);

        QualityReport ok = gate.merge(base, Fixtures.good().build(), obama1, QualityStage.ENROLLMENT);
        assertThat(ok.passed()).isTrue();
        assertThat(ok.score()).isEqualTo(87.0);
        assertThat(ok.policyVersion()).isEqualTo("ofiq-1.0.3-policy-v1");

        QualityReport bad = gate.merge(base, Fixtures.good().build(), twoPeople, QualityStage.ENROLLMENT);
        assertThat(bad.passed()).isFalse();
        assertThat(bad.issues()).extracting("code")
                .contains(OfiqQualityGate.ISSUE_LOW_INTER_EYE_DISTANCE,
                        OfiqQualityGate.ISSUE_SINGLE_FACE_PRESENT_FAILED);
    }
}
