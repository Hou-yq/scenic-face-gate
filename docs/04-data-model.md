# 数据模型 v0.1 — 景区人脸闸机核验原型

> 依据：`docs/00-scope-and-contract.md`；接口语义见 `docs/03-api-spec.md`，机器可读接口见 `docs/openapi-v0.1.yaml`。
> 本文档描述原型在 `./data/state.json` 中保存的逻辑实体、字段、派生状态与敏感数据建议，不改变契约定义的 API 字段。
>
> **2026-12-23 OFIQ amendment**：默认质量 provider=`ofiq`（旧启发式 hard gate + OFIQ 1.0.3）。`QualitySnapshot` 新增可选 `ofiq`；`score`/`policyVersion`/issue 枚举按 provider 区分；原图临时文件例外见 §6.4。详见 [10](10-ofiq-integration.md)。

## 1. 总则

- **存储**：单实例、单进程；启动时加载 `./data/state.json`（相对进程工作目录，默认项目根下的 `data/state.json`），每次状态变更整份原子写回（契约 §7）。没有数据库、没有第二套缓存真相。`data/` 已列入 `.gitignore`，状态文件不得提交。
- **实体**：`Enrollment`、`GateConfig`（内嵌一个 `Thresholds` 值对象）、`VerificationRecord`、`AuditLog`。`Thresholds` 没有独立身份，随 `GateConfig` 保存。
- **类型记号**：`string`、`boolean`、`integer`、`number`、`date-time`（ISO-8601 Instant，统一 UTC `Z` 字符串，如 `2026-12-23T02:05:11.482Z`）、`T[]`（数组）、`A | B`（枚举）。`可空=是` 表示该字段允许 JSON `null`。
- **ID**：主键是服务端生成的不透明字符串。前缀固定：`enr_`、`ver_`、`aud_`；建议后缀使用 UUID/ULID 等唯一值。客户端不得解析前缀后的结构。
- **枚举**：取值必须与契约和 `docs/03-api-spec.md` §2 完全一致，不得新增；状态枚举除外另行说明。
- **时间**：保存带 `Z` 的 UTC Instant；比较用解析后的时刻，不用字符串比较。契约的“边界含等号”：`validFrom <= now <= validTo` 为有效时间。
- **不存原图**：任何实体的任何字段都不得保存上传 / 抓拍图片的原始字节、base64、缩略图、人脸裁剪图。详见 §6（OFIQ provider 的请求内临时文件例外见 §6.4）。
- **数字**：embedding 用 128 维 float32 语义；其余分数/阈值用 JSON number。API 数值精度不做额外规定，内部判定使用全精度。

## 2. 实体关系（逻辑）

```mermaid
erDiagram
    GATE_CONFIG ||--|| THRESHOLDS : "内嵌值对象"
    GATE_CONFIG ||--o{ AUDIT_LOG : "每次成功 PUT 产生 1 条"
    ENROLLMENT ||--o{ VERIFICATION_RECORD : "candidateEnrollmentId 软引用（可空）"
```

- `GateConfig` 是单例；`Thresholds` 是它的值对象，无独立 ID，只能随 `GateConfig` 一起读写。
- `VerificationRecord.candidateEnrollmentId` 是对 `Enrollment.enrollmentId` 的可空**软引用**：不强制外键、不级联。Enrollment 被 `REVOKED` 后，历史核验记录仍保存原 candidate ID，不改写、不删除。
- `AuditLog` 与配置版本独立保存；审计行没有指向版本号的字段，只在 `message` 中写摘要。
- 配置修改**不会**回改历史 `VerificationRecord`：核验记录保存当时的 `configuredMode`、`effectiveMode` 与阈值快照。
- `state.json` 内部以平铺数组存这些实体，关系是逻辑关系，不是数据库约束。

## 3. 公共值对象

### 3.1 `QualitySnapshot`（quality）

建档成功的 `Enrollment.quality` 与每条 `VerificationRecord.quality` 都保存完整快照。`stage` 分别为 `ENROLLMENT` / `CAPTURE`。

| 字段 | 类型 | 可空 | 默认值 | 约束 / 说明 |
|---|---|---|---|---|
| `passed` | boolean | 否 | — | 质量门禁结论；通过时为 true |
| `score` | number | 是 | — | 默认 OFIQ provider：`UnifiedQualityScore.scalar`（0..100 越高越好，不是概率；无效时 null）；heuristic provider：旧 `quality-v1` 0..100 启发式展示分。仅无法评分（如不可读按 A-1 走 200）时可为 null |
| `stage` | QualityStage | 否 | — | `ENROLLMENT`（建档）或 `CAPTURE`（核验） |
| `policyVersion` | string | 否 | — | 默认 OFIQ：`ofiq-1.0.3-policy-v1`；heuristic：`quality-v1`；表示本次使用的策略版本 |
| `issues` | QualityIssue[] | 否 | `[]` | 通过时为空数组；失败时至少一项 |
| `metrics` | QualityMetrics | 否 | — | 质量度量快照，见 3.3 |
| `ofiq` | OfiqDetails | 是 | null | 仅 OFIQ provider 成功评估时出现；heuristic / `IMAGE_UNREADABLE` 时为 null（序列化省略）；见 §3.5 |

