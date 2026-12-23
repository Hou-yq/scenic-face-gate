# 10 — OFIQ 1.0.3 接入说明（默认质量 provider 为 ofiq）

- 日期：2026-12-23（Asia/Shanghai）。状态：**已接入代码与测试**；阈值仍是未标定初始值。
- 相关：[09 政策研究](09-ofiq-policy-research.md)、[00 契约](00-scope-and-contract.md)、[03 API 规范](03-api-spec.md)、[04 数据模型](04-data-model.md)、[06 评测方案](06-evaluation-and-thresholds.md)。
- 范围：OFIQ 只做**图像质量**，不是身份匹配分、不是活体结果。v0.1 仍 `livenessChecked=false`，不能用于真实放行。

## 1. 一句话结论

默认 `app.quality.provider=ofiq`：**旧启发式 hard gate + OFIQ 1.0.3**。旧阈值与 11 个旧 issue 全部保留，OFIQ 再追加 4 个 issue；`passed = heuristic.passed && ofiqIssues.isEmpty()`。UQS 合法时 `score=UnifiedQualityScore.scalar`、`policyVersion=ofiq-1.0.3-policy-v1`，并新增可选 `quality.ofiq`。OFIQ 进程失败 → 500 `INTERNAL_ERROR`，不写 VerificationRecord、不回退启发式。`--app.quality.provider=heuristic` 或 `APP_QUALITY_PROVIDER=heuristic` 可整体切回 `quality-v1`。

## 2. 质量门禁语义

### 2.1 OFIQ provider 的合并规则

`QualityService.assess(byte[], FaceAnalysis, QualityStage)` 先照旧计算启发式报告，再调用 `OfiqClient.analyze(bytes)`，最后 `OfiqQualityGate.merge(...)`：

1. **旧启发式 hard gate 仍在**：`app.quality.enrollment.*` / `capture.*` 的旧阈值和 `IMAGE_TOO_SMALL`、`NO_FACE`、`MULTIPLE_FACES`、`FACE_TOO_SMALL`、`FACE_TOO_LARGE`、`LOW_FACE_CONFIDENCE`、`TOO_DARK`、`TOO_BRIGHT`、`LOW_CONTRAST`、`BLURRY` 仍会让 `passed=false`。**即使旧 gate 已失败，OFIQ 仍会运行并合并**（测试 `ofiqProviderStillRunsOfiqWhenTheHeuristicGateFails`）。
2. **OFIQ 追加 4 个 issue**（阈值见 §2.2）：
   - `OFIQ_LOW_UNIFIED_QUALITY_SCORE`：UQS.scalar 合法且 `< T_UQS(stage)`；
   - `OFIQ_LOW_INTER_EYE_DISTANCE`：InterEyeDistance.scalar 合法且 `< T_IED(stage)`；
   - `OFIQ_SINGLE_FACE_PRESENT_FAILED`：SingleFacePresent.scalar 合法且 `< 100`；
   - `OFIQ_NOT_ASSESSABLE`：**任一 scalar**（包括非 gate 分量）为 `-1`、非有限或不在 `[0,100]`（FailureToAssess / 无效）。
3. `issues` = 旧 heuristic issues + OFIQ issues（旧在前；OFIQ 顺序 UQS → IED → SFP → NOT_ASSESSABLE）；客户端不得依赖顺序。
4. `passed = heuristic.passed && ofiqIssues.isEmpty()`（等价于 `issues` 为空）。**边界含等号**：只有 `<` 才失败——UQS=50、IED=50 在 ENROLLMENT 通过；SFP 只有正好 100 通过。
5. `IMAGE_UNREADABLE` 不调用 OFIQ：沿用 A-1（200 质量失败、score=null、metrics 全 null、issue=IMAGE_UNREADABLE）；`policyVersion` 仍跟随 provider（见 §2.4）。

### 2.2 当前阈值（全部未标定）

| stage | UnifiedQualityScore.scalar 下限 | InterEyeDistance.scalar 下限 | SingleFacePresent.scalar |
|---|---:|---:|---:|
| ENROLLMENT | 50 | 50 | = 100 |
| CAPTURE | 40 | 30 | = 100 |

