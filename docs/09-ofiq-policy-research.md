# 09 — OFIQ 1.0.3 质量门禁：政策与映射研究（给 Lead 的可执行建议）

- 日期：2026-12-23（Asia/Shanghai）
- 角色：ofiq-analyst。写入范围：仅本文件；未改代码 / 契约 / git，未 commit。
- 基线：`00-scope-and-contract.md` §5.2/§6、`03-api-spec.md` 附录 A（A-1、A-18）、`04-data-model.md` §3.1。
- 状态：**建议稿。所有数值阈值都是未标定初始值，不是 OFIQ 官方阈值，未经现场验证。**
- **实施状态（2026-12-23，优先）**：OFIQ 已接入；**实际行为以 [10](10-ofiq-integration.md) 与代码为准**。本文是接入前的政策研究建议稿，不是实现规格。已落地与本文不同的地方：① 旧启发式 hard gate（全部旧 issue / 阈值）仍保留，不是只用 OFIQ 三 gate；② 多脸 issue 是 `OFIQ_SINGLE_FACE_PRESENT_FAILED`，不是复用 `MULTIPLE_FACES`；③ `OFIQ_NOT_ASSESSABLE` 对任一 scalar 无效都触发；④ `quality.ofiq` 实际字段为 `libraryVersion`、`version`、`unifiedQualityScore`、`componentScores`、`assessmentTimeMs`、`failed`（没有 raw / `configSha256` / `errors`）；⑤ `timeout-ms` 默认 120000，ENROLLMENT UQS 初始 50（非 60）；⑥ 无脸 = heuristic 的 `NO_FACE`（若有）+ `OFIQ_NOT_ASSESSABLE`。下文中的“建议 / S1 / S2”等仅作研究记录；冲突以 docs/10 为准。

## 0. 结论先行

1. **语义**：`raw` 是各算法自己的原生值（像素、角度、比例、模型输出，量纲不一）；`scalar` 是按分量映射的 0–100 质量分（成功时为整数，越高越好；`-1` = FailureToAssess）。`UnifiedQualityScore.scalar`（下称 UQS）是整体识别效用分，不是概率、不是 SFace 匹配分、不是活体结论。
2. **初始门禁 S1（推荐起点，未标定）**：两个 stage 都用 `UnifiedQualityScore.scalar`、`SingleFacePresent.scalar == 100`、`InterEyeDistance.scalar` 三项 OFIQ gate。UQS 起点与 Lead 当前暂定一致：ENROLLMENT ≥ 50、CAPTURE ≥ 40；另建议 ENROLLMENT IED ≥ 50、CAPTURE IED ≥ 30。UQS 单独挡不住低分辨率：Lead 的 240p 样本 UQS 85 但 IED.scalar 8；two_people UQS 66 但 SFP.scalar 2。
3. **可选 S2（仅 ENROLLMENT 更严）**：S1 外再要求 `EyesVisible.scalar ≥ 50` 与 `FaceOcclusionPrevention.scalar ≥ 50`。会提高遮挡/眼镜误拒，先标定再用。`HeadSize`、crop/margin、`ExpressionNeutrality`、`MouthClosed`、`HeadPose*` 等首版不做门禁。
4. **兼容**：`quality` 顶层六字段与 `metrics` 九字段原样保留；新增可空 `ofiq` 子对象。成功时 `score = UQS.scalar`，`policyVersion = ofiq-1.0.3-policy-v1`；issue 能沿用就沿用 `NO_FACE`、`MULTIPLE_FACES`、`IMAGE_UNREADABLE`，新条件用 `OFIQ_*`。
5. **失败**：OFIQ 缺失、超时、非零退出、CSV 缺失/不完整 → fail-closed，500 `INTERNAL_ERROR`，不写 VerificationRecord（A-18），不静默回退启发式。合法 no-face 结果（exit 0、全部 scalar = -1）→ 200 质量失败（实际为 heuristic `NO_FACE` + `OFIQ_NOT_ASSESSABLE`）、score = null。阈值必须按 `06-evaluation-and-thresholds.md` §6.1 用自有数据重标。