持久化约束：`quality.passed == false` 时 `issues` 非空；`quality.passed == true` 时 `issues` 为空。被保存为 Enrollment 的 `quality.stage` 必须是 `ENROLLMENT` 且 `passed == true`（质量不通过不建 Enrollment）；`VerificationRecord.quality.stage` 必须是 `CAPTURE`。QualitySnapshot 写入后不可变。

### 3.2 `QualityIssue`

| 字段 | 类型 | 可空 | 默认值 | 说明 |
|---|---|---|---|---|
| `code` | QualityIssueCode | 否 | — | 见 §3.4；大小写全大写 snake |
| `message` | string | 否 | — | 中文重拍提示，如 `画面过暗，请补光后重拍` |

### 3.3 `QualityMetrics`

| 字段 | 类型 | 可空 | 默认值 | 含义 |
|---|---|---|---|---|
| `imageWidth` | integer | 是 | — | 图像宽（px） |
| `imageHeight` | integer | 是 | — | 图像高（px） |
| `faceCount` | integer | 是 | — | 检出人脸数；无脸通常为 0 |
| `faceConfidence` | number | 是 | — | 人脸检测置信度（0..1）；无脸时可 null |
| `faceWidthPx` | number | 是 | — | 人脸框宽（px）；无脸时可 null |
| `faceWidthRatio` | number | 是 | — | `faceWidthPx / imageWidth`；无脸时可 null |
| `brightnessMean` | number | 是 | — | 平均亮度 |
| `contrastStd` | number | 是 | — | 对比度（亮度标准差） |
| `sharpnessLaplacianVar` | number | 是 | — | 清晰度（Laplacian 方差） |

契约允许 `quality.metrics` 的数值字段在无脸时为 null；图像不可读时也可以全部为 null。不得用 0 冒充“未测出”。阈值属于 `application.yml` 的 `app.quality.*`，**不存**在 QualitySnapshot 里，也不在本数据模型内。

### 3.4 枚举（与 API 共用）

| 枚举 | 取值（必须完全一致） |
|---|---|
| `QualityStage` | `ENROLLMENT`、`CAPTURE` |
| `QualityIssueCode` | `IMAGE_UNREADABLE`、`IMAGE_TOO_SMALL`、`NO_FACE`、`MULTIPLE_FACES`、`FACE_TOO_SMALL`、`FACE_TOO_LARGE`、`LOW_FACE_CONFIDENCE`、`TOO_DARK`、`TOO_BRIGHT`、`LOW_CONTRAST`、`BLURRY`、`OFIQ_LOW_UNIFIED_QUALITY_SCORE`、`OFIQ_LOW_INTER_EYE_DISTANCE`、`OFIQ_SINGLE_FACE_PRESENT_FAILED`、`OFIQ_NOT_ASSESSABLE` |
| `Mode` | `ONE_TO_ONE`、`ONE_TO_N`、`AUTO` |
| `Decision` | `PASS`、`REJECT`、`MANUAL_REVIEW` |
| `ReasonCode` | `MATCH`、`REVIEW_BAND`、`MARGIN_TOO_SMALL`、`NO_MATCH`、`QUALITY_REJECTED`、`TICKET_REQUIRED`、`TICKET_NOT_ENROLLED`、`TICKET_NOT_YET_VALID`、`TICKET_EXPIRED`、`TICKET_EXHAUSTED` |
| `EnrollmentStatus` | `ACTIVE`、`REVOKED` |
| `AuditAction` | `CONFIG_UPDATED` |

`QualityIssueCode` 的触发含义见 `docs/03-api-spec.md` §2.5；`ReasonCode` 与 `decision` 的对应及触发条件见同文档 §2.3。

### 3.5 `OfiqDetails`（`quality.ofiq`，可选）

仅 OFIQ provider 实际评估图像时出现；heuristic provider 与 `IMAGE_UNREADABLE` 时为 null / 序列化省略（`@JsonInclude(NON_NULL)`）。它随 `Enrollment.quality` / `VerificationRecord.quality` 的完整快照保存。

