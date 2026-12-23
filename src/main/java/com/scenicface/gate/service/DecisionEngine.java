package com.scenicface.gate.service;

import com.scenicface.gate.model.Decision;
import com.scenicface.gate.model.Mode;
import com.scenicface.gate.model.ReasonCode;
import com.scenicface.gate.model.Thresholds;

/**
 * Pure decision rules (contract section 4.1 / 4.2). No storage side effects here.
 */
public final class DecisionEngine {

    private DecisionEngine() {
    }

    /** Resolve the effective mode from the configured mode and the normalized (trimmed) ticket code. */
    public static Mode resolveEffectiveMode(Mode configuredMode, String normalizedTicketCode) {
        if (configuredMode == null) {
            throw new IllegalArgumentException("configuredMode must not be null");
        }
        return switch (configuredMode) {
            case ONE_TO_ONE -> Mode.ONE_TO_ONE;
            case ONE_TO_N -> Mode.ONE_TO_N;
            case AUTO -> (normalizedTicketCode == null || normalizedTicketCode.isBlank())
                    ? Mode.ONE_TO_N : Mode.ONE_TO_ONE;
        };
    }

    /**
     * Cosine similarity = dot(a,b) / (||a|| * ||b||).
     * Returns 0.0 when either vector has zero norm (a zero vector is never a match).
     * Throws IllegalArgumentException for null/mismatched/non-finite vectors.
     */
    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null) {
            throw new IllegalArgumentException("embedding must not be null");
        }
        if (a.length == 0 || a.length != b.length) {
            throw new IllegalArgumentException("embedding dimensions do not match");
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            float x = a[i];
            float y = b[i];
            if (!Float.isFinite(x) || !Float.isFinite(y)) {
                throw new IllegalArgumentException("embedding contains a non-finite value");
            }
            double dx = x;
            double dy = y;
            dot += dx * dy;
            normA += dx * dx;
            normB += dy * dy;
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        double similarity = dot / (Math.sqrt(normA) * Math.sqrt(normB));
        // Guard against tiny floating-point excursions outside [-1, 1].
        if (similarity > 1.0) {
            similarity = 1.0;
        } else if (similarity < -1.0) {
            similarity = -1.0;
        }
        return similarity;
    }

    /** Result of applying one threshold band: decision + reason + operator message. */
    public record DecisionResult(Decision decision, ReasonCode reasonCode, String message) {
    }

    /** 1:1: accept >= threshold => PASS; review band => MANUAL_REVIEW; otherwise REJECT. */
    public static DecisionResult decideOneToOne(double score, Thresholds thresholds) {
        if (score >= thresholds.oneToOneAccept()) {
            return result(Decision.PASS, ReasonCode.MATCH);
        }
        if (score >= thresholds.oneToOneReview()) {
            return result(Decision.MANUAL_REVIEW, ReasonCode.REVIEW_BAND);
        }
        return result(Decision.REJECT, ReasonCode.NO_MATCH);
    }

    /**
     * 1:N: only the best and second-best scores are needed. A missing second candidate
     * satisfies the margin rule. Ties at the top therefore fail the margin check and go to review.
     */
    public static DecisionResult decideOneToN(double bestScore, Double secondScore, Thresholds thresholds) {
        if (bestScore >= thresholds.oneToNAccept()) {
            if (secondScore == null || bestScore - secondScore >= thresholds.oneToNMargin()) {
                return result(Decision.PASS, ReasonCode.MATCH);
            }
            return result(Decision.MANUAL_REVIEW, ReasonCode.MARGIN_TOO_SMALL);
        }
        if (bestScore >= thresholds.oneToNReview()) {
            return result(Decision.MANUAL_REVIEW, ReasonCode.REVIEW_BAND);
        }
        return result(Decision.REJECT, ReasonCode.NO_MATCH);
    }

    private static DecisionResult result(Decision decision, ReasonCode reasonCode) {
        return new DecisionResult(decision, reasonCode, messageFor(reasonCode));
    }

    /** Operator-facing Chinese message per reason code. Clients must branch on the code, not this text. */
    public static String messageFor(ReasonCode code) {
        return switch (code) {
            case MATCH -> "比对通过，请通行";
            case REVIEW_BAND -> "相似度处于复核区间，请转人工复核";
            case MARGIN_TOO_SMALL -> "最高相似度与次高过于接近，请转人工复核";
            case NO_MATCH -> "人脸比对未通过，禁止通行";
            case QUALITY_REJECTED -> "抓拍照片质量不符合要求，请按提示重新采集";
            case TICKET_REQUIRED -> "缺少票码，请提供票码后进行 1:1 核验";
            case TICKET_NOT_ENROLLED -> "该票码尚未建档，无法通行";
            case TICKET_NOT_YET_VALID -> "该票尚未到生效时间，无法通行";
            case TICKET_EXPIRED -> "该票已过期，无法通行";
            case TICKET_EXHAUSTED -> "该票可用次数已用尽，无法通行";
        };
    }
}
