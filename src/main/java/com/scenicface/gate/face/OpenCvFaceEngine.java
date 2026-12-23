package com.scenicface.gate.face;

import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.opencv.opencv_core.Mat;
import org.bytedeco.opencv.opencv_core.Size;
import org.bytedeco.opencv.opencv_objdetect.FaceDetectorYN;
import org.bytedeco.opencv.opencv_objdetect.FaceRecognizerSF;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.bytedeco.opencv.global.opencv_core.CV_32F;
import static org.bytedeco.opencv.global.opencv_core.CV_64F;
import static org.bytedeco.opencv.global.opencv_core.CV_8UC1;
import static org.bytedeco.opencv.global.opencv_core.meanStdDev;
import static org.bytedeco.opencv.global.opencv_imgcodecs.IMREAD_COLOR;
import static org.bytedeco.opencv.global.opencv_imgcodecs.imdecode;
import static org.bytedeco.opencv.global.opencv_imgproc.COLOR_BGR2GRAY;
import static org.bytedeco.opencv.global.opencv_imgproc.Laplacian;
import static org.bytedeco.opencv.global.opencv_imgproc.cvtColor;

/**
 * OpenCV YuNet (detection) + SFace (128-dimensional embedding) 的人脸分析实现。
 *
 * <p>只负责检测和度量：单张图中所有人脸都计数，并取面积最大的一张脸做质量度量和特征提取。
 * 质量阈值、业务决策和存储由上层负责。无脸不是错误，会返回 faceCount=0，
 * 但整图亮度、对比度、清晰度仍然有效。</p>
 *
 * <p>JavaCPP 的 FaceDetectorYN 保存输入尺寸等可变状态，不能跨线程并发使用。
 * 这里用同一个对象锁串行化 analyze/close，模型只需加载一次。调用方可在应用关闭时调用
 * {@link #close()} 释放 native 模型；即使不调用，进程退出时也会由 JavaCPP 回收。</p>
 */
public final class OpenCvFaceEngine implements FaceEngine, AutoCloseable {

    public static final String MODEL_VERSION = "yunet-2023mar+sface-2021dec";
    static final String YUNET_MODEL_FILE = "face_detection_yunet_2023mar.onnx";
    static final String SFACE_MODEL_FILE = "face_recognition_sface_2021dec.onnx";

    private static final float SCORE_THRESHOLD = 0.6f;
    private static final float NMS_THRESHOLD = 0.3f;
    private static final int TOP_K = 5000;
    private static final int EMBEDDING_SIZE = 128;
    private static final int YUNET_COLUMNS = 15;
    private static final int SCORE_COLUMN = 14;

    private final FaceDetectorYN detector;
    private final FaceRecognizerSF recognizer;
    private boolean closed;

    /**
     * 从 modelsDir 加载 YuNet 和 SFace 模型。模型缺失或加载失败时 fail-fast。
     *
     * @param modelsDir 存放两个 ONNX 文件的目录
     */
    public OpenCvFaceEngine(Path modelsDir) {
        if (modelsDir == null) {
            throw new FaceEngineException("MODEL_NOT_FOUND", "模型目录不能为空");
        }
        Path modelDir = modelsDir.toAbsolutePath().normalize();
        Path yunetPath = requireModelFile(modelDir, YUNET_MODEL_FILE, "人脸检测");
        Path sfacePath = requireModelFile(modelDir, SFACE_MODEL_FILE, "人脸特征");

        FaceDetectorYN createdDetector = null;
        FaceRecognizerSF createdRecognizer = null;
        try (Size initialSize = new Size(320, 320)) {
            createdDetector = FaceDetectorYN.create(
                    yunetPath.toString(), "", initialSize,
                    SCORE_THRESHOLD, NMS_THRESHOLD, TOP_K, 0, 0);
            if (createdDetector == null || createdDetector.isNull()) {
                throw new IllegalStateException("FaceDetectorYN.create 返回空对象");
            }
            createdDetector.setScoreThreshold(SCORE_THRESHOLD);
            createdDetector.setNMSThreshold(NMS_THRESHOLD);
            createdDetector.setTopK(TOP_K);

            createdRecognizer = FaceRecognizerSF.create(sfacePath.toString(), "");
            if (createdRecognizer == null || createdRecognizer.isNull()) {
                throw new IllegalStateException("FaceRecognizerSF.create 返回空对象");
            }
        } catch (RuntimeException | LinkageError e) {
            closeQuietly(createdRecognizer);
            closeQuietly(createdDetector);
            throw new FaceEngineException(
                    "MODEL_LOAD_FAILED",
                    "人脸模型加载失败，请确认 YuNet 和 SFace 的 ONNX 文件完整且可读",
                    e);
        }
        this.detector = createdDetector;
        this.recognizer = createdRecognizer;
    }

