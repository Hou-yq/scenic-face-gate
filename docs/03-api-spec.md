# 景区人脸闸机核验原型 v0.1 — API 规范

> 状态：由 `docs/00-scope-and-contract.md`（下称“契约”）展开的实现级规范，2026-12-23。
> 唯一上位约束是契约；本文档不新增端点或业务能力，不改变契约的字段、枚举、错误码与决策规则。
> 机器可读版本：`docs/openapi-v0.1.yaml`（OpenAPI 3.1）。数据存储见 `docs/04-data-model.md`。
>
> **2026-12-23 OFIQ amendment**：运行时默认 `app.quality.provider=ofiq` = 旧启发式 hard gate + OFIQ 1.0.3。下文带 `quality-v1` 的示例是 heuristic provider 的旧形态；默认 OFIQ 时 `quality.policyVersion=ofiq-1.0.3-policy-v1`、`quality.score=UnifiedQualityScore.scalar`，并可能带可选 `quality.ofiq`。新增 4 个 `OFIQ_*` issue code。字段、阈值、切换见 §3.1.3 与 [10](10-ofiq-integration.md)。

## 1. 定位与通用约定

### 1.1 规范性用语与约定编号

- “必须 / 不得 / 必须不” 是规范性要求；“建议 / 可” 是允许的实现选择。
- 契约没有写死、经 Lead 于 2026-12-23 逐条裁决采用的工程约定以 **[A-n]** 标注，并在附录 A 集中列出（A-1 至 A-18 均采用）。它们不改变契约语义；后续如有调整，以更新后的契约为准。
- 示例里的时间、ID、分数、耗时只用来展示结构，不是固定值。

### 1.2 传输层约定

| 项 | 约定 |
|---|---|
| Base URL | `http://localhost:8080`（可用 `--server.port` 覆盖端口）；全部端点以 `/api` 为前缀 |
| 请求 JSON | `Content-Type: application/json`；UTF-8 |
| 请求上传 | `Content-Type: multipart/form-data`；字段是 form part，文本字段同样按 UTF-8 传 |
| 响应 | 成功与错误一律 `application/json`（HTTP 头不带 charset 参数），JSON 正文为 UTF-8 |
| 鉴权 | v0.1 无鉴权、无多租户；按契约仅本机演示 |
| 时间 | 入参为 ISO-8601 时间点（推荐带 `Z`，如 `2026-12-23T01:30:00Z`）；出参一律为 UTC `Z` 形式，如 `2026-12-23T02:05:11.482Z` |
| ID | 不透明字符串，带前缀：建档 `enr_...`、核验 `ver_...`、审计 `aud_...`；客户端不得解析其中编码 |
| 数值 | 阈值与相似度是 JSON number；相似度范围 -1..1，阈值范围 0..1，`quality.score` 范围 0..100。API 不规定四舍五入位数 |
| null | 字段可以出现且必须保留，表示为 JSON `null`；表示“未比对 / 无值”，不等同于 0 |
| 未知字段 / 重复 part | 契约未定义；客户端不得依赖未知字段或重复同名字段的行为 |
| 上传大小 | multipart 单文件上限 10 MB，整个请求上限 12 MB（Lead 2026-12-23 裁决）；超限请求拒绝且不进入质量门禁，按 400 `VALIDATION_ERROR` 返回统一错误体 |

### 1.3 默认值

默认值都是原型占位，未来由票务系统替换。

| 字段 / 项 | 未提供时的默认值 |
|---|---|
| `validFrom` | 建档请求处理时刻（服务器当前时间，即“建档时刻”） |
| `validTo` | 建档时刻 + 24 小时；**不是** `validFrom + 24h`，即使提供了 `validFrom` 也按建档时刻计算 |
| `maxEntries` | `1`（可传 1..100） |
| `gateId` | `GATE-001` |
| `consentVersion` | `v1` |
| 初始 `GateConfig.mode` | `ONE_TO_ONE` |
| 初始阈值 | `oneToOneAccept=0.40`、`oneToOneReview=0.30`、`oneToNAccept=0.50`、`oneToNReview=0.35`、`oneToNMargin=0.08` |
| 初始 `version` / `updatedBy` | `1` / `system`；`updatedAt` 为启动初始化时刻 |

### 1.4 文本归一化与校验约定 [A-9]

- 文本 part `ticketCode`、`gateId`、`consentVersion` 在判空、保存和回显前去除首尾空白（trim）。
- `ticketCode` 为必填（建档）或可选（核验）。trim 后为空：建档报 `VALIDATION_ERROR`；核验视为未提供（响应 `ticketCode:null`），在解析为 1:1 时报 `TICKET_REQUIRED`。
- 可选文本 `gateId`、`consentVersion` 省略或 trim 后为空时使用默认值。
- `consent` 只有 trim 后等于 `true`（不区分大小写）才算同意；`false`、缺失、其他文本都返回 400 `CONSENT_REQUIRED`。
- 同一请求存在多个校验错误时契约没有规定优先级；本文档建议按 §4.2 的校验顺序返回首个错误，测试不应依赖该顺序。

### 1.5 有效票池

`有效票池` = `status == ACTIVE` 且 `validFrom <= now <= validTo` 且 `entriesUsed < maxEntries` 的所有 enrollment（边界含等号）。`now` 为本次核验在服务器上取得的一个时间点。过期 / 用尽是从该定义推导的可用性状态，不是 `Enrollment.status` 的枚举值，见 §2.6 与 `docs/04-data-model.md`。

## 2. 公共枚举与错误码

### 2.1 Mode（`configuredMode` 的取值）

| 枚举 | 含义 |
|---|---|
| `ONE_TO_ONE` | 1:1：始终需要 `ticketCode`，按票码取 ACTIVE enrollment 的模板比对 |
| `ONE_TO_N` | 1:N：在有效票池内搜索；请求中的 `ticketCode` 仅回显，不参与查模板 |
| `AUTO` | 请求带非空 `ticketCode` → 1:1，否则 → 1:N；`AUTO` 只可能是 `configuredMode`，`effectiveMode` 不会是 `AUTO` |

`effectiveMode` 的取值只有 `ONE_TO_ONE`、`ONE_TO_N`。

### 2.2 Decision

| 枚举 | 含义 | 是否可开闸 |
|---|---|---|
| `PASS` | 比对通过 | **唯一**可以开闸的结论 |
| `REJECT` | 不通过 | 否 |
| `MANUAL_REVIEW` | 相似度处于复核区间或 1:N margin 不足，转人工 | 否，不开闸，转人工 |

API 本身不包含闸机控制端点；“只有 PASS 才能开闸；MANUAL_REVIEW 不开闸、转人工”是调用方必须遵守的规则。

### 2.3 ReasonCode（全部取值与触发条件）

下表按契约 §4.2 的判定顺序列出。表中的 `best` / `second` 是 1:N 有效票池内余弦相似度最高 / 次高的**两个不同 enrollment**；`second` 不存在时为 `null`。

