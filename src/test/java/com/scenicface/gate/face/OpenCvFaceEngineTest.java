package com.scenicface.gate.face;

import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.opencv.opencv_core.Mat;
import org.bytedeco.opencv.opencv_core.Size;
import org.bytedeco.opencv.opencv_objdetect.FaceDetectorYN;
import org.bytedeco.opencv.opencv_objdetect.FaceRecognizerSF;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.bytedeco.opencv.global.opencv_core.CV_8UC1;
import static org.bytedeco.opencv.global.opencv_imgcodecs.IMREAD_COLOR;
import static org.bytedeco.opencv.global.opencv_imgcodecs.imdecode;

@DisplayName("OpenCvFaceEngine - YuNet 2023mar + SFace 2021dec")
class OpenCvFaceEngineTest {

    private static final Path PROJECT_ROOT = Path.of("").toAbsolutePath();
    private static final Path SAMPLE_DIR = PROJECT_ROOT.resolve("sample-data");
    private static final Path MODEL_DIR = PROJECT_ROOT.resolve("models");

    private static final List<String> SINGLE_FACE_SAMPLES = List.of(
            "obama1.jpg", "obama2.jpg", "biden1.jpg", "biden2.jpg");
    private static final String TWO_PEOPLE = "two_people.jpg";
    private static final String LOW_RESOLUTION = "obama-240p.jpg";
    private static final List<String> ALL_SAMPLES = List.of(
            "obama1.jpg", "obama2.jpg", "biden1.jpg", "biden2.jpg", TWO_PEOPLE, LOW_RESOLUTION);
    private static final int EMBEDDING_SIZE = 128;

    private static OpenCvFaceEngine engine;
    private static final Map<String, byte[]> sampleBytes = new LinkedHashMap<>();
    private static final Map<String, FaceAnalysis> analyses = new ConcurrentHashMap<>();

    @BeforeAll
    static void loadModelsAndSamples() throws Exception {
        boolean modelsPresent = Files.isRegularFile(MODEL_DIR.resolve(OpenCvFaceEngine.YUNET_MODEL_FILE))
                && Files.isRegularFile(MODEL_DIR.resolve(OpenCvFaceEngine.SFACE_MODEL_FILE));
        Assumptions.assumeTrue(modelsPresent,
                "models missing: run node scripts/fetch-models.mjs before this test class");
        for (String name : ALL_SAMPLES) {
            Path path = SAMPLE_DIR.resolve(name);
            Assumptions.assumeTrue(Files.isRegularFile(path), "sample missing: " + path);
            sampleBytes.put(name, Files.readAllBytes(path));
        }
        engine = new OpenCvFaceEngine(MODEL_DIR);
    }

    @AfterAll
    static void closeEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void reportsContractModelVersion() {
        assertEquals("yunet-2023mar+sface-2021dec", engine.modelVersion());
    }

    @Test
    void detectsExpectedFaceCountsInAllProvidedSamples() {
        Map<String, Integer> expected = new LinkedHashMap<>();
        for (String name : SINGLE_FACE_SAMPLES) {
            expected.put(name, 1);
        }
        expected.put(TWO_PEOPLE, 2);
        expected.put(LOW_RESOLUTION, 1);

        for (Map.Entry<String, Integer> entry : expected.entrySet()) {
            FaceAnalysis analysis = analyze(entry.getKey());
            assertEquals(entry.getValue().intValue(), analysis.faceCount(), entry.getKey() + " faceCount");
            assertTrue(analysis.imageWidth() > 0, "imageWidth");
            assertTrue(analysis.imageHeight() > 0, "imageHeight");
        }
    }

