package com.scenicface.gate.face;

public class FaceEngineException extends RuntimeException {
    private final String code;

    public FaceEngineException(String code, String message) {
        super(message);
        this.code = code;
    }

    public FaceEngineException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