## 1. 已在本地核对的事实（本建议的依据）

- **版本**：`ofiq/win64/OFIQSampleApp.exe` 运行打印 `OFIQ library version: 1.0.3`；4 张 conformance 图（smile / mask / frontal / twofaces）输出与 `ofiq/win64/table.csv` 全部数值逐项一致，仅 assessment_time 不同。本地 CSV 在 `target/ofiq-*.csv`。这是**符合性**证据，不是阈值标定。
- **列结构**：`table.csv` 共 58 列 = Filename + **28 个 measure** 的 raw + 同 28 个 `.scalar` + `assessment_time_in_ms`。28 个 measure = `UnifiedQualityScore` + 27 个 component（官方 FAQ 的 “27 quality components”）。不是 28 个 component 外加 UQS。
- **耗时**：新进程初始化 5.5–5.8 s；sample jpg 的 assessment_time 383–430 ms（总墙钟约 6 s），conformance 图 515–637 ms。若每请求起 `OFIQSampleApp.exe`，仅初始化就约 5.5 s，远高于现有 320 ms 级接口示例；要常驻/预热 worker，或显式接受延迟并排队。
- **无脸**：纯色无脸探针 exit 0、有 CSV 行；**28 个 raw 全 0、28 个 scalar 全 -1**、assessment_time 18–19 ms。`-1` 是 per-component FailureToAssess；不能只检查 UQS，也不能把 raw 0 当“评出 0 分”。
- **exit 0 ≠ 成功**：损坏图片探针 stderr 有 `[ERROR] failed to read image file`，exit 0，但 CSV 只有 `Filename;assessment_time_in_ms;` 的单列行；缺输入路径才 exit 1、无 CSV。必须校验表头、列数、行和数据（§5）。
- **官方口径**：FAQ 明确 UQS 阈值取决于系统与用例、“the standard does not define thresholds”；public report 说明原生值无统一量纲，映射后的 scalar 才是 [0,100] higher-is-better；refman 定义 scalar 为 [0,100]（-1 = failed/unassigned）。链接见 §7。

Lead 实测（`target/ofiq-*.csv`；只作 sanity check，**不是标定**）：

| 样本 | UQS.scalar | SingleFacePresent.scalar | InterEyeDistance raw / scalar | S1 ENROLLMENT（UQS 50） | S1 CAPTURE（UQS 40） |
|---|---:|---:|---:|---|---|
| obama1 | 87 | 100 | 101.1 / 83 | pass | pass |
| obama2 | 94 | 100 | 123.5 / 94 | pass | pass |
| biden1 | 58 | 100 | 119.5 / 92 | pass（若 UQS 取 60 则被拒） | pass |
| biden2 | 81 | 100 | 179.3 / 100 | pass | pass |
| two_people | 66 | 2 | 63.4 / 42 | fail SFP | fail SFP |
| obama-240p（427×240） | 85 | 100 | 22.0 / 8 | fail IED | fail IED |

（4 张常规单脸的 ExpressionNeutrality.scalar 为 12/40/97/13：证件式分量不能直接套阈值。详见 §2.4。）

## 2. raw / scalar 的语义与门禁候选

### 2.1 定义

- `rawScore`：该分量算法自己的原生值。量纲不统一，例如 `InterEyeDistance.raw` 是像素、`HeadSize.raw` 是 T/imageHeight、`HeadPoseYaw/Pitch/Roll.raw` 是角度、`LuminanceMean.raw` 约 0.3（归一化亮度）、`SingleFacePresent.raw` 是第二/最大脸面积比。**不能拿不同分量的 raw 互比或套同一个阈值**。
- `scalar`：默认配置下把 raw 按每个分量各自的 sigmoid 映射到 [0,100]（可配置；round 后 clamp），成功时为整数，**越大越好**，100 = 最优；`-1` 表示 FailureToAssess/未赋值。CSV 只暴露 -1，API 的 `QualityMeasureResult.code` 才有具体失败码。除 -1 外不要接受越界/NaN。
- 映射依赖 `ofiq_config.jaxn`：同一 raw 在不同 config/版本下可得不同 scalar；换 config 必须换 `policyVersion` 并记录 `configSha256`。raw 适合留档/解释，门禁默认用 scalar；如用 raw 阈值须写清单位（如 IED 像素）。
- 这些都不是概率：0–100 不是 FAR/FNMR，不是活体，也不能当 SFace 比对分数。