| 字段 | 类型 | 可空 | 说明 |
|---|---|---|---|
| `libraryVersion` | string | 否 | 从 OFIQSampleApp 日志解析的库版本（当前 1.0.3）；缺失时 fallback `1.0.3` |
| `version` | string | 否 | `libraryVersion` 的同值别名，两个键都序列化 |
| `unifiedQualityScore` | number | 是 | UQS.scalar；无效 / -1 时 null |
| `componentScores` | object<string,number> | 否 | 28 个 measure 的 scalar，以 measure 名为键（含 `UnifiedQualityScore`）；-1 = FailureToAssess |
| `assessmentTimeMs` | integer | 否 | CSV `assessment_time_in_ms`（取整）；不是接口 latency |
| `failed` | string[] | 否 | scalar 无效的 measure 名；正常 `[]` |

约束：`componentScores` 的值可为 -1（无效），客户端不得当合法质量分；没有 raw / configSha256 / errors 字段。OFIQ provider 下旧启发式 issue 仍会与 4 个 `OFIQ_*` issue 一起出现在 `issues`。字段与示例见 [10](10-ofiq-integration.md)。

## 4. 实体字段表

### 4.1 `Enrollment`（一条建档）

存储位置：`state.enrollments[]`。只有质量通过且未与 ACTIVE 记录冲突的请求才会创建记录。

| 字段 | 类型 | 可空 | 默认值 | 约束 / 说明 |
|---|---|---|---|---|
| `enrollmentId` | string | 否 | 创建时生成 | 主键，唯一、不变；`enr_` 前缀，不透明 |
| `ticketCode` | string | 否 | — | 去首尾空白后非空；同一时刻最多一个 `ACTIVE` enrollment 拥有同一票码（唯一约束按 `status == ACTIVE` 划定） |
| `status` | EnrollmentStatus | 否 | `ACTIVE` | 仅存 `ACTIVE` 或 `REVOKED`；`REVOKED` 为终态 |
| `createdAt` | date-time | 否 | 建档时刻 | 服务器时间；创建后不变 |
| `validFrom` | date-time | 否 | `createdAt` | 请求给了就用请求值；`validFrom < validTo` 必须成立 |
| `validTo` | date-time | 否 | `createdAt + 24h` | 请求给了就用请求值；缺省按建档时刻（不是 validFrom）+24h；边界含等号 |
| `maxEntries` | integer | 否 | `1` | `1..100` 的整数（2026-12-23 Lead 收紧）；创建后没有修改接口 |
| `entriesUsed` | integer | 否 | `0` | `0 <= entriesUsed <= maxEntries`；**仅核验 PASS 命中时 +1** |
| `embedding` | float32[128] | 否 | 通过时由引擎生成 | 与闸机同一 SFace 模型的 128 维特征；永不通过 API 返回；见 §6 |
| `modelVersion` | string | 否 | `yunet-2023mar+sface-2021dec` | 建档使用模型版本，写入后不变 |
| `quality` | QualitySnapshot | 否 | — | `stage == ENROLLMENT`、`passed == true` 的完整快照；`quality.score` 是 API `qualityScore` 的来源 |
| `consentVersion` | string | 否 | `v1` | 告知同意的版本字符串（敏感合规字段，API 不返回；见 §6） |
| `consentedAt` | date-time | 否 | 建档时刻 | 服务端接收同意请求的时间（与 createdAt 共用同一 now）；只是接收时间，**不等于**完整有效同意证据（见 docs/05） |
| `revokedAt` | date-time | 是 | `null` | 内部字段。DELETE 成功撤销时写入当前时刻；仅 `status == REVOKED` 时非 null；不通过 API 返回 |

**不变式（每次写入前应检查）**：

- `validFrom < validTo`；`1 <= maxEntries <= 100`；`0 <= entriesUsed <= maxEntries`。
- 同一 `ticketCode` 在 `status == ACTIVE` 的记录中最多出现一次（质量通过后的 409 判定依赖它）。
- `embedding` 恰为 128 个有限数值；`quality.stage == ENROLLMENT` 且 `quality.passed == true`。
- `status == REVOKED` ⇔ `revokedAt != null`；`status == ACTIVE` 时 `revokedAt == null`。
- 除以下三件事外没有更新途径：核验 PASS 时 `entriesUsed += 1`；DELETE 时 `status=REVOKED, revokedAt=now`；无任何“修改有效期/次数/特征”的 API。

**生命周期与派生可用性**：

`EnrollmentStatus` 只有 `ACTIVE` / `REVOKED` 两个持久化值。关于“未生效 / 有效 / 过期 / 用尽”的判断按下表推导，**不新增、不持久化**为 status（契约 §3 的有效票池也是按条件计算的集合）：

