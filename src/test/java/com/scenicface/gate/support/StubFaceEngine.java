package com.scenicface.gate.support;

import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.face.FaceEngine;
import com.scenicface.gate.face.FaceEngineException;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Test double keyed by the UTF-8 text of the uploaded bytes. No OpenCV native library is touched.
 */
public class StubFaceEngine implements FaceEngine {

    private final Map<String, FaceAnalysis> analyses = new HashMap<>();
    private final Map<String, String> failureCodes = new HashMap<>();

    public static byte[] image(String key) {
        return key.getBytes(StandardCharsets.UTF_8);
    }

    public StubFaceEngine put(String key, FaceAnalysis analysis) {
        analyses.put(key, analysis);
        return this;
    }

    public StubFaceEngine putGood(String key) {
        analyses.put(key, Fixtures.good().build());
        return this;
    }

    public StubFaceEngine putUnreadable(String key) {
        failureCodes.put(key, "IMAGE_UNREADABLE");
        return this;
    }

    public StubFaceEngine putFailure(String key, String code) {
        failureCodes.put(key, code);
        return this;
    }

    @Override
    public FaceAnalysis analyze(byte[] imageBytes) {
        String key = imageBytes == null ? null : new String(imageBytes, StandardCharsets.UTF_8);
        String failureCode = failureCodes.get(key);
        if (failureCode != null) {
            throw new FaceEngineException(failureCode, "stub failure " + failureCode);
        }
        FaceAnalysis analysis = analyses.get(key);
        if (analysis == null) {
            throw new AssertionError("StubFaceEngine has no analysis registered for image key: " + key);
        }
        return analysis;
    }

    @Override
    public String modelVersion() {
        return Fixtures.MODEL_VERSION;
    }
}
