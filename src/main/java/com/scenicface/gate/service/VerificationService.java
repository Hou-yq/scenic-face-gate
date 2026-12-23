package com.scenicface.gate.service;

import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.face.FaceEngine;
import com.scenicface.gate.face.FaceEngineException;
import com.scenicface.gate.model.Decision;
import com.scenicface.gate.model.Enrollment;
import com.scenicface.gate.model.EnrollmentStatus;
import com.scenicface.gate.model.GateConfig;
import com.scenicface.gate.model.Mode;
import com.scenicface.gate.model.QualityReport;
import com.scenicface.gate.model.QualityStage;
import com.scenicface.gate.model.ReasonCode;
import com.scenicface.gate.model.StateData;
import com.scenicface.gate.model.Thresholds;
import com.scenicface.gate.model.VerificationRecord;
import com.scenicface.gate.store.StateStore;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Gate verification use case (contract section 4.2).
 *
 * <p>Order: CAPTURE quality gate -> resolve effective mode -> 1:1 ticket checks or 1:N
 * eligible-pool search -> thresholds/margin -> only PASS increments entriesUsed.
 * Every valid call writes exactly one VerificationRecord, including quality rejections.
 * The whole flow runs in one {@link StateStore#transaction}: one consistent config/now snapshot,
 * and PASS is returned only after the increment and record have been persisted.</p>
 */
@Service
public class VerificationService {

    private static final int MAX_LIMIT = 500;

    private final StateStore store;
    private final FaceEngine faceEngine;
    private final QualityService qualityService;

    public VerificationService(StateStore store, FaceEngine faceEngine, QualityService qualityService) {
        this.store = store;
        this.faceEngine = faceEngine;
        this.qualityService = qualityService;
    }

    /** POST /api/verifications. */
    public VerificationRecord verify(byte[] imageBytes, String ticketCodeRaw, String gateIdRaw) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw ApiException.imageRequired("请上传抓拍人脸照片（image）");
        }
        long startedNanos = System.nanoTime();
        return store.transaction(() -> verifyLocked(imageBytes, ticketCodeRaw, gateIdRaw, startedNanos));
    }

    private VerificationRecord verifyLocked(byte[] imageBytes, String ticketCodeRaw, String gateIdRaw,
                                            long startedNanos) {
        StateData state = store.state();
        GateConfig config = state.getConfig();
        Mode configuredMode = config.mode();
        Thresholds thresholds = config.thresholds();

        String ticketCode = Texts.trimToNull(ticketCodeRaw);
        String gateId = Texts.trimToNull(gateIdRaw);
        if (gateId == null) {
            gateId = "GATE-001";
        }

        Mode effectiveMode = DecisionEngine.resolveEffectiveMode(configuredMode, ticketCode);
        double acceptThreshold = effectiveMode == Mode.ONE_TO_ONE
                ? thresholds.oneToOneAccept() : thresholds.oneToNAccept();
        double reviewThreshold = effectiveMode == Mode.ONE_TO_ONE
                ? thresholds.oneToOneReview() : thresholds.oneToNReview();
        Double marginThreshold = effectiveMode == Mode.ONE_TO_N ? thresholds.oneToNMargin() : null;

        // One time point for all validity checks of this verification.
        Instant now = Instant.now();

        FaceAnalysis analysis = null;
        try {
            analysis = faceEngine.analyze(imageBytes);
        } catch (FaceEngineException e) {
            if (!QualityService.ISSUE_IMAGE_UNREADABLE.equals(e.getCode())) {
                throw e;
            }
            // A-1: undecodable image is a CAPTURE quality failure, recorded as REJECT/QUALITY_REJECTED.
        }
        QualityReport quality = analysis == null
                ? qualityService.assessUnreadable(QualityStage.CAPTURE)
                : qualityService.assess(imageBytes, analysis, QualityStage.CAPTURE);

        Decision decision;
        ReasonCode reasonCode;
        String candidateEnrollmentId = null;
        Double score = null;
        Double secondScore = null;
        Enrollment hit = null;

        if (!quality.passed()) {
            decision = Decision.REJECT;
            reasonCode = ReasonCode.QUALITY_REJECTED;
        } else if (effectiveMode == Mode.ONE_TO_ONE) {
            if (ticketCode == null) {
                decision = Decision.REJECT;
                reasonCode = ReasonCode.TICKET_REQUIRED;
            } else {
                Enrollment enrollment = EnrollmentLookup.findActiveByTicket(state.getEnrollments(), ticketCode);
                if (enrollment == null) {
                    decision = Decision.REJECT;
                    reasonCode = ReasonCode.TICKET_NOT_ENROLLED;
                } else {
                    // A-3: the found ACTIVE enrollment is reported as candidate on validity/exhaustion rejections.
                    candidateEnrollmentId = enrollment.getEnrollmentId();
                    if (now.isBefore(enrollment.getValidFrom())) {
                        decision = Decision.REJECT;
                        reasonCode = ReasonCode.TICKET_NOT_YET_VALID;
                    } else if (now.isAfter(enrollment.getValidTo())) {
                        decision = Decision.REJECT;
                        reasonCode = ReasonCode.TICKET_EXPIRED;
                    } else if (enrollment.getEntriesUsed() >= enrollment.getMaxEntries()) {
                        decision = Decision.REJECT;
                        reasonCode = ReasonCode.TICKET_EXHAUSTED;
                    } else {
                        double similarity = DecisionEngine.cosine(analysis.embedding(), enrollment.getEmbedding());
                        score = similarity;
                        DecisionEngine.DecisionResult result = DecisionEngine.decideOneToOne(similarity, thresholds);
                        decision = result.decision();
                        reasonCode = result.reasonCode();
                        if (decision == Decision.PASS) {
                            hit = enrollment;
                        }
                    }
                }
            }
        } else {
            // ONE_TO_N: search only the eligible pool (ACTIVE, within validity, entries remaining).
            List<Scored> pool = new ArrayList<>();
            for (Enrollment enrollment : state.getEnrollments()) {
                boolean eligible = enrollment.getStatus() == EnrollmentStatus.ACTIVE
                        && !now.isBefore(enrollment.getValidFrom())
                        && !now.isAfter(enrollment.getValidTo())
                        && enrollment.getEntriesUsed() < enrollment.getMaxEntries();
                if (eligible) {
                    double similarity = DecisionEngine.cosine(analysis.embedding(), enrollment.getEmbedding());
                    pool.add(new Scored(enrollment, similarity));
                }
            }
            if (pool.isEmpty()) {
                decision = Decision.REJECT;
                reasonCode = ReasonCode.NO_MATCH;
            } else {
                // A-11: score desc, then createdAt asc, then enrollmentId asc for deterministic ties.
                pool.sort(VerificationService::compareScored);
                Scored best = pool.get(0);
                Scored second = pool.size() > 1 ? pool.get(1) : null;
                candidateEnrollmentId = best.enrollment().getEnrollmentId();
                score = best.score();
                secondScore = second == null ? null : second.score();
                DecisionEngine.DecisionResult result = DecisionEngine.decideOneToN(best.score(), secondScore, thresholds);
                decision = result.decision();
                reasonCode = result.reasonCode();
                if (decision == Decision.PASS) {
                    hit = best.enrollment();
                }
            }
        }

        if (decision == Decision.PASS) {
            if (hit == null) {
                throw new IllegalStateException("PASS decision without a matched enrollment");
            }
            // Mutate only in memory here; the enclosing transaction rolls this back if save() fails.
            hit.setEntriesUsed(hit.getEntriesUsed() + 1);
        } else if (hit != null) {
            throw new IllegalStateException("non-PASS decision must not carry an increment target");
        }

        long elapsedNanos = System.nanoTime() - startedNanos;
        int latencyMs = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, elapsedNanos / 1_000_000L));

        String message = reasonCode == ReasonCode.QUALITY_REJECTED && !quality.issues().isEmpty()
                ? "抓拍照片质量不符合要求：" + quality.issues().get(0).message()
                : DecisionEngine.messageFor(reasonCode);

        VerificationRecord record = new VerificationRecord(
                "ver_" + randomId(),
                decision,
                reasonCode,
                message,
                configuredMode,
                effectiveMode,
                gateId,
                ticketCode,
                candidateEnrollmentId,
                score,
                secondScore,
                acceptThreshold,
                reviewThreshold,
                marginThreshold,
                quality,
                false,
                latencyMs,
                Instant.now()
        );

        state.getVerifications().add(record);
        store.save();
        return record;
    }

    private static int compareScored(Scored left, Scored right) {
        int byScore = Double.compare(right.score(), left.score());
        if (byScore != 0) {
            return byScore;
        }
        int byCreatedAt = left.enrollment().getCreatedAt().compareTo(right.enrollment().getCreatedAt());
        if (byCreatedAt != 0) {
            return byCreatedAt;
        }
        return left.enrollment().getEnrollmentId().compareTo(right.enrollment().getEnrollmentId());
    }

    /** GET /api/verifications?limit=50: newest createdAt first, tie => latest inserted first. */
    public List<VerificationRecord> listVerifications(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw ApiException.validation("limit 必须是 1..500 的整数");
        }
        return store.read(() -> {
            StateData state = store.state();
            List<VerificationRecord> sorted = new ArrayList<>(state.getVerifications());
            Collections.reverse(sorted);
            sorted.sort(Comparator.comparing(VerificationRecord::createdAt).reversed());
            int end = Math.min(limit, sorted.size());
            return new ArrayList<>(sorted.subList(0, end));
        });
    }

    private static String randomId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private record Scored(Enrollment enrollment, double score) {
    }
}