| 派生状态 | 判定条件（按优先级） | 是否在有效票池 | 持久化 |
|---|---|---|---|
| `REVOKED` | `status == REVOKED` | 否 | 是（status） |
| `NOT_YET_VALID`（未生效） | 非 REVOKED，且 `now < validFrom` | 否 | 否，读取时计算 |
| `EXPIRED`（过期） | 非 REVOKED，已过生效判断，且 `now > validTo` | 否 | 否，读取时计算 |
| `EXHAUSTED`（用尽） | 非 REVOKED，`validFrom <= now <= validTo`，且 `entriesUsed >= maxEntries` | 否 | 否，读取时计算 |
| `VALID`（有效） | 非 REVOKED，`validFrom <= now <= validTo`，且 `entriesUsed < maxEntries` | **是** | 否，读取时计算 |

```text
if status == REVOKED:                 REVOKED
else if now < validFrom:              NOT_YET_VALID
else if now > validTo:                EXPIRED
else if entriesUsed >= maxEntries:    EXHAUSTED
else:                                 VALID       # 有效票池成员
```

注意：`EXPIRED` / `EXHAUSTED` 不是在 `status` 字段里存的值；API 的 `status` 只能返回 `ACTIVE` / `REVOKED`。1:1 核验的拒绝原因按契约顺序取 `TICKET_NOT_YET_VALID` → `TICKET_EXPIRED` → `TICKET_EXHAUSTED`（同时命中多项时以前者为准）。

**状态转换**：

| 事件 | 前置 | 后置 / 结果 | 备注 |
|---|---|---|---|
| 建档成功（质量通过且票码无 ACTIVE） | — | 新建 `ACTIVE`，`entriesUsed=0` | 记录连同 quality、embedding、consentVersion 一起保存 |
| 建档质量不通过 | — | **不创建任何 Enrollment** | HTTP 200 `accepted:false`；不占用票码 |
| 建档票码已有 ACTIVE | — | 不创建；409 `TICKET_ALREADY_ENROLLED` | 先经过质量门禁，顺序见 03 的 A-10 |
| 核验 PASS（1:1 命中该记录，或 1:N 选中该记录为 best） | `status==ACTIVE` 且该记录在有效票池 | `entriesUsed += 1`；若达到 `maxEntries` 则派生为 `EXHAUSTED` | 与写 VerificationRecord 同一次原子持久化；status 仍是 `ACTIVE` |
| 核验 REJECT / MANUAL_REVIEW | 任意 | `entriesUsed` 不变 | 包括质量拒绝；不开闸 |
| 时间流逝 | `ACTIVE` | `NOT_YET_VALID → VALID → EXPIRED` 自动按 now 派生 | 不写状态字段；重启后按新 now 重新计算 |
| DELETE 撤销 | ID 存在（ACTIVE 或已 REVOKED） | `ACTIVE → REVOKED`，写 `revokedAt`；已 REVOKED 重复 DELETE 仍 200 且不再变化 | 从有效票池立即消失；历史核验记录不改写 |
| 撤销后重新建档 | 该票码已无 ACTIVE 记录 | 新建另一条 `enrollmentId` 的 ACTIVE 记录 | 旧记录保留为 REVOKED |
| 重启加载 | — | status 原样；派生状态按当前时刻重算 | 初始配置不算审计 |

**按契约字面需注意（见 03 的 A-14）**：过期或用尽只会让记录不在有效票池，**不会**把 `status` 改成 `REVOKED`。所以“同一 ticketCode 已有 ACTIVE enrollment → 409”仍可能拦住过期/用尽票码的重新建档；v0.1 要先 DELETE 撤销，再重新 POST。系统没有恢复、延期、改次数、加次数的接口。

**访问模式（state.json 的数组，内存可建索引）**：按 `enrollmentId` 主键查；按 `ticketCode + ACTIVE` 唯一查（1:1）；按 `ACTIVE` 且时间/次数条件扫描有效票池（1:N）；`GET /api/enrollments` 全量按 `createdAt` 降序。

**API 投影**：`GET /api/enrollments` 只返回 `enrollmentId,ticketCode,status,createdAt,validFrom,validTo,maxEntries,entriesUsed,qualityScore,modelVersion`；其中 `qualityScore = Enrollment.quality.score`。`embedding`、`consentVersion`、`quality` 明细、`revokedAt` 不出现在该列表响应里。

### 4.2 `GateConfig`（全局配置单例）

存储位置：`state.config`（单对象，不是数组）。应用启动时若不存在则按默认值初始化；初始配置**不**产生审计。

