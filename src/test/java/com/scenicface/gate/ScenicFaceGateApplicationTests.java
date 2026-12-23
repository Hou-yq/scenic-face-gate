package com.scenicface.gate;

import com.scenicface.gate.config.QualityProperties;
import com.scenicface.gate.face.FaceAnalysis;
import com.scenicface.gate.face.FaceEngine;
import com.scenicface.gate.support.Fixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full Spring Boot smoke test: configuration binding, bean wiring, controller mappings, the
 * real Servlet multipart stack and the global exception handler. The single FaceEngine bean is
 * replaced by a Mockito mock so OpenCvFaceEngine (and its native libraries) are never created.
 */
// application.yml selects OFIQ by default; this smoke test explicitly pins the legacy provider
// so it stays fast and does not need OFIQSampleApp.exe. OFIQ wiring is covered separately.
@SpringBootTest(properties = "app.quality.provider=heuristic")
@AutoConfigureMockMvc
class ScenicFaceGateApplicationTests {

    private static final Path STATE_FILE = Path.of("target",
            "spring-context-test-state-" + UUID.randomUUID() + ".json");

    @DynamicPropertySource
    static void stateFile(DynamicPropertyRegistry registry) {
        registry.add("app.state-file", STATE_FILE::toString);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private QualityProperties qualityProperties;

    @MockitoBean
    private FaceEngine faceEngine;

    @Test
    void contextWiresRealServicesAndServesTheContract() throws Exception {
        // application.yml binds into app.quality.* with the documented defaults.
        assertThat(qualityProperties.getPolicyVersion()).isEqualTo("quality-v1");
        assertThat(qualityProperties.getEnrollment().getMinImageWidth()).isEqualTo(480);
        assertThat(qualityProperties.getEnrollment().getBrightnessMin()).isEqualTo(45.0);
        assertThat(qualityProperties.getEnrollment().getBrightnessMax()).isEqualTo(215.0);
        assertThat(qualityProperties.getEnrollment().getMaxFaceCount()).isEqualTo(1);
        assertThat(qualityProperties.getCapture().getMinImageWidth()).isEqualTo(320);
        assertThat(qualityProperties.getCapture().getBrightnessMin()).isEqualTo(35.0);
        assertThat(qualityProperties.getCapture().getBrightnessMax()).isEqualTo(225.0);

        // The OFIQ settings still bind from application.yml even while the test pins heuristic.
        assertThat(qualityProperties.getProvider()).isEqualTo("heuristic");
        assertThat(qualityProperties.getOfiq().getHome()).isEqualTo("./ofiq");
        assertThat(qualityProperties.getOfiq().getTimeoutMs()).isEqualTo(120000L);
        assertThat(qualityProperties.getOfiq().getPolicyVersion()).isEqualTo("ofiq-1.0.3-policy-v1");
        assertThat(qualityProperties.getOfiq().getEnrollmentMinUnifiedScore()).isEqualTo(50.0);
        assertThat(qualityProperties.getOfiq().getCaptureMinUnifiedScore()).isEqualTo(40.0);
        assertThat(qualityProperties.getOfiq().getEnrollmentMinInterEyeDistance()).isEqualTo(50.0);
        assertThat(qualityProperties.getOfiq().getCaptureMinInterEyeDistance()).isEqualTo(30.0);

        FaceAnalysis good = Fixtures.good().build();
        when(faceEngine.analyze(any(byte[].class))).thenReturn(good);
        when(faceEngine.modelVersion()).thenReturn(Fixtures.MODEL_VERSION);

        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.modelVersion").value(Fixtures.MODEL_VERSION))
                .andExpect(jsonPath("$.livenessChecked").value(false));

        mockMvc.perform(get("/api/admin/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("ONE_TO_ONE"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.updatedBy").value("system"));

        MockMultipartFile image = new MockMultipartFile("image", "face.jpg", "image/jpeg",
                "smoke-image".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/enrollments").file(image)
                        .param("ticketCode", "T-SMOKE").param("consent", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(true))
                .andExpect(jsonPath("$.quality.passed").value(true))
                .andExpect(jsonPath("$.quality.stage").value("ENROLLMENT"))
                .andExpect(jsonPath("$.maxEntries").value(1));

        mockMvc.perform(multipart("/api/verifications").file(image).param("ticketCode", "T-SMOKE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("PASS"))
                .andExpect(jsonPath("$.reasonCode").value("MATCH"))
                .andExpect(jsonPath("$.quality.stage").value("CAPTURE"))
                .andExpect(jsonPath("$.secondScore").value(nullValue()))
                .andExpect(jsonPath("$.marginThreshold").value(nullValue()))
                .andExpect(jsonPath("$.livenessChecked").value(false));

        mockMvc.perform(get("/api/enrollments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].entriesUsed").value(1));

        mockMvc.perform(put("/api/admin/config")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"AUTO\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("AUTO"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.updatedBy").value("admin"));

        mockMvc.perform(get("/api/admin/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].action").value("CONFIG_UPDATED"));

        // A request error still gets the unified error envelope from the real advice.
        mockMvc.perform(get("/api/verifications").param("limit", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.message").isNotEmpty());
    }
}