### 2.2 UnifiedQualityScore.scalar 怎么读

- 官方定位：对**最大检测脸**的整体质量（utility for recognition）预测，来自 MagFace 模型。默认映射 `Q = round(100 * sigmoid(raw, 23, 2.6))`（raw 是模型输出，约 23 附近过 50）。FAQ：0 = very bad、100 = very good。
- 它是“概括”分；质量低时再用 27 个 component 找原因（FAQ：components meant to explain the cause of a low UQS）。UQS 高不代表每个 component 都高：240p 样本 UQS 85，但 IED.scalar 仅 8。
- **没有官方阈值**；conformance table 的 2–86 只是 28 张测试图的范围，不是值域，也不是阈值。不要用 UQS 单独当唯一门禁；S1 还叠 SFP 与 IED。

### 2.3 `HeadSize.scalar` 0–4 的误会（重点）

- `HeadSize.raw = T/imageHeight`（T = 两眼中心到下巴）。默认映射 `scalar = clamp(round(200*(1−sigmoid(|raw−0.45|,0,0.05))), 0,100)`，峰值仅在 raw≈0.45（ID 照片头高规范）。conformance 28 张图 raw 约 0.13–0.26 → scalar 0–4，所以看起来像 0–4 等级；**理论上仍是 [0,100]，不是 0–4 序数**。
- 不能套“HeadSize.scalar ≥ 50”：这等于要求 T/imageHeight 必须在 0.45 附近，普通自拍/闸机抓拍几乎全被拒（Lead 的正常样本也只 0–10）。适合诊断/解释；要限定头肩几何时用 raw 的明确区间，且需自标定，不列入首版 gate。
- 同理 `Leftward/RightwardCropOfTheFaceImage`、`MarginAbove/BelowOfTheFaceImage` 是证件构图合规量；Lead 样本的 MarginAbove.scalar 仅 3–66（conformance 图反而 82–100，取决于构图），不能直接设通用阈值。首版跳过。

### 2.4 哪些能做门禁（首版分类）

| 分类 | measure | 说明 |
|---|---|---|
| S1 初始 gate | UnifiedQualityScore、SingleFacePresent、InterEyeDistance | 第 3 节给阈值；以 scalar 判定 |
| S2 可选 gate（仅 ENROLLMENT，先标定） | EyesVisible、FaceOcclusionPrevention | 用于眼区/全脸遮挡；先看 Q-FRR |
| 反馈/诊断，暂不 gate | UnderExposurePrevention、OverExposurePrevention、LuminanceMean、LuminanceVariance、IlluminationUniformity、DynamicRange、Sharpness、CompressionArtifacts、NaturalColour、BackgroundUniformity、HeadPoseYaw、HeadPosePitch、HeadPoseRoll、EyesOpen、MouthClosed、ExpressionNeutrality、NoHeadCoverings、MouthOcclusionPrevention | 保留每张图 raw/scalar 供提示、观测与未来标定；阈值未定不得参与 passed |
| 首版不用 scalar 阈值 | HeadSize、LeftwardCropOfTheFaceImage、RightwardCropOfTheFaceImage、MarginAboveOfTheFaceImage、MarginBelowOfTheFaceImage | ID 证件几何/构图量；需要时只用 raw + 自定规则 |

补充：