- 来自 `application.yml` 的 `app.quality.ofiq.*`（`enrollment-min-unified-score: 50`、`capture-min-unified-score: 40`、`enrollment-min-inter-eye-distance: 50`、`capture-min-inter-eye-distance: 30`）。**不是 OFIQ 官方阈值，也不是现场标定结果**；只是初始占位，按 06 §6.1 重标后要 bump `policy-version`。
- 典型样例（`target/ofiq-*.csv`）：obama1 87/100/83、obama2 94/100/94、biden1 58/100/92、biden2 81/100/100、two_people 66/2/42、obama-240p（427×240）85/100/8（UQS/SFP/IED）。two_people 由 SFP、240p 由 IED 拦下；UQS 单独拦不住低分辨率。

### 2.3 4 个新增 issue code

| code | 触发 |
|---|---|
| `OFIQ_LOW_UNIFIED_QUALITY_SCORE` | UQS.scalar < 本 stage 阈值（50/40）；message 含实测值/阈值 |
| `OFIQ_LOW_INTER_EYE_DISTANCE` | InterEyeDistance.scalar < 本 stage 阈值（50/30） |
| `OFIQ_SINGLE_FACE_PRESENT_FAILED` | SingleFacePresent.scalar < 100（多脸或第二张脸过大） |
| `OFIQ_NOT_ASSESSABLE` | 任一 scalar `-1`/无效；例如无脸时 OFIQ 全 -1；或单个非 gate 分量失败 |

旧 issue code 在 OFIQ provider 下**仍然可能出现**（旧 hard gate 保留）；不要把“OFIQ 默认”理解为只剩这 4 个码。

### 2.4 score / metrics / policyVersion

- `score`：UQS.scalar 有效时等于它（0..100，越高越好，不是概率）；无效或 `-1` → `null`。即使 `passed=false`（如旧 `TOO_DARK` 使然），只要 UQS 有效，`score` 仍是 UQS 值。**默认 OFIQ 下不再是 100−扣分**；只有 heuristic provider 才是旧 `quality-v1` 展示分。`EnrollmentListItem.qualityScore` 仍取 `quality.score`，因此默认是 UQS。
- `metrics`：**仍是 `FaceAnalysis` 的旧 9 字段**（imageWidth…sharpnessLaplacianVar），含义/单位未变，不来自 OFIQ；不要拿 OFIQ 的 `LuminanceMean.raw`、`Sharpness.raw` 填入。
- `policyVersion`：OFIQ provider = `app.quality.ofiq.policy-version`（默认 `ofiq-1.0.3-policy-v1`），两个 stage 共用；heuristic provider = `app.quality.policy-version`（`quality-v1`）。`IMAGE_UNREADABLE` 也跟随 provider。

## 3. 配置与切换

`application.yml` 当前默认：

```yaml
app:
  quality:
    provider: ofiq            # 缺省运行时；可改 heuristic 切回旧质量门禁
    policy-version: quality-v1  # 仅 heuristic provider 用
    ofiq:
      home: ./ofiq
      timeout-ms: 120000
      policy-version: ofiq-1.0.3-policy-v1
      enrollment-min-unified-score: 50
      capture-min-unified-score: 40
      enrollment-min-inter-eye-distance: 50
      capture-min-inter-eye-distance: 30
```

- **切回启发式**：`--app.quality.provider=heuristic` 或环境变量 `APP_QUALITY_PROVIDER=heuristic`（启动参数；质量阈值不在 `/api/admin/config` 中，需重启生效）。其他值在 `QualityService` 构造时抛 `IllegalArgumentException`（启动失败）。
- **Java 类默认**：`new QualityProperties()` 的 `provider` 字段初始值是 `heuristic`（单测友好：不加载 application.yml 时保持旧行为）。**运行时默认是 application.yml 的 `ofiq`**；`QualityService` 的两参旧 `assess(FaceAnalysis, stage)` 永远走启发式，新调用用 `assess(byte[], FaceAnalysis, stage)`。
- **OFIQ 运行文件**：`ofiq/`（gitignore，约 500 MB；不提交）。来源 eu-LISA `https://resources.eulisa.europa.eu/research/OFIQ-PrecompiledBinaries.zip`；解压后需有 `<home>/win64/OFIQSampleApp.exe`、`<home>/data/ofiq_config.jaxn` 及 `data/models/`（当前 `ofiq/{win64,data,docs,tests}` 布局）。`ofiq.home` 默认 `./ofiq`；换路径用 `--app.quality.ofiq.home=...`。
- 版本现状：运行时日志打印 `OFIQ library version: 1.0.3`，代码从日志解析 `libraryVersion`（缺失时回退 `1.0.3`）；**当前不强制拦截非 1.0.3 版本**，部署时请核对（换版本应更新 policyVersion 并复测）。