| 字段 | 类型 | 可空 | 默认值 | 约束 / 说明 |
|---|---|---|---|---|
| `mode` | Mode | 否 | `ONE_TO_ONE` | 取值 `ONE_TO_ONE` / `ONE_TO_N` / `AUTO` |
| `thresholds` | Thresholds | 否 | 见 §4.3 默认值 | 内嵌值对象，5 个字段全部必须有 |
| `version` | integer | 否 | `1` | 初始 1；每次 `PUT /api/admin/config` 成功恰为旧值 +1，不因重启复位 |
| `updatedAt` | date-time | 否 | 启动初始化时刻 | 最后成功修改（或初始化）的时间 |
| `updatedBy` | string | 否 | `system` | 初始 `system`；成功 PUT 后 `admin`（无鉴权占位，见 03 的 A-7） |

**更新规则（仅来自 `PUT /api/admin/config`，且整体生效）**：

1. 请求的 `mode`（若有）设置新值；请求的 `thresholds` 与旧值**按字段合并**，缺省字段保持原值（部分更新约定见 03 的 A-7）。
2. 对合并后的完整阈值重新校验：`0 <= oneToOneReview <= oneToOneAccept <= 1`、`0 <= oneToNReview <= oneToNAccept <= 1`、`0 < oneToNMargin <= 1`。任何字段不合法或 `mode` 非法：400 `VALIDATION_ERROR`，**配置、version、审计都不变**。
3. 成功：**原子地**写入新 `mode` / `thresholds`、`version = 旧 version + 1`、`updatedAt = now`、`updatedBy = admin`，追加一条 `CONFIG_UPDATED` 的 AuditLog（含无实际值变化的成功 PUT）。
4. 没有历史配置列表 / 乐观锁 / 请求版本号；`version` 只是只读修订号。单实例串行化写。

初始配置示例：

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

### 4.3 `Thresholds`（GateConfig 内嵌值对象）

无独立主键、无独立存储位置；在 `state.config.thresholds` 中，只能随 `GateConfig` 更新。

| 字段 | 类型 | 可空 | 默认值 | 约束 |
|---|---|---|---|---|
| `oneToOneAccept` | number | 否 | `0.40` | 0..1；与 review 合并校验 `oneToOneReview <= oneToOneAccept` |
| `oneToOneReview` | number | 否 | `0.30` | 0..1；`>= 0` 且 `<= oneToOneAccept` |
| `oneToNAccept` | number | 否 | `0.50` | 0..1；`oneToNReview <= oneToNAccept` |
| `oneToNReview` | number | 否 | `0.35` | 0..1；`>= 0` 且 `<= oneToNAccept` |
| `oneToNMargin` | number | 否 | `0.08` | `0 < oneToNMargin <= 1`（契约 `>=0` 且 `>0` 即开区间下界） |

- 校验总是针对 `GateConfig` 更新后的完整阈值集合；1:1 与 1:N 两对之间没有跨对约束。
- 与 API 的对应：核验 1:1 时 `acceptThreshold=oneToOneAccept`、`reviewThreshold=oneToOneReview`、`marginThreshold=null`；1:N 时 `acceptThreshold=oneToNAccept`、`reviewThreshold=oneToNReview`、`marginThreshold=oneToNMargin`。
- `VerificationRecord` 只保存本次用到的三个阈值快照（见 4.4），不保存全部五个；之后改配置不回写历史记录。

### 4.4 `VerificationRecord`（一次闸机核验，含全部拒绝）

存储位置：`state.verifications[]`。每次合法 `POST /api/verifications` 都追加一条并持久化，无论 PASS / REJECT / MANUAL_REVIEW、无论质量是否通过。

| 字段 | 类型 | 可空 | 默认值 | 约束 / 说明 |
|---|---|---|---|---|
| `recordId` | string | 否 | 创建时生成 | 主键，唯一；`ver_` 前缀 |
| `decision` | Decision | 否 | — | `PASS` / `REJECT` / `MANUAL_REVIEW` |
| `reasonCode` | ReasonCode | 否 | — | 10 个值之一；与 `decision` 的对应见 03 §2.3 |
| `message` | string | 否 | — | 中文操作员提示 |
| `configuredMode` | Mode | 否 | — | 核验时 `GateConfig.mode` 的快照，可为 `AUTO` |
| `effectiveMode` | string | 否 | — | 解析结果，仅 `ONE_TO_ONE`（1:1）或 `ONE_TO_N`（1:N），不会是 `AUTO` |
| `gateId` | string | 否 | 缺省 `GATE-001` | 请求值 trim 后回显；仅记录用途 |
| `ticketCode` | string | 是 | null | 归一化后的请求票码回显；未带/空为 null；1:N 时仍可回显但不参与匹配 |
| `candidateEnrollmentId` | string | 是 | null | 命中 / 候选 Enrollment 的 `enrollmentId`，软引用；规则见 03 §4.5 与 A-3 |
| `score` | number | 是 | null | 余弦相似度（-1..1）；1:1 为与 e 的分数，1:N 为 best.score；未比对为 null |
| `secondScore` | number | 是 | null | 仅 1:N 且存在第二不同候选时为 second.score；否则 null |
| `acceptThreshold` | number | 否 | — | 判定时 accept 阈值快照（按 effectiveMode 取，0..1） |
| `reviewThreshold` | number | 否 | — | 判定时 review 阈值快照（按 effectiveMode 取，0..1） |
| `marginThreshold` | number | 是 | null | 1:N 为 `oneToNMargin` 快照；1:1 为 null |
| `quality` | QualitySnapshot | 否 | — | stage 必为 `CAPTURE`；必须保存完整 quality（含 issues、metrics） |
| `livenessChecked` | boolean | 否 | `false` | 本版本恒为 `false`，不得写成 true |
| `latencyMs` | integer | 否 | — | 服务端处理耗时毫秒，`>= 0`；信息性字段 |
| `createdAt` | date-time | 否 | 记录创建时刻 | 写入时服务器时间；UTC `Z` |

