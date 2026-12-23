package com.scenicface.gate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenicface.gate.config.AppProperties;
import com.scenicface.gate.model.*;
import com.scenicface.gate.service.ApiException;
import com.scenicface.gate.service.VerificationService;
import com.scenicface.gate.store.StateStore;
import com.scenicface.gate.support.Fixtures;
import com.scenicface.gate.support.FlowHarness;
import com.scenicface.gate.support.StubFaceEngine;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.within;

/**
 * Flow-level service tests over a real StateStore (fresh JSON file per test) and a stub FaceEngine.
 * No Spring context and no OpenCV native code are involved.
 */
class GateFlowServiceTest {

    private FlowHarness h;

    @BeforeEach
    void setUp() {
        h = FlowHarness.fresh();
    }

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.cleanup();
        }
    }

    // ------------------------------------------------------------------ helpers

    private EnrollmentResponse enroll(String imageKey, String ticketCode) {
        return h.enrollmentService.enroll(StubFaceEngine.image(imageKey), ticketCode, "true",
                null, null, null, null);
    }

    private EnrollmentResponse enrollWindow(String imageKey, String ticketCode, Instant from, Instant to,
                                            String maxEntries) {
        return h.enrollmentService.enroll(StubFaceEngine.image(imageKey), ticketCode, "true", null,
                from == null ? null : from.toString(), to == null ? null : to.toString(), maxEntries);
    }

    private VerificationRecord verify(String imageKey, String ticketCode) {
        return h.verificationService.verify(StubFaceEngine.image(imageKey), ticketCode, null);
    }

    private GateConfig updateConfig(String json) {
        try {
            return h.configService.updateConfig(h.mapper.readTree(json));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void setMode(Mode mode) {
        updateConfig("{\"mode\":\"" + mode.name() + "\"}");
    }

    private Enrollment enrollmentByTicket(String ticketCode) {
        return h.store.state().getEnrollments().stream()
                .filter(e -> ticketCode.equals(e.getTicketCode()))
                .findFirst()
                .orElseThrow();
    }

    private static ApiException expectApi(int status, String code, ThrowingCallable callable) {
        Throwable thrown = catchThrowable(callable);
        assertThat(thrown).as("expected ApiException %s but got %s", code, thrown).isInstanceOf(ApiException.class);
        ApiException api = (ApiException) thrown;
        assertThat(api.getStatus()).isEqualTo(status);
        assertThat(api.getCode()).isEqualTo(code);
        assertThat(api.getMessage()).isNotBlank();
        return api;
    }

    private static List<String> issueCodes(QualityReport report) {
        return report.issues().stream().map(QualityIssue::code).toList();
    }

    // ------------------------------------------------------------------ enrollment

    @Test
    void enrollmentSuccessPersistsTemplateWithDefaultsAndListHidesBiometrics() throws IOException {
        h.engine.putGood("face");

        EnrollmentResponse resp = enroll("face", "  T-001  ");

        assertThat(resp.accepted()).isTrue();
        assertThat(resp.enrollmentId()).startsWith("enr_");
        assertThat(resp.ticketCode()).isEqualTo("T-001");
        assertThat(resp.message()).isEqualTo("照片质量符合要求，已建档");
        assertThat(resp.quality().passed()).isTrue();
        assertThat(resp.quality().stage()).isEqualTo(QualityStage.ENROLLMENT);
        assertThat(resp.quality().score()).isEqualTo(100.0);
        assertThat(resp.quality().policyVersion()).isEqualTo("quality-v1");
        assertThat(resp.validFrom()).isNotNull();
        assertThat(resp.validTo()).isAfter(resp.validFrom());
        assertThat(Duration.between(resp.validFrom(), resp.validTo()).toMillis())
                .isEqualTo(Duration.ofHours(24).toMillis());
        assertThat(resp.createdAt()).isEqualTo(resp.validFrom());
        assertThat(resp.maxEntries()).isEqualTo(1);
        assertThat(resp.entriesUsed()).isZero();
        assertThat(resp.modelVersion()).isEqualTo(Fixtures.MODEL_VERSION);

        assertThat(h.store.state().getEnrollments()).hasSize(1);
        Enrollment saved = h.store.state().getEnrollments().get(0);
        assertThat(saved.getStatus()).isEqualTo(EnrollmentStatus.ACTIVE);
        assertThat(saved.getEmbedding()).containsExactly(Fixtures.embeddingForCosine(1.0));
        assertThat(saved.getConsentVersion()).isEqualTo("v1");
        assertThat(saved.getConsentedAt()).isEqualTo(resp.createdAt());
        assertThat(saved.getQuality().score()).isEqualTo(100.0);

        List<EnrollmentListItem> items = h.enrollmentService.listEnrollments();
        assertThat(items).hasSize(1);
        EnrollmentListItem item = items.get(0);
        assertThat(item.enrollmentId()).isEqualTo(resp.enrollmentId());
        assertThat(item.ticketCode()).isEqualTo("T-001");
        assertThat(item.status()).isEqualTo(EnrollmentStatus.ACTIVE);
        assertThat(item.createdAt()).isEqualTo(resp.createdAt());
        assertThat(item.validFrom()).isEqualTo(resp.validFrom());
        assertThat(item.validTo()).isEqualTo(resp.validTo());
        assertThat(item.maxEntries()).isEqualTo(1);
        assertThat(item.entriesUsed()).isZero();
        assertThat(item.qualityScore()).isEqualTo(100.0);
        assertThat(item.modelVersion()).isEqualTo(Fixtures.MODEL_VERSION);

        String listJson = h.mapper.writeValueAsString(new ItemsResponse<>(items));
        assertThat(listJson).doesNotContain("embedding");
        assertThat(listJson).doesNotContain("consentVersion");
        assertThat(listJson).doesNotContain("consentedAt");

        // The state file loads back with the template intact, and leaves no temp file behind.
        AppProperties properties = new AppProperties();
        properties.setStateFile(h.stateFile.toString());
        StateStore reloaded = new StateStore(properties, h.mapper);
        assertThat(reloaded.state().getEnrollments()).hasSize(1);
        assertThat(reloaded.state().getEnrollments().get(0).getEmbedding())
                .containsExactly(Fixtures.embeddingForCosine(1.0));
        assertThat(reloaded.state().getConfig().version()).isEqualTo(1);
        assertThat(reloaded.state().getConfig().updatedBy()).isEqualTo("system");
        try (Stream<Path> files = Files.list(h.stateFile.getParent())) {
            assertThat(files.map(p -> p.getFileName().toString()).toList()).containsExactly("state.json");
        }
    }

    @Test
    void enrollmentQualityFailureReturns200FalseAndDoesNotSave() throws IOException {
        h.engine.put("dark", Fixtures.good().brightnessMean(10.0).build());

        EnrollmentResponse resp = enroll("dark", "T-QUALITY");

        assertThat(resp.accepted()).isFalse();
        assertThat(resp.enrollmentId()).isNull();
        assertThat(resp.ticketCode()).isEqualTo("T-QUALITY");
        assertThat(resp.message()).contains("画面过暗");
        assertThat(resp.quality().passed()).isFalse();
        assertThat(resp.quality().stage()).isEqualTo(QualityStage.ENROLLMENT);
        assertThat(resp.quality().score()).isEqualTo(80.0);
        assertThat(issueCodes(resp.quality())).containsExactly("TOO_DARK");
        assertThat(resp.quality().issues().get(0).message()).isEqualTo("画面过暗，请补光后重拍");
        assertThat(resp.validFrom()).isNotNull();
        assertThat(resp.validTo()).isAfter(resp.validFrom());
        assertThat(resp.maxEntries()).isEqualTo(1);
        assertThat(resp.entriesUsed()).isZero();
        assertThat(resp.modelVersion()).isEqualTo(Fixtures.MODEL_VERSION);
        assertThat(resp.createdAt()).isNull();

        assertThat(h.store.state().getEnrollments()).isEmpty();
        assertThat(h.enrollmentService.listEnrollments()).isEmpty();
        assertThat(Files.readString(h.stateFile)).doesNotContain("T-QUALITY");
    }

    @Test
    void enrollmentDuplicateActiveTicketIs409OnlyAfterQualityPasses() {
        h.engine.putGood("good");
        h.engine.put("good2", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.5)).build());
        h.engine.put("dark", Fixtures.good().brightnessMean(10.0).build());

        EnrollmentResponse first = enroll("good", "T-DUP");
        expectApi(409, "TICKET_ALREADY_ENROLLED", () -> enroll("good2", "T-DUP"));
        assertThat(h.store.state().getEnrollments()).hasSize(1);

        // A-10: quality failure wins over the duplicate check -> 200 accepted:false.
        EnrollmentResponse darkDuplicate = enroll("dark", "T-DUP");
        assertThat(darkDuplicate.accepted()).isFalse();
        assertThat(darkDuplicate.enrollmentId()).isNull();
        assertThat(darkDuplicate.quality().issues().get(0).code()).isEqualTo("TOO_DARK");
        assertThat(h.store.state().getEnrollments()).hasSize(1);

        // After revoking, the ticket may be enrolled again with a new id; old row remains REVOKED.
        h.enrollmentService.deleteEnrollment(first.enrollmentId());
        h.engine.putGood("good3");
        EnrollmentResponse again = enroll("good3", "T-DUP");
        assertThat(again.accepted()).isTrue();
        assertThat(again.enrollmentId()).isNotEqualTo(first.enrollmentId());
        assertThat(h.store.state().getEnrollments()).hasSize(2);
        assertThat(h.enrollmentService.listEnrollments())
                .extracting(EnrollmentListItem::status)
                .containsExactlyInAnyOrder(EnrollmentStatus.ACTIVE, EnrollmentStatus.REVOKED);
    }

    @Test
    void enrollmentConsentMustBeTrueCaseInsensitivelyAfterTrim() {
        h.engine.putGood("face");

        for (String consent : new String[]{null, "", "false", "1", "yes"}) {
            expectApi(400, "CONSENT_REQUIRED", () -> h.enrollmentService.enroll(
                    StubFaceEngine.image("face"), "T-CONSENT", consent, null, null, null, null));
        }
        assertThat(h.store.state().getEnrollments()).isEmpty();

        EnrollmentResponse ok = h.enrollmentService.enroll(
                StubFaceEngine.image("face"), "T-CONSENT", " TRUE ", "  v2  ", null, null, null);
        assertThat(ok.accepted()).isTrue();
        assertThat(h.store.state().getEnrollments().get(0).getConsentVersion()).isEqualTo("v2");
    }

    @Test
    void enrollmentValidationErrorsUseContractCodesAndDoNotSave() {
        h.engine.putGood("face");

        expectApi(400, "IMAGE_REQUIRED", () -> h.enrollmentService.enroll(
                null, "T", "true", null, null, null, null));
        expectApi(400, "IMAGE_REQUIRED", () -> h.enrollmentService.enroll(
                new byte[0], "T", "true", null, null, null, null));

        // consent check comes before ticket/time validation (A-10)
        expectApi(400, "CONSENT_REQUIRED", () -> h.enrollmentService.enroll(
                StubFaceEngine.image("face"), "  ", "false", null, null, null, null));

        expectApi(400, "VALIDATION_ERROR", () -> enroll("face", "   "));
        for (String badMax : List.of("0", "101", "-1", "1.5", "abc")) {
            expectApi(400, "VALIDATION_ERROR", () -> h.enrollmentService.enroll(
                    StubFaceEngine.image("face"), "T", "true", null, null, null, badMax));
        }
        expectApi(400, "VALIDATION_ERROR", () -> h.enrollmentService.enroll(
                StubFaceEngine.image("face"), "T", "true", null, "not-a-time", null, null));
        expectApi(400, "VALIDATION_ERROR", () -> h.enrollmentService.enroll(
                StubFaceEngine.image("face"), "T", "true", null, null, "2026-13-40T25:00:00Z", null));

        Instant now = Instant.now();
        expectApi(400, "VALIDATION_ERROR", () -> enrollWindow("face", "T", now.plusSeconds(3600), now.plusSeconds(60), null));
        expectApi(400, "VALIDATION_ERROR", () -> enrollWindow("face", "T", now, now, null));
        assertThat(h.store.state().getEnrollments()).isEmpty();

        Instant from = now.minus(1, ChronoUnit.HOURS);
        EnrollmentResponse ok = enrollWindow("face", "T-OK", from, now.plus(1, ChronoUnit.HOURS), "3");
        assertThat(ok.accepted()).isTrue();
        assertThat(ok.maxEntries()).isEqualTo(3);
        assertThat(ok.validFrom()).isEqualTo(from);
        assertThat(h.store.state().getEnrollments().get(0).getEntriesUsed()).isZero();
    }

    @Test
    void deleteRevokesIdempotentlyAndUnknownIdIs404() {
        h.engine.putGood("face");
        EnrollmentResponse enrolled = enroll("face", "T-DEL");

        EnrollmentDeleteResponse first = h.enrollmentService.deleteEnrollment(enrolled.enrollmentId());
        assertThat(first.deleted()).isTrue();
        assertThat(first.enrollmentId()).isEqualTo(enrolled.enrollmentId());
        Enrollment stored = enrollmentByTicket("T-DEL");
        assertThat(stored.getStatus()).isEqualTo(EnrollmentStatus.REVOKED);
        assertThat(stored.getRevokedAt()).isNotNull();
        assertThat(stored.getEntriesUsed()).isZero();

        EnrollmentDeleteResponse second = h.enrollmentService.deleteEnrollment(enrolled.enrollmentId());
        assertThat(second.deleted()).isTrue();
        assertThat(second.enrollmentId()).isEqualTo(enrolled.enrollmentId());

        expectApi(404, "ENROLLMENT_NOT_FOUND", () -> h.enrollmentService.deleteEnrollment("enr_missing"));
        expectApi(404, "ENROLLMENT_NOT_FOUND", () -> h.enrollmentService.deleteEnrollment(null));

        // Revoked templates leave the active ticket lookup and are still listed with status REVOKED.
        VerificationRecord rec = verify("face", "T-DEL");
        assertThat(rec.decision()).isEqualTo(Decision.REJECT);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.TICKET_NOT_ENROLLED);
        assertThat(rec.candidateEnrollmentId()).isNull();
        assertThat(h.enrollmentService.listEnrollments()).extracting(EnrollmentListItem::status)
                .containsExactly(EnrollmentStatus.REVOKED);
    }

    // ------------------------------------------------------------------ 1:1 verification

    @Test
    void oneToOnePassIncrementsOnceAndWritesFullRecord() {
        h.engine.putGood("enroll-face");
        EnrollmentResponse enrolled = enroll("enroll-face", "T-PASS");
        h.engine.put("probe", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.8)).build());

        VerificationRecord rec = verify("probe", "T-PASS");

        assertThat(rec.recordId()).startsWith("ver_");
        assertThat(rec.decision()).isEqualTo(Decision.PASS);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.MATCH);
        assertThat(rec.message()).isEqualTo("比对通过，请通行");
        assertThat(rec.configuredMode()).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(rec.effectiveMode()).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(rec.gateId()).isEqualTo("GATE-001");
        assertThat(rec.ticketCode()).isEqualTo("T-PASS");
        assertThat(rec.candidateEnrollmentId()).isEqualTo(enrolled.enrollmentId());
        assertThat(rec.score()).isCloseTo(0.8, within(1e-5));
        assertThat(rec.secondScore()).isNull();
        assertThat(rec.acceptThreshold()).isEqualTo(0.40);
        assertThat(rec.reviewThreshold()).isEqualTo(0.30);
        assertThat(rec.marginThreshold()).isNull();
        assertThat(rec.quality().passed()).isTrue();
        assertThat(rec.quality().stage()).isEqualTo(QualityStage.CAPTURE);
        assertThat(rec.livenessChecked()).isFalse();
        assertThat(rec.latencyMs()).isGreaterThanOrEqualTo(0);
        assertThat(rec.createdAt()).isNotNull();

        assertThat(enrollmentByTicket("T-PASS").getEntriesUsed()).isEqualTo(1);
        assertThat(h.store.state().getVerifications()).containsExactly(rec);
        assertThat(h.verificationService.listVerifications(50)).containsExactly(rec);

        // maxEntries default is 1: the next verification is exhausted, does not compare or increment.
        VerificationRecord exhausted = verify("probe", "T-PASS");
        assertThat(exhausted.decision()).isEqualTo(Decision.REJECT);
        assertThat(exhausted.reasonCode()).isEqualTo(ReasonCode.TICKET_EXHAUSTED);
        assertThat(exhausted.candidateEnrollmentId()).isEqualTo(enrolled.enrollmentId());
        assertThat(exhausted.score()).isNull();
        assertThat(enrolled.enrollmentId()).isEqualTo(rec.candidateEnrollmentId());
        assertThat(enrollmentByTicket("T-PASS").getEntriesUsed()).isEqualTo(1);
    }

    @Test
    void oneToOneReviewBandIsManualReviewWithoutIncrement() {
        h.engine.putGood("enroll-face");
        EnrollmentResponse enrolled = enroll("enroll-face", "T-REVIEW");
        h.engine.put("probe", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.35)).build());

        VerificationRecord rec = verify("probe", "T-REVIEW");

        assertThat(rec.decision()).isEqualTo(Decision.MANUAL_REVIEW);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.REVIEW_BAND);
        assertThat(rec.candidateEnrollmentId()).isEqualTo(enrolled.enrollmentId());
        assertThat(rec.score()).isCloseTo(0.35, within(1e-5));
        assertThat(rec.secondScore()).isNull();
        assertThat(rec.acceptThreshold()).isEqualTo(0.40);
        assertThat(rec.reviewThreshold()).isEqualTo(0.30);
        assertThat(rec.marginThreshold()).isNull();
        assertThat(rec.message()).isNotBlank();
        assertThat(enrollmentByTicket("T-REVIEW").getEntriesUsed()).isZero();
        assertThat(h.store.state().getVerifications()).hasSize(1);
    }

    @Test
    void oneToOneNoMatchIsRejectWithoutIncrement() {
        h.engine.putGood("enroll-face");
        EnrollmentResponse enrolled = enroll("enroll-face", "T-NOMATCH");
        h.engine.put("probe", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.1)).build());

        VerificationRecord rec = verify("probe", "T-NOMATCH");

        assertThat(rec.decision()).isEqualTo(Decision.REJECT);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.NO_MATCH);
        assertThat(rec.candidateEnrollmentId()).isEqualTo(enrolled.enrollmentId());
        assertThat(rec.score()).isCloseTo(0.1, within(1e-5));
        assertThat(rec.message()).isNotBlank();
        assertThat(enrollmentByTicket("T-NOMATCH").getEntriesUsed()).isZero();
        assertThat(h.store.state().getVerifications()).hasSize(1);
    }

    @Test
    void oneToOneMissingTicketIsTicketRequiredWithNullableComparisonFields() {
        h.engine.put("probe", Fixtures.good().build());

        for (String ticket : new String[]{null, "   "}) {
            VerificationRecord rec = verify("probe", ticket);
            assertThat(rec.decision()).isEqualTo(Decision.REJECT);
            assertThat(rec.reasonCode()).isEqualTo(ReasonCode.TICKET_REQUIRED);
            assertThat(rec.configuredMode()).isEqualTo(Mode.ONE_TO_ONE);
            assertThat(rec.effectiveMode()).isEqualTo(Mode.ONE_TO_ONE);
            assertThat(rec.ticketCode()).isNull();
            assertThat(rec.candidateEnrollmentId()).isNull();
            assertThat(rec.score()).isNull();
            assertThat(rec.secondScore()).isNull();
            assertThat(rec.acceptThreshold()).isEqualTo(0.40);
            assertThat(rec.reviewThreshold()).isEqualTo(0.30);
            assertThat(rec.marginThreshold()).isNull();
            assertThat(rec.quality().stage()).isEqualTo(QualityStage.CAPTURE);
            assertThat(rec.quality().passed()).isTrue();
            assertThat(rec.gateId()).isEqualTo("GATE-001");
        }
        assertThat(h.store.state().getVerifications()).hasSize(2);
    }

    @Test
    void oneToOneUnknownNotYetValidAndExpiredTicketsRejectWithExpectedCandidates() {
        h.engine.put("probe", Fixtures.good().build());

        VerificationRecord unknown = verify("probe", "T-UNKNOWN");
        assertThat(unknown.reasonCode()).isEqualTo(ReasonCode.TICKET_NOT_ENROLLED);
        assertThat(unknown.candidateEnrollmentId()).isNull();
        assertThat(unknown.score()).isNull();

        Instant now = Instant.now();
        EnrollmentResponse notYet = enrollWindow("probe", "T-NY",
                now.plus(1, ChronoUnit.HOURS), now.plus(2, ChronoUnit.HOURS), null);
        VerificationRecord notYetRec = verify("probe", "T-NY");
        assertThat(notYetRec.decision()).isEqualTo(Decision.REJECT);
        assertThat(notYetRec.reasonCode()).isEqualTo(ReasonCode.TICKET_NOT_YET_VALID);
        assertThat(notYetRec.candidateEnrollmentId()).isEqualTo(notYet.enrollmentId());
        assertThat(notYetRec.score()).isNull();
        assertThat(enrollmentByTicket("T-NY").getEntriesUsed()).isZero();

        EnrollmentResponse expired = enrollWindow("probe", "T-EXP",
                now.minus(2, ChronoUnit.HOURS), now.minus(1, ChronoUnit.HOURS), null);
        VerificationRecord expiredRec = verify("probe", "T-EXP");
        assertThat(expiredRec.decision()).isEqualTo(Decision.REJECT);
        assertThat(expiredRec.reasonCode()).isEqualTo(ReasonCode.TICKET_EXPIRED);
        assertThat(expiredRec.candidateEnrollmentId()).isEqualTo(expired.enrollmentId());
        assertThat(expiredRec.score()).isNull();
        assertThat(enrollmentByTicket("T-EXP").getEntriesUsed()).isZero();

        // Validation state: even though probe is identical to the template, no score or count was recorded.
        assertThat(h.store.state().getVerifications()).hasSize(3);
        assertThat(enrollmentByTicket("T-NY").getEntriesUsed()).isZero();
        assertThat(enrollmentByTicket("T-EXP").getEntriesUsed()).isZero();
    }

    @Test
    void verificationQualityRejectedStillWritesRecordAndDoesNotIncrement() {
        h.engine.putGood("enroll-face");
        enroll("enroll-face", "T-Q");
        h.engine.put("dark", Fixtures.good().brightnessMean(10.0).build());

        VerificationRecord rec = verify("dark", "T-Q");

        assertThat(rec.decision()).isEqualTo(Decision.REJECT);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.QUALITY_REJECTED);
        assertThat(rec.candidateEnrollmentId()).isNull();
        assertThat(rec.score()).isNull();
        assertThat(rec.secondScore()).isNull();
        assertThat(rec.configuredMode()).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(rec.effectiveMode()).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(rec.acceptThreshold()).isEqualTo(0.40);
        assertThat(rec.reviewThreshold()).isEqualTo(0.30);
        assertThat(rec.marginThreshold()).isNull();
        assertThat(rec.quality().passed()).isFalse();
        assertThat(rec.quality().stage()).isEqualTo(QualityStage.CAPTURE);
        assertThat(issueCodes(rec.quality())).contains("TOO_DARK");
        assertThat(rec.message()).contains("质量不符合要求");
        assertThat(rec.livenessChecked()).isFalse();
        assertThat(rec.ticketCode()).isEqualTo("T-Q");
        assertThat(enrollmentByTicket("T-Q").getEntriesUsed()).isZero();
        assertThat(h.store.state().getVerifications()).containsExactly(rec);
    }

    @Test
    void unreadableImageIsAQualityFailureOnBothEndpoints() {
        h.engine.putUnreadable("bad");

        EnrollmentResponse enrollment = enroll("bad", "T-BAD");
        assertThat(enrollment.accepted()).isFalse();
        assertThat(enrollment.enrollmentId()).isNull();
        assertThat(enrollment.createdAt()).isNull();
        assertThat(enrollment.quality().passed()).isFalse();
        assertThat(enrollment.quality().score()).isNull();
        assertThat(issueCodes(enrollment.quality())).containsExactly("IMAGE_UNREADABLE");
        assertThat(enrollment.quality().metrics().imageWidth()).isNull();
        assertThat(enrollment.quality().metrics().faceCount()).isNull();
        assertThat(h.store.state().getEnrollments()).isEmpty();

        h.engine.putGood("face");
        enroll("face", "T-OK");
        VerificationRecord rec = h.verificationService.verify(StubFaceEngine.image("bad"), "T-OK", null);
        assertThat(rec.decision()).isEqualTo(Decision.REJECT);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.QUALITY_REJECTED);
        assertThat(issueCodes(rec.quality())).containsExactly("IMAGE_UNREADABLE");
        assertThat(rec.quality().score()).isNull();
        assertThat(rec.score()).isNull();
        assertThat(rec.candidateEnrollmentId()).isNull();
        assertThat(h.store.state().getVerifications()).containsExactly(rec);
        assertThat(enrollmentByTicket("T-OK").getEntriesUsed()).isZero();
    }

    // ------------------------------------------------------------------ 1:N verification

    @Test
    void oneToNPassUsesBestCandidateAndIncrementsOnlyTheMatchedEnrollment() {
        setMode(Mode.ONE_TO_N);
        h.engine.put("A", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.95)).build());
        h.engine.put("B", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.10)).build());
        EnrollmentResponse a = enroll("A", "T-A");
        EnrollmentResponse b = enroll("B", "T-B");
        h.engine.put("probe", Fixtures.good().build());

        // ticketCode is only echoed in ONE_TO_N: pass T-B yet the best face template is A's.
        VerificationRecord rec = verify("probe", "T-B");

        assertThat(rec.decision()).isEqualTo(Decision.PASS);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.MATCH);
        assertThat(rec.configuredMode()).isEqualTo(Mode.ONE_TO_N);
        assertThat(rec.effectiveMode()).isEqualTo(Mode.ONE_TO_N);
        assertThat(rec.ticketCode()).isEqualTo("T-B");
        assertThat(rec.candidateEnrollmentId()).isEqualTo(a.enrollmentId());
        assertThat(rec.score()).isCloseTo(0.95, within(1e-5));
        assertThat(rec.secondScore()).isCloseTo(0.10, within(1e-5));
        assertThat(rec.acceptThreshold()).isEqualTo(0.50);
        assertThat(rec.reviewThreshold()).isEqualTo(0.35);
        assertThat(rec.marginThreshold()).isEqualTo(0.08);
        assertThat(enrollmentByTicket("T-A").getEntriesUsed()).isEqualTo(1);
        assertThat(enrollmentByTicket("T-B").getEntriesUsed()).isZero();
        assertThat(h.store.state().getVerifications()).hasSize(1);
    }

    @Test
    void oneToNMarginTooSmallIsManualReviewWithoutIncrement() {
        setMode(Mode.ONE_TO_N);
        h.engine.put("A", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.90)).build());
        h.engine.put("B", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.85)).build());
        EnrollmentResponse a = enroll("A", "T-A");
        enroll("B", "T-B");
        h.engine.put("probe", Fixtures.good().build());

        VerificationRecord rec = verify("probe", null);

        assertThat(rec.decision()).isEqualTo(Decision.MANUAL_REVIEW);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.MARGIN_TOO_SMALL);
        assertThat(rec.candidateEnrollmentId()).isEqualTo(a.enrollmentId());
        assertThat(rec.score()).isCloseTo(0.90, within(1e-5));
        assertThat(rec.secondScore()).isCloseTo(0.85, within(1e-5));
        assertThat(rec.score() - rec.secondScore()).isLessThan(0.08);
        assertThat(rec.acceptThreshold()).isEqualTo(0.50);
        assertThat(rec.reviewThreshold()).isEqualTo(0.35);
        assertThat(rec.marginThreshold()).isEqualTo(0.08);
        assertThat(enrollmentByTicket("T-A").getEntriesUsed()).isZero();
        assertThat(enrollmentByTicket("T-B").getEntriesUsed()).isZero();
        assertThat(h.store.state().getVerifications()).containsExactly(rec);
    }

    @Test
    void oneToNReviewBandIsManualReviewWithoutIncrement() {
        setMode(Mode.ONE_TO_N);
        h.engine.put("A", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.40)).build());
        EnrollmentResponse a = enroll("A", "T-BAND");
        h.engine.put("probe", Fixtures.good().build());

        VerificationRecord rec = verify("probe", null);

        assertThat(rec.decision()).isEqualTo(Decision.MANUAL_REVIEW);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.REVIEW_BAND);
        assertThat(rec.candidateEnrollmentId()).isEqualTo(a.enrollmentId());
        assertThat(rec.score()).isCloseTo(0.40, within(1e-5));
        assertThat(rec.secondScore()).isNull();
        assertThat(rec.acceptThreshold()).isEqualTo(0.50);
        assertThat(rec.reviewThreshold()).isEqualTo(0.35);
        assertThat(enrollmentByTicket("T-BAND").getEntriesUsed()).isZero();
        assertThat(h.store.state().getVerifications()).hasSize(1);
    }

    @Test
    void oneToNBelowReviewIsRejectNoMatchWithBestAsCandidate() {
        setMode(Mode.ONE_TO_N);
        h.engine.put("A", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.20)).build());
        EnrollmentResponse a = enroll("A", "T-LOW");
        h.engine.put("probe", Fixtures.good().build());

        VerificationRecord rec = verify("probe", null);

        assertThat(rec.decision()).isEqualTo(Decision.REJECT);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.NO_MATCH);
        assertThat(rec.candidateEnrollmentId()).isEqualTo(a.enrollmentId());
        assertThat(rec.score()).isCloseTo(0.20, within(1e-5));
        assertThat(rec.secondScore()).isNull();
        assertThat(enrollmentByTicket("T-LOW").getEntriesUsed()).isZero();
    }

    @Test
    void oneToNEmptyEligiblePoolIsRejectNoMatchWithNullComparisonFields() {
        setMode(Mode.ONE_TO_N);
        h.engine.put("expired", Fixtures.good().build());
        Instant now = Instant.now();
        enrollWindow("expired", "T-OLD", now.minus(2, ChronoUnit.HOURS), now.minus(1, ChronoUnit.HOURS), null);
        h.engine.put("probe", Fixtures.good().build());

        VerificationRecord rec = verify("probe", null);

        assertThat(rec.decision()).isEqualTo(Decision.REJECT);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.NO_MATCH);
        assertThat(rec.candidateEnrollmentId()).isNull();
        assertThat(rec.score()).isNull();
        assertThat(rec.secondScore()).isNull();
        assertThat(rec.configuredMode()).isEqualTo(Mode.ONE_TO_N);
        assertThat(rec.effectiveMode()).isEqualTo(Mode.ONE_TO_N);
        assertThat(rec.acceptThreshold()).isEqualTo(0.50);
        assertThat(rec.reviewThreshold()).isEqualTo(0.35);
        assertThat(rec.marginThreshold()).isEqualTo(0.08);
        assertThat(h.store.state().getVerifications()).containsExactly(rec);
    }

    // ------------------------------------------------------------------ AUTO

    @Test
    void autoWithTicketUsesOneToOneAndNeverFallsBackToOneToN() {
        setMode(Mode.AUTO);
        h.engine.put("A", Fixtures.good().build());
        EnrollmentResponse a = enroll("A", "T-A");

        // A wrong ticket must reject, even though the face matches A in the 1:N pool.
        VerificationRecord unknown = verify("A", "T-UNKNOWN");
        assertThat(unknown.configuredMode()).isEqualTo(Mode.AUTO);
        assertThat(unknown.effectiveMode()).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(unknown.decision()).isEqualTo(Decision.REJECT);
        assertThat(unknown.reasonCode()).isEqualTo(ReasonCode.TICKET_NOT_ENROLLED);
        assertThat(unknown.candidateEnrollmentId()).isNull();
        assertThat(unknown.score()).isNull();
        assertThat(unknown.acceptThreshold()).isEqualTo(0.40);
        assertThat(unknown.reviewThreshold()).isEqualTo(0.30);
        assertThat(unknown.marginThreshold()).isNull();
        assertThat(enrollmentByTicket("T-A").getEntriesUsed()).isZero();

        VerificationRecord pass = verify("A", "T-A");
        assertThat(pass.configuredMode()).isEqualTo(Mode.AUTO);
        assertThat(pass.effectiveMode()).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(pass.decision()).isEqualTo(Decision.PASS);
        assertThat(pass.reasonCode()).isEqualTo(ReasonCode.MATCH);
        assertThat(pass.candidateEnrollmentId()).isEqualTo(a.enrollmentId());
        assertThat(enrollmentByTicket("T-A").getEntriesUsed()).isEqualTo(1);
    }

    @Test
    void autoWithoutTicketUsesOneToNFaceSearch() {
        setMode(Mode.AUTO);
        h.engine.put("A", Fixtures.good().build());
        EnrollmentResponse a = enroll("A", "T-A");

        VerificationRecord rec = verify("A", "   ");

        assertThat(rec.configuredMode()).isEqualTo(Mode.AUTO);
        assertThat(rec.effectiveMode()).isEqualTo(Mode.ONE_TO_N);
        assertThat(rec.decision()).isEqualTo(Decision.PASS);
        assertThat(rec.reasonCode()).isEqualTo(ReasonCode.MATCH);
        assertThat(rec.ticketCode()).isNull();
        assertThat(rec.candidateEnrollmentId()).isEqualTo(a.enrollmentId());
        assertThat(rec.score()).isCloseTo(1.0, within(1e-9));
        assertThat(rec.secondScore()).isNull();
        assertThat(rec.acceptThreshold()).isEqualTo(0.50);
        assertThat(rec.reviewThreshold()).isEqualTo(0.35);
        assertThat(rec.marginThreshold()).isEqualTo(0.08);
        assertThat(enrollmentByTicket("T-A").getEntriesUsed()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ config / audit

    @Test
    void configUpdatesMergePartiallyIncrementVersionAndAppendAudit() {
        GateConfig initial = h.configService.getConfig();
        assertThat(initial.version()).isEqualTo(1);
        assertThat(initial.updatedBy()).isEqualTo("system");
        assertThat(initial.mode()).isEqualTo(Mode.ONE_TO_ONE);
        assertThat(initial.thresholds()).isEqualTo(Thresholds.defaults());
        assertThat(initial.updatedAt()).isNotNull();
        assertThat(h.configService.listAudits(50)).isEmpty();

        GateConfig afterMode = updateConfig("{\"mode\":\"AUTO\"}");
        assertThat(afterMode.mode()).isEqualTo(Mode.AUTO);
        assertThat(afterMode.version()).isEqualTo(2);
        assertThat(afterMode.updatedBy()).isEqualTo("admin");
        assertThat(afterMode.updatedAt()).isAfterOrEqualTo(initial.updatedAt());
        assertThat(afterMode.thresholds()).isEqualTo(initial.thresholds());
        List<AuditLog> audits = h.configService.listAudits(50);
        assertThat(audits).hasSize(1);
        assertThat(audits.get(0).id()).startsWith("aud_");
        assertThat(audits.get(0).at()).isEqualTo(afterMode.updatedAt());
        assertThat(audits.get(0).action()).isEqualTo(AuditAction.CONFIG_UPDATED);
        assertThat(audits.get(0).message()).isEqualTo("模式由 ONE_TO_ONE 切换为 AUTO");

        GateConfig afterThresholds = updateConfig(
                "{\"thresholds\":{\"oneToNAccept\":0.6,\"oneToNMargin\":0.1}}");
        assertThat(afterThresholds.version()).isEqualTo(3);
        assertThat(afterThresholds.mode()).isEqualTo(Mode.AUTO);
        assertThat(afterThresholds.thresholds())
                .isEqualTo(new Thresholds(0.40, 0.30, 0.60, 0.35, 0.10));
        assertThat(h.configService.listAudits(50)).hasSize(2);
        String thresholdMessage = h.configService.listAudits(50).get(0).message();
        assertThat(thresholdMessage).contains("oneToNAccept").contains("oneToNMargin")
                .contains("0.5").contains("0.6");

        // Even a no-change PUT increments version and writes one audit entry (A-7).
        GateConfig noOp = updateConfig("{\"mode\":\"AUTO\"}");
        assertThat(noOp.version()).isEqualTo(4);
        assertThat(h.configService.listAudits(50)).hasSize(3);
        assertThat(h.configService.listAudits(50).get(0).message()).contains("无实际变化");

        // Audit list is newest first and honours limit.
        List<AuditLog> newestTwo = h.configService.listAudits(2);
        assertThat(newestTwo).hasSize(2);
        assertThat(newestTwo.get(0).message()).contains("无实际变化");
        assertThat(newestTwo.get(1).at()).isEqualTo(afterThresholds.updatedAt());
        expectApi(400, "VALIDATION_ERROR", () -> h.configService.listAudits(0));
        expectApi(400, "VALIDATION_ERROR", () -> h.configService.listAudits(501));

        // Reloading from disk keeps the updated config and audit trail.
        AppProperties properties = new AppProperties();
        properties.setStateFile(h.stateFile.toString());
        StateStore reloaded = new StateStore(properties, h.mapper);
        assertThat(reloaded.state().getConfig()).isEqualTo(noOp);
        assertThat(reloaded.state().getAudits()).hasSize(3);
    }

    @Test
    void configUpdateRejectsInvalidPayloadsWithoutChangingState() {
        List<String> invalid = List.of(
                "{}",
                "{\"thresholds\":{}}",
                "{\"mode\":\"BOGUS\"}",
                "{\"mode\":null}",
                "{\"thresholds\":null}",
                "{\"unknownField\":1}",
                "{\"thresholds\":{\"unknownThreshold\":0.5}}",
                "{\"thresholds\":{\"oneToOneAccept\":0.2}}",
                "{\"thresholds\":{\"oneToNAccept\":0.3}}",
                "{\"thresholds\":{\"oneToNMargin\":0}}",
                "{\"thresholds\":{\"oneToNMargin\":1.1}}",
                "{\"thresholds\":{\"oneToOneAccept\":1.1}}",
                "{\"thresholds\":{\"oneToOneAccept\":\"0.5\"}}",
                "{\"thresholds\":{\"oneToOneAccept\":null}}",
                "[]",
                "null"
        );
        for (String json : invalid) {
            expectApi(400, "VALIDATION_ERROR", () -> updateConfig(json));
            GateConfig current = h.configService.getConfig();
            assertThat(current.version()).as("after invalid payload %s", json).isEqualTo(1);
            assertThat(current.mode()).isEqualTo(Mode.ONE_TO_ONE);
            assertThat(current.thresholds()).isEqualTo(Thresholds.defaults());
            assertThat(h.configService.listAudits(50)).isEmpty();
        }
        expectApi(400, "VALIDATION_ERROR", () -> h.configService.updateConfig(null));
        assertThat(h.configService.getConfig().version()).isEqualTo(1);
    }

    @Test
    void configUpdateAcceptsValidBoundaryThresholds() {
        GateConfig updated = updateConfig("{\"thresholds\":{"
                + "\"oneToOneAccept\":1.0,\"oneToOneReview\":0.0,"
                + "\"oneToNAccept\":1.0,\"oneToNReview\":0.0,\"oneToNMargin\":1.0}}");
        assertThat(updated.version()).isEqualTo(2);
        assertThat(updated.thresholds())
                .isEqualTo(new Thresholds(1.0, 0.0, 1.0, 0.0, 1.0));
        assertThat(h.configService.listAudits(50)).hasSize(1);
    }

    // ------------------------------------------------------------------ lists / persistence

    @Test
    void verificationListIsNewestFirstAndValidatesLimit() {
        h.engine.putGood("face");
        enroll("face", "T-LIST");
        VerificationRecord pass = verify("face", "T-LIST");
        assertThat(pass.decision()).isEqualTo(Decision.PASS);
        VerificationRecord exhausted1 = verify("face", "T-LIST");
        VerificationRecord exhausted2 = verify("face", "T-LIST");

        List<VerificationRecord> all = h.verificationService.listVerifications(50);
        assertThat(all).extracting(VerificationRecord::recordId)
                .containsExactly(exhausted2.recordId(), exhausted1.recordId(), pass.recordId());
        List<VerificationRecord> newestTwo = h.verificationService.listVerifications(2);
        assertThat(newestTwo).extracting(VerificationRecord::recordId)
                .containsExactly(exhausted2.recordId(), exhausted1.recordId());
        assertThat(h.verificationService.listVerifications(1)).hasSize(1);

        expectApi(400, "VALIDATION_ERROR", () -> h.verificationService.listVerifications(0));
        expectApi(400, "VALIDATION_ERROR", () -> h.verificationService.listVerifications(501));
    }

    @Test
    void failedPersistenceRollsBackCountAndVerificationRecord() {
        h.engine.putGood("face");
        EnrollmentResponse enrolled = enroll("face", "T-ROLLBACK");
        h.engine.put("probe", Fixtures.good().embedding(Fixtures.embeddingForCosine(0.8)).build());

        AppProperties properties = new AppProperties();
        properties.setStateFile(h.stateFile.toString());
        FailingSaveStore failingStore = new FailingSaveStore(properties, h.mapper);
        VerificationService failingService = new VerificationService(
                failingStore, h.engine, h.qualityService);

        assertThat(catchThrowable(() -> failingService.verify(
                StubFaceEngine.image("probe"), "T-ROLLBACK", null)))
                .isInstanceOf(IllegalStateException.class);

        // The in-memory transaction was rolled back: no count bump, no verification record.
        assertThat(failingStore.state().getEnrollments().get(0).getEntriesUsed()).isZero();
        assertThat(failingStore.state().getVerifications()).isEmpty();
        // The on-disk state is unchanged as well.
        StateStore reloaded = new StateStore(properties, h.mapper);
        assertThat(reloaded.state().getEnrollments().get(0).getEntriesUsed()).isZero();
        assertThat(reloaded.state().getVerifications()).isEmpty();
        assertThat(h.store.state().getEnrollments().get(0).getEnrollmentId())
                .isEqualTo(enrolled.enrollmentId());
    }

    private static final class FailingSaveStore extends StateStore {
        FailingSaveStore(AppProperties properties, ObjectMapper mapper) {
            super(properties, mapper);
        }

        @Override
        public synchronized void save() {
            throw new IllegalStateException("simulated persistence failure");
        }
    }
}
