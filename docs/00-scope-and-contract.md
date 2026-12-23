# 景区人脸闸机核验原型 v0.1 — 范围与实现契约

> 状态：Lead 初稿，2026-12-23。后端、前端与文档都以本文件为规范；如需偏离，先在这里改并通知 Lead。
>
> **2026-12-23 OFIQ 接入 amendment**：默认质量 provider 为 `ofiq` = OFIQ 1.0.3 + 既有启发式 hard gate（旧 11 个 issue / 阈值全部保留）；`--app.quality.provider=heuristic` / `APP_QUALITY_PROVIDER=heuristic` 可切回 `quality-v1`。新增 4 个 issue code：`OFIQ_LOW_UNIFIED_QUALITY_SCORE`、`OFIQ_LOW_INTER_EYE_DISTANCE`、`OFIQ_SINGLE_FACE_PRESENT_FAILED`、`OFIQ_NOT_ASSESSABLE`；新增可选 `quality.ofiq`。`passed = heuristic.passed && OFIQ issues empty`；UQS 合法时 `score=UnifiedQualityScore.scalar`（0-100、越高越好、不是概率），`policyVersion=ofiq-1.0.3-policy-v1`；`metrics` 仍为旧 9 字段。OFIQ 进程失败 500 `INTERNAL_ERROR`、不写记录、不回退。详见 §6 与 [10](10-ofiq-integration.md)。此前“质量评估不是 OFIQ / 启发式占位”的表述仅适用于 2026-12-23 前或 heuristic provider；**所有阈值仍未标定**。

## 1. 目标

面向景区场景，做一个**可本地运行、可演示、可测试**的原型，验证下面这条主线：

1. 游客上传照片（上传建档）：先过人脸质量门禁；通过才提取特征并保存模板（绑定票号）。
2. 游客到闸机：抓拍人脸 → 再做一次质量检查 → 按后台配置的模式做比对 → 给出 PASS / REJECT / MANUAL_REVIEW。
3. 后台可切换三种模式：`ONE_TO_ONE`（1:1，凭票码取模板）、`ONE_TO_N`（1:N，在有效票池内搜索）、`AUTO`（有票码走 1:1，无票码走 1:N）。切换要留审计记录。

## 2. 非目标（v0.1 明确不做）

- 不做真实活体检测 / 防伪。当前版本 `livenessChecked=false`，UI 必须显著提示“不能用于真实放行”。
- 不接真实票务系统。票号是调用方传入的字符串；有效期、可用次数在原型里按默认值/入参模拟。
- 不做生产级认证、多租户、限流、集群/高可用。当前是**单实例、本地状态文件**的生产前原型。
- 质量评估：默认 `ofiq` provider = 旧 OpenCV 启发式指标 hard gate + OFIQ 1.0.3 scalar 门；可用 `heuristic` provider 切回 `quality-v1`。OFIQ 只做图像质量，不等于 ISO/IEC 29794-5 认证；阈值未用现场数据标定。
- 不做跨景区/多摄像头管理。默认只有一个景区、一个逻辑闸机（`gateId` 仅记录用途）。

## 3. 术语与默认假设

| 项 | 含义 |
|---|---|
| ticketCode | 票码字符串，同一时刻只能绑定一份 ACTIVE 建档（一个票码一个模板，团体票请拆子码） |
| enrollment | 一条建档：票码 + 特征向量 + 质量快照 + 有效期 + 已用次数 |
| 有效票池 | status=ACTIVE 且 validFrom ≤ now ≤ validTo 且 entriesUsed < maxEntries 的 enrollment 集合 |
| 模式 | `ONE_TO_ONE` / `ONE_TO_N` / `AUTO`，全局配置，PUT 修改，version 自增 |
| 游客 | 上传图片建档并使用闸机的人 |
| 管理员 | 可切换模式/查看审计（原型无登录鉴权） |

**默认值（均为占位，未来由票务系统替换）**：不传 validFrom → 建档时刻；不传 validTo → 建档时刻 + 24h；不传 maxEntries → 1；`gateId` 默认 `GATE-001`；`consentVersion` 默认 `v1`。

时间统一用 ISO-8601（Java `Instant`，输出带 `Z`）。所有接口 UTF-8 JSON。

## 4. 决策规则（必须按此实现）

配置默认值（初始，未标定）：mode = `ONE_TO_ONE`；
阈值：`oneToOneAccept=0.40`, `oneToOneReview=0.30`, `oneToNAccept=0.50`, `oneToNReview=0.35`, `oneToNMargin=0.08`。
分数 = SFace 特征余弦相似度（范围 -1..1，越大越像）。

### 4.1 模式解析