- `SingleFacePresent.scalar = round(100*(1 − a2/a1))`（a1、a2 为最大、次大检测脸框面积）。单脸=100，多脸越小；two_people=2，conformance 的 c-07-twofaces=67。它是面积占比的连续量，不是脸数；`scalar == 100` 意味着没有第二个达到检测阈值的脸（第二张脸极小可能四舍五入到 100）。
- `InterEyeDistance.scalar` 官方用它评估图像分辨率（考虑头姿的透视）；默认约 `round(100*sigmoid(IED_px, 70, 20))`，即 scalar 50 ≈ 70 px、30 ≈ 53 px 两眼间距。它补上 UQS 漏掉的低分辨率。
- 不要拿 `Sharpness.raw` 对比旧 `sharpnessLaplacianVar`，也不要拿 `LuminanceMean.raw` 对比旧 `brightnessMean`：量纲不同。各分量映射独立，不能跨分量平均或互相代换。

## 3. 两套初始门禁（全部未标定）

### 3.1 S1：最小 OFIQ gate（推荐作为首次接入默认候选）

对每个 stage 按以下顺序判定：

1. 图片不能解码 → 沿用 `IMAGE_UNREADABLE`（A-1：200、accepted:false / REJECT、quality.passed=false、score=null、metrics 全 null；**不调用 OFIQ**）。
2. 调用 OFIQ 1.0.3 并成功解析 28 组 `{raw,scalar}`；调用/协议异常按 §5 → 500 `INTERNAL_ERROR`，不写 VerificationRecord。
3. gate 的三项 scalar 必须存在且非 -1。**28 个 scalar 全为 -1** → `NO_FACE`（合法 200 质量失败）。只有部分 gate scalar 为 -1 → `OFIQ_NOT_ASSESSABLE`。
4. 以下任一 → fail：`SingleFacePresent.scalar < 100` → `MULTIPLE_FACES`；`UnifiedQualityScore.scalar < T_UQS` → `OFIQ_LOW_UNIFIED_QUALITY_SCORE`；`InterEyeDistance.scalar < T_IED` → `OFIQ_LOW_INTER_EYE_DISTANCE`。
5. 全过 → `passed=true, issues=[]`；否则 `passed=false`，每个原因一条 issue。**边界通过**：只有 `<` 才 fail（与现有 QualityService 的 strictly outside 一致）。可按固定顺序输出，但客户端不得依赖顺序。

| stage | T_UQS | T_IED | SingleFacePresent.scalar |
|---|---:|---:|---:|
| ENROLLMENT | 50 | 50 | = 100 |
| CAPTURE | 40 | 30 | = 100 |

- T_UQS 对齐 Lead 当前暂定 50/40；我一度建议 ENROLLMENT 用 60（会拒 biden1，UQS 58），但两条线都**没有任何数据依据**，50 或 60 都只是占位。标定后按数据选正式值并 bump policyVersion。
- T_IED 的锚来自默认映射（50 ≈ 70 px、30 ≈ 53 px 两眼距），是工程几何起点，不是官方推荐；实际按自己相机/分辨率分布看。
- Lead 6 样本 sanity check（上表）：S1 能拦 two_people（SFP=2）与 240p（IED=8）；4 张常规单脸都过 ENROLLMENT 50。**6 个样本不能当标定集**。
- **（建议稿，未采用）** 旧的 11 个启发式码/阈值不再参与 `passed`（`metrics` 仍保留，见 §4）。**实际实现保留旧 heuristic hard gate，见 docs/10 §2。** 若产品仍要保 `imageWidth/imageHeight` 最低像素的廉价守卫，写成显式标注为旧启发式的 pre-check，别混称 OFIQ gate。

### 3.2 S2：更严格的 ENROLLMENT（可选；未标定）

在 S1 的 ENROLLMENT 上再加两个 gate（CAPTURE 不变）：

| 新 gate（ENROLLMENT only） | 阈值 | fail issue |
|---|---:|---|
| EyesVisible.scalar | ≥ 50 | OFIQ_EYES_NOT_VISIBLE |
| FaceOcclusionPrevention.scalar | ≥ 50 | OFIQ_FACE_OCCLUDED |