## 4. 调用链与实现落点

- 入口：`EnrollmentService` / `VerificationService` 对已解码图片调用 `qualityService.assess(imageBytes, analysis, stage)`；解码失败时调用 `assessUnreadable(stage)`（不调用 OFIQ）。
- `config/QualityProperties.java`：`app.quality.provider`（默认 heuristic）与 `app.quality.ofiq.*`；`service/QualityService.java`：选 provider、调用 OFIQ、合并。
- `ofiq/OfiqClient.java`：每次调用在 `java.io.tmpdir` 建 `scenic-ofiq-*` 目录，写 `upload.<ext>`、`ofiq-result.csv`、`ofiq.log`；以 `win64` 为工作目录运行 `OFIQSampleApp.exe -c <config> -i <upload> -o <csv>`，超时 `timeout-ms`（默认 120 s），合并 stdout/stderr；要求 exit=0 且 CSV 可解析。**无跨请求复用/缓存**。
- `ofiq/OfiqQualityGate.java`：合并旧 heuristic 报告与 `OfiqResult`，生成 4 个 `OFIQ_*` issue + `OfiqDetails`；`ofiq/OfiqResult.java`：CSV 解析结果（28 个 scalar、版本、耗时）。
- `model/QualityReport.java`：新增可选 `ofiq` 字段（`@JsonInclude(NON_NULL)`）；`model/OfiqDetails.java`：对外 `quality.ofiq`。
- CSV 校验：必须有一行表头 + 一行结果；表头/数据列数一致；至少含 `UnifiedQualityScore.scalar`、`SingleFacePresent.scalar`、`InterEyeDistance.scalar`、`assessment_time_in_ms`；每个 scalar 必须是 `-1` 或有限 `[0,100]`（否则 OfiqException → 500）；`-1` 保留不替换。

## 5. 响应新增字段与示例

`quality.ofiq` 只在 OFIQ provider 实际评估了图像时出现；heuristic provider 或 `IMAGE_UNREADABLE` 时不存在（字段为 null 时被 `@JsonInclude(NON_NULL)` 省略）。字段如下：

| 字段 | 类型 | 说明 |
|---|---|---|
| `libraryVersion` | string | 从 OFIQSampleApp 日志解析的运行版本（例 1.0.3） |
| `version` | string | `libraryVersion` 的同值别名（便于按 name 读取；两者都序列化） |
| `unifiedQualityScore` | number\|null | UQS.scalar；无效/=-1 时 null |
| `componentScores` | object<string, number> | 28 个 measure 的 `.scalar`，以 measure 名为键（含 `UnifiedQualityScore`）；值可为 `-1` |
| `assessmentTimeMs` | integer | CSV 的 `assessment_time_in_ms`（OFIQ 内部耗时；不是接口 latency） |
| `failed` | string[] | scalar 无效（-1 等）的 measure 名；正常 `[]` |

示例（`obama1` 的真实 OFIQ scalar；`metrics` 数值只作示意）：

```json
"quality": {
  "passed": true,
  "score": 87.0,
  "stage": "ENROLLMENT",
  "policyVersion": "ofiq-1.0.3-policy-v1",
  "issues": [],
  "metrics": {"imageWidth":1024,"imageHeight":768,"faceCount":1,"faceConfidence":0.96,"faceWidthPx":310,"faceWidthRatio":0.303,"brightnessMean":122.4,"contrastStd":54.2,"sharpnessLaplacianVar":238.9},
  "ofiq": {
    "libraryVersion": "1.0.3",
    "version": "1.0.3",
    "unifiedQualityScore": 87.0,
    "componentScores": {
      "UnifiedQualityScore": 87, "BackgroundUniformity": 43, "IlluminationUniformity": 66,
      "LuminanceMean": 89, "LuminanceVariance": 99, "UnderExposurePrevention": 100,
      "OverExposurePrevention": 100, "DynamicRange": 89, "Sharpness": 99,
      "CompressionArtifacts": 100, "NaturalColour": 100, "SingleFacePresent": 100,
      "EyesOpen": 97, "MouthClosed": 79, "EyesVisible": 100, "MouthOcclusionPrevention": 100,
      "FaceOcclusionPrevention": 100, "InterEyeDistance": 83, "HeadSize": 1,
      "LeftwardCropOfTheFaceImage": 100, "RightwardCropOfTheFaceImage": 100,
      "MarginAboveOfTheFaceImage": 3, "MarginBelowOfTheFaceImage": 100, "HeadPoseYaw": 100,
      "HeadPosePitch": 99, "HeadPoseRoll": 100, "ExpressionNeutrality": 12, "NoHeadCoverings": 100
    },
    "assessmentTimeMs": 412,
    "failed": []
  }
}
```