- `ONE_TO_ONE` → 始终 1:1，需要 ticketCode。
- `ONE_TO_N` → 始终 1:N，ticketCode 作为普通字段忽略（可以传，但不参与查模板）。
- `AUTO` → 请求带了非空 ticketCode 走 1:1，否则走 1:N。
- 解析出的模式记为 `effectiveMode`；配置里的记为 `configuredMode`。

### 4.2 闸机核验步骤

1. 解码图片，用**抓拍（CAPTURE）质量策略**评估。质量不通过 → `decision=REJECT, reasonCode=QUALITY_REJECTED`（仍要落一条核验记录）。
2. 按 4.1 得 effectiveMode。
3. **ONE_TO_ONE**：
   - ticketCode 为空 → `REJECT / TICKET_REQUIRED`
   - 找不到有效 enrollment（不存在或已 REVOKED）→ `REJECT / TICKET_NOT_ENROLLED`
   - now < validFrom → `REJECT / TICKET_NOT_YET_VALID`；now > validTo → `REJECT / TICKET_EXPIRED`；entriesUsed ≥ maxEntries → `REJECT / TICKET_EXHAUSTED`
   - 计算与 enrollment 模板的余弦相似度 score：score ≥ oneToOneAccept → `PASS / MATCH`；score ≥ oneToOneReview → `MANUAL_REVIEW / REVIEW_BAND`；否则 `REJECT / NO_MATCH`。
   - `candidateEnrollmentId` = 该 enrollment id。
4. **ONE_TO_N**：只搜“有效票池”。取 best、second（没有 second 则 null）。
   - 没有候选 → `REJECT / NO_MATCH`
   - best ≥ oneToNAccept：若 best − second ≥ oneToNMargin 或没有 second → `PASS / MATCH`；否则 `MANUAL_REVIEW / MARGIN_TOO_SMALL`
   - 否则若 best ≥ oneToNReview → `MANUAL_REVIEW / REVIEW_BAND`
   - 否则 → `REJECT / NO_MATCH`
5. `PASS` 时把命中的 enrollment 的 entriesUsed +1 并持久化；REJECT / MANUAL_REVIEW 不改计数（也不开闸）。
6. 每次核验都要记一条 VerificationRecord（含被拒绝的）。

`decision` 只有 `PASS`、`REJECT`、`MANUAL_REVIEW`。**只有 PASS 才能开闸**；MANUAL_REVIEW 不开闸、转人工。

### 4.3 建档流程

1. 校验 consent 必须为 true（否则 400 `CONSENT_REQUIRED`）；ticketCode 非空；validTo>validFrom；maxEntries 为 1..100 的整数（防误输入，Lead 2026-12-23 裁决）。
2. 用**建档（ENROLLMENT）质量策略**评估。不通过 → HTTP 200，`accepted:false`，不保存记录。
3. 通过 → 计算 embedding（与闸机同一模型）并保存 enrollment；同一 ticketCode 已有 ACTIVE enrollment → 409 `TICKET_ALREADY_ENROLLED`。
4. 返回 200 `accepted:true` + quality + 有效期 + enrollmentId。

## 5. API 契约（v0.1，路径前缀 /api）

### 5.1 健康检查
`GET /api/health` → 200
```json
{"status":"UP","service":"scenic-face-gate","version":"0.1.0","engine":"opencv-yunet-sface","modelVersion":"yunet-2023mar+sface-2021dec","livenessChecked":false,"time":"..."}
```

### 5.2 建档
`POST /api/enrollments` — `multipart/form-data` 字段：`image`(文件，必填)、`ticketCode`(文本，必填)、`consent`(文本 true/false，必填)、可选 `consentVersion`、`validFrom`、`validTo`、`maxEntries`。
成功/质量不通过均 HTTP 200，响应：

> 注（2026-12-23 OFIQ amendment）：以下 JSON 示例是 heuristic provider 的旧 `quality-v1` 形态；默认 OFIQ provider 下 `policyVersion=ofiq-1.0.3-policy-v1`、`score=UQS.scalar`，并多出可选 `ofiq` 对象（字段见 [10](10-ofiq-integration.md) §5）。

