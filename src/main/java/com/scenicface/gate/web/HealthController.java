package com.scenicface.gate.web;

import com.scenicface.gate.face.FaceEngine;
import com.scenicface.gate.model.HealthResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
public class HealthController {

    private final FaceEngine faceEngine;

    public HealthController(FaceEngine faceEngine) {
        this.faceEngine = faceEngine;
    }

    @GetMapping("/api/health")
    public HealthResponse health() {
        return new HealthResponse(
                "UP",
                "scenic-face-gate",
                "0.1.0",
                "opencv-yunet-sface",
                faceEngine.modelVersion(),
                false,
                Instant.now()
        );
    }
}
