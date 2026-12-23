package com.scenicface.gate.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;

/**
 * Internal enrollment record. It is persisted in state.json and never serialized directly by an API.
 * embedding is a biometric template and must not appear in HTTP responses or logs.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class Enrollment {

    private String enrollmentId;
    private String ticketCode;
    private EnrollmentStatus status;
    private Instant createdAt;
    private Instant validFrom;
    private Instant validTo;
    private int maxEntries;
    private int entriesUsed;
    private QualityReport quality;
    private String modelVersion;
    private float[] embedding;
    private String consentVersion;
    private Instant consentedAt;
    private Instant revokedAt;

    public String getEnrollmentId() {
        return enrollmentId;
    }

    public void setEnrollmentId(String enrollmentId) {
        this.enrollmentId = enrollmentId;
    }

    public String getTicketCode() {
        return ticketCode;
    }

    public void setTicketCode(String ticketCode) {
        this.ticketCode = ticketCode;
    }

    public EnrollmentStatus getStatus() {
        return status;
    }

    public void setStatus(EnrollmentStatus status) {
        this.status = status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getValidFrom() {
        return validFrom;
    }

    public void setValidFrom(Instant validFrom) {
        this.validFrom = validFrom;
    }

    public Instant getValidTo() {
        return validTo;
    }

    public void setValidTo(Instant validTo) {
        this.validTo = validTo;
    }

    public int getMaxEntries() {
        return maxEntries;
    }

    public void setMaxEntries(int maxEntries) {
        this.maxEntries = maxEntries;
    }

    public int getEntriesUsed() {
        return entriesUsed;
    }

    public void setEntriesUsed(int entriesUsed) {
        this.entriesUsed = entriesUsed;
    }

    public QualityReport getQuality() {
        return quality;
    }

    public void setQuality(QualityReport quality) {
        this.quality = quality;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public void setModelVersion(String modelVersion) {
        this.modelVersion = modelVersion;
    }

    public float[] getEmbedding() {
        return embedding;
    }

    public void setEmbedding(float[] embedding) {
        this.embedding = embedding;
    }

    public String getConsentVersion() {
        return consentVersion;
    }

    public void setConsentVersion(String consentVersion) {
        this.consentVersion = consentVersion;
    }

    public Instant getConsentedAt() {
        return consentedAt;
    }

    public void setConsentedAt(Instant consentedAt) {
        this.consentedAt = consentedAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public void setRevokedAt(Instant revokedAt) {
        this.revokedAt = revokedAt;
    }
}