    @Test
    void returnsSaneFaceMeasurementsAnd128DimensionalRawEmbedding() {
        for (String name : ALL_SAMPLES) {
            FaceAnalysis analysis = analyze(name);
            assertNotNull(analysis.brightnessMean(), name + " brightnessMean");
            assertNotNull(analysis.contrastStd(), name + " contrastStd");
            assertNotNull(analysis.sharpnessLaplacianVar(), name + " sharpnessLaplacianVar");
            assertTrue(analysis.faceCount() > 0, name + " should contain a detectable face");
            assertNotNull(analysis.faceConfidence(), name + " faceConfidence");
            assertNotNull(analysis.faceWidthPx(), name + " faceWidthPx");
            assertNotNull(analysis.faceWidthRatio(), name + " faceWidthRatio");
            assertNotNull(analysis.embedding(), name + " embedding");
            assertEquals(EMBEDDING_SIZE, analysis.embedding().length, name + " embedding length");
            assertTrue(analysis.faceConfidence() >= 0.6 && analysis.faceConfidence() <= 1.0,
                    name + " confidence should respect score threshold and be in [0,1]");
            assertTrue(analysis.faceWidthPx() > 0.0, name + " faceWidthPx > 0");
            assertEquals(analysis.faceWidthPx() / analysis.imageWidth(), analysis.faceWidthRatio(), 1e-12,
                    name + " faceWidthRatio = faceWidthPx / imageWidth");
            assertTrue(Double.isFinite(analysis.brightnessMean()), name + " finite brightnessMean");
            assertTrue(Double.isFinite(analysis.contrastStd()) && analysis.contrastStd() >= 0.0,
                    name + " finite contrastStd");
            assertTrue(Double.isFinite(analysis.sharpnessLaplacianVar())
                    && analysis.sharpnessLaplacianVar() >= 0.0, name + " finite sharpness");
            for (float value : analysis.embedding()) {
                assertTrue(Float.isFinite(value), name + " embedding values must be finite");
            }
            assertTrue(vectorNorm(analysis.embedding()) > 0.0, name + " embedding must not be zero");
            System.out.println(metricLine(name, analysis));
        }
    }

    @Test
    void lowResolutionSampleIsDetectedButIsDarkAndSmall() {
        FaceAnalysis analysis = analyze(LOW_RESOLUTION);
        assertEquals(427, analysis.imageWidth(), "obama-240p width");
        assertEquals(240, analysis.imageHeight(), "obama-240p height");
        assertEquals(1, analysis.faceCount(), "obama-240p still has one detectable face");
        assertTrue(analysis.brightnessMean() < 50.0, "obama-240p is a dark sample");
        assertNotNull(analysis.embedding(), "obama-240p must still have an embedding");
    }

    @Test
    void samePersonCosineIsClearlyGreaterThanDifferentPersonCosine() {
        List<String> matrixNames = List.of(
                "obama1.jpg", "obama2.jpg", "biden1.jpg", "biden2.jpg", TWO_PEOPLE);
        double[][] cosine = new double[matrixNames.size()][matrixNames.size()];
        for (int i = 0; i < matrixNames.size(); i++) {
            for (int j = 0; j < matrixNames.size(); j++) {
                cosine[i][j] = cosine(analyze(matrixNames.get(i)).embedding(),
                        analyze(matrixNames.get(j)).embedding());
            }
        }

        System.out.println("=== SFace cosine similarity matrix (raw 128-D, normalized only for cosine) ===");
        System.out.printf(Locale.ROOT, "%-20s", "cosine");
        for (String name : matrixNames) {
            System.out.printf(Locale.ROOT, "%18s", name);
        }
        System.out.println();
        for (int i = 0; i < matrixNames.size(); i++) {
            System.out.printf(Locale.ROOT, "%-20s", matrixNames.get(i));
            for (int j = 0; j < matrixNames.size(); j++) {
                System.out.printf(Locale.ROOT, "%18.4f", cosine[i][j]);
            }
            System.out.println();
        }

        double obamaSame = cosine[0][1];
        double bidenSame = cosine[2][3];
        double maxImpostor = 0.0;
        for (int i = 0; i <= 1; i++) {
            for (int j = 2; j <= 3; j++) {
                maxImpostor = Math.max(maxImpostor, Math.max(cosine[i][j], cosine[j][i]));
            }
        }
        System.out.printf(Locale.ROOT,
                "SAME_PAIRS obama=%.6f biden=%.6f; MAX_IMPOSTOR=%.6f; MIN_GENUINE=%.6f; GAP=%.6f%n",
                obamaSame, bidenSame, maxImpostor, Math.min(obamaSame, bidenSame),
                Math.min(obamaSame, bidenSame) - maxImpostor);

        assertTrue(obamaSame > maxImpostor + 0.25, "Obama same-person cosine should clearly exceed impostor cosine");
        assertTrue(bidenSame > maxImpostor + 0.25, "Biden same-person cosine should clearly exceed impostor cosine");
        assertTrue(obamaSame > bidenSame, "Samples are expected to place Obama self-similarity above Biden self-similarity");
        // two_people.jpg is a composite: Obama is on the left and Biden on the right.
        // YuNet reports the Biden face as the larger one, so the contract requires keeping it.
        assertTrue(cosine[2][4] > cosine[0][4] + 0.25,
                "two_people embedding should match the larger Biden face, not the Obama face");
        assertTrue(cosine[3][4] > cosine[0][4] + 0.25,
                "two_people embedding should match Biden samples");
    }

