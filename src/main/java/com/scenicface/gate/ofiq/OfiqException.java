package com.scenicface.gate.ofiq;

/**
 * Raised when OFIQ cannot be run or its output is missing, malformed or untrustworthy.
 * The web layer maps this to HTTP 500 INTERNAL_ERROR. There is deliberately no silent
 * fallback to the heuristic quality gate: a failed OFIQ run is an integration failure, not
 * a photo-quality failure.
 */
public class OfiqException extends RuntimeException {

    public OfiqException(String message) {
        super(message);
    }

    public OfiqException(String message, Throwable cause) {
        super(message, cause);
    }
}
