# NOTICE — 第三方组件、模型与样例数据

本原型内没有打包 SmartJavaAI 或 OFIQ。下文列出当前实际使用到的第三方组件、模型和样例数据；它们是原型/评测用途，不等同于生产授权结论。

## 依赖（Maven 解析，不在仓库中保存二进制）

- Spring Boot 3.5.16 — Apache License 2.0
- bytedeco JavaCPP / opencv 4.11.0-1.5.12 (windows-x86_64) — Apache License 2.0（OpenCV 本体为 Apache 2.0，JavaCPP Presets 为 Apache 2.0）
- JavaCPP / OpenBLAS — Apache License 2.0 / BSD-3-Clause

## Face models（用 scripts/fetch-models.mjs 下载，models/ 不入 git）

- YuNet: `face_detection_yunet_2023mar.onnx`，来自 [opencv/opencv_zoo · face_detection_yunet](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet)，目录内 LICENSE 为 **MIT**（Copyright (c) 2020 Shiqi Yu）。
- SFace: `face_recognition_sface_2021dec.onnx`，来自 [opencv/opencv_zoo · face_recognition_sface](https://github.com/opencv/opencv_zoo/tree/main/models/face_recognition_sface)，目录内 LICENSE 为 **Apache License 2.0**。
- 模型下载地址为 opencv_zoo 仓内 media.githubusercontent.com 链接（见 scripts/fetch-models.mjs）。

## sample-data（仅供离线单元测试/演示）

`sample-data/` 里的 6 张人像来自 [ageitgey/face_recognition](https://github.com/ageitgey/face_recognition) 的 examples（源码仓库为 MIT License）。这些照片是从公开来源收集的测试样例，版权归原始权利人；本仓库只用于**离线测试和原型演示**，不得用于商业宣传、训练、身份核验或再分发。

## 参考但未打包

- OFIQ（BSI，MIT）：现已接入，作为默认质量评估引擎。运行文件放在 gitignore 的 `ofiq/`，来自 eu-LISA 的 OFIQ-PrecompiledBinaries.zip（OFIQ 1.0.3）。
  - 来源：https://resources.eulisa.europa.eu/research/OFIQ-PrecompiledBinaries.zip ；仓库：https://github.com/BSI-OFIQ/OFIQ-Project
  - OFIQ 本体 MIT（Copyright (c) 2024 Federal Office for Information Security, Germany）；`ofiq/docs/LICENSE.md` 说明依赖许可；模型/依赖另有各自的 LICENSE.md。
  - 未改 OFIQ 源码/二进制；运行时为官方预编译 win64 包。
- SmartJavaAI（geekwenjie，Mulan PSL v2）：只出现在调研与方案讨论中，不在依赖中。
