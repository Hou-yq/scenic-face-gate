package com.scenicface.gate.ofiq;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

/** CSV parsing tests only: no subprocess and no OFIQ installation is needed. */
class OfiqClientCsvTest {

    /** Actual OFIQ 1.0.3 output for sample-data/obama1.jpg (UQS 87, SFP 100, IED 83). */
    private static final String OBAMA1_CSV = "Filename;UnifiedQualityScore;BackgroundUniformity;IlluminationUniformity;LuminanceMean;LuminanceVariance;UnderExposurePrevention;OverExposurePrevention;DynamicRange;Sharpness;CompressionArtifacts;NaturalColour;SingleFacePresent;EyesOpen;MouthClosed;EyesVisible;MouthOcclusionPrevention;FaceOcclusionPrevention;InterEyeDistance;HeadSize;LeftwardCropOfTheFaceImage;RightwardCropOfTheFaceImage;MarginAboveOfTheFaceImage;MarginBelowOfTheFaceImage;HeadPoseYaw;HeadPosePitch;HeadPoseRoll;ExpressionNeutrality;NoHeadCoverings;UnifiedQualityScore.scalar;BackgroundUniformity.scalar;IlluminationUniformity.scalar;LuminanceMean.scalar;LuminanceVariance.scalar;UnderExposurePrevention.scalar;OverExposurePrevention.scalar;DynamicRange.scalar;Sharpness.scalar;CompressionArtifacts.scalar;NaturalColour.scalar;SingleFacePresent.scalar;EyesOpen.scalar;MouthClosed.scalar;EyesVisible.scalar;MouthOcclusionPrevention.scalar;FaceOcclusionPrevention.scalar;InterEyeDistance.scalar;HeadSize.scalar;LeftwardCropOfTheFaceImage.scalar;RightwardCropOfTheFaceImage.scalar;MarginAboveOfTheFaceImage.scalar;MarginBelowOfTheFaceImage.scalar;HeadPoseYaw.scalar;HeadPosePitch.scalar;HeadPoseRoll.scalar;ExpressionNeutrality.scalar;NoHeadCoverings.scalar;assessment_time_in_ms;\r\n../../sample-data/obama1.jpg;28.053444;132.679667;0.245117;0.302145;0.019194;0.081852;0.000019;7.100047;44;0.963560;0;0;0.054292;0.121342;0;0;0.001361;101.098921;0.181205;5.404881;4.603058;1.053200;4.465178;2.266938;5.790952;-0.836458;-15024.636719;0;87;43;66;89;99;100;100;89;99;100;100;100;97;79;100;100;100;83;1;100;100;3;100;100;99;100;12;100;412\r\n";

    private static final String COMPACT_HEADER = "Filename;UnifiedQualityScore;SingleFacePresent;InterEyeDistance;"
            + "UnifiedQualityScore.scalar;SingleFacePresent.scalar;InterEyeDistance.scalar;assessment_time_in_ms;";

    private static String compactCsv(String values) {
        return COMPACT_HEADER + "\n" + "upload.jpg;28.05;0.14;101.09;" + values + "\n";
    }

    @Test
    void parsesRealSampleCsvPreservingScalarOrderAndValues() {
        OfiqResult result = OfiqClient.parseCsv(OBAMA1_CSV, "1.0.3");

        assertThat(result.libraryVersion()).isEqualTo("1.0.3");
        assertThat(result.unifiedQualityScore()).isEqualTo(87.0);
        assertThat(result.scalarScores()).hasSize(28);
        assertThat(result.scalar("SingleFacePresent")).isEqualTo(100.0);
        assertThat(result.scalar("InterEyeDistance")).isEqualTo(83.0);
        assertThat(result.scalar("HeadSize")).isEqualTo(1.0);
        assertThat(result.assessmentTimeMs()).isEqualTo(412L);
        assertThat(result.hasFailureToAssess()).isFalse();

        // LinkedHashMap column order: the first scalar column is UQS, the last is NoHeadCoverings.
        ArrayList<String> keys = new ArrayList<>(result.scalarScores().keySet());
        assertThat(keys.get(0)).isEqualTo("UnifiedQualityScore");
        assertThat(keys.get(27)).isEqualTo("NoHeadCoverings");
    }

    @Test
    void toleratesTrailingSemicolonsAndKeepsScalarColumnOrder() {
        OfiqResult result = OfiqClient.parseCsv(compactCsv("87;100;83;412;"), null);

        assertThat(result.libraryVersion()).isEqualTo(OfiqClient.FALLBACK_LIBRARY_VERSION);
        assertThat(result.unifiedQualityScore()).isEqualTo(87.0);
        assertThat(result.scalarScores()).containsExactly(
                entry("UnifiedQualityScore", 87.0),
                entry("SingleFacePresent", 100.0),
                entry("InterEyeDistance", 83.0));
        assertThat(result.assessmentTimeMs()).isEqualTo(412L);
        assertThat(result.hasFailureToAssess()).isFalse();
    }

