package com.scenicface.gate.ofiq;

import com.scenicface.gate.config.QualityProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs the OFIQ 1.0.3 reference implementation (OFIQSampleApp.exe) in a child process for one
 * uploaded image and parses its one-row CSV into an {@link OfiqResult}.
 *
 * <p>Each call gets its own directory under {@code java.io.tmpdir} that holds the uploaded
 * image, the output CSV and the merged stdout/stderr log; the directory is always removed in
 * a {@code finally} block. The app is started with its working directory set to
 * {@code <home>/win64} and with absolute {@code -c/-i/-o} paths.</p>
 *
 * <p>Any failure (spawn error, non-zero exit, timeout, missing CSV, malformed CSV) raises
 * {@link OfiqException}. Callers must not fall back to the heuristic report.</p>
 */
@Component
public class OfiqClient {

    /** Used when the app's stdout does not contain the library version banner. */
    public static final String FALLBACK_LIBRARY_VERSION = "1.0.3";

    public static final String UNIFIED_QUALITY_SCORE = "UnifiedQualityScore";
    public static final String SINGLE_FACE_PRESENT = "SingleFacePresent";
    public static final String INTER_EYE_DISTANCE = "InterEyeDistance";

    private static final String CSV_SCALAR_SUFFIX = ".scalar";
    private static final String ASSESSMENT_TIME_COLUMN = "assessment_time_in_ms";
    private static final Pattern LIBRARY_VERSION = Pattern.compile("OFIQ library version:\\s*([^\\s]+)");

    private final QualityProperties properties;

    public OfiqClient(QualityProperties properties) {
        this.properties = properties;
    }

    /**
     * Startup check for the default OFIQ provider: fail fast with a Chinese message when the
     * local OFIQ 1.0.3 installation is incomplete, instead of waiting for the first upload.
     * Runs only when the configured provider is "ofiq" (the OfiqClient bean also exists in
     * heuristic mode, where missing OFIQ files are irrelevant).
     */
    @PostConstruct
    void validateInstallation() {
        String provider = properties.getProvider();
        if (provider == null || !"ofiq".equals(provider.trim().toLowerCase(Locale.ROOT))) {
            return;
        }
        Path home = Path.of(properties.getOfiq().getHome()).toAbsolutePath().normalize();
        Path exe = home.resolve("win64").resolve("OFIQSampleApp.exe");
        Path config = home.resolve("data").resolve("ofiq_config.jaxn");
        Path model = home.resolve("data").resolve("models").resolve("unified_quality_score")
                .resolve("magface_iresnet50_norm.onnx");
        List<Path> missing = new ArrayList<>();
        for (Path path : List.of(exe, config, model)) {
            if (!Files.isRegularFile(path) || !isNonEmpty(path)) {
                missing.add(path);
            }
        }
        if (!missing.isEmpty()) {
            StringBuilder message = new StringBuilder();
            message.append("OFIQ 质量门禁资源不完整（app.quality.provider=ofiq），应用启动中止。缺少或无效的文件：");
            for (Path path : missing) {
                message.append(System.lineSeparator()).append("  - ").append(path);
            }
            message.append(System.lineSeparator())
                    .append("请先运行 start.cmd bootstrap（或 scripts\\bootstrap.ps1）下载 OFIQ 1.0.3 资源；")
                    .append("如只需临时使用启发式质量门禁，可加参数 --app.quality.provider=heuristic。");
            throw new IllegalStateException(message.toString());
        }
    }

