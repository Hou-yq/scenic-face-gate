package com.scenicface.gate.service;

import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.face.FaceEngine;
import com.scenicface.gate.face.FaceEngineException;
import com.scenicface.gate.model.Enrollment;
import com.scenicface.gate.model.EnrollmentDeleteResponse;
import com.scenicface.gate.model.EnrollmentListItem;
import com.scenicface.gate.model.EnrollmentResponse;
import com.scenicface.gate.model.EnrollmentStatus;
import com.scenicface.gate.model.QualityReport;
import com.scenicface.gate.model.QualityStage;
import com.scenicface.gate.model.StateData;
import com.scenicface.gate.store.StateStore;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Enrollment use cases: validate consent/fields, run the ENROLLMENT quality gate,
 * reject duplicate ACTIVE ticket codes after quality passes, and persist the enrollment.
 *
 * <p>All state access runs inside {@link StateStore#transaction} so every mutation is
 * serialized and rolled back if persistence fails. Raw image bytes are only passed to the
 * engine and are never stored or logged.</p>
 */
@Service
public class EnrollmentService {

    private final StateStore store;
    private final FaceEngine faceEngine;
    private final QualityService qualityService;

    public EnrollmentService(StateStore store, FaceEngine faceEngine, QualityService qualityService) {
        this.store = store;
        this.faceEngine = faceEngine;
        this.qualityService = qualityService;
    }

    /**
     * POST /api/enrollments.
     *
     * @param imageBytes        uploaded image bytes (already in memory; never persisted)
     * @param ticketCodeRaw     required ticket code
     * @param consentRaw        must be true (case-insensitive after trim)
     * @param consentVersionRaw optional consent version, default v1
     * @param validFromRaw      optional ISO-8601 instant, default now
     * @param validToRaw        optional ISO-8601 instant, default now + 24h
     * @param maxEntriesRaw     optional integer in 1..100, default 1
     */
    public EnrollmentResponse enroll(byte[] imageBytes, String ticketCodeRaw, String consentRaw,
                                     String consentVersionRaw, String validFromRaw, String validToRaw,
                                     String maxEntriesRaw) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw ApiException.imageRequired("请上传人脸照片（image）");
        }
        return store.transaction(() -> enrollLocked(imageBytes, ticketCodeRaw, consentRaw,
                consentVersionRaw, validFromRaw, validToRaw, maxEntriesRaw));
    }

    private EnrollmentResponse enrollLocked(byte[] imageBytes, String ticketCodeRaw, String consentRaw,
                                            String consentVersionRaw, String validFromRaw, String validToRaw,
                                            String maxEntriesRaw) {
        // A-10: consent check first, then the other field validations, then quality, then duplicate check.
        if (consentRaw == null || !"true".equalsIgnoreCase(consentRaw.trim())) {
            throw ApiException.consentRequired();
        }
        String ticketCode = Texts.trimToNull(ticketCodeRaw);
        if (ticketCode == null) {
            throw ApiException.validation("ticketCode 不能为空");
        }
        Instant now = Instant.now();
        Instant validFrom = parseInstant(validFromRaw, "validFrom");
        Instant validTo = parseInstant(validToRaw, "validTo");
        if (validFrom == null) {
            validFrom = now;
        }
        if (validTo == null) {
            validTo = now.plus(24, ChronoUnit.HOURS);
        }
        if (!validTo.isAfter(validFrom)) {
            throw ApiException.validation("validTo 必须晚于 validFrom");
        }
        int maxEntries = parseMaxEntries(maxEntriesRaw);
        String consentVersion = Texts.trimToNull(consentVersionRaw);
        if (consentVersion == null) {
            consentVersion = "v1";
        }

        String modelVersion = faceEngine.modelVersion();
        FaceAnalysis analysis = null;
        try {
            analysis = faceEngine.analyze(imageBytes);
        } catch (FaceEngineException e) {
            if (!QualityService.ISSUE_IMAGE_UNREADABLE.equals(e.getCode())) {
                throw e;
            }
            // A-1: image decode failure is a quality-gate failure, not an HTTP error.
        }
        QualityReport quality = analysis == null
                ? qualityService.assessUnreadable(QualityStage.ENROLLMENT)
                : qualityService.assess(imageBytes, analysis, QualityStage.ENROLLMENT);

        if (!quality.passed()) {
            String message = quality.issues().isEmpty()
                    ? "照片质量不符合要求，请重新拍摄上传"
                    : "照片质量不符合要求：" + quality.issues().get(0).message();
            return new EnrollmentResponse(false, null, ticketCode, message, quality,
                    validFrom, validTo, maxEntries, 0, modelVersion, null);
        }

        StateData state = store.state();
        if (EnrollmentLookup.findActiveByTicket(state.getEnrollments(), ticketCode) != null) {
            throw ApiException.ticketAlreadyEnrolled();
        }
        float[] embedding = analysis == null ? null : analysis.embedding();
        requireUsableEmbedding(embedding);

        Enrollment enrollment = new Enrollment();
        enrollment.setEnrollmentId("enr_" + randomId());
        enrollment.setTicketCode(ticketCode);
        enrollment.setStatus(EnrollmentStatus.ACTIVE);
        enrollment.setCreatedAt(now);
        enrollment.setValidFrom(validFrom);
        enrollment.setValidTo(validTo);
        enrollment.setMaxEntries(maxEntries);
        enrollment.setEntriesUsed(0);
        enrollment.setQuality(quality);
        enrollment.setModelVersion(modelVersion);
        enrollment.setEmbedding(embedding.clone());
        enrollment.setConsentVersion(consentVersion);
        enrollment.setConsentedAt(now);
        enrollment.setRevokedAt(null);

        state.getEnrollments().add(enrollment);
        store.save();

        return new EnrollmentResponse(true, enrollment.getEnrollmentId(), ticketCode,
                "照片质量符合要求，已建档", quality, validFrom, validTo, maxEntries, 0,
                modelVersion, now);
    }

    /** GET /api/enrollments: all enrollments (including REVOKED), newest createdAt first. */
    public List<EnrollmentListItem> listEnrollments() {
        return store.read(() -> {
            StateData state = store.state();
            List<Enrollment> sorted = new ArrayList<>(state.getEnrollments());
            // Reverse first so a stable sort puts later insertions first for equal createdAt values.
            Collections.reverse(sorted);
            sorted.sort(Comparator.comparing(Enrollment::getCreatedAt).reversed());
            List<EnrollmentListItem> items = new ArrayList<>(sorted.size());
            for (Enrollment e : sorted) {
                Double qualityScore = e.getQuality() == null ? null : e.getQuality().score();
                items.add(new EnrollmentListItem(
                        e.getEnrollmentId(),
                        e.getTicketCode(),
                        e.getStatus(),
                        e.getCreatedAt(),
                        e.getValidFrom(),
                        e.getValidTo(),
                        e.getMaxEntries(),
                        e.getEntriesUsed(),
                        qualityScore,
                        e.getModelVersion()
                ));
            }
            return items;
        });
    }

    /** DELETE /api/enrollments/{enrollmentId}: soft-revoke; repeated DELETE is idempotent. */
    public EnrollmentDeleteResponse deleteEnrollment(String enrollmentId) {
        return store.transaction(() -> {
            StateData state = store.state();
            Enrollment target = null;
            for (Enrollment e : state.getEnrollments()) {
                if (e.getEnrollmentId().equals(enrollmentId)) {
                    target = e;
                    break;
                }
            }
            if (target == null) {
                throw ApiException.enrollmentNotFound();
            }
            if (target.getStatus() != EnrollmentStatus.REVOKED) {
                target.setStatus(EnrollmentStatus.REVOKED);
                target.setRevokedAt(Instant.now());
                store.save();
            }
            return new EnrollmentDeleteResponse(true, enrollmentId);
        });
    }

    private static void requireUsableEmbedding(float[] embedding) {
        if (embedding == null || embedding.length == 0) {
            throw new IllegalStateException("face embedding missing after a passed quality check");
        }
        for (float v : embedding) {
            if (!Float.isFinite(v)) {
                throw new IllegalStateException("face embedding contains a non-finite value");
            }
        }
    }

    private static int parseMaxEntries(String raw) {
        String value = Texts.trimToNull(raw);
        if (value == null) {
            return 1;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw ApiException.validation("maxEntries 必须是 1 到 100 的整数");
        }
        if (parsed < 1 || parsed > 100) {
            throw ApiException.validation("maxEntries 必须是 1 到 100 的整数");
        }
        return parsed;
    }

    private static Instant parseInstant(String raw, String field) {
        String value = Texts.trimToNull(raw);
        if (value == null) {
            return null;
        }
        try {
            try {
                return Instant.parse(value);
            } catch (DateTimeParseException ignored) {
                return OffsetDateTime.parse(value).toInstant();
            }
        } catch (DateTimeParseException e) {
            throw ApiException.validation(field + " 必须是 ISO-8601 时间点，例如 2026-12-23T01:30:00Z");
        }
    }

    private static String randomId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