    @Test
    void twoPeopleUsesLargestAreaFaceForEmbedding() {
        byte[] bytes = sampleBytes.get(TWO_PEOPLE);
        float[] largestFaceEmbedding = null;
        float[] smallerFaceEmbedding = null;
        int largestRow = -1;
        float largestArea = -1.0f;
        float[] areas = new float[2];
        try (Size initialSize = new Size(320, 320);
             FaceDetectorYN detector = FaceDetectorYN.create(
                     MODEL_DIR.resolve(OpenCvFaceEngine.YUNET_MODEL_FILE).toString(), "", initialSize,
                     0.6f, 0.3f, 5000, 0, 0);
             FaceRecognizerSF recognizer = FaceRecognizerSF.create(
                     MODEL_DIR.resolve(OpenCvFaceEngine.SFACE_MODEL_FILE).toString(), "");
             BytePointer encodedBytes = new BytePointer(bytes);
             Mat encodedMat = new Mat(1, bytes.length, CV_8UC1, encodedBytes);
             Mat image = imdecode(encodedMat, IMREAD_COLOR);
             Mat faces = new Mat()) {
            detector.setScoreThreshold(0.6f);
            detector.setNMSThreshold(0.3f);
            detector.setTopK(5000);
            try (Size inputSize = image.size()) {
                detector.setInputSize(inputSize);
            }
            detector.detect(image, faces);
            assertEquals(2, faces.rows(), "two_people.jpg must report both rows");
            BytePointer faceData = faces.data();
            for (int row = 0; row < faces.rows(); row++) {
                float width = faceData.getFloat(row * faces.step() + 2L * Float.BYTES);
                float height = faceData.getFloat(row * faces.step() + 3L * Float.BYTES);
                areas[row] = width * height;
                if (areas[row] > largestArea) {
                    largestArea = areas[row];
                    largestRow = row;
                }
            }
            for (int row = 0; row < faces.rows(); row++) {
                try (Mat faceRow = faces.row(row); Mat aligned = new Mat(); Mat feature = new Mat()) {
                    recognizer.alignCrop(image, faceRow, aligned);
                    recognizer.feature(aligned, feature);
                    float[] embedding = new float[128];
                    BytePointer featureData = feature.data();
                    for (int i = 0; i < embedding.length; i++) {
                        embedding[i] = featureData.getFloat((long) i * Float.BYTES);
                    }
                    if (row == largestRow) {
                        largestFaceEmbedding = embedding;
                    } else {
                        smallerFaceEmbedding = embedding;
                    }
                }
            }
        }
        assertNotNull(largestFaceEmbedding, "largest face embedding");
        assertNotNull(smallerFaceEmbedding, "smaller face embedding");
        FaceAnalysis engineResult = analyze(TWO_PEOPLE);
        assertArrayEquals(largestFaceEmbedding, engineResult.embedding(), 1e-6f,
                "engine must keep the embedding of the largest-area detected face");
        assertTrue(cosine(smallerFaceEmbedding, engineResult.embedding()) < 0.5,
                "the smaller face is a different identity and must not be the one embedded");
        System.out.printf(Locale.ROOT,
                "TWO_PEOPLE rows=2 areas=[%.3f, %.3f] largestRow=%d largestArea=%.3f%n",
                areas[0], areas[1], largestRow, largestArea);
    }

    @Test
    void noFaceImageStillHasWholeImageQualityStatistics() throws Exception {
        byte[] solidGrayPng = solidGrayPng(160, 120, 100, 120, 140);
        FaceAnalysis analysis = engine.analyze(solidGrayPng);

        assertEquals(160, analysis.imageWidth(), "imageWidth");
        assertEquals(120, analysis.imageHeight(), "imageHeight");
        assertEquals(0, analysis.faceCount(), "faceCount");
        assertNull(analysis.faceConfidence(), "faceConfidence");
        assertNull(analysis.faceWidthPx(), "faceWidthPx");
        assertNull(analysis.faceWidthRatio(), "faceWidthRatio");
        assertNull(analysis.embedding(), "embedding");
        assertNotNull(analysis.brightnessMean(), "brightnessMean must still be present");
        assertNotNull(analysis.contrastStd(), "contrastStd must still be present");
        assertNotNull(analysis.sharpnessLaplacianVar(), "sharpness must still be present");
        assertEquals(116.3, analysis.brightnessMean(), 1.0, "grayscale brightness of solid (100,120,140) BGR image");
        assertEquals(0.0, analysis.contrastStd(), 1e-6, "solid image contrastStd");
        assertEquals(0.0, analysis.sharpnessLaplacianVar(), 1e-6, "solid image Laplacian variance");
        System.out.printf(Locale.ROOT, "NO_FACE brightness=%.4f contrast=%.4f lapVar=%.4f%n",
                analysis.brightnessMean(), analysis.contrastStd(), analysis.sharpnessLaplacianVar());
    }

