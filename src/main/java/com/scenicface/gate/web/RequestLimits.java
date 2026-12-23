package com.scenicface.gate.web;

import com.scenicface.gate.service.ApiException;

/** Parses the optional ?limit= query parameter: default 50, integer 1..500, else 400 VALIDATION_ERROR. */
final class RequestLimits {

    static final int DEFAULT_LIMIT = 50;
    static final int MAX_LIMIT = 500;

    private RequestLimits() {
    }

    static int parse(String raw) {
        if (raw == null) {
            return DEFAULT_LIMIT;
        }
        int limit;
        try {
            limit = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw invalid();
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw invalid();
        }
        return limit;
    }

    private static ApiException invalid() {
        return ApiException.validation("limit 必须是 1..500 的整数");
    }
}