注意：`componentScores` 只有 scalar；没有 raw、没有 `configSha256`、没有 `errors`（这些是 09 号建议稿里的提案，未实现）。无脸图像会是 heuristic 的 `NO_FACE` + OFIQ 的 `OFIQ_NOT_ASSESSABLE`；若旧 heuristic 未报 NO_FACE，则只剩 `OFIQ_NOT_ASSESSABLE`。

## 6. 失败 / 异常语义（fail-closed）

| 情况 | 行为 |
|---|---|
| OFIQ 可执行文件/配置缺失、spawn IOException、初始化失败 | `OfiqException` → HTTP 500 `INTERNAL_ERROR`；不写 VerificationRecord；不静默回退 |
| 超时（默认 120000 ms） | 强制杀子进程（等 5 s）→ 500；不写记录 |
| 非零退出 | 500；stderr/log 只进内部日志，不回给客户端 |
| 无 CSV / CSV 为空 / 缺表头或行 / 列数不一致 / 缺必需列 / scalar 越界或 NaN / assessment_time 非法 | 500 `INTERNAL_ERROR`（不是 200 质量失败）。实测：exit 0 也可能只生成单列 CSV，故 exit 0 不算成功 |
| 任一 scalar == -1/无效 | **不是 500**：OFIQ 结果有效返回，加 `OFIQ_NOT_ASSESSABLE`、passed=false；UQS 无效时 score=null；`ofiq.failed` 列出名字 |
| 全部 scalar == -1（无脸常见） | 200 质量失败（passed=false、score=null、OFIQ_NOT_ASSESSABLE + 旧 NO_FACE）；不是异常 |
| 旧启发式已失败 | 仍调用 OFIQ 并合并；passed 仍 false，score 仍可为有效 UQS |
| 解码失败（FaceEngineException IMAGE_UNREADABLE） | 200 质量失败；不调用 OFIQ；ofiq 省略；policyVersion 跟随 provider |
| provider 为未知值 | 启动时 QualityService 构造抛 IllegalArgumentException |

500 用既有统一错误体 `{"error":{"code":"INTERNAL_ERROR","message":"..."}}`（GlobalExceptionHandler 的通用异常分支）；不写 VerificationRecord 依据 A-18（验证：`OfiqProviderSpringWiringTest` 用 mock 抛 OfiqException，断言 500 且 enrollment 数不变）。**不自动切换/回退到 heuristic**。

## 7. 性能

- 单次 OFIQ 约 6 s：新进程初始化 5.5–5.8 s + 单图 assessment 0.4–0.6 s（`assessment_time_in_ms` 样本 412；conformance 515–637 ms）；`timeout-ms` 默认 120000（2 分钟）。
- 每次可判定上传都会启动一个 `OFIQSampleApp.exe` 进程（无 worker 池/无缓存）；所以默认 OFIQ provider 的每次建档/核验会明显慢于旧 heuristic 的约 320 ms 示例。`latencyMs` 会包含这段耗时。
- 后续降延迟：常驻 worker / JNI / 复用已加载模型（未实现）。当前超时值只是保护，不是性能目标。

## 8. 隐私与合规注意（新增临时文件）

- **OFIQ CLI 需要把上传图写到临时文件**：`OfiqClient` 在 `java.io.tmpdir` 下创建 `scenic-ofiq-*` 目录，写 `upload.<ext>`（就是请求的图片字节）、CSV、日志；调用结束（含异常/超时）在 `finally` 中递归删除。此前“原图只在内存、从不落盘”的表述在 OFIQ provider 下**不再严格成立**，应改为“持久层不存原图；OFIQ 评估期间有一次性的本机临时副本，立即删除”。
- 删除是 best-effort：`deleteRecursively` 吞掉 IOException；JVM 崩溃/被杀/磁盘故障时可能残留 `java.io.tmpdir/scenic-ofiq-*`。上线前需：专用 tmp 根目录 + 权限收紧、启动/定时清理孤儿目录、删除失败告警、日志不写图片内容、禁止把 upload 日志化；这是临时副本，不得当缓存或留存。
- `ofiq.log` stdout/stderr 可能含路径/错误文本；留在临时目录且随目录删除；不得回给客户端。
- 这在 `docs/04` §6.4 的原图禁止落盘硬约束中是**唯一获准的临时处理例外**；`state.json`/日志/审计仍不得存原图。合规结论不变：仍无活体、未标定、无鉴权，OFIQ 接入不算 ISO/IEC 29794-5 认证，也不能让系统用于真实放行。

