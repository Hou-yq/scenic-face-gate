#!/usr/bin/env node
/**
 * 下载景区刷脸原型所需的两个 OpenCV Zoo ONNX 模型。
 *
 * 用法:
 *   node scripts/fetch-models.mjs
 *   node scripts/fetch-models.mjs --force
 *
 * 不依赖 npm 包；Node 24 的全局 fetch 即可。已有文件大小在合理范围内会跳过，
 * --force 会强制重新下载。目标目录默认是项目根的 models/；测试时可用
 * SCENIC_FACE_MODELS_DIR 覆盖（非必需）。
 */
import { mkdir, rename, rm, stat, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";

const PROJECT_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const MODELS_DIR = process.env.SCENIC_FACE_MODELS_DIR
  ? path.resolve(process.env.SCENIC_FACE_MODELS_DIR)
  : path.join(PROJECT_ROOT, "models");

const MODEL_BASE_URL =
  "https://media.githubusercontent.com/media/opencv/opencv_zoo/main/models";

const MODELS = [
  {
    file: "face_detection_yunet_2023mar.onnx",
    url: `${MODEL_BASE_URL}/face_detection_yunet/face_detection_yunet_2023mar.onnx`,
    minBytes: 150_000,
    maxBytes: 2_000_000,
  },
  {
    file: "face_recognition_sface_2021dec.onnx",
    url: `${MODEL_BASE_URL}/face_recognition_sface/face_recognition_sface_2021dec.onnx`,
    minBytes: 25_000_000,
    maxBytes: 70_000_000,
  },
];

function printUsage() {
  console.log("用法: node scripts/fetch-models.mjs [--force]");
  console.log("  --force  即使 models/ 中已有合理大小的模型也重新下载");
  console.log("  --help   显示此帮助");
}

function parseArgs(argv) {
  let force = false;
  for (const arg of argv) {
    if (arg === "--force") {
      force = true;
    } else if (arg === "--help" || arg === "-h") {
      printUsage();
      process.exit(0);
    } else {
      console.error(`未知参数: ${arg}`);
      printUsage();
      process.exit(2);
    }
  }
  return { force };
}

function isPlausibleSize(bytes, model) {
  return bytes >= model.minBytes && bytes <= model.maxBytes;
}

async function getFileSize(file) {
  try {
    const info = await stat(file);
    return info.isFile() ? info.size : null;
  } catch (error) {
    if (error.code === "ENOENT") return null;
    throw error;
  }
}

async function downloadModel(model, target) {
  const partFile = `${target}.download-${process.pid}-${Date.now()}.part`;
  try {
    console.log(`[fetch] ${model.file}`);
    console.log(`        ${model.url}`);
    const response = await fetch(model.url, {
      redirect: "follow",
      signal: AbortSignal.timeout(180_000),
      headers: {
        "Accept": "application/octet-stream",
        "User-Agent": "scenic-face-gate-fetch-models/1.0",
      },
    });
    if (!response.ok) {
      let detail = "";
      try {
        detail = (await response.text()).slice(0, 300).replace(/\s+/g, " ");
      } catch {
        // 错误响应体不是必要信息。
      }
      throw new Error(`HTTP ${response.status} ${response.statusText}${detail ? `: ${detail}` : ""}`);
    }
    const bytes = Buffer.from(await response.arrayBuffer());
    if (!isPlausibleSize(bytes.length, model)) {
      throw new Error(
        `下载内容大小异常: ${bytes.length} bytes，期望 ${model.minBytes}..${model.maxBytes}`
      );
    }
    await writeFile(partFile, bytes);
    await rename(partFile, target);
    console.log(`[ok]    ${model.file}: ${bytes.length} bytes -> ${target}`);
    return bytes.length;
  } finally {
    await rm(partFile, { force: true }).catch(() => {});
  }
}

async function main() {
  const { force } = parseArgs(process.argv.slice(2));
  await mkdir(MODELS_DIR, { recursive: true });
  console.log(`模型目录: ${MODELS_DIR}`);

  let downloaded = 0;
  let skipped = 0;
  let failed = 0;

  for (const model of MODELS) {
    const target = path.join(MODELS_DIR, model.file);
    try {
      const existingSize = await getFileSize(target);
      if (existingSize !== null && !isPlausibleSize(existingSize, model)) {
        console.log(`[stale] ${model.file}: 现有 ${existingSize} bytes 大小不合理，将重新下载`);
      }
      if (!force && existingSize !== null && isPlausibleSize(existingSize, model)) {
        console.log(`[skip]  ${model.file}: 已存在且大小合理 (${existingSize} bytes) -> ${target}`);
        skipped += 1;
        continue;
      }
      await downloadModel(model, target);
      downloaded += 1;
    } catch (error) {
      failed += 1;
      console.error(`[FAIL]  ${model.file}: ${error?.message ?? error}`);
    }
  }

  console.log(`完成: 下载 ${downloaded}，跳过 ${skipped}，失败 ${failed}`);
  if (failed > 0) process.exitCode = 1;
}

main().catch((error) => {
  console.error(`[FATAL] ${error?.stack ?? error}`);
  process.exitCode = 1;
});