| reasonCode | decision | 适用 | 触发条件 |
|---|---|---|---|
| `QUALITY_REJECTED` | `REJECT` | 两种 | CAPTURE 质量 `quality.passed == false`。在票码、模式判定之前命中；仍写一条核验记录 |
| `TICKET_REQUIRED` | `REJECT` | 1:1 | `effectiveMode == ONE_TO_ONE` 且归一化后 `ticketCode` 为空 |
| `TICKET_NOT_ENROLLED` | `REJECT` | 1:1 | `ticketCode` 非空，但不存在 `status == ACTIVE` 的 enrollment（不存在，或只有 REVOKED 记录） |
| `TICKET_NOT_YET_VALID` | `REJECT` | 1:1 | 找到 ACTIVE enrollment，且 `now < validFrom` |
| `TICKET_EXPIRED` | `REJECT` | 1:1 | 已找到 ACTIVE enrollment，且 `now > validTo` |
| `TICKET_EXHAUSTED` | `REJECT` | 1:1 | 已找到 ACTIVE enrollment，时间在有效期内，且 `entriesUsed >= maxEntries` |
| `MATCH` | `PASS` | 两种 | 质量通过且达到接受规则：1:1 `score >= oneToOneAccept`；1:N `best >= oneToNAccept` 且（没有 `second` 或 `best - second >= oneToNMargin`）。**唯一会使 `entriesUsed + 1` 的 reasonCode** |
| `REVIEW_BAND` | `MANUAL_REVIEW` | 两种 | 1:1：`oneToOneReview <= score < oneToOneAccept`。1:N：`best < oneToNAccept` 且 `best >= oneToNReview` |
| `MARGIN_TOO_SMALL` | `MANUAL_REVIEW` | 1:N | `best >= oneToNAccept`，存在 `second`，且 `best - second < oneToNMargin` |
| `NO_MATCH` | `REJECT` | 两种 | 1:1：`score < oneToOneReview`。1:N：有效票池为空，或 `best < oneToNReview` |

说明：

- 1:1 的检查顺序必须是：无票码 → 无 ACTIVE 建档 → `now < validFrom` → `now > validTo` → 用尽 → 计算 score 并按阈值分流。
- 1:N 只搜索有效票池；票池为空直接 `REJECT / NO_MATCH`。
- `PASS`、`MANUAL_REVIEW`、`REJECT` 均返回 HTTP 200（只要请求本身合法），不是错误响应。

### 2.4 QualityStage

| 枚举 | 使用处 | 质量策略 |
|---|---|---|
| `ENROLLMENT` | `POST /api/enrollments` 的 `quality.stage` | 建档策略（比 CAPTURE 严） |
| `CAPTURE` | `POST /api/verifications`、核验列表中的 `quality.stage` | 抓拍策略 |

### 2.5 QualityIssueCode

`quality.issues[]` 每项有一个 `code` 和中文 `message`。下表是全部 issue code 及触发含义；阈值集中放在 `application.yml` 的 `app.quality.*`（可由环境变量覆盖），ENROLLMENT 与 CAPTURE 各一套，**不属于本 API 的字段**。默认 `provider=ofiq` 下旧启发式 issue 仍全部保留，并额外追加 4 个 `OFIQ_*` issue（[10](10-ofiq-integration.md) §2）。

| code | 触发条件（按质量策略阈值） |
|---|---|
| `IMAGE_UNREADABLE` | 图片字节无法解码为图像；按已裁决的 [A-1] 统一走 200 质量失败，不是 400 |
| `IMAGE_TOO_SMALL` | 图像宽或高小于策略下限 |
| `NO_FACE` | `faceCount == 0` |
| `MULTIPLE_FACES` | `faceCount` 大于策略允许上限（原型只接受一张主脸） |
| `FACE_TOO_SMALL` | 人脸宽 `faceWidthPx` 或占宽比 `faceWidthRatio` 小于策略下限 |
| `FACE_TOO_LARGE` | 人脸宽或占宽比大于策略上限 |
| `LOW_FACE_CONFIDENCE` | 人脸检测置信度 `faceConfidence` 小于策略下限 |
| `TOO_DARK` | 平均亮度 `brightnessMean` 小于策略下限 |
| `TOO_BRIGHT` | 平均亮度 `brightnessMean` 大于策略上限 |
| `LOW_CONTRAST` | 对比度 `contrastStd` 小于策略下限 |
| `BLURRY` | 清晰度 `sharpnessLaplacianVar` 小于策略下限 |
| `OFIQ_LOW_UNIFIED_QUALITY_SCORE` | OFIQ provider：UnifiedQualityScore.scalar 小于本 stage 下限（初始 ENROLLMENT 50 / CAPTURE 40） |
| `OFIQ_LOW_INTER_EYE_DISTANCE` | OFIQ provider：InterEyeDistance.scalar 小于本 stage 下限（初始 50 / 30） |
| `OFIQ_SINGLE_FACE_PRESENT_FAILED` | OFIQ provider：SingleFacePresent.scalar < 100（单脸必须正好 100） |
| `OFIQ_NOT_ASSESSABLE` | OFIQ provider：任一 scalar 为 -1 / 无效（FailureToAssess）；UQS 无效时 score=null |

- `quality.passed == false` 当且仅当 `quality.issues` 非空；`passed == true` 时 `issues` 为 `[]`。
- 一次评估可以同时返回多个 issue（例如 `TOO_DARK` 与 `BLURRY`）；契约未规定 issue 的排序，客户端不得依赖顺序。
- 默认 `ofiq` provider 的 `quality.score=UnifiedQualityScore.scalar`（0..100，越高越好，不是概率；无效/=-1 时 null）；heuristic provider 的 `quality.score` 是 0..100 的 `quality-v1` 启发式展示分。OFIQ provider 的 `passed` 还必须满足旧启发式 hard gate（`passed = heuristic.passed && OFIQ issues empty`）。

### 2.6 EnrollmentStatus

| 枚举 | 含义 |
|---|---|
| `ACTIVE` | 已建档、未被撤销。仍可能因未生效、过期或用尽而不在有效票池中 |
| `REVOKED` | `DELETE /api/enrollments/{enrollmentId}` 软删除后的状态；不再进入有效票池；不再转为 ACTIVE |

`status` 只持久化 `ACTIVE` / `REVOKED` 两种值。“未生效 / 过期 / 用尽 / 有效”是从 `validFrom`、`validTo`、`entriesUsed`、`maxEntries` 与当前时间推导的可用性，**不得**新增到 `EnrollmentStatus` 枚举，也不通过任何更新接口写入。状态转换详见 `docs/04-data-model.md`。

### 2.7 AuditAction

| 枚举 | 触发 |
|---|---|
| `CONFIG_UPDATED` | 每次 `PUT /api/admin/config` 成功都会追加一条审计（含模式、阈值、或无实际变化的成功 PUT）；启动时初始配置不写审计 |

v0.1 只定义 `CONFIG_UPDATED`。

### 2.8 ErrorCode 与错误响应

非 2xx 响应体必须统一为：

```json
{"error":{"code":"CONSENT_REQUIRED","message":"必须同意告知后才能提交"}}
```

| HTTP | 错误码 | 触发条件 |
|---|---|---|
| 400 | `VALIDATION_ERROR` | 请求字段缺失、类型/枚举/范围/时间格式非法等一般校验失败（如建档缺 `ticketCode`、`validTo <= validFrom`、`maxEntries` 不在 1..100、PUT 配置阈值约束不满足、`limit` 非法、上传超过大小限制） |
| 400 | `CONSENT_REQUIRED` | 建档 `consent` 缺失或不等于 true（见 [A-9]） |
| 400 | `IMAGE_REQUIRED` | 建档或核验缺少 `image` 文件 part |
| 404 | `ENROLLMENT_NOT_FOUND` | `DELETE /api/enrollments/{enrollmentId}` 的 ID 不存在 |
| 409 | `TICKET_ALREADY_ENROLLED` | 建档质量通过后，`ticketCode` 已存在 ACTIVE enrollment [A-10] |
| 500 | `INTERNAL_ERROR` | 未知异常、存储失败等；默认 OFIQ provider 下 OFIQ 进程缺失、超时、非零退出、CSV 不完整/无效也走此码（不写记录、不回退启发式）；不得返回栈、异常类名或内部路径 |

错误响应 `error` 对象必须有 `code`（上表之一）和中文 `message` 两个字段。HTTP 状态码必须与上表一致。除上表外，契约没有其它错误码。质量不通过（`accepted:false` / `decision:REJECT`）属于业务结果，用 HTTP 200，不是错误响应。

