package com.scenicface.gate.service;

/** Small text-normalization helpers shared by the services (trim, blank => null). */
final class Texts {

    private Texts() {
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
