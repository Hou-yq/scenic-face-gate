package com.scenicface.gate.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.scenicface.gate.config.AppProperties;
import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.service.ConfigService;
import com.scenicface.gate.service.EnrollmentService;
import com.scenicface.gate.service.QualityService;
import com.scenicface.gate.service.VerificationService;
import com.scenicface.gate.store.StateStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.stream.Stream;

/** Builds the real services over a fresh state file and a stub engine, without a Spring context. */
public class FlowHarness {

    public final Path stateFile;
    public final ObjectMapper mapper;
    public final StubFaceEngine engine;
    public final QualityService qualityService;
    public final StateStore store;
    public final EnrollmentService enrollmentService;
    public final VerificationService verificationService;
    public final ConfigService configService;

    public FlowHarness(Path stateFile) {
        this.stateFile = stateFile;
        this.mapper = newMapper();
        AppProperties appProperties = new AppProperties();
        appProperties.setStateFile(stateFile.toString());
        appProperties.setModelsDir("unused-in-tests");
        this.engine = new StubFaceEngine();
        this.qualityService = new QualityService(new QualityProperties());
        this.store = new StateStore(appProperties, mapper);
        this.enrollmentService = new EnrollmentService(store, engine, qualityService);
        this.verificationService = new VerificationService(store, engine, qualityService);
        this.configService = new ConfigService(store);
    }

    public static ObjectMapper newMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        return mapper;
    }

    /** Fresh state under target/ (never the system temp directory). */
    public static FlowHarness fresh() {
        Path dir = Path.of("target", "gate-test-state", UUID.randomUUID().toString());
        return new FlowHarness(dir.resolve("state.json"));
    }

    /** Best-effort cleanup of a harness directory after a test. */
    public void cleanup() {
        Path dir = stateFile.getParent();
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // test cleanup only
                }
            });
        } catch (IOException ignored) {
            // test cleanup only
        }
    }
}