## 9. 验证证据（Lead 提供，2026-12-23）

- OFIQ 1.0.3 在 4 张 conformance 图（b-01-smile、b-06-mask、c-01-frontal、c-07-twofaces）上与 `ofiq/win64/table.csv` 的全部数值一致（assessment_time 除外）。这只证明实现符合性，不是阈值标定。
- 新增测试覆盖：`OfiqClientCsvTest`（CSV 解析/非法输入/-1）、`OfiqQualityGateTest`（合并/阈值边界/issue）、`QualityServiceProviderTest`（provider 切换、无回退、unreadable 跟随 policy）、`OfiqProviderSpringWiringTest`（默认 yml=ofiq、JSON 序列化、500 不写记录）、`OfiqClientIntegrationTest`（真实子进程，需开启）。
- 默认测试：**81 run / 0 fail / 1 skipped**（integration 被跳过；不需要 OFIQ 安装）；开启 `OFIQ_INTEGRATION=true`（或 `-Dofiq.integration=true`）：**81 / 0 / 0，约 44 s**。
- 旧 59 个测试中针对 heuristic 的断言仍由 `QualityProperties` 默认 heuristic 与 heuristic provider 路径保留；默认 yml=ofiq 的 Spring 上下文测试单独覆盖。

## 10. 仍未标定与下一步

- **全部阈值仍未用景区现场数据标定**：UQS 50/40、IED 50/30 只是初始值；SFP=100 是逻辑要求而非统计阈值。按 [06](06-evaluation-and-thresholds.md) §6.1：人工标 USABLE/RETRY，报 QRR/Q-FRR/Q-FAR、逐 issue、分层 fairness、下游 FNMR。
- 这是“旧启发式 hard gate + OFIQ”的混合门禁，不是纯 OFIQ gate；对外别写“质量评估完全由 OFIQ 决定”。
- 未实现的可选 S2：`EyesVisible.scalar`、`FaceOcclusionPrevention.scalar` 阈值（建议 ENROLLMENT 先试；见 [09](09-ofiq-policy-research.md) §3.2）——需先标定。
- 待办：常驻 worker/JNI 把 6 s 降下来；把孤儿临时目录清理与权限做成测试；校准阈值并冻结 config；更新 UI/文案中 heuristic 的残留；评估 UQS 对低分辨率外缺陷的补充价值。
- 与 09 号建议稿的差异（以代码/本文为准）：旧 heuristic issues 未废弃；多脸码用 `OFIQ_SINGLE_FACE_PRESENT_FAILED` 而非复用 `MULTIPLE_FACES`；`OFIQ_NOT_ASSESSABLE` 看任一 scalar（不限 gate）；`ofiq` 用 `libraryVersion`/`version`/`unifiedQualityScore`/`componentScores`/`assessmentTimeMs`/`failed`，没有 raw/configSha256/errors；timeout 默认 120000 ms；ENROLLMENT UQS 初始用 50 不是 60。

## 11. 参考

- OFIQ Project（源码、refman、报告）：https://github.com/BSI-OFIQ/OFIQ-Project ; https://bsi.bund.de/dok/OFIQ-e
- OFIQ FAQ（阈值由用例决定、标准不定义阈值、偏差）：https://www.eulisa.europa.eu/sites/default/files/documents/ofiq-faq.pdf
- Public Report V1.2：https://github.com/BSI-OFIQ/OFIQ-Project/blob/main/doc/reports/Public_Report_V1.2_2024_11_06.pdf
- 预编译包：https://resources.eulisa.europa.eu/research/OFIQ-PrecompiledBinaries.zip ; 许可：`ofiq/docs/LICENSE.md`、[NOTICE.md](../NOTICE.md)
- 细节政策研究（未标定阈值、raw/scalar、HeadSize 误区、评分/引文）：[09-ofiq-policy-research.md](09-ofiq-policy-research.md)
