package com.scenicface.gate.service;

/**
 * Business/validation error carrying the HTTP status and the contract error code.
 * The global exception handler renders it as {"error":{"code","message"}}.
 */
public class ApiException extends RuntimeException {

    private final int status;
    private final String code;

    public ApiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public static ApiException validation(String message) {
        return new ApiException(400, "VALIDATION_ERROR", message);
    }

    public static ApiException consentRequired() {
        return new ApiException(400, "CONSENT_REQUIRED", "必须同意告知后才能提交");
    }

    public static ApiException imageRequired(String message) {
        return new ApiException(400, "IMAGE_REQUIRED", message);
    }

    public static ApiException ticketAlreadyEnrolled() {
        return new ApiException(409, "TICKET_ALREADY_ENROLLED",
                "该票码已有生效中的建档，如需重新建档请先撤销原建档");
    }

    public static ApiException enrollmentNotFound() {
        return new ApiException(404, "ENROLLMENT_NOT_FOUND", "未找到该建档记录");
    }
}