## 3. 公共对象

### 3.1 Quality

`quality` 出现在建档响应的 `quality` 字段与核验记录的 `quality` 字段。

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `passed` | boolean | 否 | 质量门禁结论 |
| `score` | number | 是 | 默认 ofiq provider：`UnifiedQualityScore.scalar`（0..100，越高越好，不是概率；无效时 null）；heuristic provider：0..100 的 `quality-v1` 启发式展示分。按 [A-1] 以 200 返回的 `IMAGE_UNREADABLE` 为 `null` |
| `stage` | QualityStage | 否 | `ENROLLMENT` 或 `CAPTURE` |
| `policyVersion` | string | 否 | 默认 OFIQ provider：`ofiq-1.0.3-policy-v1`；heuristic provider：`quality-v1`。`IMAGE_UNREADABLE` 也跟随 provider |
| `issues` | QualityIssue[] | 否 | 空数组表示通过；失败时至少一项；每项有 `code`、`message` |
| `metrics` | QualityMetrics | 否 | 质量度量快照；数值项契约允许在无脸时为 `null` |
| `ofiq` | OfiqDetails | 是 | 仅 OFIQ provider 实际评估图像时存在（heuristic provider 或 `IMAGE_UNREADABLE` 时省略，`@JsonInclude NON_NULL`）；字段见 §3.1.3 |

#### 3.1.1 QualityMetrics

| 字段 | 类型 | 可空 | 含义 |
|---|---|---|---|
| `imageWidth` | integer | 是 | 图像宽（px） |
| `imageHeight` | integer | 是 | 图像高（px） |
| `faceCount` | integer | 是 | 检测到的人脸数；无脸通常为 0 |
| `faceConfidence` | number | 是 | 人脸检测置信度（0..1）；人脸相关量在无脸时为 null |
| `faceWidthPx` | number | 是 | 人脸框宽（px）；无脸时为 null |
| `faceWidthRatio` | number | 是 | `faceWidthPx / imageWidth` 的比例；无脸时为 null |
| `brightnessMean` | number | 是 | 平均亮度；整体图像统计量 |
| `contrastStd` | number | 是 | 对比度（亮度标准差） |
| `sharpnessLaplacianVar` | number | 是 | 清晰度（Laplacian 方差） |

“可空”是契约明确允许的：`quality.metrics` 的数值字段在无脸时可为 `null`。具体哪些字段为 null 由引擎结果决定，客户端必须能接受 null；计算质量 issue 的阈值属于 `app.quality.*`，服务端不回传阈值表。

#### 3.1.2 QualityIssue

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `code` | QualityIssueCode（§2.5） | 否 | 机器判定用 |
| `message` | string | 否 | 给用户看的中文重拍提示，例如 `画面过暗，请补光后重拍` |

客户端必须按 `code` 分支，`message` 文本不保证固定。

#### 3.1.3 OfiqDetails（`quality.ofiq`，可选，仅 OFIQ provider）

`quality.ofiq` 只在 OFIQ provider 实际评估了图像时出现；heuristic provider 与 `IMAGE_UNREADABLE` 响应里该字段省略（即使 policyVersion 同为 `ofiq-1.0.3-policy-v1`）。字段名与序列化结果一致：

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `libraryVersion` | string | 否 | 从 OFIQSampleApp 日志解析的库版本（一般为 `1.0.3`）；当前代码不强制拦截其他版本 |
| `version` | string | 否 | `libraryVersion` 的同值别名（两个键都序列化） |
| `unifiedQualityScore` | number | 是 | UQS.scalar（0..100 越高越好）；无效 / -1 时 `null` |
| `componentScores` | object<string, number> | 否 | 28 个 measure 的 `.scalar`，以 measure 名为键（含 `UnifiedQualityScore`）；值为 0..100 或 -1（FailureToAssess） |
| `assessmentTimeMs` | integer | 否 | CSV 的 `assessment_time_in_ms`（OFIQ 内部评估耗时，不是接口 latency） |
| `failed` | string[] | 否 | scalar 无效（-1 等）的 measure 名；正常为 `[]` |

说明（2026-12-23 OFIQ amendment）：OFIQ provider 保留旧启发式 hard gate，因此 `issues` 可能同时含旧 code（如 `TOO_DARK`）与 `OFIQ_*`。`score` 即使 `passed=false` 仍可为有效的 UQS；`metrics` 仍为旧 FaceAnalysis 的 9 字段，不来自 OFIQ。没有 raw / configSha256 / errors 等字段（09 号研究稿的提案，未实现）。完整说明与请求示例见 [10](10-ofiq-integration.md)。

### 3.2 ErrorResponse

见 §2.8：`{"error":{"code":"...","message":"..."}}`，`error.code` 与 `error.message` 均必有且不能为空。

## 4. 端点详述

以下 9 个操作就是契约 §5 列出的全部端点。除特别说明外，响应都是 `application/json`。没有分页信封、没有额外的 `total` 字段。

### 4.1 `GET /api/health` — 健康检查

**请求**：无路径参数、无查询参数、无请求体。

**200 响应**：

| 字段 | 类型 | 说明 |
|---|---|---|
| `status` | string | 固定 `UP` |
| `service` | string | 固定 `scenic-face-gate` |
| `version` | string | 固定 `0.1.0` |
| `engine` | string | 固定 `opencv-yunet-sface` |
| `modelVersion` | string | 固定 `yunet-2023mar+sface-2021dec` |
| `livenessChecked` | boolean | 永远 `false` |
| `time` | date-time | 服务器当前时间，UTC `Z` |

**示例 200**：

```json
{
  "status": "UP",
  "service": "scenic-face-gate",
  "version": "0.1.0",
  "engine": "opencv-yunet-sface",
  "modelVersion": "yunet-2023mar+sface-2021dec",
  "livenessChecked": false,
  "time": "2026-12-23T00:55:00Z"
}
```

**错误状态**：500 `INTERNAL_ERROR`（仅内部异常）。

### 4.2 `POST /api/enrollments` — 上传建档

**请求**：`Content-Type: multipart/form-data`；无路径/查询参数。

| 部件 | 类型 | 必填 | 缺省 | 校验与说明 |
|---|---|---|---|---|
| `image` | 文件（二进制 part） | 是 | — | 缺失 → 400 `IMAGE_REQUIRED`。不可解码按 [A-1] 走 200 `accepted:false`（issues 含 `IMAGE_UNREADABLE`）；其余按 ENROLLMENT 策略；不存原图 |
| `ticketCode` | 文本 | 是 | — | trim 后必须非空，否则 400 `VALIDATION_ERROR`；同一时刻该票码只能有一份 ACTIVE 建档。重复时在质量通过后返回 409 [A-10] |
| `consent` | 文本 | 是 | — | 必须为 `true`（trim 后，不区分大小写），否则 400 `CONSENT_REQUIRED` [A-9] |
| `consentVersion` | 文本 | 否 | `v1` | trim；空串等同未提供；无枚举约束 |
| `validFrom` | 文本（ISO-8601 时间点） | 否 | 建档时刻 | 格式非法 → 400 `VALIDATION_ERROR`；允许未来时刻，此时建档成功但暂不在有效票池 |
| `validTo` | 文本（ISO-8601 时间点） | 否 | 建档时刻 + 24h | 必须严格大于生效后的 `validFrom`，否则 400 `VALIDATION_ERROR` |
| `maxEntries` | 文本整数 | 否 | `1` | 必须是 1..100 的整数，否则 400 `VALIDATION_ERROR`（契约 §4.3，2026-12-23 收紧） |

**校验与处理顺序** [A-10]：