    @Override
    public String modelVersion() {
        return MODEL_VERSION;
    }

    @Override
    public FaceAnalysis analyze(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw unreadableImage(null);
        }
        synchronized (this) {
            ensureOpen();
            // Keep both the BytePointer and its Mat view alive until imdecode returns.
            try (BytePointer encodedBytes = new BytePointer(imageBytes);
                 Mat encodedMat = new Mat(1, imageBytes.length, CV_8UC1, encodedBytes);
                 Mat decoded = decodeImage(encodedMat)) {
                return analyzeDecoded(decoded);
            }
        }
    }

    private FaceAnalysis analyzeDecoded(Mat image) {
        int imageWidth = image.cols();
        int imageHeight = image.rows();
        ImageStats stats = measureImage(image);

        try (Mat faces = new Mat()) {
            try (Size inputSize = image.size()) {
                detector.setInputSize(inputSize);
            }
            detector.detect(image, faces);
            // OpenCV 4.11 can return a smaller count than the actual output rows
            // (e.g. two_people.jpg returns 1 while faces.rows() == 2). The matrix is authoritative.
            int faceCount = faces.rows();
            if (faceCount <= 0) {
                return new FaceAnalysis(
                        imageWidth, imageHeight, 0,
                        null, null, null,
                        stats.brightnessMean(), stats.contrastStd(), stats.sharpnessLaplacianVar(),
                        null);
            }
            if (faces.cols() < YUNET_COLUMNS || faces.depth() != CV_32F || faces.channels() != 1) {
                throw new FaceEngineException("FACE_ANALYSIS_FAILED", "人脸检测结果格式异常");
            }

            int bestFaceRow = findLargestFace(faces, faceCount);
            float faceWidth = floatAt(faces.data(), faces.step(), bestFaceRow, 2);
            float faceConfidence = floatAt(faces.data(), faces.step(), bestFaceRow, SCORE_COLUMN);
            float[] embedding;
            try (Mat faceRow = faces.row(bestFaceRow);
                 Mat aligned = new Mat();
                 Mat feature = new Mat()) {
                recognizer.alignCrop(image, faceRow, aligned);
                if (aligned.empty()) {
                    throw new FaceEngineException("FACE_ANALYSIS_FAILED", "人脸对齐失败，无法提取特征");
                }
                recognizer.feature(aligned, feature);
                embedding = copyEmbedding(feature);
            }

            return new FaceAnalysis(
                    imageWidth, imageHeight, faceCount,
                    (double) faceConfidence,
                    (double) faceWidth,
                    (double) faceWidth / (double) imageWidth,
                    stats.brightnessMean(), stats.contrastStd(), stats.sharpnessLaplacianVar(),
                    embedding);
        } catch (FaceEngineException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            throw new FaceEngineException(
                    "FACE_ANALYSIS_FAILED", "人脸分析失败，请稍后重试", e);
        }
    }

    /** 灰度图亮度均值/对比度标准差，以及 CV_64F Laplacian 的标准差平方（方差）。 */
    private static ImageStats measureImage(Mat image) {
        try (Mat gray = new Mat()) {
            cvtColor(image, gray, COLOR_BGR2GRAY);
            double[] grayStats = meanAndStd(gray);
            try (Mat laplacian = new Mat()) {
                Laplacian(gray, laplacian, CV_64F);
                double[] laplacianStats = meanAndStd(laplacian);
                return new ImageStats(
                        grayStats[0],
                        grayStats[1],
                        laplacianStats[1] * laplacianStats[1]);
            }
        }
    }

    /** meanStdDev 的两个输出都是 1x1 CV_64F Mat。 */
    private static double[] meanAndStd(Mat source) {
        try (Mat mean = new Mat(); Mat stddev = new Mat()) {
            meanStdDev(source, mean, stddev);
            if (mean.empty() || stddev.empty()) {
                throw new FaceEngineException("FACE_ANALYSIS_FAILED", "图像质量统计失败");
            }
            return new double[]{mean.data().getDouble(0), stddev.data().getDouble(0)};
        }
    }

    /** YuNet 每行 15 个 float：x, y, w, h, 5 个关键点(x,y), score；面积按检测框宽*高。 */
    private static int findLargestFace(Mat faces, int faceCount) {
        BytePointer data = faces.data();
        long step = faces.step();
        int bestRow = -1;
        double bestArea = -1.0d;
        for (int row = 0; row < faceCount; row++) {
            float width = floatAt(data, step, row, 2);
            float height = floatAt(data, step, row, 3);
            if (!Float.isFinite(width) || !Float.isFinite(height) || width <= 0.0f || height <= 0.0f) {
                continue;
            }
            double area = (double) width * (double) height;
            if (area > bestArea) {
                bestArea = area;
                bestRow = row;
            }
        }
        if (bestRow < 0) {
            throw new FaceEngineException("FACE_ANALYSIS_FAILED", "未找到有效的人脸检测框");
        }
        return bestRow;
    }

    private static float floatAt(BytePointer data, long rowStep, int row, int column) {
        return data.getFloat(row * rowStep + (long) column * Float.BYTES);
    }

    /** SFace.feature 输出 1x128 CV_32F；原样拷贝，不额外做 L2 归一化。 */
    private static float[] copyEmbedding(Mat feature) {
        if (feature.empty()
                || feature.total() != EMBEDDING_SIZE
                || feature.channels() != 1
                || feature.depth() != CV_32F
                || !feature.isContinuous()) {
            throw new FaceEngineException("FACE_ANALYSIS_FAILED", "人脸特征维度异常，期望 128 维 SFace 特征");
        }
        float[] embedding = new float[EMBEDDING_SIZE];
        BytePointer featureData = feature.data();
        for (int i = 0; i < EMBEDDING_SIZE; i++) {
            embedding[i] = featureData.getFloat((long) i * Float.BYTES);
        }
        return embedding;
    }

    private static Mat decodeImage(Mat encoded) {
        Mat image = null;
        try {
            image = imdecode(encoded, IMREAD_COLOR);
            if (image == null || image.empty()) {
                closeQuietly(image);
                throw unreadableImage(null);
            }
            return image;
        } catch (FaceEngineException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            closeQuietly(image);
            throw unreadableImage(e);
        }
    }

    private static FaceEngineException unreadableImage(Throwable cause) {
        String message = "图片无法读取或已损坏，请上传有效的 JPG、PNG 或 WebP 图片";
        return cause == null
                ? new FaceEngineException("IMAGE_UNREADABLE", message)
                : new FaceEngineException("IMAGE_UNREADABLE", message, cause);
    }

    private static Path requireModelFile(Path dir, String fileName, String description) {
        Path path = dir.resolve(fileName);
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
            throw new FaceEngineException(
                    "MODEL_NOT_FOUND",
                    description + "模型文件不存在或不可读：" + path);
        }
        return path;
    }

    private void ensureOpen() {
        if (closed) {
            throw new FaceEngineException("ENGINE_CLOSED", "人脸引擎已关闭");
        }
    }

    /** 释放 native 模型。关闭后 analyze 会抛出 ENGINE_CLOSED；重复调用是幂等的。 */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            detector.close();
        } finally {
            recognizer.close();
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (RuntimeException | LinkageError ignored) {
            // Best-effort cleanup while constructing/failing.
        } catch (Exception ignored) {
            // AutoCloseable declares checked Exception; native wrappers throw unchecked.
        }
    }

    private record ImageStats(
            double brightnessMean,
            double contrastStd,
            double sharpnessLaplacianVar) {
    }
}