- 收益：登记照片要求“完整可用的脸”，减少眼区/大面遮挡导致的坏模板。
- 代价：FAQ 说眼镜不透明框/镜片反光算遮挡，且这些分量可能有设备、年龄、肤色等偏差差异；误拒会直接抬高 Q-FRR 与重拍。必须在眼镜/头巾/口罩/年龄/肤色等分层看 Q-FRR 可接受才启用。
- **不建议**首版 gate `EyesOpen`、`MouthClosed`、`ExpressionNeutrality`、`HeadPose*`、`NoHeadCoverings`、`HeadSize`：它们是证件照合规/姿态要求；样本里 ExpressionNeutrality.scalar 在正常脸上 12–97，直接套阈值会误拒。也不要在 CAPTURE 叠 S2（排队成本高）。
- 更保守版本可先把 EyesVisible / FaceOcclusionPrevention 只作 feedback（message / 建议重拍），不置于 passed。

### 3.3 判定口径的硬要求

- 只把 scalar 用于门槛；raw 仅记录/解释（除非另行声明按 raw 的 px 等阈值）。
- `passed=true` ⇔ `issues == []`；任何 OFIQ 集成异常都不能产生 `passed=true`，也不能伪造 issues 当作用户质量失败（§5）。
- 每个 stage 的阈值集中配置并 versioned；冻结 `ofiq_config.jaxn`（SHA-256）与 1.0.3 二进制/模型；改阈值、config 或版本都换 `policyVersion`。

## 4. 与现有 QualityReport JSON 的兼容方案

### 4.1 保持不变（旧 UI / 旧测试依赖）

- `quality` 六个顶层字段的名称、类型、可空性不变：`passed:boolean`、`score:number|null`、`stage`、`policyVersion:string`、`issues:{code,message}[]`、`metrics:{9 fields}`；`passed == issues.isEmpty()`、失败至少一条 issue、message 非空。
- `metrics` 原 9 字段**原样保留**：仍来自现有 `FaceAnalysis`（OpenCV），含义/单位不变（brightnessMean 0–255 级、sharpnessLaplacianVar 是 Laplacian 方差等）。**不要**把 OFIQ 的 `LuminanceMean.raw`（归一化）填进 brightnessMean，也不要把 OFIQ `Sharpness` 填进 sharpnessLaplacianVar。旧 UI 的 metrics 网格、旧测试的 metrics 断言照旧；OFIQ 模式下它们只是“旧引擎诊断”，不再决定 passed。
- 旧记录（`policyVersion=quality-v1`）不重写，仍可读；客户端按 policyVersion 区分新旧，**不要把旧 score 与 UQS 比**。
- UI 已随接入更新：存在 `ofiq` 或 `policyVersion=ofiq-*` 时显示“OFIQ 统一质量分”并列出 OFIQ 分项（UnifiedQualityScore/SingleFacePresent/InterEyeDistance/EyesVisible/FaceOcclusionPrevention）；heuristic provider 仍显示旧的“启发式质量分”。旧客户端忽略未知 `ofiq` 字段不受影响。
- 旧测试：形状/不变式断言可留；`QualityServiceTest` 中 `quality-v1`、`score==100.0`、旧 issue 精确列表的用例是**针对旧策略的**，需改写/替换为 OFIQ 用例（CSV parser、no-face 等）。`QualityReport` 加字段后旧构造器调用要改；可保留 6 参重载（传 null ofiq）减小改动面。

### 4.2 新增 `ofiq` 子对象（additive、可空）

> 建议稿，未全部采用：实际字段与 JSON 见 [10](10-ofiq-integration.md) §5（没有 `configSha256`/`errors`/raw，用 `componentScores` 等）。

加在 `QualityReport` 末尾；null 时 `@JsonInclude(NON_NULL)` 省略。正常结果节选（实际写全部 28 个 measure）：