1. 解析 multipart；缺 `image` → 400 `IMAGE_REQUIRED`。
2. `consent` 不是 true → 400 `CONSENT_REQUIRED`。
3. `ticketCode` 为空、可选字段语法非法、`validTo` 不大于 `validFrom`、`maxEntries` 不在 1..100 → 400 `VALIDATION_ERROR`。
4. 用 **ENROLLMENT** 策略做质量门禁。不通过 → HTTP 200，`accepted:false`，**不保存记录**（也不占用票码 / 不生成 enrollmentId）。
5. 质量通过 → 计算与闸机同一个 SFace 模型的 embedding，检查 `ticketCode` 是否已有 ACTIVE enrollment；有 → 409 `TICKET_ALREADY_ENROLLED`，不保存新记录。
6. 保存新 Enrollment（`status:ACTIVE`、`entriesUsed:0`）→ HTTP 200，`accepted:true`。

**200 响应字段**（成功与质量不通过共用同一形状）：

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `accepted` | boolean | 否 | 是否建档成功；质量不通过为 false |
| `enrollmentId` | string | 是 | 成功为 `enr_...`；质量不通过为 `null` |
| `ticketCode` | string | 否 | 归一化后的请求票码回显 |
| `message` | string | 否 | 中文提示；通过示例为 `照片质量符合要求，已建档`，不通过为可读重拍提示 |
| `quality` | Quality | 否 | `stage` 必为 `ENROLLMENT`；失败时 `quality.passed:false`，`quality.issues` 非空 |
| `validFrom` | date-time | 否 | 生效后的值（含缺省）[A-8] |
| `validTo` | date-time | 否 | 生效后的值（含缺省）[A-8] |
| `maxEntries` | integer | 否 | 生效后的值（含缺省，范围 1..100）[A-8] |
| `entriesUsed` | integer | 否 | 成功新建为 0；质量不通过时按 [A-8] 回显 0（没有记录） |
| `modelVersion` | string | 否 | `yunet-2023mar+sface-2021dec` |
| `createdAt` | date-time | 是 | 成功为建档时刻；质量不通过为 `null`（无记录）[A-8] |

> 质量不通过时契约只明确 `accepted:false`、`enrollmentId:null`、`quality.passed:false`、`quality.issues` 与 `message`；其余字段的回显约定见 [A-8]。`quality.score` 在无法评分时可空 [A-1]。

**状态码与条件**：

| HTTP | 条件 | 响应体 |
|---|---|---|
| 200 | 质量通过并保存成功 | EnrollmentResponse，`accepted:true` |
| 200 | 质量不通过（含 `IMAGE_UNREADABLE`） | EnrollmentResponse，`accepted:false`，`enrollmentId:null` |
| 400 | 字段校验失败（含 maxEntries 越界、超过上传大小） | 错误码 `VALIDATION_ERROR` |
| 400 | consent 缺失或不是 true | 错误码 `CONSENT_REQUIRED` |
| 400 | 缺 image part | 错误码 `IMAGE_REQUIRED` |
| 409 | `ticketCode` 已有 ACTIVE enrollment（质量通过后） | 错误码 `TICKET_ALREADY_ENROLLED` |
| 500 | 未预期异常 | 错误码 `INTERNAL_ERROR` |

**示例 200 — 质量通过并建档**：

```json
{
  "accepted": true,
  "enrollmentId": "enr_7c1f0a2b9d4e",
  "ticketCode": "T-DEMO-001",
  "message": "照片质量符合要求，已建档",
  "quality": {
    "passed": true,
    "score": 82.4,
    "stage": "ENROLLMENT",
    "policyVersion": "quality-v1",
    "issues": [],
    "metrics": {
      "imageWidth": 1024,
      "imageHeight": 768,
      "faceCount": 1,
      "faceConfidence": 0.96,
      "faceWidthPx": 310,
      "faceWidthRatio": 0.303,
      "brightnessMean": 122.4,
      "contrastStd": 54.2,
      "sharpnessLaplacianVar": 238.9
    }
  },
  "validFrom": "2026-12-23T01:30:00Z",
  "validTo": "2026-12-24T01:30:00Z",
  "maxEntries": 1,
  "entriesUsed": 0,
  "modelVersion": "yunet-2023mar+sface-2021dec",
  "createdAt": "2026-12-23T01:30:00Z"
}
```

**示例 200 — 质量不通过，不保存**：

```json
{
  "accepted": false,
  "enrollmentId": null,
  "ticketCode": "T-DEMO-002",
  "message": "照片质量不符合要求，请补光后重拍",
  "quality": {
    "passed": false,
    "score": 41.2,
    "stage": "ENROLLMENT",
    "policyVersion": "quality-v1",
    "issues": [
      {
        "code": "TOO_DARK",
        "message": "画面过暗，请补光后重拍"
      }
    ],
    "metrics": {
      "imageWidth": 1024,
      "imageHeight": 768,
      "faceCount": 1,
      "faceConfidence": 0.91,
      "faceWidthPx": 300,
      "faceWidthRatio": 0.293,
      "brightnessMean": 38.6,
      "contrastStd": 47.5,
      "sharpnessLaplacianVar": 204.1
    }
  },
  "validFrom": "2026-12-23T01:35:00Z",
  "validTo": "2026-12-24T01:35:00Z",
  "maxEntries": 1,
  "entriesUsed": 0,
  "modelVersion": "yunet-2023mar+sface-2021dec",
  "createdAt": null
}
```

**示例 409 — 票码已建档**：

```json
{"error":{"code":"TICKET_ALREADY_ENROLLED","message":"该票码已有生效中的建档，如需重新建档请先撤销原建档"}}
```

### 4.3 `GET /api/enrollments` — 建档列表

**请求**：无路径参数、查询参数、请求体。

**200 响应**：`{"items":[EnrollmentListItem]}`。v0.1 返回全部 enrollment（**包括 `REVOKED`**），按 `createdAt` 降序（最新在前）；不分页 [A-4]。不返回 embedding、consentVersion 或 quality 明细。

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `enrollmentId` | string | 否 | 建档 ID |
| `ticketCode` | string | 否 | 票码 |
| `status` | EnrollmentStatus | 否 | `ACTIVE` 或 `REVOKED` |
| `createdAt` | date-time | 否 | 建档时刻 |
| `validFrom` | date-time | 否 | 生效开始（含） |
| `validTo` | date-time | 否 | 生效结束（含；之后过期） |
| `maxEntries` | integer | 否 | 可用总次数（1..100） |
| `entriesUsed` | integer | 否 | 已使用次数；只在 PASS 时增加 |
| `qualityScore` | number | 否 | 建档通过时质量快照的 `quality.score`（0..100） |
| `modelVersion` | string | 否 | 建档使用的模型版本 |

**示例 200**（含一条 ACTIVE、一条 REVOKED）：

```json
{
  "items": [
    {
      "enrollmentId": "enr_7c1f0a2b9d4e",
      "ticketCode": "T-DEMO-001",
      "status": "ACTIVE",
      "createdAt": "2026-12-23T01:30:00Z",
      "validFrom": "2026-12-23T01:30:00Z",
      "validTo": "2026-12-24T01:30:00Z",
      "maxEntries": 1,
      "entriesUsed": 0,
      "qualityScore": 82.4,
      "modelVersion": "yunet-2023mar+sface-2021dec"
    },
    {
      "enrollmentId": "enr_4d8e2f6a1c90",
      "ticketCode": "T-GROUP-017",
      "status": "REVOKED",
      "createdAt": "2026-12-23T00:20:00Z",
      "validFrom": "2026-12-23T00:20:00Z",
      "validTo": "2026-12-24T00:20:00Z",
      "maxEntries": 3,
      "entriesUsed": 1,
      "qualityScore": 88.6,
      "modelVersion": "yunet-2023mar+sface-2021dec"
    }
  ]
}
```

**错误状态**：500 `INTERNAL_ERROR`。

### 4.4 `DELETE /api/enrollments/{enrollmentId}` — 撤销建档