```json
{
  "accepted": true,
  "enrollmentId": "enr_...",
  "ticketCode": "T-DEMO-001",
  "message": "照片质量符合要求，已建档",
  "quality": {
    "passed": true,
    "score": 82.4,
    "stage": "ENROLLMENT",
    "policyVersion": "quality-v1",
    "issues": [],
    "metrics": {"imageWidth":1024,"imageHeight":768,"faceCount":1,"faceConfidence":0.96,"faceWidthPx":310,"faceWidthRatio":0.303,"brightnessMean":122.4,"contrastStd":54.2,"sharpnessLaplacianVar":238.9}
  },
  "validFrom": "...", "validTo": "...", "maxEntries": 1, "entriesUsed": 0,
  "modelVersion": "yunet-2023mar+sface-2021dec", "createdAt": "..."
}
```
质量不通过时：`accepted:false, enrollmentId:null`，`quality.passed:false`，`quality.issues` 为 `[{"code":"TOO_DARK","message":"画面过暗，请补光后重拍"}]` 形式，`message` 给出重拍提示。`quality.metrics` 的数值字段在无脸时可为 null。

`GET /api/enrollments` → `{"items":[{enrollmentId,ticketCode,status,createdAt,validFrom,validTo,maxEntries,entriesUsed,qualityScore,modelVersion}]}`（不含 embedding）。
`DELETE /api/enrollments/{enrollmentId}` → 200 `{"deleted":true,"enrollmentId":"..."}`；404 `ENROLLMENT_NOT_FOUND`。置 REVOKED 即可（从有效票池消失）。

### 5.3 闸机核验
`POST /api/verifications` — `multipart/form-data`：`image`(必填)、`ticketCode`(可选)、`gateId`(可选，默认 GATE-001)。
响应 200（无论 PASS/REJECT/MANUAL_REVIEW）：
```json
{
  "recordId": "ver_...",
  "decision": "PASS",
  "reasonCode": "MATCH",
  "message": "比对通过，请通行",
  "configuredMode": "ONE_TO_ONE",
  "effectiveMode": "ONE_TO_ONE",
  "gateId": "GATE-001",
  "ticketCode": "T-DEMO-001",
  "candidateEnrollmentId": "enr_...",
  "score": 0.712,
  "secondScore": null,
  "acceptThreshold": 0.40,
  "reviewThreshold": 0.30,
  "marginThreshold": null,
  "quality": { ... 同 5.2 的 quality，stage=CAPTURE ... },
  "livenessChecked": false,
  "latencyMs": 320,
  "createdAt": "..."
}
```
`score/secondScore/...` 在未比对时为 null。1:N 时 marginThreshold = oneToNMargin，1:1 时 marginThreshold=null。`message` 用中文给操作员看。
`GET /api/verifications?limit=50` → `{"items":[上面同一形状的记录，最新在前]}`。

### 5.4 后台配置 / 审计
`GET /api/admin/config` → 200
```json
{"mode":"ONE_TO_ONE","thresholds":{"oneToOneAccept":0.40,"oneToOneReview":0.30,"oneToNAccept":0.50,"oneToNReview":0.35,"oneToNMargin":0.08},"version":1,"updatedAt":"...","updatedBy":"system"}
```
`PUT /api/admin/config` — JSON body，任意子集：`{"mode":"AUTO"}` 和/或 `{"thresholds":{...}}`。校验：mode 枚举；0≤review≤accept≤1；margin∈[0,1] 且 >0。成功 → 200 返回新配置，version+1，并追加审计。
`GET /api/admin/audit?limit=50` → `{"items":[{"id":"aud_...","at":"...","action":"CONFIG_UPDATED","message":"模式由 ONE_TO_ONE 切换为 AUTO"}]}`（最新在前）。
所有配置修改必须留一条审计；启动时初始配置不算。

### 5.5 错误响应
非 2xx：`{"error":{"code":"CONSENT_REQUIRED","message":"必须同意告知后才能提交"}}`。
错误码：`VALIDATION_ERROR`(400), `CONSENT_REQUIRED`(400), `TICKET_ALREADY_ENROLLED`(409), `ENROLLMENT_NOT_FOUND`(404), `IMAGE_REQUIRED`(400), `INTERNAL_ERROR`(500)。
未知异常统一 500 `INTERNAL_ERROR`，不要把栈泄露给前端。

## 6. 质量门禁（默认 OFIQ 1.0.3 + 旧启发式 hard gate，待标定）

由 `FaceAnalysis`（OpenCV）给：imageWidth, imageHeight, faceCount, faceConfidence, faceWidthPx, faceWidthRatio, brightnessMean, contrastStd, sharpnessLaplacianVar，另加 SFace 128 维 embedding。
两个策略（ENROLLMENT 严于 CAPTURE），阈值集中放在 `application.yml` 的 `app.quality.*` 并可被环境变量覆盖（初始默认值由引擎 agent 用样图实测后提出，并在 README/quality 文档写明）。
必须检查的 issue codes（小写？全大写 snake）：`IMAGE_UNREADABLE`(这不是质量检查内部，可 400 也可), `IMAGE_TOO_SMALL`, `NO_FACE`, `MULTIPLE_FACES`, `FACE_TOO_SMALL`, `FACE_TOO_LARGE`, `LOW_FACE_CONFIDENCE`, `TOO_DARK`, `TOO_BRIGHT`, `LOW_CONTRAST`, `BLURRY`。
每项 issue 有中文 `message` 和 `code`。