```json
"ofiq": {
  "version": "1.0.3",
  "configSha256": "<64位hex>",
  "unifiedQualityScore": 87,
  "components": {
    "UnifiedQualityScore": {"raw": 28.053444, "scalar": 87},
    "SingleFacePresent": {"raw": 0.0, "scalar": 100},
    "InterEyeDistance": {"raw": 101.098921, "scalar": 83},
    "HeadSize": {"raw": 0.181205, "scalar": 1},
    "…其余 24 个 measure 同形…": {"raw": 0, "scalar": 100}
  },
  "assessmentTimeMs": 412,
  "failed": [],
  "errors": []
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| version | string | 实际运行的 OFIQ 版本，应为 `1.0.3`；启动/首用校验，不符即失败 |
| configSha256 | string | `ofiq_config.jaxn` 的 SHA-256，供对比回溯 |
| unifiedQualityScore | number\|null | UQS.scalar；=-1 或无可评估则 null（与 score 相同）；也可从 components 读 |
| components | object | **全部 28 个 measure → {raw:number, scalar:integer}**（保留 -1）；不要删未通过分量，也不要用 0 冒充未测出 |
| assessmentTimeMs | integer\|null | CSV 的 assessment_time_in_ms（OFIQ 内部评估耗时，非接口 latency；样本 412） |
| failed | string[] | scalar == -1 的 measure 名；正常 []；no-face 时为全部 28 个 |
| errors | array | 正常 []；只放非致命说明。主路径集成失败走 §5 的 500，不用 200 伪装 |

### 4.3 `score` 与 `policyVersion`

- `score`：OFIQ 模式下取 `UnifiedQualityScore.scalar`（转 double）作 0..100 展示分；UQS.scalar == -1 或没有可判定结果 → null。**不用 100−扣分**。旧 UI 的 0–100 比例条仍可用；`qualityScore` 列表投影自动成为 UQS。
- `policyVersion`：换为 `ofiq-1.0.3-policy-v1`（含 OFIQ 版本 + 策略修订）；换阈值/config 就 bump v2。旧 `quality-v1` 明确不再表示 OFIQ。`ofiq.libraryVersion` / `version` 单列运行版本（提案的 `configSha256` 未实现）。
- 可选：`app.quality.mode=ofiq` 显式 switch 供一次性迁移/回滚（整体切回旧版，不是按请求 fallback）。不要在同一质量报告里混两种 score 口径。

### 4.4 issue code（`OFIQ_*` 命名）

> 建议稿，未全部采用：实际 4 个 code 及触发见 [10](10-ofiq-integration.md) §2.3（SFP 用 `OFIQ_SINGLE_FACE_PRESENT_FAILED`）。

| 触发 | 建议 code | 说明 |
|---|---|---|
| UQS.scalar < T_UQS | `OFIQ_LOW_UNIFIED_QUALITY_SCORE` | 新增 |
| IED.scalar < T_IED | `OFIQ_LOW_INTER_EYE_DISTANCE` | 新增（分辨率） |
| SingleFacePresent.scalar < 100 | `MULTIPLE_FACES` | 沿用旧的等价语义 |
| 28 个 scalar 全 -1 | `NO_FACE` | 沿用旧的等价语义 |
| 部分 gate scalar == -1 | `OFIQ_NOT_ASSESSABLE` | 新增 |
| EyesVisible.scalar < T（S2） | `OFIQ_EYES_NOT_VISIBLE` | 新增 |
| FaceOcclusionPrevention.scalar < T（S2） | `OFIQ_FACE_OCCLUDED` | 新增 |
| 图片解码失败 | `IMAGE_UNREADABLE` | 沿用旧路径 / A-1 |

- 新码统一 `OFIQ_` + UPPER_SNAKE，一因一码；不要复用 `TOO_DARK`/`BLURRY` 等旧码代表不同来源（接入前建议如此；实际旧启发式仍产出，见 docs/10）。message 中文可改，客户端按 code 分支。
- 同步更新 `QualityIssueCode` 枚举、`03-api-spec.md` §2.5、`04-data-model.md` §3.4、`00` §6（本文件不改；由 Lead 合并）。

## 5. 失败 / 异常映射（推荐 fail-closed）

> 建议稿：实际实现的失败/无效映射以 [10](10-ofiq-integration.md) §6 为准。

总规则：**能用 OFIQ 结果判定的图像问题 → HTTP 200 质量失败并写 quality；没有产生可判定结果的集成故障 → 500 `INTERNAL_ERROR`，不写 VerificationRecord（A-18），不返回 passed=true，不静默用旧启发式兜底。** 失败计数（超时/不可用）要单独可观测，不能混进 QRR/Q-FRR 当成“用户质量差”。

| 情况 | 如何识别 | 建议映射 |
|---|---|---|
| OFIQ 二进制/配置/模型缺失，初始化失败 | spawn 失败、stderr、启动自检失败 | 500 INTERNAL_ERROR；启动自检报错；质量请求必须拒绝 |
| 超时 | 超过 `app.ofiq.timeoutMs` 未退出 | 杀进程树；500 INTERNAL_ERROR。初始建议 20s（init 5.5–5.8s + 单图 0.4–0.6s，留余量），warm 后重设 |
| 非零退出 | exitCode != 0（缺输入实测 exit 1） | 500 INTERNAL_ERROR；记录 stderr |
| CSV 无输出/为空/只有表头/缺列/行不对/NaN/非数/非法值 | 按预期 58 列表头（名与顺序）、行数、字段数、数值范围校验 | 500 INTERNAL_ERROR；**exit 0 也不算成功**（损坏图实测 exit 0 + 单列 CSV） |
| 全 28 个 scalar == -1（无脸） | exit 0 + 一行 + 全部 -1（raw 可全 0） | 200 质量失败：passed=false、score=null、issues=[NO_FACE]、ofiq.failed=全部；Enrollment accepted=false；核验 REJECT/QUALITY_REJECTED 并写记录 |
| 部分 scalar == -1 | 仅 gate 分量 | gate 分量 → 200 失败 `OFIQ_NOT_ASSESSABLE`；非 gate → 不影响 passed，只进 `ofiq.failed` |
| OFIQ 没检到脸但旧 faceCount>0（或反之） | OFIQ 全部 -1 | 以 OFIQ 为准 → NO_FACE；不要用旧 faceCount 翻案。旧 metrics 仅展示 |
| 已有解码失败 | FaceEngineException IMAGE_UNREADABLE | 保持 A-1：200 质量失败 `IMAGE_UNREADABLE`、score/metrics null；**不调用 OFIQ** |
| 意外 scalar 越界/非整数/缺 measure | 解析校验 | 500；不能忽略后当通过 |
| 版本不是 1.0.3 或 configSha256 变了 | 启动自检/运行检查 | 500/不可用；不要静默继续（scalar 含义可能变） |
| OOM / 模型加载失败 | exit !=0 / 超时 / stderr | 500；重试策略另定，不得放大排队 |

- 不要做“OFIQ 不可用时自动回退 `quality-v1` 且 passed=true”。要回滚就整体切回旧版本（policyVersion 同步回退），不要同一次请求混合两套政策。
- 若 Lead 选择把集成故障也回 200（不推荐）：必须 score=null、passed=false、issue `OFIQ_EVALUATOR_ERROR`、`ofiq.errors=[{code:...}]`，并在质量统计里与真实质量拒绝分开报告。按 A-18 的正道是 500。

## 6. 评测与标定提醒（决定能否把“初始”变“正式”）

- **没有官方 pass/fail 阈值**：FAQ 的 “What threshold should be chosen…” 明说 UQS 阈值取决于系统与用例；ISO/IEC 29794-5 不定义阈值；ISO/IEC TR 25722（工作稿）将给各用例最佳实践。FAQ 也引用 IEEE 11411711 的分布/可能阈值表，但不是我们的现场数据，不能直接当验收值。因此 §3 数字只是初始值。
- **conformance ≠ 标定**：28 张官方图用于验证实现是否符合标准（容差 1 点），不是样本分布；不能拿 `table.csv` 的 min/max（UQS 2–86、SFP 67–100、EyesVisible 0–100、HeadSize 0–4）当阈值/值域。Lead 4 张完全对上证明的是算法符合性。
- **指标意义**：UQS 是识别效用预测，不是 FAR/FNMR 概率；`scalar` 都是 0–100 higher-is-better，但不是同一把尺，不能跨分量平均。质量门禁评估按 `06-evaluation-and-thresholds.md` §4.1/§6.1：人工标 USABLE/RETRY，报告逐 stage 的 QRR、Q-FRR、Q-FAR、逐 issue 命中；看下游 FNMR/复核率；score 可做辅助 AUC，不得当唯一依据。用 FNM-EDC/EDC 看拒绝的是不是难例。
- **数据要自有、分层、独立**：按 stage 分别采；覆盖背光、低清、眼镜、帽/头巾、口罩、年龄、肤色等层（FAQ 已承认 Sharpness 的年龄/性别偏差、exposure 的肤色偏差；public report 仍列 fairness 为未来工作）。开发集选阈值、锁定测试集只验一次；报 n、CI、各层。相机/镜头/安装/补光/人群变化要复评。
- **阈值探索**：先看 UQS、IED、SFP 的分布/错分；再讨论 S2 的 EyesVisible/FaceOcclusionPrevention。不要先拍数字后找理由；记录选点、数据版本、policyVersion、日期、负责人。样本不足写“不可估计”，不得声称已验证。
- **不要**：把 UQS 当同人概率；用质量分改比对阈值（v0.1 未授权，需按 06 §6.4 单独验证）；把质量门禁当活体/防伪；宣称通过 ISO/IEC 29794-5 认证。OFIQ 只做图像质量。

## 7. 引用与本地材料

官方来源（在线访问 2026-12-23）：

- [S1] OFIQ Project（README / 源码 / refman）— https://github.com/BSI-OFIQ/OFIQ-Project ；refman: https://github.com/BSI-OFIQ/OFIQ-Project/blob/main/doc/refman.pdf
- [S2] BSI OFIQ 主页 — https://bsi.bund.de/dok/OFIQ-e
- [S3] eu-LISA OFIQ FAQ — https://www.eulisa.europa.eu/sites/default/files/documents/ofiq-faq.pdf （阈值问答、偏差、平台差异）
- [S4] Public Report V1.2 — https://github.com/BSI-OFIQ/OFIQ-Project/blob/main/doc/reports/Public_Report_V1.2_2024_11_06.pdf （§3：raw 无统一量纲 → scalar [0,100] higher-is-better）
- [S5] OFIQ 1.0 Short Report — https://www.bsi.bund.de/SharedDocs/Downloads/EN/BSI/OFIQ/OFIQ_1_0_short_report.pdf?__blob=publicationFile&v=3
- [S6] OFIQ 1.0 Conformance Tests — https://www.bsi.bund.de/SharedDocs/Downloads/EN/BSI/OFIQ/OFIQ_1_0_conformance_tests.pdf?__blob=publicationFile&v=2
- [S7] BioID OFIQ Quality Measures（28 measure 语义）— https://developer.bioid.com/bws/ofiq
- [S8] CHANGELOG（1.1.0 起 conformant 但非 reference implementation；latest reference = 1.0.3）— https://github.com/BSI-OFIQ/OFIQ-Project/blob/main/CHANGELOG.md
- [S9] 源码 ScalarConversion（clamp 0..100）— https://github.com/BSI-OFIQ/OFIQ-Project/blob/main/OFIQlib/modules/measures/Measure.h ；HeadSize — …/modules/measures/src/HeadSize.cpp；SingleFacePresent — …/SingleFacePresent.cpp；EyesVisible — …/EyesVisible.cpp
- [S10] NIST FATE Quality SIDD — https://pages.nist.gov/frvt/reports/quality_sidd/frvt_quality_sidd_report.pdf
- [S11] IEEE 11411711（FAQ 引用的 operational threshold 分布）— https://ieeexplore.ieee.org/document/11411711
- ISO/IEC TR 25722（FAQ 提及）— https://www.iso.org/standard/91308.html

本地证据：`target/ofiq-{obama1,obama2,biden1,biden2,two_people,obama-240p,conformance,noface}.csv`、`ofiq/win64/table.csv`、`ofiq/data/ofiq_config.jaxn`、`ofiq/docs/CHANGELOG.md`、`ofiq/tests/images/`。探针 CSV 在 `D:\Documents\temp\ofiq-*.csv`（临时，不入库）。