**请求**：路径参数 `enrollmentId`（string，必填，来自列表/建档响应的 `enr_...`）。无请求体。

**行为**：

- ID 对应记录不存在 → 404 `ENROLLMENT_NOT_FOUND`。
- 找到 → 将其 `status` 置为 `REVOKED`，记录保留（软删除）；从有效票池消失。已过去的核验记录不改写。
- 记录已经是 `REVOKED` 时再次 DELETE → 仍为 200，返回同形响应（幂等约定 [A-6]）。
- 撤销后该票码不再有 ACTIVE enrollment，可以重新 `POST /api/enrollments`；新记录是新 ID，旧 REVOKED 记录仍在列表中。

**200 响应**：

| 字段 | 类型 | 说明 |
|---|---|---|
| `deleted` | boolean | 固定 `true` |
| `enrollmentId` | string | 被撤销的建档 ID |

```json
{"deleted":true,"enrollmentId":"enr_7c1f0a2b9d4e"}
```

**状态码**：200 成功（含重复 DELETE）；404 `ENROLLMENT_NOT_FOUND`；500 `INTERNAL_ERROR`。

### 4.5 `POST /api/verifications` — 闸机核验

**请求**：`Content-Type: multipart/form-data`；无路径参数。

| 部件 | 类型 | 必填 | 缺省 | 校验与说明 |
|---|---|---|---|---|
| `image` | 文件（二进制 part） | 是 | — | 抓拍照片；缺失 → 400 `IMAGE_REQUIRED`；按 CAPTURE 策略做质量门禁 |
| `ticketCode` | 文本 | 否 | 无 | trim 后为空视为未提供；在 `ONE_TO_ONE` 时必须非空，在 `ONE_TO_N` 时只回显、不参与查找模板；`AUTO` 时非空 → 1:1，为空 → 1:N |
| `gateId` | 文本 | 否 | `GATE-001` | trim 后空串用默认值；仅作记录用途（单闸机原型），不参与决策；无枚举/长度约束 |

**模式解析（契约 §4.1）**：

| `configuredMode` | 请求 `ticketCode` 非空？ | `effectiveMode` |
|---|---|---|
| `ONE_TO_ONE` | 任意（空或不带也先解析为 1:1） | `ONE_TO_ONE` |
| `ONE_TO_N` | 任意（回显但不参与匹配） | `ONE_TO_N` |
| `AUTO` | 是 | `ONE_TO_ONE` |
| `AUTO` | 否 | `ONE_TO_N` |

`configuredMode` 是本次核验开始时 `GateConfig.mode` 的值；`effectiveMode` 由它和请求票码推导，取值只能是 `ONE_TO_ONE` 或 `ONE_TO_N`。

**判定过程（必须按契约 §4.2 的顺序）**：

```text
q = evaluateQuality(image, CAPTURE)
if q.passed == false:                 -> REJECT / QUALITY_REJECTED   (不再查票，仍写记录)
m = resolveEffectiveMode(configuredMode, ticketCode)

if m == ONE_TO_ONE:
    if ticketCode 为空:                -> REJECT / TICKET_REQUIRED
    e = 按 ticketCode 找 status==ACTIVE 的 enrollment
    if e 不存在:                       -> REJECT / TICKET_NOT_ENROLLED
    if now < e.validFrom:              -> REJECT / TICKET_NOT_YET_VALID
    if now > e.validTo:                -> REJECT / TICKET_EXPIRED
    if e.entriesUsed >= e.maxEntries:  -> REJECT / TICKET_EXHAUSTED
    s = cosine(e.embedding, captureEmbedding)
    if s >= oneToOneAccept:            -> PASS / MATCH
    elif s >= oneToOneReview:          -> MANUAL_REVIEW / REVIEW_BAND
    else:                              -> REJECT / NO_MATCH
else:  # ONE_TO_N
    pool = { e | e.status==ACTIVE and e.validFrom <= now <= e.validTo and e.entriesUsed < e.maxEntries }
    best, second = pool 内余弦相似度最高的两个不同 enrollment (只有一个时 second = null)
    if pool 为空:                      -> REJECT / NO_MATCH
    elif best.score >= oneToNAccept:
        if second == null or best.score - second.score >= oneToNMargin:
                                       -> PASS / MATCH
        else:                          -> MANUAL_REVIEW / MARGIN_TOO_SMALL
    elif best.score >= oneToNReview:   -> MANUAL_REVIEW / REVIEW_BAND
    else:                              -> REJECT / NO_MATCH

if decision == PASS: e.entriesUsed += 1 并持久化
总是写入一条 VerificationRecord（含所有 REJECT / MANUAL_REVIEW）
```

补充约束：

- `now` 是一次核验使用的同一个服务器时间点；边界含等号（`validFrom <= now <= validTo`）。
- 1:1 的“检查顺序”按上面从上到下；例如同时过期又用尽时返回 `TICKET_EXPIRED`。
- 1:N 相似度并列时的确定性排序见 [A-11]；`second` 是不同于 `best` 的次高 enrollment。
- `best.score - second.score` 是 margin；`second == null` 时不比较 margin，直接进入 PASS。
- 质量失败时判定在第一步终止；但响应仍回填 `configuredMode`、`effectiveMode`、阈值 [A-2]。
- 只有 `PASS` 才执行计数 +1 与持久化；`REJECT`、`MANUAL_REVIEW` 不改 `entriesUsed`、不开闸。

**阈值字段如何由 `effectiveMode` 取值**：

| `effectiveMode` | `acceptThreshold` | `reviewThreshold` | `marginThreshold` |
|---|---|---|---|
| `ONE_TO_ONE` | `oneToOneAccept` | `oneToOneReview` | `null` |
| `ONE_TO_N` | `oneToNAccept` | `oneToNReview` | `oneToNMargin` |

阈值字段是本次判定时使用的配置快照；即使未比对也按 `effectiveMode` 填充（1:1 时 margin 仍为 null）[A-2]。

**200 响应字段**（PASS / REJECT / MANUAL_REVIEW 统一形状）：

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `recordId` | string | 否 | 本次核验记录 ID `ver_...` |
| `decision` | Decision | 否 | `PASS` / `REJECT` / `MANUAL_REVIEW` |
| `reasonCode` | ReasonCode | 否 | §2.3 的十种之一，须与 `decision` 匹配 |
| `message` | string | 否 | 中文操作员提示；客户端必须按 `reasonCode` 分支，不按文案 |
| `configuredMode` | Mode | 否 | 核验时全局配置：`ONE_TO_ONE` / `ONE_TO_N` / `AUTO` |
| `effectiveMode` | string | 否 | 解析后模式：`ONE_TO_ONE` 或 `ONE_TO_N`，不会是 `AUTO` |
| `gateId` | string | 否 | 归一化后的请求 `gateId`，缺省 `GATE-001` |
| `ticketCode` | string | 是 | 归一化后的请求票码回显；未带/空 → null；1:N 时也照原值回显但不参与匹配 |
| `candidateEnrollmentId` | string | 是 | 候选 / 命中 enrollment ID；未比对或没有候选时为 null，规则见下表与 [A-3] |
| `score` | number | 是 | 1:1 相似度或 1:N 的 `best.score`（-1..1）；未计算相似度时为 null |
| `secondScore` | number | 是 | 仅 1:N 且存在第二个不同候选时为 `second.score`；其余为 null |
| `acceptThreshold` | number | 否 | 按上表取 0..1 的 accept 阈值 |
| `reviewThreshold` | number | 否 | 按上表取 0..1 的 review 阈值 |
| `marginThreshold` | number | 是 | 1:N 为 `oneToNMargin`（0..1）；1:1 为 null |
| `quality` | Quality | 否 | `stage` 必为 `CAPTURE` |
| `livenessChecked` | boolean | 否 | 恒为 `false`；当前结果不能用于真实放行 |
| `latencyMs` | integer | 否 | 服务端本次核验处理耗时（毫秒，≥0，信息性，不影响判定）[A-12] |
| `createdAt` | date-time | 否 | 核验记录创建时刻（UTC `Z`） |

