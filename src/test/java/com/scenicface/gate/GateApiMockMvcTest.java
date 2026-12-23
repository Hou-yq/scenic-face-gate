package com.scenicface.gate;

import com.scenicface.gate.model.EnrollmentResponse;
import com.scenicface.gate.support.Fixtures;
import com.scenicface.gate.support.FlowHarness;
import com.scenicface.gate.support.StubFaceEngine;
import com.scenicface.gate.web.AdminController;
import com.scenicface.gate.web.EnrollmentController;
import com.scenicface.gate.web.GlobalExceptionHandler;
import com.scenicface.gate.web.HealthController;
import com.scenicface.gate.web.VerificationController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-layer tests using standalone MockMvc with the real controllers/services and a stub engine.
 * No Spring context, no OpenCV.
 */
class GateApiMockMvcTest {

    private FlowHarness h;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        h = FlowHarness.fresh();
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new HealthController(h.engine),
                        new EnrollmentController(h.enrollmentService),
                        new VerificationController(h.verificationService),
                        new AdminController(h.configService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(h.mapper))
                .build();
    }

    @AfterEach
    void tearDown() {
        if (h != null) {
            h.cleanup();
        }
    }

    private static MockMultipartFile imagePart(String key) {
        return new MockMultipartFile("image", "photo.jpg", "image/jpeg", StubFaceEngine.image(key));
    }

    private ResultActions expectError(ResultActions actions, int httpStatus, String code) throws Exception {
        return actions
                .andExpect(status().is(httpStatus))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").isMap())
                .andExpect(jsonPath("$.error.code").value(code))
                .andExpect(jsonPath("$.error.message").isNotEmpty());
    }

    // ------------------------------------------------------------------ read endpoints

    @Test
    void healthAndEmptyListsMatchContractShape() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.service").value("scenic-face-gate"))
                .andExpect(jsonPath("$.version").value("0.1.0"))
                .andExpect(jsonPath("$.engine").value("opencv-yunet-sface"))
                .andExpect(jsonPath("$.modelVersion").value(Fixtures.MODEL_VERSION))
                .andExpect(jsonPath("$.livenessChecked").value(false))
                .andExpect(jsonPath("$.time").isString());

        mockMvc.perform(get("/api/admin/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("ONE_TO_ONE"))
                .andExpect(jsonPath("$.thresholds.oneToOneAccept").value(0.40))
                .andExpect(jsonPath("$.thresholds.oneToOneReview").value(0.30))
                .andExpect(jsonPath("$.thresholds.oneToNAccept").value(0.50))
                .andExpect(jsonPath("$.thresholds.oneToNReview").value(0.35))
                .andExpect(jsonPath("$.thresholds.oneToNMargin").value(0.08))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.updatedBy").value("system"))
                .andExpect(jsonPath("$.updatedAt").isString());

        mockMvc.perform(get("/api/enrollments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items.length()").value(0));
        mockMvc.perform(get("/api/verifications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items.length()").value(0));
        mockMvc.perform(get("/api/admin/audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    // ------------------------------------------------------------------ enrollment over multipart

    @Test
    void enrollmentMultipartReturnsContractShapeAndListHidesEmbedding() throws Exception {
        h.engine.putGood("face");

        MvcResult result = mockMvc.perform(multipart("/api/enrollments")
                        .file(imagePart("face"))
                        .param("ticketCode", "  T-API  ")
                        .param("consent", "true"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.accepted").value(true))
                .andExpect(jsonPath("$.enrollmentId").isString())
                .andExpect(jsonPath("$.ticketCode").value("T-API"))
                .andExpect(jsonPath("$.quality.passed").value(true))
                .andExpect(jsonPath("$.quality.score").value(100.0))
                .andExpect(jsonPath("$.quality.stage").value("ENROLLMENT"))
                .andExpect(jsonPath("$.quality.policyVersion").value("quality-v1"))
                .andExpect(jsonPath("$.quality.issues").isArray())
                .andExpect(jsonPath("$.quality.issues.length()").value(0))
                .andExpect(jsonPath("$.quality.metrics.imageWidth").value(1024))
                .andExpect(jsonPath("$.quality.metrics.faceCount").value(1))
                .andExpect(jsonPath("$.quality.metrics.faceConfidence").value(0.96))
                .andExpect(jsonPath("$.validFrom").isString())
                .andExpect(jsonPath("$.validTo").isString())
                .andExpect(jsonPath("$.maxEntries").value(1))
                .andExpect(jsonPath("$.entriesUsed").value(0))
                .andExpect(jsonPath("$.modelVersion").value(Fixtures.MODEL_VERSION))
                .andExpect(jsonPath("$.createdAt").isString())
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("embedding").doesNotContain("consentVersion").doesNotContain("consentedAt");

        mockMvc.perform(get("/api/enrollments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].ticketCode").value("T-API"))
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.items[0].qualityScore").value(100.0))
                .andExpect(jsonPath("$.items[0].entriesUsed").value(0))
                .andExpect(jsonPath("$.items[0].embedding").doesNotExist())
                .andExpect(jsonPath("$.items[0].consentVersion").doesNotExist());
    }

    @Test
    void enrollmentMultipartValidationErrorsUseUniformErrorBody() throws Exception {
        h.engine.putGood("face");

        // missing image part
        expectError(mockMvc.perform(multipart("/api/enrollments")
                .param("ticketCode", "T-NOIMG").param("consent", "true")), 400, "IMAGE_REQUIRED");

        // consent false / missing
        expectError(mockMvc.perform(multipart("/api/enrollments")
                .file(imagePart("face")).param("ticketCode", "T-C").param("consent", "false")),
                400, "CONSENT_REQUIRED");
        expectError(mockMvc.perform(multipart("/api/enrollments")
                .file(imagePart("face")).param("ticketCode", "T-C")),
                400, "CONSENT_REQUIRED");

        // blank ticket / bad maxEntries / bad time
        expectError(mockMvc.perform(multipart("/api/enrollments")
                .file(imagePart("face")).param("ticketCode", "   ").param("consent", "true")),
                400, "VALIDATION_ERROR");
        expectError(mockMvc.perform(multipart("/api/enrollments")
                .file(imagePart("face")).param("ticketCode", "T-C").param("consent", "true")
                .param("maxEntries", "0")), 400, "VALIDATION_ERROR");
        expectError(mockMvc.perform(multipart("/api/enrollments")
                .file(imagePart("face")).param("ticketCode", "T-C").param("consent", "true")
                .param("validFrom", "not-a-time")), 400, "VALIDATION_ERROR");

        // wrong content type on a multipart-only endpoint is reported in the unified shape as 400
        expectError(mockMvc.perform(post("/api/enrollments")
                .contentType(MediaType.APPLICATION_JSON).content("{}")), 400, "VALIDATION_ERROR");

        // nothing was saved by these failed requests
        mockMvc.perform(get("/api/enrollments"))
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void enrollmentQualityFailureReturns200FalseAndDuplicateIs409() throws Exception {
        h.engine.put("dark", Fixtures.good().brightnessMean(10.0).build());
        h.engine.putGood("face");

        mockMvc.perform(multipart("/api/enrollments")
                        .file(imagePart("dark")).param("ticketCode", "T-DARK").param("consent", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(false))
                .andExpect(jsonPath("$.enrollmentId").value(nullValue()))
                .andExpect(jsonPath("$.createdAt").value(nullValue()))
                .andExpect(jsonPath("$.quality.passed").value(false))
                .andExpect(jsonPath("$.quality.stage").value("ENROLLMENT"))
                .andExpect(jsonPath("$.quality.issues[0].code").value("TOO_DARK"))
                .andExpect(jsonPath("$.quality.issues[0].message").isNotEmpty())
                .andExpect(jsonPath("$.entriesUsed").value(0))
                .andExpect(jsonPath("$.validFrom").isString())
                .andExpect(jsonPath("$.validTo").isString())
                .andExpect(jsonPath("$.maxEntries").value(1))
                .andExpect(jsonPath("$.modelVersion").value(Fixtures.MODEL_VERSION));

        mockMvc.perform(multipart("/api/enrollments")
                        .file(imagePart("face")).param("ticketCode", "T-API").param("consent", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(true));
        expectError(mockMvc.perform(multipart("/api/enrollments")
                        .file(imagePart("face")).param("ticketCode", "T-API").param("consent", "true")),
                409, "TICKET_ALREADY_ENROLLED");

        mockMvc.perform(get("/api/enrollments"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].ticketCode").value("T-API"));
    }

    @Test
    void deleteEndpointIsIdempotentAndUnknownIdIs404() throws Exception {
        h.engine.putGood("face");
        EnrollmentResponse enrolled = h.enrollmentService.enroll(
                StubFaceEngine.image("face"), "T-DEL", "true", null, null, null, null);

        mockMvc.perform(delete("/api/enrollments/{id}", enrolled.enrollmentId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true))
                .andExpect(jsonPath("$.enrollmentId").value(enrolled.enrollmentId()));
        mockMvc.perform(delete("/api/enrollments/{id}", enrolled.enrollmentId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));

        mockMvc.perform(get("/api/enrollments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].status").value("REVOKED"));

        expectError(mockMvc.perform(delete("/api/enrollments/enr_missing")), 404, "ENROLLMENT_NOT_FOUND");
    }

    // ------------------------------------------------------------------ verification over multipart

    @Test
    void verificationMultipartPassAppearsInHistoryAndIncrementsEnrollmentList() throws Exception {
        h.engine.putGood("face");
        EnrollmentResponse enrolled = h.enrollmentService.enroll(
                StubFaceEngine.image("face"), "T-API", "true", null, null, null, null);

        mockMvc.perform(multipart("/api/verifications")
                        .file(imagePart("face"))
                        .param("ticketCode", "T-API")
                        .param("gateId", "GATE-009"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.recordId").isString())
                .andExpect(jsonPath("$.decision").value("PASS"))
                .andExpect(jsonPath("$.reasonCode").value("MATCH"))
                .andExpect(jsonPath("$.configuredMode").value("ONE_TO_ONE"))
                .andExpect(jsonPath("$.effectiveMode").value("ONE_TO_ONE"))
                .andExpect(jsonPath("$.gateId").value("GATE-009"))
                .andExpect(jsonPath("$.ticketCode").value("T-API"))
                .andExpect(jsonPath("$.candidateEnrollmentId").value(enrolled.enrollmentId()))
                .andExpect(jsonPath("$.score").value(1.0))
                .andExpect(jsonPath("$.secondScore").value(nullValue()))
                .andExpect(jsonPath("$.acceptThreshold").value(0.40))
                .andExpect(jsonPath("$.reviewThreshold").value(0.30))
                .andExpect(jsonPath("$.marginThreshold").value(nullValue()))
                .andExpect(jsonPath("$.quality.stage").value("CAPTURE"))
                .andExpect(jsonPath("$.quality.passed").value(true))
                .andExpect(jsonPath("$.livenessChecked").value(false))
                .andExpect(jsonPath("$.latencyMs").isNumber())
                .andExpect(jsonPath("$.createdAt").isString());

        mockMvc.perform(get("/api/verifications").param("limit", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].decision").value("PASS"))
                .andExpect(jsonPath("$.items[0].quality.stage").value("CAPTURE"));

        mockMvc.perform(get("/api/enrollments"))
                .andExpect(jsonPath("$.items[0].entriesUsed").value(1));
    }

    @Test
    void verificationErrorsAndQualityRejectsStillUseHttp200ForDecisions() throws Exception {
        // missing image on verification -> 400 IMAGE_REQUIRED
        expectError(mockMvc.perform(multipart("/api/verifications").param("ticketCode", "T-API")),
                400, "IMAGE_REQUIRED");

        h.engine.putGood("face");
        h.enrollmentService.enroll(StubFaceEngine.image("face"), "T-OK", "true", null, null, null, null);
        h.engine.put("dark", Fixtures.good().brightnessMean(10.0).build());

        mockMvc.perform(multipart("/api/verifications")
                        .file(imagePart("dark")).param("ticketCode", "T-OK"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("REJECT"))
                .andExpect(jsonPath("$.reasonCode").value("QUALITY_REJECTED"))
                .andExpect(jsonPath("$.candidateEnrollmentId").value(nullValue()))
                .andExpect(jsonPath("$.score").value(nullValue()))
                .andExpect(jsonPath("$.quality.passed").value(false))
                .andExpect(jsonPath("$.quality.issues[0].code").value("TOO_DARK"))
                .andExpect(jsonPath("$.acceptThreshold").value(0.40))
                .andExpect(jsonPath("$.reviewThreshold").value(0.30))
                .andExpect(jsonPath("$.marginThreshold").value(nullValue()));

        // bad ticket still returns 200 REJECT, not a 4xx.
        mockMvc.perform(multipart("/api/verifications")
                        .file(imagePart("face")).param("ticketCode", "T-UNKNOWN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.decision").value("REJECT"))
                .andExpect(jsonPath("$.reasonCode").value("TICKET_NOT_ENROLLED"));

        mockMvc.perform(get("/api/verifications"))
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    // ------------------------------------------------------------------ admin config / audit over JSON

    @Test
    void configPutAndAuditOverHttp() throws Exception {
        mockMvc.perform(put("/api/admin/config")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"AUTO\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("AUTO"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.updatedBy").value("admin"))
                .andExpect(jsonPath("$.thresholds.oneToOneAccept").value(0.40))
                .andExpect(jsonPath("$.thresholds.oneToNMargin").value(0.08))
                .andExpect(jsonPath("$.updatedAt").isString());

        mockMvc.perform(get("/api/admin/audit").param("limit", "50"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").isString())
                .andExpect(jsonPath("$.items[0].action").value("CONFIG_UPDATED"))
                .andExpect(jsonPath("$.items[0].message").isNotEmpty())
                .andExpect(jsonPath("$.items[0].at").isString());

        mockMvc.perform(put("/api/admin/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"thresholds\":{\"oneToNAccept\":0.56}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.mode").value("AUTO"))
                .andExpect(jsonPath("$.thresholds.oneToNAccept").value(0.56))
                .andExpect(jsonPath("$.thresholds.oneToNReview").value(0.35));

        // invalid payload must not bump the version or add audit rows
        expectError(mockMvc.perform(put("/api/admin/config")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"thresholds\":{\"oneToNMargin\":0}}")),
                400, "VALIDATION_ERROR");
        expectError(mockMvc.perform(put("/api/admin/config")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"NOPE\"}")),
                400, "VALIDATION_ERROR");
        expectError(mockMvc.perform(put("/api/admin/config")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")),
                400, "VALIDATION_ERROR");
        expectError(mockMvc.perform(put("/api/admin/config")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":")),
                400, "VALIDATION_ERROR");

        mockMvc.perform(get("/api/admin/config"))
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.thresholds.oneToNAccept").value(0.56));
        mockMvc.perform(get("/api/admin/audit"))
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void unexpectedEngineFailureReturns500InternalErrorWithoutLeakingDetails() throws Exception {
        h.engine.putFailure("boom", "MODEL_FAILED");

        MvcResult result = mockMvc.perform(multipart("/api/enrollments")
                        .file(imagePart("boom"))
                        .param("ticketCode", "T-500").param("consent", "true"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.error.message").isNotEmpty())
                .andExpect(jsonPath("$.trace").doesNotExist())
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("MODEL_FAILED").doesNotContain("FaceEngineException").doesNotContain("stub");

        mockMvc.perform(get("/api/enrollments"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void limitQueryParameterValidationReturns400ValidationError() throws Exception {
        for (String path : List.of(
                "/api/verifications?limit=0",
                "/api/verifications?limit=501",
                "/api/verifications?limit=abc",
                "/api/verifications?limit=",
                "/api/admin/audit?limit=0",
                "/api/admin/audit?limit=501",
                "/api/admin/audit?limit=1.5")) {
            expectError(mockMvc.perform(get(path)), 400, "VALIDATION_ERROR");
        }

        mockMvc.perform(get("/api/verifications").param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
        mockMvc.perform(get("/api/admin/audit").param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }
}