    private static boolean isNonEmpty(Path path) {
        try {
            return Files.size(path) > 0L;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Runs OFIQSampleApp.exe for one image. Never returns null and never falls back on error.
     * The timeout comes from {@code app.quality.ofiq.timeout-ms} (default 120000 ms).
     */
    public OfiqResult analyze(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new OfiqException("OFIQ 质量评估失败：图片内容为空");
        }
        Path tempDir = null;
        Process process = null;
        try {
            Path tmpRoot = Path.of(System.getProperty("java.io.tmpdir"));
            Files.createDirectories(tmpRoot); // surefire may point java.io.tmpdir at a missing target/tmp
            tempDir = Files.createTempDirectory(tmpRoot, "scenic-ofiq-");
            Path image = tempDir.resolve("upload" + imageExtension(imageBytes));
            Files.write(image, imageBytes);
            Path csv = tempDir.resolve("ofiq-result.csv");
            Path log = tempDir.resolve("ofiq.log");

            Path home = Path.of(properties.getOfiq().getHome()).toAbsolutePath().normalize();
            Path workDir = home.resolve("win64");
            Path exe = workDir.resolve("OFIQSampleApp.exe");
            Path config = home.resolve("data").resolve("ofiq_config.jaxn");
            if (!Files.isRegularFile(exe)) {
                throw new OfiqException("OFIQ 可执行文件不存在: " + exe);
            }
            if (!Files.isRegularFile(config)) {
                throw new OfiqException("OFIQ 配置文件不存在: " + config);
            }

            List<String> command = List.of(
                    exe.toString(),
                    "-c", config.toString(),
                    "-i", image.toAbsolutePath().toString(),
                    "-o", csv.toAbsolutePath().toString()
            );
            ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(workDir.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(log.toFile());
            process = builder.start();

            long timeoutMs = Math.max(1L, properties.getOfiq().getTimeoutMs());
            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
                throw new OfiqException("OFIQ 质量评估超时（超过 " + timeoutMs + " ms）");
            }

            int exitCode = process.exitValue();
            String logText = readLog(log);
            if (exitCode != 0) {
                throw new OfiqException("OFIQ 子进程异常退出（exit=" + exitCode + "）" + logTail(logText));
            }
            if (!Files.isRegularFile(csv)) {
                throw new OfiqException("OFIQ 未生成结果 CSV" + logTail(logText));
            }
            String csvText = Files.readString(csv, StandardCharsets.UTF_8);
            return parseCsv(csvText, extractLibraryVersion(logText));
        } catch (IOException e) {
            throw new OfiqException("无法运行 OFIQ：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OfiqException("OFIQ 质量评估被中断", e);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                try {
                    process.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            deleteRecursively(tempDir);
        }
    }

    /** Extracts the running OFIQ version from the sample app's log; falls back to 1.0.3. */
    public static String extractLibraryVersion(String logText) {
        if (logText != null) {
            Matcher matcher = LIBRARY_VERSION.matcher(logText);
            if (matcher.find()) {
                String version = matcher.group(1).trim();
                if (!version.isEmpty()) {
                    return version;
                }
            }
        }
        return FALLBACK_LIBRARY_VERSION;
    }

    /**
     * Parses the one-row semicolon-separated CSV written by OFIQSampleApp. A trailing semicolon
     * (and blank lines) are tolerated; the column count, required columns and scalar ranges
     * are validated. Values of -1 are kept as-is and mean FailureToAssess.
     */
    public static OfiqResult parseCsv(String csvContent, String libraryVersion) {
        if (csvContent == null || csvContent.isBlank()) {
            throw new OfiqException("OFIQ CSV 为空");
        }
        String text = csvContent;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        List<String> rows = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (!line.isBlank()) {
                rows.add(line);
            }
        }
        if (rows.size() < 2) {
            throw new OfiqException("OFIQ CSV 缺少表头或结果行");
        }
        List<String> header = splitCsvLine(rows.get(0));
        List<String> values = splitCsvLine(rows.get(1));
        if (header.size() != values.size()) {
            throw new OfiqException("OFIQ CSV 列数不一致: 表头 " + header.size() + " 列，数据 " + values.size() + " 列");
        }
        Map<String, Integer> columnIndex = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            columnIndex.putIfAbsent(header.get(i), i);
        }
        if (!columnIndex.containsKey(UNIFIED_QUALITY_SCORE + CSV_SCALAR_SUFFIX)) {
            throw new OfiqException("OFIQ CSV 缺少列: " + UNIFIED_QUALITY_SCORE + CSV_SCALAR_SUFFIX);
        }
        if (!columnIndex.containsKey(SINGLE_FACE_PRESENT + CSV_SCALAR_SUFFIX)) {
            throw new OfiqException("OFIQ CSV 缺少列: " + SINGLE_FACE_PRESENT + CSV_SCALAR_SUFFIX);
        }
        if (!columnIndex.containsKey(INTER_EYE_DISTANCE + CSV_SCALAR_SUFFIX)) {
            throw new OfiqException("OFIQ CSV 缺少列: " + INTER_EYE_DISTANCE + CSV_SCALAR_SUFFIX);
        }
        if (!columnIndex.containsKey(ASSESSMENT_TIME_COLUMN)) {
            throw new OfiqException("OFIQ CSV 缺少列: " + ASSESSMENT_TIME_COLUMN);
        }

        LinkedHashMap<String, Double> scalarScores = new LinkedHashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String name = header.get(i);
            if (!name.endsWith(CSV_SCALAR_SUFFIX) || name.length() == CSV_SCALAR_SUFFIX.length()) {
                continue;
            }
            String measure = name.substring(0, name.length() - CSV_SCALAR_SUFFIX.length());
            scalarScores.put(measure, parseScalar(values.get(i), name));
        }
        Double unified = scalarScores.get(UNIFIED_QUALITY_SCORE);
        if (unified == null) {
            throw new OfiqException("OFIQ CSV 缺少 UnifiedQualityScore.scalar 的数值");
        }
        double timeValue = parseNumber(values.get(columnIndex.get(ASSESSMENT_TIME_COLUMN)), ASSESSMENT_TIME_COLUMN);
        if (!Double.isFinite(timeValue) || timeValue < 0) {
            throw new OfiqException("OFIQ CSV 的 assessment_time_in_ms 非法: " + values.get(columnIndex.get(ASSESSMENT_TIME_COLUMN)));
        }
        String version = (libraryVersion == null || libraryVersion.isBlank())
                ? FALLBACK_LIBRARY_VERSION : libraryVersion.trim();
        return new OfiqResult(version, unified, scalarScores, Math.round(timeValue));
    }

    /** Convenience overload: parses CSV without a version banner (uses the 1.0.3 fallback). */
    public static OfiqResult parseCsv(String csvContent) {
        return parseCsv(csvContent, FALLBACK_LIBRARY_VERSION);
    }

    private static List<String> splitCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        for (String field : line.split(";", -1)) {
            fields.add(field.trim());
        }
        while (!fields.isEmpty() && fields.get(fields.size() - 1).isEmpty()) {
            fields.remove(fields.size() - 1);
        }
        return fields;
    }

    private static double parseScalar(String raw, String column) {
        double value = parseNumber(raw, column);
        if (value != -1.0 && !(value >= 0.0 && value <= 100.0)) {
            throw new OfiqException("OFIQ CSV 的 scalar 超出 [0,100]（或 -1）: " + column + "=" + raw);
        }
        return value;
    }

    private static double parseNumber(String raw, String column) {
        try {
            double value = Double.parseDouble(raw.trim());
            if (!Double.isFinite(value)) {
                throw new OfiqException("OFIQ CSV 数值非法: " + column + "=" + raw);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new OfiqException("OFIQ CSV 数值非法: " + column + "=" + raw, e);
        }
    }

    private static String readLog(Path log) {
        if (!Files.isRegularFile(log)) {
            return "";
        }
        try {
            return decodeText(Files.readAllBytes(log));
        } catch (IOException e) {
            return "";
        }
    }

    /** The sample app log may be UTF-8 or UTF-16 (Windows PowerShell redirection adds a BOM). */
    private static String decodeText(byte[] bytes) {
        if (bytes.length >= 2) {
            int first = bytes[0] & 0xFF;
            int second = bytes[1] & 0xFF;
            if (first == 0xFF && second == 0xFE) {
                return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
            }
            if (first == 0xFE && second == 0xFF) {
                return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
            }
            if (bytes.length >= 4 && bytes[1] == 0 && bytes[3] == 0) {
                return new String(bytes, StandardCharsets.UTF_16LE);
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String logTail(String logText) {
        if (logText == null || logText.isBlank()) {
            return "";
        }
        String oneLine = logText.trim().replaceAll("\\s+", " ");
        if (oneLine.length() > 500) {
            oneLine = oneLine.substring(oneLine.length() - 500);
        }
        return "，日志: " + oneLine;
    }

    private static String imageExtension(byte[] bytes) {
        if (bytes.length >= 8 && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N'
                && bytes[3] == 'G') {
            return ".png";
        }
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
            return ".jpg";
        }
        if (bytes.length >= 2 && bytes[0] == 'B' && bytes[1] == 'M') {
            return ".bmp";
        }
        if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return ".webp";
        }
        return ".jpg";
    }

    private static void deleteRecursively(Path directory) {
        if (directory == null) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best-effort cleanup of our own temp directory
                }
            });
        } catch (IOException ignored) {
            // best-effort cleanup of our own temp directory
        }
    }
}