**未比对 / 不同分支的字段填充**：

| 场景 | `effectiveMode` | `candidateEnrollmentId` | `score` | `secondScore` | decision / reasonCode |
|---|---|---|---|---|---|
| 质量不通过 | 已解析 | null | null | null | `REJECT / QUALITY_REJECTED` |
| 1:1 无票码 | `ONE_TO_ONE` | null | null | null | `REJECT / TICKET_REQUIRED` |
| 1:1 无 ACTIVE 建档 | `ONE_TO_ONE` | null | null | null | `REJECT / TICKET_NOT_ENROLLED` |
| 1:1 未生效 | `ONE_TO_ONE` | e.id | null | null | `REJECT / TICKET_NOT_YET_VALID` |
| 1:1 过期 | `ONE_TO_ONE` | e.id | null | null | `REJECT / TICKET_EXPIRED` |
| 1:1 用尽 | `ONE_TO_ONE` | e.id | null | null | `REJECT / TICKET_EXHAUSTED` |
| 1:1 已比对 | `ONE_TO_ONE` | e.id | s | null | 按阈值得 `PASS/MATCH`、`MANUAL_REVIEW/REVIEW_BAND` 或 `REJECT/NO_MATCH` |
| 1:N 票池为空 | `ONE_TO_N` | null | null | null | `REJECT / NO_MATCH` |
| 1:N 有候选 | `ONE_TO_N` | best.id | best.score | second 存在则为其分数，否则 null | 按 1:N 分支得 `PASS/MATCH`、`MANUAL_REVIEW/MARGIN_TOO_SMALL`、`MANUAL_REVIEW/REVIEW_BAND` 或 `REJECT/NO_MATCH` |

e = 本次按 ticketCode 找到的 ACTIVE enrollment；best/second = 有效票池内按相似度排序的前两个不同 enrollment。表中 1:1 有效期 / 用尽拒绝也给出 `candidateEnrollmentId` 是本规范的选择（契约只写明打分分支），见 [A-3]。质量失败时因未查票，candidate 为 null。

**状态码与错误**：

| HTTP | 条件 | 响应体 |
|---|---|---|
| 200 | 任意合法核验：`PASS`、`REJECT`、`MANUAL_REVIEW`；包括质量不通过 | VerificationRecord |
| 400 | 缺 `image` part | 错误码 `IMAGE_REQUIRED` |
| 400 | multipart 无法解析、超过上传大小等一般请求校验失败 | 错误码 `VALIDATION_ERROR` |
| 500 | 未预期异常 | 错误码 `INTERNAL_ERROR` |

票不存在、票过期、没带票码、质量差都不是 HTTP 4xx；它们走 200 + `decision`/`reasonCode`。没有 404 票码错误。

内部 500 异常不产出可判定的核验记录（见 [A-18]）。

**示例 200 — 1:1 PASS（含计数 +1）**：

```json
{
  "recordId": "ver_5e2d9c0b7a41",
  "decision": "PASS",
  "reasonCode": "MATCH",
  "message": "比对通过，请通行",
  "configuredMode": "ONE_TO_ONE",
  "effectiveMode": "ONE_TO_ONE",
  "gateId": "GATE-001",
  "ticketCode": "T-DEMO-001",
  "candidateEnrollmentId": "enr_7c1f0a2b9d4e",
  "score": 0.712,
  "secondScore": null,
  "acceptThreshold": 0.4,
  "reviewThreshold": 0.3,
  "marginThreshold": null,
  "quality": {
    "passed": true,
    "score": 78.1,
    "stage": "CAPTURE",
    "policyVersion": "quality-v1",
    "issues": [],
    "metrics": {
      "imageWidth": 1280,
      "imageHeight": 720,
      "faceCount": 1,
      "faceConfidence": 0.95,
      "faceWidthPx": 248,
      "faceWidthRatio": 0.194,
      "brightnessMean": 118.7,
      "contrastStd": 49.8,
      "sharpnessLaplacianVar": 201.3
    }
  },
  "livenessChecked": false,
  "latencyMs": 320,
  "createdAt": "2026-12-23T02:05:11.482Z"
}
```

**示例 200 — 1:N，best 达到 accept 但 margin 不足，转人工**：

```json
{
  "recordId": "ver_2f6a8c1d4b93",
  "decision": "MANUAL_REVIEW",
  "reasonCode": "MARGIN_TOO_SMALL",
  "message": "命中票与次选票的相似度过于接近，请转人工复核",
  "configuredMode": "ONE_TO_N",
  "effectiveMode": "ONE_TO_N",
  "gateId": "GATE-001",
  "ticketCode": null,
  "candidateEnrollmentId": "enr_7c1f0a2b9d4e",
  "score": 0.842,
  "secondScore": 0.797,
  "acceptThreshold": 0.5,
  "reviewThreshold": 0.35,
  "marginThreshold": 0.08,
  "quality": {
    "passed": true,
    "score": 80.3,
    "stage": "CAPTURE",
    "policyVersion": "quality-v1",
    "issues": [],
    "metrics": {
      "imageWidth": 1280,
      "imageHeight": 720,
      "faceCount": 1,
      "faceConfidence": 0.94,
      "faceWidthPx": 240,
      "faceWidthRatio": 0.188,
      "brightnessMean": 120.2,
      "contrastStd": 51.6,
      "sharpnessLaplacianVar": 189.4
    }
  },
  "livenessChecked": false,
  "latencyMs": 512,
  "createdAt": "2026-12-23T02:12:03.007Z"
}
```

**示例 200 — 抓拍质量不通过，仍写记录**：

```json
{
  "recordId": "ver_9a1b7c3d5e60",
  "decision": "REJECT",
  "reasonCode": "QUALITY_REJECTED",
  "message": "抓拍照片质量不符合要求，请重新抓拍",
  "configuredMode": "AUTO",
  "effectiveMode": "ONE_TO_ONE",
  "gateId": "GATE-001",
  "ticketCode": "T-DEMO-002",
  "candidateEnrollmentId": null,
  "score": null,
  "secondScore": null,
  "acceptThreshold": 0.4,
  "reviewThreshold": 0.3,
  "marginThreshold": null,
  "quality": {
    "passed": false,
    "score": 36.8,
    "stage": "CAPTURE",
    "policyVersion": "quality-v1",
    "issues": [
      {
        "code": "BLURRY",
        "message": "画面模糊，请保持稳定后重试"
      }
    ],
    "metrics": {
      "imageWidth": 1280,
      "imageHeight": 720,
      "faceCount": 1,
      "faceConfidence": 0.9,
      "faceWidthPx": 210,
      "faceWidthRatio": 0.164,
      "brightnessMean": 103.1,
      "contrastStd": 42.3,
      "sharpnessLaplacianVar": 12.7
    }
  },
  "livenessChecked": false,
  "latencyMs": 180,
  "createdAt": "2026-12-23T02:07:42.109Z"
}
```

**建议的 `message` 文案（非机器契约，按 `reasonCode` 分支）**：

| reasonCode | 建议中文 message |
|---|---|
| `MATCH` | `比对通过，请通行` |
| `REVIEW_BAND` | `相似度处于复核区间，请转人工复核` |
| `MARGIN_TOO_SMALL` | `命中票与次选票的相似度过于接近，请转人工复核` |
| `NO_MATCH` | `未找到匹配的建档，请重试或转人工` |
| `QUALITY_REJECTED` | `抓拍照片质量不符合要求，请重新抓拍` |
| `TICKET_REQUIRED` | `请提供票码后再核验` |
| `TICKET_NOT_ENROLLED` | `该票码尚未建档或建档已撤销` |
| `TICKET_NOT_YET_VALID` | `该票码尚未到生效时间` |
| `TICKET_EXPIRED` | `该票码已过期` |
| `TICKET_EXHAUSTED` | `该票码可用次数已用尽` |

