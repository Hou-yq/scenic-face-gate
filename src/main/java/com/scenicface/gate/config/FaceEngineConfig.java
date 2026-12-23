package com.scenicface.gate.config;

import com.scenicface.gate.face.FaceEngine;
import com.scenicface.gate.face.OpenCvFaceEngine;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

/**
 * Creates the single production FaceEngine bean. Tests replace it with a stub/mock
 * so that no OpenCV native library or model is loaded during unit tests.
 */
@Configuration
public class FaceEngineConfig {

    @Bean
    public FaceEngine faceEngine(AppProperties appProperties) {
        return new OpenCvFaceEngine(Path.of(appProperties.getModelsDir()));
    }
}