    @Test
    void negativeOneIsKeptAndReportedAsFailureToAssess() {
        OfiqResult result = OfiqClient.parseCsv(compactCsv("-1;-1;-1;19;"), "1.0.3");

        assertThat(result.unifiedQualityScore()).isEqualTo(-1.0);
        assertThat(result.scalarScores().values()).allSatisfy(v -> assertThat(v).isEqualTo(-1.0));
        assertThat(result.hasFailureToAssess()).isTrue();
        assertThat(OfiqResult.isFailureToAssess(-1.0)).isTrue();
        assertThat(OfiqResult.isValidScalar(-1.0)).isFalse();
        assertThat(result.assessmentTimeMs()).isEqualTo(19L);

        // A single -1 component (not the unified score) is still FailureToAssess.
        OfiqResult partial = OfiqClient.parseCsv(compactCsv("87;-1;83;412;"), "1.0.3");
        assertThat(partial.unifiedQualityScore()).isEqualTo(87.0);
        assertThat(partial.hasFailureToAssess()).isTrue();
    }

    @Test
    void malformedCsvRaisesOfiqException() {
        assertThatThrownBy(() -> OfiqClient.parseCsv(null, "1.0.3")).isInstanceOf(OfiqException.class);
        assertThatThrownBy(() -> OfiqClient.parseCsv("   ", "1.0.3")).isInstanceOf(OfiqException.class);
        assertThatThrownBy(() -> OfiqClient.parseCsv(COMPACT_HEADER + "\n", "1.0.3"))
                .isInstanceOf(OfiqException.class).hasMessageContaining("缺少");
        assertThatThrownBy(() -> OfiqClient.parseCsv(COMPACT_HEADER + "\nimg;87;100;83;412\n", "1.0.3"))
                .isInstanceOf(OfiqException.class).hasMessageContaining("列数");
        assertThatThrownBy(() -> OfiqClient.parseCsv(compactCsv("87;100;83;abc;"), "1.0.3"))
                .isInstanceOf(OfiqException.class).hasMessageContaining("数值非法");
        assertThatThrownBy(() -> OfiqClient.parseCsv(compactCsv("101;100;83;412;"), "1.0.3"))
                .isInstanceOf(OfiqException.class).hasMessageContaining("scalar");
        assertThatThrownBy(() -> OfiqClient.parseCsv(compactCsv("87;-1;83;not-a-number;"), "1.0.3"))
                .isInstanceOf(OfiqException.class);

        String withoutUnified = "Filename;SingleFacePresent.scalar;InterEyeDistance.scalar;assessment_time_in_ms;\n"
                + "img.png;100;83;412;\n";
        assertThatThrownBy(() -> OfiqClient.parseCsv(withoutUnified, "1.0.3"))
                .isInstanceOf(OfiqException.class).hasMessageContaining("UnifiedQualityScore.scalar");

        String withoutSingleFace = "Filename;UnifiedQualityScore.scalar;InterEyeDistance.scalar;assessment_time_in_ms;\n"
                + "img.png;87;83;412;\n";
        assertThatThrownBy(() -> OfiqClient.parseCsv(withoutSingleFace, "1.0.3"))
                .isInstanceOf(OfiqException.class).hasMessageContaining("SingleFacePresent.scalar");

        String withoutInterEye = "Filename;UnifiedQualityScore.scalar;SingleFacePresent.scalar;assessment_time_in_ms;\n"
                + "img.png;87;100;412;\n";
        assertThatThrownBy(() -> OfiqClient.parseCsv(withoutInterEye, "1.0.3"))
                .isInstanceOf(OfiqException.class).hasMessageContaining("InterEyeDistance.scalar");

        String withoutTime = "Filename;UnifiedQualityScore.scalar;SingleFacePresent.scalar;InterEyeDistance.scalar;\n"
                + "img.png;87;100;83;\n";
        assertThatThrownBy(() -> OfiqClient.parseCsv(withoutTime, "1.0.3"))
                .isInstanceOf(OfiqException.class).hasMessageContaining("assessment_time_in_ms");
    }

    @Test
    void extractsLibraryVersionFromBannerAndFallsBackWhenAbsent() {
        assertThat(OfiqClient.extractLibraryVersion(
                "[INFO] Initialization took: 5588ms\r\nOFIQ library version: 1.0.3\r\n")).isEqualTo("1.0.3");
        assertThat(OfiqClient.extractLibraryVersion("OFIQ library version: 1.1.0")).isEqualTo("1.1.0");
        assertThat(OfiqClient.extractLibraryVersion("no banner here"))
                .isEqualTo(OfiqClient.FALLBACK_LIBRARY_VERSION);
        assertThat(OfiqClient.extractLibraryVersion(null)).isEqualTo("1.0.3");
    }
}