仅 `MATCH` 的 `比对通过，请通行` 与 `CONSENT_REQUIRED` 的 `必须同意告知后才能提交` 是契约给出的示例文案；其余为建议文案。

### 4.6 `GET /api/verifications?limit=50` — 核验记录列表

**请求**：无路径参数；查询参数 `limit`（可选）。

| 参数 | 类型 | 必填 | 默认 | 约束 |
|---|---|---|---|---|
| `limit` | integer | 否 | `50` | 1..500 的整数 [A-5]；非整数、越界 → 400 `VALIDATION_ERROR` |

**200 响应**：`{"items":[VerificationRecord]}`，每个元素与 §4.5 的 200 响应**同一形状**；最新在前（按 `createdAt` 降序，时间相同按写入逆序）。包括 PASS / REJECT / MANUAL_REVIEW，也包括质量拒绝记录。

**示例 200**（只列一条，完整字段形状同 §4.5）：

```json
{
  "items": [
    {
      "recordId": "ver_5e2d9c0b7a41",
      "decision": "PASS",
      "reasonCode": "MATCH",
      "message": "比对通过，请通行",
      "configuredMode": "ONE_TO_ONE",
      "effectiveMode": "ONE_TO_ONE",
      "gateId": "GATE-001",
      "ticketCode": "T-DEMO-001",
      "candidateEnrollmentId": "enr_7c1f0a2b9d4e",
      "score": 0.712,
      "secondScore": null,
      "acceptThreshold": 0.4,
      "reviewThreshold": 0.3,
      "marginThreshold": null,
      "quality": {
        "passed": true,
        "score": 78.1,
        "stage": "CAPTURE",
        "policyVersion": "quality-v1",
        "issues": [],
        "metrics": {
          "imageWidth": 1280,
          "imageHeight": 720,
          "faceCount": 1,
          "faceConfidence": 0.95,
          "faceWidthPx": 248,
          "faceWidthRatio": 0.194,
          "brightnessMean": 118.7,
          "contrastStd": 49.8,
          "sharpnessLaplacianVar": 201.3
        }
      },
      "livenessChecked": false,
      "latencyMs": 320,
      "createdAt": "2026-12-23T02:05:11.482Z"
    }
  ]
}
```

**错误状态**：400 `VALIDATION_ERROR`（`limit` 非法）；500 `INTERNAL_ERROR`。

### 4.7 `GET /api/admin/config` — 读取全局配置

**请求**：无参数。**200 响应**：

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `mode` | Mode | 否 | 当前全局模式 |
| `thresholds` | Thresholds | 否 | 五个阈值；字段见 §4.8 |
| `version` | integer | 否 | 配置版本号，初始 1；每次成功 PUT +1 |
| `updatedAt` | date-time | 否 | 最后更新时间；初始为启动初始化时刻 |
| `updatedBy` | string | 否 | 初始 `system`；成功 PUT 后为 `admin`（无鉴权占位）[A-7] |

**示例 200（初始配置）**：

```json
{
  "mode": "ONE_TO_ONE",
  "thresholds": {
    "oneToOneAccept": 0.4,
    "oneToOneReview": 0.3,
    "oneToNAccept": 0.5,
    "oneToNReview": 0.35,
    "oneToNMargin": 0.08
  },
  "version": 1,
  "updatedAt": "2026-12-23T00:55:00Z",
  "updatedBy": "system"
}
```

**错误状态**：500 `INTERNAL_ERROR`。

### 4.8 `PUT /api/admin/config` — 修改全局配置

**请求**：`Content-Type: application/json`；无路径/查询参数。请求体为 `ConfigUpdateRequest`，字段全部可选，但只能出现下列键：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `mode` | Mode | 否 | 设置新模式；不接受 `null` 或枚举以外的字符串 |
| `thresholds` | object | 否 | 对阈值的部分更新；对象内每个阈值字段可选（[A-7]），未出现的阈值保持原值 |
| `thresholds.oneToOneAccept` | number | 否 | 0..1；合并后必须满足 `oneToOneReview <= oneToOneAccept` |
| `thresholds.oneToOneReview` | number | 否 | 0..1；合并后必须满足 `oneToOneReview <= oneToOneAccept` |
| `thresholds.oneToNAccept` | number | 否 | 0..1；合并后必须满足 `oneToNReview <= oneToNAccept` |
| `thresholds.oneToNReview` | number | 否 | 0..1；合并后必须满足 `oneToNReview <= oneToNAccept` |
| `thresholds.oneToNMargin` | number | 否 | `0 < oneToNMargin <= 1`（契约的 `>=0 且 >0` 即开区间下界） |

**校验与成功语义**：

1. 请求体至少包含 `mode` 或 `thresholds` 中一个有实际内容的对象；`{}`、`thresholds:{}`、未知顶层 / 嵌套字段、`null` → 400 `VALIDATION_ERROR` [A-7]。
2. 合并：`newThresholds = old + 请求 thresholds 的字段`；校验针对**合并后的完整阈值**进行。
3. 约束：`0 <= oneToOneReview <= oneToOneAccept <= 1`，`0 <= oneToNReview <= oneToNAccept <= 1`，`0 < oneToNMargin <= 1`；若不满足 → 400 `VALIDATION_ERROR`（不修改配置，不写审计）。
4. 成功：原子地保存新配置，`version = old.version + 1`（即使值与旧值相同）、`updatedAt = now`、`updatedBy = "admin"`；追加一条 Action 为 `CONFIG_UPDATED` 的审计记录。响应 200 返回**完整的新配置**（形状同 §4.7）。
5. 无乐观锁 / 版本前置条件：请求不接受 `version` 字段；每次成功 PUT 都自增并审计。v0.1 单实例内写操作串行化。
6. 审计 `message` 为中文摘要。只改模式时必须形如 `模式由 ONE_TO_ONE 切换为 AUTO`（用旧 / 新值替换）；阈值修改的文案实现自定，但须可读。

**示例请求 1（只改模式）**：

```json
{"mode":"AUTO"}
```

**示例 200 响应 1**：

```json
{
  "mode": "AUTO",
  "thresholds": {
    "oneToOneAccept": 0.4,
    "oneToOneReview": 0.3,
    "oneToNAccept": 0.5,
    "oneToNReview": 0.35,
    "oneToNMargin": 0.08
  },
  "version": 2,
  "updatedAt": "2026-12-23T01:10:31.275Z",
  "updatedBy": "admin"
}
```

**示例请求 2（模式 + 部分阈值）**：

```json
{"mode":"AUTO","thresholds":{"oneToNAccept":0.52,"oneToNMargin":0.1}}
```

**示例 200 响应 2**（其余阈值保留，version 再 +1）：

```json
{
  "mode": "AUTO",
  "thresholds": {
    "oneToOneAccept": 0.4,
    "oneToOneReview": 0.3,
    "oneToNAccept": 0.52,
    "oneToNReview": 0.35,
    "oneToNMargin": 0.1
  },
  "version": 3,
  "updatedAt": "2026-12-23T01:14:08.009Z",
  "updatedBy": "admin"
}
```

**错误状态**：400 `VALIDATION_ERROR`（枚举、范围、类型、空请求体等）；500 `INTERNAL_ERROR`。校验失败不得改 version、配置或审计。

### 4.9 `GET /api/admin/audit?limit=50` — 配置审计列表

