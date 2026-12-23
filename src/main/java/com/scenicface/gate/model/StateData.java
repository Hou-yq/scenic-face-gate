package com.scenicface.gate.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Root of the JSON state file. schemaVersion is informational for the prototype.
 * enrollment.embedding and consent fields live only here, never in API projections.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class StateData {

    private int schemaVersion = 1;
    private List<Enrollment> enrollments = new ArrayList<>();
    private GateConfig config;
    private List<AuditLog> audits = new ArrayList<>();
    private List<VerificationRecord> verifications = new ArrayList<>();

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(int schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public List<Enrollment> getEnrollments() {
        return enrollments;
    }

    public void setEnrollments(List<Enrollment> enrollments) {
        this.enrollments = enrollments;
    }

    public GateConfig getConfig() {
        return config;
    }

    public void setConfig(GateConfig config) {
        this.config = config;
    }

    public List<AuditLog> getAudits() {
        return audits;
    }

    public void setAudits(List<AuditLog> audits) {
        this.audits = audits;
    }

    public List<VerificationRecord> getVerifications() {
        return verifications;
    }

    public void setVerifications(List<VerificationRecord> verifications) {
        this.verifications = verifications;
    }
}