**不变式与写入规则**：

- `VerificationRecord` 写入后**不可变**（无 PUT/PATCH/DELETE 端点）；拒绝记录同样保留；v0.1 无 TTL 清理。
- `decision == PASS` ⇔ `reasonCode == MATCH`；其它 reason 必须落 `REJECT` 或 `MANUAL_REVIEW`，所有组合与阈值规则按 `docs/03-api-spec.md` §2.3 / §4.5。
- 只有 `PASS`（`MATCH`）才对应命中 Enrollment 的 `entriesUsed + 1`；该 +1 与插入 VerificationRecord **必须处于同一次 state.json 原子写入**中，要么都在磁盘上要么都不在。
- `REJECT` / `MANUAL_REVIEW` 不改任何 Enrollment 的 `entriesUsed`；质量拒绝也写 record。
- `quality.stage` 必须 `CAPTURE`；`livenessChecked` 必须 false。
- `candidateEnrollmentId` 是软引用，可以为 null；指向的 Enrollment 后续可被 REVOKED，但历史 record 的字段不改写。
- 不保存抓拍原图、抓拍 embedding 或人脸裁剪（见 §6）。
- 没有幂等键：同一请求重发就是新的 record（A-15）；写操作串行化。

**API 关系**：`POST /api/verifications` 的 200 响应体与 `GET /api/verifications` 的 items 元素就是这个记录的全部公开字段（同形、同可空性）；没有额外的隐藏返回字段。

### 4.5 `AuditLog`（配置修改审计）

存储位置：`state.auditLogs[]`。只追加；只在成功的 `PUT /api/admin/config` 后新增一条。

| 字段 | 类型 | 可空 | 默认值 | 约束 / 说明 |
|---|---|---|---|---|
| `id` | string | 否 | 创建时生成 | 主键，唯一；`aud_` 前缀 |
| `at` | date-time | 否 | 审计发生时刻 | 与成功 PUT 的 `updatedAt` 是同一时刻（实现建议同一次 now） |
| `action` | AuditAction | 否 | — | v0.1 固定 `CONFIG_UPDATED` |
| `message` | string | 否 | — | 可读中文摘要；只改模式时形如 `模式由 ONE_TO_ONE 切换为 AUTO` |

- `GET /api/admin/audit` 返回这四个字段（最新在前）；不得把 embedding、consent 或图片内容写进 message。
- 初始配置（启动）不写审计；失败的 PUT 不写审计；成功但无实际字段变化的 PUT 也必须写 1 条（见 03 的 A-7）。
- 审计不记录结构化 before/after 或 version 字段（契约只定义这四个字段）；如果需要，需扩展契约。
- 审计不可编辑、不可删除，v0.1 无 TTL。

## 5. `state.json` 持久化

### 5.1 顶层布局（建议，语义必须一致）

```text
{
  "schemaVersion": 1,
  "config": GateConfig,
  "enrollments": [Enrollment, ...],
  "verifications": [VerificationRecord, ...],
  "auditLogs": [AuditLog, ...]
}
```

- `schemaVersion` 为内部结构版本（建议初始 1），不属于任何 API；用于将来迁移。
- `config` 为单对象；其余三者为数组。键名统一 camelCase，与 API 字段同名。
- `auditLogs` 按追加顺序保存，列表读取时倒序（最新在前）；`verifications` 同理按 `createdAt` 降序读取。
- 建议保留所有记录到用户手动清除 state.json；v0.1 没有到期自动清理。

### 5.2 初始状态