**请求**：无路径参数；查询参数 `limit` 可选，默认 50，1..500 的整数，非法 → 400 `VALIDATION_ERROR` [A-5]。

**200 响应**：`{"items":[AuditLogItem]}`，最新在前。审计只记录成功的配置修改；应用启动时初始配置不算，不产生记录；没有其它 action。

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `id` | string | 否 | `aud_...` |
| `at` | date-time | 否 | 审计发生时刻（UTC `Z`） |
| `action` | AuditAction | 否 | 固定 `CONFIG_UPDATED` |
| `message` | string | 否 | 中文摘要，例如 `模式由 ONE_TO_ONE 切换为 AUTO` |

**示例 200**（对应将 `ONE_TO_ONE` 切换为 `AUTO` 的那次 PUT）：

```json
{
  "items": [
    {
      "id": "aud_3b2c1d0e4f56",
      "at": "2026-12-23T01:10:31.275Z",
      "action": "CONFIG_UPDATED",
      "message": "模式由 ONE_TO_ONE 切换为 AUTO"
    }
  ]
}
```

**错误状态**：400 `VALIDATION_ERROR`（`limit` 非法）；500 `INTERNAL_ERROR`。

## 5. 横切一致性检查清单

- [ ] 非 2xx 响应只有 §2.8 的 6 个错误码，结构是 `{"error":{"code","message"}}`；500 不泄露栈。
- [ ] `decision` 只有 `PASS` / `REJECT` / `MANUAL_REVIEW`；`PASS` 才有计数 +1；`MANUAL_REVIEW` 不开闸。
- [ ] `reasonCode` 只用 §2.3 的 10 个值，并且与 `decision` 的对应关系一致。
- [ ] 质量不通过的两个入口均落记录：register 返回 200 accepted:false 不建档；verification 返回 200 REJECT/QUALITY_REJECTED 并写 VerificationRecord。
- [ ] 每次核验（包括拒识、质量拒绝、转人工）都写一条 VerificationRecord；所有时间带 `Z`。
- [ ] 响应中不出现 embedding、consentVersion、原图或图片字节。
- [ ] 成功 PUT 配置必须 version+1 并追加一条 `CONFIG_UPDATED` 审计；启动初始化不算。
- [ ] 初值、阈值、模式解析、1:1 / 1:N 判定、有效票池边界（含等号）与契约 §4 一致。

## 附录 A：契约未明确处的已裁决约定（Lead 2026-12-23 裁决）

下列编号在正文出现，记录契约未写死、由 Lead 于 2026-12-23 逐条裁决的工程约定；A-1 至 A-18 均采用，不再有未定项。它们是实现与测试的共同约定，不改变契约语义；后续如调整，先更新契约并同步 `docs/openapi-v0.1.yaml` 与 `docs/04-data-model.md`。

| 编号 | 主题 | 已裁决约定 | 落地要点 |
|---|---|---|---|
| A-1 | `IMAGE_UNREADABLE` 的载体 | 两个端点都按 200 质量失败处理：建档 `accepted:false`、`quality.passed:false`、`issues` 含 `IMAGE_UNREADABLE`；核验 `REJECT/QUALITY_REJECTED`、`quality.issues` 含该 code，仍写 VerificationRecord。 | 不再走 400、不得自造错误码。 |
| A-2 | 未比对时哪些字段为 null | 始终解析 `effectiveMode`，并按它填 `acceptThreshold`、`reviewThreshold`、`marginThreshold`（1:1 margin 为 null；质量失败也解析模式）；只有 `candidateEnrollmentId`、`score`、`secondScore` 可为 null（规则见 A-3）。 | 阈值字段不因 `quality.passed=false` 置 null。 |
| A-3 | 有效期/用尽拒绝时的 `candidateEnrollmentId` | 1:1 已找到 ACTIVE enrollment 但因未生效/过期/用尽拒绝时 = e.id；1:N 有候选（即使最终 NO_MATCH / REVIEW）时 = best.id；质量失败、无票码、无 ACTIVE 建档、1:N 空池时为 null。 | — |
| A-4 | `GET /api/enrollments` 包含哪些、排序 | 返回全部（含 REVOKED），`createdAt` 降序，不分页。 | — |
| A-5 | `limit` 范围与非法处理 | default 50，合法 1..500 整数；非法 → 400 `VALIDATION_ERROR`。 | — |
| A-6 | 重复 DELETE | 已有记录（含已 REVOKED）→ 200 同形；仅不存在 → 404；幂等。 | — |
| A-7 | PUT config 细节 | `thresholds` 子字段部分更新合并；空 / 未知 / null 键 → 400；成功后 `updatedBy="admin"`（已定）；无乐观锁（不接受 version）；无变化也 `version+1` 并追加审计；阈值文案实现自定。 | — |
| A-8 | 质量不通过时 enrollment 响应其它字段 | 同一 EnrollmentResponse 形状：回显归一化后的 validFrom/validTo/maxEntries，`entriesUsed:0`、`modelVersion` 当前版本、`createdAt:null`、`enrollmentId:null`；`quality.score` 无法评估时可为 null。 | — |
| A-9 | 文本 trim 与 consent 的“true”判定 | 文本 trim；可选文本空白视同省略；consent 仅 trim 后大小写不敏感等于 `true` 才通过，缺失 / false / 其他 → `CONSENT_REQUIRED`。 | — |
| A-10 | 校验顺序与重复票码检查时机 | 顺序：image 存在性 → consent → ticketCode 等语法/范围 → 质量门禁 → 409 检查。质量不通过 + 重复票码时返回 200 `accepted:false`（不报 409）。 | — |
| A-11 | 1:N 并列 / `second` 定义 | 以 cosine 降序；同分按 `createdAt` 升序、再 `enrollmentId` 字典序升序。`second` 是不同于 best 的下一条 enrollment；只有一条时 null。 | — |
| A-12 | `latencyMs` 口径 | 服务器从开始处理核验到生成结果记录的整型耗时毫秒数（>=0）；信息性字段，不参与判定。 | — |
| A-13 | 上传格式/大小 | 不限定 MIME/文件名，按“能否解码”处理；multipart 单文件上限 10 MB、整个请求上限 12 MB（Lead 2026-12-23 裁决）。 | 超限按 400 `VALIDATION_ERROR` 返回统一错误体，不进入质量门禁。 |
| A-14 | 过期 / 用尽后再次建档 | 过期或用尽的 ACTIVE 仍会阻止同票码新建（409）；需先 DELETE 撤销，再重新 POST；新记录新 ID，旧记录 REVOKED 保留。 | — |
| A-15 | 重试 / 幂等 | 不实现幂等：同一请求重发就是新的一次核验或建档；PASS 的计数 +1 与记录同一次原子持久化，但客户端重试可能再次 +1。单实例内写操作串行化。 | — |
| A-16 | 审计阈值文案、初始/启动值、无效 PUT | 启动：config 初始 version 1、updatedBy system、updatedAt 启动时刻；阈值摘要文案实现自定；无效 PUT 不改 version 不写审计；成功 PUT（含无变化）写一条。 | — |
| A-17 | 精度与其它未见约定 | API 不规定数值四舍五入；ID 只需前缀不透明；未知字段 / 重复 part 行为不属契约；`message` 只作展示，客户端必须按 code 分支。 | — |
| A-18 | 引擎/存储 500 是否写 VerificationRecord | 未产生可判定结果的内部异常走 HTTP 500 `INTERNAL_ERROR`，不写 VerificationRecord；`PASS` 必须以成功持久化记录与计数为前提；已评估但写盘失败返回 500，绝不对外报告 PASS。 | — |

以上 A-1..A-18 已全部裁决采用（Lead，2026-12-23）；正文中的“见 [A-n]”均指本表。如需调整，先更新 `docs/00-scope-and-contract.md`，并同步本文件、OpenAPI 与 Data Model。
