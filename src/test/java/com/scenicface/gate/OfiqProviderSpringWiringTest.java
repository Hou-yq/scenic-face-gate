package com.scenicface.gate;

import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.face.FaceEngine;
import com.scenicface.gate.ofiq.OfiqClient;
import com.scenicface.gate.ofiq.OfiqException;
import com.scenicface.gate.ofiq.OfiqResult;
import com.scenicface.gate.service.QualityService;
import com.scenicface.gate.support.Fixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Spring wiring for the default application.yml provider (ofiq). FaceEngine and OfiqClient are
 * mocked so this context needs no OpenCV native code and no 6s OFIQ subprocess.
 */
@SpringBootTest(properties = "app.quality.provider=ofiq")
@AutoConfigureMockMvc
class OfiqProviderSpringWiringTest {

    private static final Path STATE_FILE = Path.of("target",
            "ofiq-spring-context-test-state-" + UUID.randomUUID() + ".json");

    @DynamicPropertySource
    static void stateFile(DynamicPropertyRegistry registry) {
        registry.add("app.state-file", STATE_FILE::toString);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private QualityProperties qualityProperties;

    @Autowired
    private QualityService qualityService;

    @MockitoBean
    private FaceEngine faceEngine;

    @MockitoBean
    private OfiqClient ofiqClient;

    private static OfiqResult ofiqResult() {
        LinkedHashMap<String, Double> scalars = new LinkedHashMap<>();
        scalars.put("UnifiedQualityScore", 87.0);
        scalars.put("SingleFacePresent", 100.0);
        scalars.put("InterEyeDistance", 83.0);
        return new OfiqResult("1.0.3", 87.0, scalars, 412L);
    }

    @Test
    void applicationYmlSelectsOfiqAndTheMergedReportIsSerialized() throws Exception {
        assertThat(qualityProperties.getProvider()).isEqualTo("ofiq");
        assertThat(qualityService.isOfiqProvider()).isTrue();

        when(faceEngine.analyze(any(byte[].class))).thenReturn(Fixtures.good().build());
        when(faceEngine.modelVersion()).thenReturn(Fixtures.MODEL_VERSION);
        when(ofiqClient.analyze(any(byte[].class))).thenReturn(ofiqResult());

        MockMultipartFile image = new MockMultipartFile("image", "face.jpg", "image/jpeg",
                "ofiq-wiring-image".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/enrollments").file(image)
                        .param("ticketCode", "T-OFIQ-SMOKE").param("consent", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(true))
                .andExpect(jsonPath("$.quality.passed").value(true))
                .andExpect(jsonPath("$.quality.score").value(87.0))
                .andExpect(jsonPath("$.quality.policyVersion").value("ofiq-1.0.3-policy-v1"))
                .andExpect(jsonPath("$.quality.metrics.imageWidth").value(1024))
                .andExpect(jsonPath("$.quality.ofiq.version").value("1.0.3"))
                .andExpect(jsonPath("$.quality.ofiq.libraryVersion").value("1.0.3"))
                .andExpect(jsonPath("$.quality.ofiq.unifiedQualityScore").value(87.0))
                .andExpect(jsonPath("$.quality.ofiq.componentScores.SingleFacePresent").value(100.0))
                .andExpect(jsonPath("$.quality.ofiq.componentScores.InterEyeDistance").value(83.0))
                .andExpect(jsonPath("$.quality.ofiq.assessmentTimeMs").value(412))
                .andExpect(jsonPath("$.quality.ofiq.failed").isArray());
        verify(ofiqClient).analyze(any(byte[].class));

        // The state was deep-copied/serialized with the OFIQ details; reading it again works.
        mockMvc.perform(get("/api/enrollments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].qualityScore").value(87.0));

        // A failing OFIQ run is an internal error (fail-closed) and leaves no enrollment behind.
        when(ofiqClient.analyze(any(byte[].class))).thenThrow(new OfiqException("simulated OFIQ crash"));
        MockMultipartFile secondImage = new MockMultipartFile("image", "face2.jpg", "image/jpeg",
                "ofiq-wiring-image-2".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/enrollments").file(secondImage)
                        .param("ticketCode", "T-OFIQ-500").param("consent", "true"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.error.message").isNotEmpty());

        mockMvc.perform(get("/api/enrollments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].ticketCode").value("T-OFIQ-SMOKE"));
    }
}