- 首次启动（文件不存在）：`config = {mode:ONE_TO_ONE, thresholds: 默认五项, version:1, updatedAt: 启动时刻, updatedBy:"system"}`，`enrollments=[]`，`verifications=[]`，`auditLogs=[]`。初始配置**不算审计**。
- 启动加载已有文件：沿用其中 `config` / 版本 / 计数 / 审计，不重置 `version`；不再写初始化审计。
- 读取时不得在日志中输出 embedding。

### 5.3 原子写与单实例

- 所有 mutation（建档成功、DELETE、核验追加记录以及 PASS 计数、PUT 配置）都在同一进程内串行执行，完成后写回整份 `state.json`（契约要求“启动加载、每次变更原子写”）。
- 推荐写流程：在内存中更新并校验 → 序列化为 UTF-8 JSON → 写入 `data/` 下同目录的临时文件 → flush/fsync → 原子替换目标文件（`ATOMIC_MOVE` + `REPLACE_EXISTING`）→ 最后才返回成功。任何一步失败：保留旧文件，对请求返回 500 `INTERNAL_ERROR`，不对外声称成功。
- 开始时不支持多进程/集群；`data/state.json` 禁止被其它进程并发写。
- 若进程崩溃，磁盘上只能看到旧的或新的完整状态（不能出现半份 JSON）。
- 文件损坏 / 无法解析时：建议启动失败并留下明确错误，不要静默重置为空（会丢失 embedding / consent 证据）。该行为契约未定义，属实现建议。
- 由于每次请求都会追加核验记录，**每次合法核验都会触发一次整份写盘**；这是原型的已知性能限制。

## 6. 敏感字段与“不存原图”

### 6.1 数据落盘清单

| 数据 | 是否持久化 | 位置 / 生命周期 | 暴露面 |
|---|---|---|---|
| 建档上传原图（image 字节） | **否** | 只在请求处理内存中存在，请求结束即丢弃 | 不出现在 state.json、日志、审计、API |
| 闸机抓拍原图（image 字节） | **否** | 同上，仅在内存中解码与评估 | 同上 |
| 人脸裁剪图 / 缩略图 / EXIF | **否** | 不生成、不保存 | 同上 |
| 建档 embedding（128 维） | **是** | 仅 `Enrollment.embedding` | 不通过任何 API 返回；不进日志 / 审计 |
| 抓拍 embedding | **否** | 仅内存中用于本次 cosine；请求后丢弃 | 不落盘、不返回 |
| `consentVersion` | **是** | `Enrollment.consentVersion`（缺省 v1） | `GET /api/enrollments` 不返回，响应其它端点也不返回 |
| `quality` / `quality.metrics` / `issues` | 是 | Enrollment（仅通过建档）与每条 VerificationRecord | 建档响应、核验响应返回 quality；Enrollment 列表只返回 qualityScore |
| 核验记录 | 是 | `state.verifications[]` | `GET /api/verifications` 全部公开字段 |
| 配置与审计 | 是 | `state.config`、`state.auditLogs[]` | `GET /api/admin/config`、`/api/admin/audit` |
| 密码 / token / 密钥 | 否 | v0.1 无鉴权，本数据模型不保存任何凭据 | — |

### 6.2 `embedding` 的存储建议（生物特征模板）

- **最小使用**：embedding 只用于核验时余弦相似度计算；不得用于分析、统计、导出或外发。
- **永不通过 API 返回**：`GET /api/enrollments` 明确不包含 embedding；建档、核验响应也不包含；OpenAPI 中无此字段。
- **编码**：逻辑类型 `float32[128]`。原型 `state.json` 可存为长度 128 的 JSON 数字数组；若要节省体积，可用固定 512 字节（little-endian float32）的 Base64 字符串存放。无论哪种编码，装载时必须校验长度恰好 128 且每个值有限（不得 NaN/Infinity）。
- **不写日志**：禁止 `toString`、日志、异常 message、审计 message 打印 embedding 或整个 Enrollment 对象；调试日志不得包含请求图片字节。
- **文件保护**：`data/state.json` 仅允许运行服务的本机用户读写（收紧 NTFS ACL），不得放到 Web 静态目录；`data/` 已在 `.gitignore`，不得提交、不得打包到前端；备份与拷贝按同等敏感等级处理。
- **静态加密**：原型当前是本地明文 JSON，符合“单实例、本地演示”的定位；这是已知限制，不是生产合规。生产化建议将 embedding 存到单独加密存储，字段级 AES-GCM 或等效加密，密钥放 `state.json` 之外（环境 / KMS），并做访问审计。
- **撤销**：`DELETE /api/enrollments/{id}` 只置 `REVOKED`（软删除，契约如此），embedding 仍保留在历史 Enrollment 中并使旧核验记录可追溯。不得把“REVOKED”对外宣传为“已物理删除 / 已撤回同意”。如要物理擦除，需另定需求、接口与保留策略。