    @Test
    void unreadableOrEmptyImagesRaiseImageUnreadableWithChineseMessage() {
        List<byte[]> invalidInputs = Arrays.asList(
                null,
                new byte[0],
                "this is not an image".getBytes(StandardCharsets.UTF_8),
                new byte[]{0, 1, 2, 3, 4, 5, 6, 7});
        for (byte[] invalid : invalidInputs) {
            FaceEngineException exception = assertThrows(FaceEngineException.class,
                    () -> engine.analyze(invalid));
            assertEquals("IMAGE_UNREADABLE", exception.getCode(), "error code");
            assertNotNull(exception.getMessage(), "message");
            assertTrue(exception.getMessage().matches(".*[\u4e00-\u9fff].*"),
                    "message should be Chinese: " + exception.getMessage());
        }
    }

    @Test
    void concurrentAnalyzeDoesNotCrossContaminateMutableDetectorState() throws Exception {
        String[] names = {"obama1.jpg", "biden1.jpg", TWO_PEOPLE, LOW_RESOLUTION};
        Map<String, FaceAnalysis> baseline = new LinkedHashMap<>();
        for (String name : names) {
            baseline.put(name, analyze(name));
        }

        final int threads = names.length;
        final int repetitions = 3;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Void>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                final String name = names[t];
                futures.add(pool.submit((Callable<Void>) () -> {
                    ready.countDown();
                    if (!go.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out waiting to start concurrent analyses");
                    }
                    for (int i = 0; i < repetitions; i++) {
                        FaceAnalysis actual = engine.analyze(sampleBytes.get(name));
                        FaceAnalysis expected = baseline.get(name);
                        assertEquals(expected.faceCount(), actual.faceCount(), name + " faceCount");
                        assertEquals(expected.imageWidth(), actual.imageWidth(), name + " width");
                        assertEquals(expected.imageHeight(), actual.imageHeight(), name + " height");
                        assertArrayEquals(expected.embedding(), actual.embedding(), 1e-6f,
                                name + " embedding changed under concurrent calls");
                    }
                    return null;
                }));
            }
            assertTrue(ready.await(30, TimeUnit.SECONDS), "worker threads should be ready");
            go.countDown();
            for (Future<Void> future : futures) {
                future.get(120, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "pool should terminate");
        }
    }

    private static synchronized FaceAnalysis analyze(String sampleName) {
        return analyses.computeIfAbsent(sampleName, name -> engine.analyze(sampleBytes.get(name)));
    }

    private static String metricLine(String name, FaceAnalysis a) {
        return String.format(Locale.ROOT,
                "METRIC %-16s %4dx%-4d faces=%d conf=%.6f faceWidth=%.3f ratio=%.6f "
                        + "brightness=%.4f contrast=%.4f lapVar=%.4f norm=%.6f",
                name, a.imageWidth(), a.imageHeight(), a.faceCount(), a.faceConfidence(),
                a.faceWidthPx(), a.faceWidthRatio(), a.brightnessMean(), a.contrastStd(),
                a.sharpnessLaplacianVar(), vectorNorm(a.embedding()));
    }

    private static double vectorNorm(float[] vector) {
        double sumSquares = 0.0;
        for (float value : vector) {
            sumSquares += (double) value * (double) value;
        }
        return Math.sqrt(sumSquares);
    }

    private static double cosine(float[] left, float[] right) {
        if (left.length != right.length) {
            throw new IllegalArgumentException("vectors must have the same length");
        }
        double dot = 0.0;
        double leftNorm = 0.0;
        double rightNorm = 0.0;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * (double) right[i];
            leftNorm += (double) left[i] * (double) left[i];
            rightNorm += (double) right[i] * (double) right[i];
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }

    private static byte[] solidGrayPng(int width, int height, int red, int green, int blue) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int rgb = ((red & 0xff) << 16) | ((green & 0xff) << 8) | (blue & 0xff);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, rgb);
            }
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", png), "PNG writer should be available");
        return png.toByteArray();
    }
}