**2026-12-23 起默认 `app.quality.provider: ofiq`**：先跑旧启发式 hard gate（上面的旧 issue / 阈值全部保留），再追加 OFIQ 1.0.3 gate。OFIQ scalar 为 0..100、越高越好，`-1` = FailureToAssess。初始阈值（未标定）：ENROLLMENT UQS ≥ 50、IED ≥ 50；CAPTURE UQS ≥ 40、IED ≥ 30；两 stage `SingleFacePresent.scalar == 100`。OFIQ issue 共 4 个：`OFIQ_LOW_UNIFIED_QUALITY_SCORE`、`OFIQ_LOW_INTER_EYE_DISTANCE`、`OFIQ_SINGLE_FACE_PRESENT_FAILED`、`OFIQ_NOT_ASSESSABLE`（任一 scalar 为 -1 / 无效）。`passed = heuristic.passed && OFIQ issues empty`。UQS 合法时 `quality.score = UnifiedQualityScore.scalar`，否则 null；默认 OFIQ 下 `quality.policyVersion = ofiq-1.0.3-policy-v1`；`quality.metrics` 仍为旧 9 字段。可选 `quality.ofiq` 字段见 [10](10-ofiq-integration.md) §5。OFIQ 进程缺失 / 超时 / 非零退出 / CSV 不完整 → 500 `INTERNAL_ERROR`、不写记录、不回退；`IMAGE_UNREADABLE` 不调用 OFIQ。heuristic provider 下 `quality.score` 仍是旧的 100−扣分展示分、`policyVersion=quality-v1`；切回：`--app.quality.provider=heuristic` 或 `APP_QUALITY_PROVIDER=heuristic`。详见 [10](10-ofiq-integration.md)。

## 7. 技术栈 / 目录

- Java 21 + Spring Boot 3.5.16（web + validation），Maven Wrapper `mvnw.cmd`/`mvnw`（Maven 3.9.9；`.mvn/maven.config` 指定项目内相对 `.m2repo`；JDK 由 `start.cmd` 的 bootstrap 放到 `.runtime\jdk`）。
- 视觉：OpenCV Java (org.bytedeco:opencv 4.11.0-1.5.12，native windows-x86_64)；YuNet（face_detection_yunet_2023mar.onnx，232KB）+ SFace（face_recognition_sface_2021dec.onnx，~37MB）。模型存 `models/`（gitignore），用 `node scripts/fetch-models.mjs` 下。
- 前端：`src/main/resources/static/` 纯静态 HTML/CSS/JS（无构建步骤、无外网 CDN），由 Spring Boot 托管。
- 状态：`./data/state.json`（gitignore），启动加载、每次变更原子写。
- 端口默认 8080，可用 `--server.port=...` 覆盖。

目录：
```
src/main/java/com/scenicface/gate/   (Application, web/, service/, face/, store/, model/, config/)
src/main/resources/static/           index.html app.js styles.css
src/main/resources/application.yml
src/test/java/...                    unit + MockMvc tests
scripts/fetch-models.mjs            download models + sample images
guides/ ...
docs/                                architecture/api/data/compliance/evaluation/acceptance
```

## 8. 各角色写入范围（并行期间）

- lead：pom.xml、契约、.mvn、scripts、最终集成、git 提交。
- backend agent：`src/main/java/com/scenicface/gate/**`（除 face/**）、`src/test/java/**`（除 face/**）、`application.yml`。
- vision agent：`src/main/java/com/scenicface/gate/face/**`、对应测试、scripts/fetch-models.mjs。
- ui agent：`src/main/resources/static/**`。
- docs agents：各自的 docs/*.md。

**不要 git commit、不要碰别人范围、不要动 REA 项目、不要访问官方/游戏网络。**

## 9. 已知限制（必须写进 README/UI）

- 未实现活体检测：livenessChecked 永远 false；当前结果仅供原型演示。
- 阈值是 SFace 文档/经验值，**未用景区现场数据标定**。
- 默认质量门禁为 OFIQ 1.0.3 + 旧启发式 hard gate（可切回 heuristic provider）；阈值未用现场数据标定，OFIQ 接入不等于 ISO/IEC 29794-5 认证或已完成合规评价。
- 单实例 JSON 存储、无鉴权，仅本机演示。
- 游客上传照片是否本人未校验（需后续接实名/活体）。