### 6.3 `consentVersion` 的存储建议（合规凭证）

- 它是**必须与建档一起保存**的合规证据：默认 `v1`；请求提供了就存 trim 后的原值。它不是密钥，但属于同意 / 隐私记录，按个人数据保护。
- 只保存字符串版本；不要把它放进 URL、查询串、日志或审计 message；`GET /api/enrollments` 契约字段列表不含它，因此不要扩大列表响应。
- 与 Enrollment 同生命周期；与 embedding 一样放在受 OS 文件权限保护的 `data/state.json`，备份同样保护。v0.1 代码实际保存了 `consentVersion` 与 `consentedAt`（服务端接收时刻；不经过 API 返回）；生产化仍需告知文本哈希、purpose/scope、撤回状态等证据字段（这些扩展字段不会在本 v0.1 API 暴露，需要改契约）。
- 若未来做后台导出，必须对 consentVersion / embedding 单独做脱敏与权限控制，默认不导出。

### 6.4 原图禁止落盘（硬约束）

- `POST /api/enrollments` 与 `POST /api/verifications` 的 `image` 字节不得写入 `state.json`、日志、审计、错误响应或任何持久层。**唯一例外（2026-12-23 OFIQ 接入）**：默认 OFIQ provider 需要调用官方 `OFIQSampleApp.exe`，会把本次请求的 image 写入 `java.io.tmpdir/scenic-ofiq-*/upload.<ext>`（同目录还有 CSV、log），并在调用结束（含异常/超时）的 `finally` 中递归删除，属请求内临时处理副本、不是持久化；须限制 tmp 权限、处理崩溃残留并可抽检。详见 [10](10-ofiq-integration.md) §8。
- 不保存原图的 base64、data URL、缩略图、人脸裁剪、旋转校正后的图片或质量调试图。
- 不要记录 multipart 原文或把异常带栈的请求体写日志（500 只回 `INTERNAL_ERROR`，不泄露内部细节）。
- multipart 大小上限：单文件 10 MB、整个请求 12 MB；超限请求不进入解码或质量流程，也不写入 state.json。
- 若容器框架自己在磁盘生成 multipart 临时文件，应按其配置清理 / 或使用内存阈值；原型不应为了调试留档。
- 没有“查看原图 / 下载建档照片”的 API；将来若需求出现，必须先改契约并做隐私评审。

### 6.5 定位与已知限制

- v0.1 **无鉴权**、无 TLS 强制、单实例、本地 JSON、默认明文，只是本地演示原型；不可直接当生产方案。
- `livenessChecked` 永远 `false`；默认质量门禁 = 旧启发式 hard gate + OFIQ 1.0.3（可切回 heuristic provider）；阈值未用现场数据标定；OFIQ 接入不等于 ISO/IEC 29794-5 认证。
- 除 §6.4 的 OFIQ 临时副本外，不存原图是模型层面的硬要求；`quality.metrics`、`score` 与 `ofiq` 是派生数值，仍应按敏感数据保护，不写入公共日志。
- 若要实现“撤回同意后彻底删除”“数据保留期限”“访问审计”等，需要另行设计数据保留 / 擦除接口，不在 v0.1 范围内。

## 7. API 投影速查

| API 字段 | 数据来源 |
|---|---|
| `EnrollmentListItem.qualityScore` | `Enrollment.quality.score`（只列这个 quality 字段） |
| `EnrollmentListItem.status` | `Enrollment.status`（只有 `ACTIVE` / `REVOKED`） |
| `VerificationRecord.*` | 同名字段，全部来自 `VerificationRecord` |
| `GateConfig.*` | 同名字段，来自 `state.config`（`thresholds` 为内嵌对象） |
| `AuditLogItem.id/at/action/message` | 同名字段，来自 `AuditLog` |
| 不返回的 Enrollment 字段 | `embedding`、`consentVersion`、`quality` 明细、`revokedAt` |
| 不存在的字段 | 没有原图路径、缩略图、人脸裁剪、抓拍 embedding 等任何字段 |

数据模型与已裁决约定：`docs/03-api-spec.md` 附录 A 的 A-1..A-18 已由 Lead 于 2026-12-23 全部裁决采用。与数据模型直接相关的有 A-1（不可读图片走 200 质量失败，issues 含 `IMAGE_UNREADABLE`）、A-2/A-3（未比对时的 null 规则）、A-14（过期 ACTIVE 仍阻止重新建档）、A-15（无幂等键）、A-18（500 不写 VerificationRecord）。另外以下仅属实现建议、契约未规定：`schemaVersion` 与 state 键名、`revokedAt` 内部字段、损坏状态文件的处理、保留期限与物理擦除、state.json 加密方式。

