# 景区人脸闸机核验原型 v0.1 — 架构设计

> 角色：architect · 日期：2026-12-23
>
> 依据：`docs/00-scope-and-contract.md`（下称“契约”）。本文不修改契约；如本文与契约或实际响应不一致，以契约为准并在评审中提出。
>
> 标记：**[原型 v0.1]**＝契约要求在 v0.1 原型实现的能力；**[设计]**＝本文为放量/生产化提出的方案，**v0.1 未实现**；**[待确认]**＝契约未钉死、需评审或实测决定的点。
>
> “已实现”只以契约和实际合入代码/测试为限。本文的框图、时序图和演进讨论都不是运行证据；全文不引用任何吞吐、时延、准确率或容量实测数据。§10 给出实现边界。
>
> **2026-12-23 OFIQ 接入更新**：默认 `app.quality.provider=ofiq` = 旧启发式 hard gate + OFIQ 1.0.3（`--app.quality.provider=heuristic` / `APP_QUALITY_PROVIDER=heuristic` 可切回 `quality-v1`）。新增 `quality.ofiq` 与 4 个 `OFIQ_*` issue；OFIQ 进程失败 500、不写记录、不回退。详见 [10](10-ofiq-integration.md)。本文中“OFIQ 未实现 / 质量评估仅为启发式”的表述仅适用于 2026-12-23 前或 heuristic provider。

## 0. 一页结论

- v0.1 是**单进程、模块化单体**：Spring Boot 同进程托管静态 UI、HTTP API、质量门禁、决策、配置审计、OpenCV FaceEngine 与 JSON 状态文件，没有外部中间件。
- **质量门禁先于比对**：建档用 ENROLLMENT 策略，闸机抓拍用 CAPTURE 策略；核验质量不通过仍要写一条核验记录，但不比对、不改次数。
- **AUTO 只按“有没有非空 ticketCode”选择 1:1 或 1:N，绝不在 1:1 失败后自动回退到 1:N**。只有 `PASS` 才允许开闸；`MANUAL_REVIEW` 转人工、不开闸。
- 1:N 只搜**有效票池**：`status=ACTIVE ∧ validFrom≤now≤validTo ∧ entriesUsed<maxEntries`。原型做逻辑过滤；注册人数未知时不预设容量，放量路线为事务存储 → 分片 → ANN/向量库 → 边缘同步（全部 **[设计]**）。
- 真实票务、SmartJavaAI、活体检测仍只有集成点、**未实现**；OFIQ 1.0.3 已接入为默认质量 provider（旧启发式 hard gate 仍保留）。当前 `livenessChecked=false`，不能用于真实放行。

## 1. 上下文、角色与系统边界

### 1.1 角色

| 角色 | 职责 / 行为 | v0.1 约束 |
|---|---|---|
| 游客 / 建档渠道 | 上传照片，`consent=true`，传 `ticketCode`；可选传 `validFrom`、`validTo`、`maxEntries` | 无账户体系；“同意”只是请求字段，不是可信的同意证明；上传者是否为本人未校验 |
| 闸机客户端 / 现场操作员 | 采集抓拍图，调用核验，根据 `decision` 放行或转人工 | 只有 `PASS` 可开闸；抓拍、开闸信号、人工复核工位不在本系统内，也未实现 |
| 管理员 | `GET/PUT /api/admin/config` 管理模式与阈值，`GET /api/admin/audit` 查看审计 | 无登录鉴权；`updatedBy` 不能当作已认证身份 |
| 真实票务系统（未来） | 票的签发、有效期、次数、退票的权威来源 | v0.1 不接入；票号由调用方传字符串，有效期与 maxEntries 可由建档入参提供 |
| 运维（未来） | 部署、模型准备、状态备份、监控 | v0.1 只有单实例和本地状态文件，无高可用、无自动备份流程 |

### 1.2 上下文图

```mermaid
flowchart LR
    subgraph EXT[外部角色与系统]
        U[游客 / 建档渠道<br/>上传照片 + consent=true]
        G[闸机客户端 / 现场操作员<br/>抓拍图片 + 可选 ticketCode]
        A[管理员<br/>模式 / 阈值 / 审计]
        T[真实票务系统<br/>v0.1 未接入]
        H[闸机执行机构<br/>v0.1 未接入]
    end

    subgraph SUT[scenic-face-gate 原型：单实例 Spring Boot 进程]
        UI[静态 UI]
        API[HTTP API /api]
        CORE[建档 · 质量 · 决策 · 配置 · 审计]
        ENG[FaceEngine 进程内 OpenCV]
        DB[(data/state.json)]
    end

    U -->|"POST /api/enrollments"| API
    G -->|"POST /api/verifications"| API
    A --> UI
    UI --> API
    API --> CORE
    CORE --> ENG
    CORE --> DB
    T -.->|"票务与核销：未接入"| CORE
    G -.->|"仅 PASS 才开闸：客户端职责"| H
```

### 1.3 系统边界

- **边界以内**：单个 Spring Boot 进程；其托管静态 UI；进程内 `FaceEngine`（OpenCV Java：YuNet 检测 + SFace 特征，模型文件放在本地）；本地 `./data/state.json`；`application.yml` 中的质量策略配置。
- **边界以外**：游客终端/相机、闸机客户端及开闸执行机构、管理员浏览器；未来的真实票务、实名、活体、监控。真实票务在 v0.1 没有任何连接。
- 本系统只输出 JSON 判定，**不直接控制闸机**。安全约定是：**只有 `PASS` 才允许开闸**；`REJECT`、`MANUAL_REVIEW`、超时、5xx、无响应都不开闸。开闸动作及其硬件协议由闸机客户端/后续适配器负责。
- **明确不在 v0.1**：真实活体或防伪、真实票务、生产级认证、多租户、限流、集群/高可用、跨景区/多摄像头、现场性能与阈值标定（契约 §2、§9）。OFIQ 1.0.3 已接入为默认质量 provider，但不等于 ISO/IEC 29794-5 认证或现场标定。
- 时间统一为 ISO-8601 的 `java.time.Instant`（输出带 `Z`）。判定用服务端时钟；一次核验请求在开始处取一个 `now` 并在整条规则中复用，窗口边界按契约的 `validFrom ≤ now ≤ validTo`（等号算有效）。

## 2. 组件图与职责

下图为逻辑组件；包结构按契约 §7（`web/`、`service/`、`face/`、`store/`、`model/`、`config/`）。类名是逻辑名，不要求与实现逐字一致。

### 2.1 组件图

```mermaid
flowchart TB
    subgraph UIL[静态 UI：同源托管、无构建步骤、无外网 CDN]
        U1[建档 / 核验演示]
        U2[后台：模式 · 阈值 · 审计]
        U3[显著提示：livenessChecked=false，不能用于真实放行]
    end

    subgraph WEB[web 层]
        WC[Enrollment / Verification / Admin / Health Controller]
        EH[全局异常处理：统一错误体，500 不泄露堆栈]
    end

    subgraph SVC[service 层]
        ENRS[EnrollmentService<br/>参数 · 同意 · 质量 · 默认值 · 重复票号]
        VERS[VerificationService<br/>核验编排 · 写记录 · PASS 计数]
        QE[QualityEvaluator<br/>ENROLLMENT / CAPTURE 策略]
        DE[DecisionEngine<br/>模式解析 · 阈值 · margin]
        POOL[有效票池查询<br/>ACTIVE ∧ 有效期 ∧ 未用尽]
        CFG[ConfigService<br/>配置 · version · audit]
    end

    subgraph FACE[face 包]
        FE["FaceEngine 接口<br/>analyze(byte[]) / modelVersion()"]
        OA[OpenCvFaceEngine<br/>YuNet + SFace]
        FAA[FaceAnalysis<br/>原始质量度量 + embedding]
    end

    subgraph DATA[store / config]
        JS[JsonStateStore<br/>启动加载 · 每次变更原子写]
        SF[(data/state.json)]
        AP[application.yml<br/>app.quality.*，可被环境变量覆盖]
    end

    U1 --> WC
    U2 --> WC
    U3 -.-> U1
    WC --> ENRS
    WC --> VERS
    WC --> CFG
    WC --> EH
    ENRS --> QE
    VERS --> QE
    VERS --> DE
    VERS --> POOL
    QE --> FE
    FE -.->|"实现"| OA
    OA --> FAA
    ENRS --> JS
    VERS --> JS
    CFG --> JS
    POOL --> JS
    JS --> SF
    AP --> QE
```

### 2.2 职责

| 组件（逻辑） | 职责 | v0.1 的边界 / 不做 |
|---|---|---|
| web 层与全局异常处理 | 解析 multipart / JSON，调用 service，按契约序列化响应；错误体为 `{"error":{"code","message"}}`；未知异常收敛为 500 `INTERNAL_ERROR` | 不承载业务规则；不鉴权、不限流；500 不把栈给前端（契约 §5.5） |
| EnrollmentService | 校验 consent、ticketCode、validTo>validFrom、maxEntries 为 1..100 的整数；调用质量门禁；通过后检查同一 ticketCode 的 ACTIVE 冲突；应用默认值并保存 enrollment | 质量不通过为 HTTP 200 `accepted:false` 且不保存；有效票号重复为 409 `TICKET_ALREADY_ENROLLED`；1..100 上限见 §3.1 的 Lead 裁决 |
| QualityEvaluator（QualityService） | 默认 OFIQ provider：先按 stage 跑旧启发式 hard gate（旧阈值/issue 全保留），再运行 OFIQ 1.0.3 并用其结果合并 `score`、`policyVersion`、`issues`、`ofiq`；`metrics` 仍为 FaceAnalysis 的 9 字段。可切回 heuristic（`quality-v1`）。阈值在 `app.quality.*` / `app.quality.ofiq.*` | 不做身份比对；阈值未用景区现场数据标定；OFIQ 是图像质量，不是活体/ISO 认证。详见 [10](10-ofiq-integration.md) |
| FaceEngine | 唯一视觉边界：`FaceAnalysis analyze(byte[])`（检测、质量原始度量、embedding）与 `modelVersion()`。无脸不是异常（faceCount=0，人脸相关度量可为 null）；解码失败抛 `FaceEngineException("IMAGE_UNREADABLE")` | 质量阈值、决策与存储都不在 face 包；当前接口见源码 |
| DecisionEngine | 纯判定：configuredMode + ticketCode → effectiveMode；1:1 / 1:N 的阈值与 margin；输出 decision、reasonCode、message、命中和分数 | 不写存储、不改计数、不控制闸机；副作用由 service 层提交 |
| 有效票池查询（TicketPool） | 给定时点 `now` 的逻辑集合：`ACTIVE` ∧ 有效期内 ∧ `entriesUsed<maxEntries`；为 1:N 提供候选 | 原型不建物理 ANN 索引；1:1 按 ticketCode 定位后逐项校验（§5） |
| VerificationService | 质量 → 配置快照 → 模式解析 → 查票/搜池 → 相似度 → 决策 → 写 VerificationRecord；仅 PASS 时 `entriesUsed+1` 并持久化 | 不提供人工复核闭环、异步队列、幂等键或闸机控制 |
| ConfigService / 审计 | 读取与合并配置子集，校验 mode 枚举及阈值约束；成功后 `version+1`、写 `CONFIG_UPDATED` 审计；提供审计列表 | 无鉴权；无历史配置快照、回滚或乐观锁；`updatedBy` 仅展示 |
| JsonStateStore | 启动加载 `./data/state.json`，在内存中读写，每次变更原子写回；存 enrollments、config、audit、verification records | 单实例单写者；无数据库、事务库、备份、集群或高可用（原型） |
| 静态 UI | 建档、核验、后台配置与审计；显示 `livenessChecked=false` 与“不能用于真实放行”的显著警示；无外网 CDN、无构建步骤 | 不是生产管理台；不保证鉴权隔离（本来就没有鉴权） |

### 2.3 数据不变量（实现/验收应检查）

- **一个 ticketCode 同一时刻至多一份 ACTIVE enrollment**。`DELETE /api/enrollments/{id}` 把状态置为 `REVOKED`，不是物理删除；从有效票池消失，历史核验记录保留。
- Enrollment 列表响应不含 embedding（契约 §5.2）；embedding 与质量快照留在内部状态供核验使用。
- `entriesUsed` 只在核验结果为 `PASS` 时加 1；`REJECT` / `MANUAL_REVIEW` 一律不变。v0.1 没有减少次数、退款、重置次数的 API。
- **每次核验都必须有 VerificationRecord，包括被拒绝的**；记录含质量快照、configuredMode、effectiveMode、分数、阈值回显、`livenessChecked=false`、`latencyMs`、`createdAt` 等契约字段。
- 建档质量失败（accepted:false）**不保存 enrollment**；核验质量失败要保存核验记录（两者语义不同）。
- 阈值约束（每次 PUT 合并后校验）：mode 为三个枚举之一；每一对 `0 ≤ review ≤ accept ≤ 1`（1:1 与 1:N 各自一对）；margin 满足 `0 < margin ≤ 1`。
- 版本有三类，不可混为一谈：`config.version`（配置代际，PUT 成功自增）、`quality.policyVersion`（质量策略版本：OFIQ 默认 `ofiq-1.0.3-policy-v1`，heuristic 为 `quality-v1`）、`modelVersion`（特征模型标识，例如 `yunet-2023mar+sface-2021dec`）。只有同 `modelVersion` 的特征才可比较。
- 一致性设计：同一进程内，状态修改（尤其“重查资格 → PASS → entriesUsed+1 → 写记录”）必须串行化/原子提交，避免并发重复消耗次数；持久化失败不能对外返回 PASS **[设计约束，实现需验证]**。

## 3. 核心时序（Mermaid sequenceDiagram）

### 3.1 建档 `POST /api/enrollments`

```mermaid
sequenceDiagram
    autonumber
    actor U as 游客 / 建档渠道
    participant C as EnrollmentController
    participant S as EnrollmentService
    participant E as FaceEngine
    participant Q as QualityEvaluator
    participant ST as JsonStateStore

    U->>C: POST /api/enrollments（multipart：image, ticketCode, consent, 可选字段）
    C->>S: enroll(...)
    S->>S: 校验 consent=true、ticketCode 非空、validTo>validFrom、maxEntries 为 1..100 整数
    alt 校验失败
        S-->>C: 400 CONSENT_REQUIRED 或 VALIDATION_ERROR
        C-->>U: 错误响应
    else 校验通过
        S->>E: analyze(image)
        E-->>S: FaceAnalysis（质量原始度量 + embedding）
        S->>Q: assess(stage=ENROLLMENT, metrics)
        Q-->>S: quality（passed, issues, score, policyVersion）
        alt quality.passed == false
            S-->>C: HTTP 200 accepted=false, enrollmentId=null
            C-->>U: 质量不通过；不保存任何记录
        else quality.passed == true
            S->>ST: 查同一 ticketCode 是否已有 ACTIVE enrollment
            alt 已有 ACTIVE
                S-->>C: 409 TICKET_ALREADY_ENROLLED
                C-->>U: 错误响应；不保存
            else 无 ACTIVE 冲突
                S->>S: 应用默认值，分配 enr_ 前缀的 enrollmentId；status=ACTIVE，entriesUsed=0
                S->>ST: 追加 enrollment 并原子持久化
                ST-->>S: OK
                S-->>C: 200 accepted=true + enrollmentId + quality + 有效期 + modelVersion
                C-->>U: 建档成功
            end
        end
    end
```

说明：

- 调用顺序按契约 §4.3：参数/同意校验 → 质量门禁 → 通过后才判 ACTIVE 冲突并保存。质量失败即使该票号已有 ACTIVE，也按契约先返回 `accepted:false`，不返回 409 **[待确认：需测试固定这一顺序语义]**。
- 默认值（占位，未来由票务覆盖）：`validFrom` 缺省=建档时刻；`validTo` 缺省=建档时刻+24h；`maxEntries` 缺省=1；`consentVersion` 缺省=`v1`；`gateId` 缺省=`GATE-001`。
- **maxEntries 范围（Lead 2026-12-23 裁决）**：`maxEntries` 必须是 1..100 的整数；缺省 1，越界返回 400 `VALIDATION_ERROR`。契约 §4.3 已按 Lead 裁决修订为 1..100（比原先 `≥1` 更严的防误输入校验）。
- `FaceEngine.analyze` 在同一个调用内交付检测/质量原始度量与 embedding（与闸机核验使用同一模型）。`FaceEngineException` 走统一错误处理；`IMAGE_UNREADABLE` 是 400 还是质量 issue 的契约允许口径见 §7.3。
- 建档响应不带 embedding；`GET /api/enrollments` 也只返回摘要字段。

### 3.2 闸机核验总流程（含 AUTO 模式解析）

```mermaid
sequenceDiagram
    autonumber
    actor G as 闸机客户端
    participant C as VerificationController
    participant S as VerificationService
    participant E as FaceEngine
    participant Q as QualityEvaluator
    participant CF as ConfigService
    participant D as DecisionEngine
    participant ST as JsonStateStore

    G->>C: POST /api/verifications（image, ticketCode?, gateId?）
    C->>S: verify(...)
    S->>E: analyze(image)
    E-->>S: FaceAnalysis（metrics + embedding）
    S->>Q: assess(stage=CAPTURE, metrics)
    Q-->>S: quality
    alt quality.passed == false
        S->>ST: 写 VerificationRecord：REJECT / QUALITY_REJECTED
        ST-->>S: OK
        S-->>C: 200 decision=REJECT，score/secondScore 为 null（阈值回显见 §7.3）
        C-->>G: 响应
    else quality.passed == true
        S->>CF: 读取当前配置快照（mode, thresholds, version）
        CF-->>S: 配置快照
        alt configuredMode == ONE_TO_ONE
            Note over S: effectiveMode = ONE_TO_ONE，走 §3.3 的 1:1 分支
        else configuredMode == ONE_TO_N
            Note over S: effectiveMode = ONE_TO_N，走 §3.4 的 1:N 分支
        else configuredMode == AUTO
            alt ticketCode 非空
                Note over S: effectiveMode = ONE_TO_ONE，走 §3.3 的 1:1 分支
            else ticketCode 为空
                Note over S: effectiveMode = ONE_TO_N，走 §3.4 的 1:N 分支
            end
        end
        S->>D: decide（effectiveMode, snapshot, 候选与分数等）
        D-->>S: decision, reasonCode, score / secondScore, 命中
        alt decision == PASS
            S->>ST: 命中 enrollment 的 entriesUsed+1 与 VerificationRecord 原子持久化
        else decision == REJECT 或 MANUAL_REVIEW
            S->>ST: 只写 VerificationRecord，entriesUsed 不变
        end
        ST-->>S: OK
        S-->>C: 200 recordId + decision + reasonCode + score(s) + thresholds + quality
        C-->>G: 响应
    end
```

- `configuredMode` 是配置值，`effectiveMode` 是本次请求实际采用的模式；两者都写入记录。
- **AUTO 规则（契约 §4.1）**：请求带非空 `ticketCode` → 1:1；否则 → 1:N。带了一个无效票号仍走 1:1 并返回对应 `TICKET_*` 拒绝，**不得回退到 1:N**（否则等于绕过票务约束，也有误放行风险）。`ONE_TO_N` 下即使传了 ticketCode 也不参与查模板。
- 质量的检查在模式解析之前；质量失败时 `effectiveMode`、分数、阈值回显等未比对字段的精确取值契约没有逐字段规定 **[待确认]**（§7.3）。`03-api-spec.md` 的 [A-2] 选择“质量失败也解析并回填 effectiveMode 与阈值”，需 Lead 统一裁决。
- 实现应在一个请求内只取一次配置快照，使整次判定与回显使用同一组阈值，避免并发 PUT 造成“前半用旧阈值、后半用新阈值” **[设计约束]**；该快照对应的 `config.version` 目前不在契约的核验响应字段内（§4.4）。
- `ticketCode` 为空白字符串（例如空格）是否算“空”契约未说明；`03-api-spec.md` 的 [A-9] 选择 trim 后判空，需 Lead 裁决并统一测试 **[待确认]**。

### 3.3 1:1 分支（ONE_TO_ONE，或 AUTO 带票码）

```mermaid
sequenceDiagram
    autonumber
    participant S as VerificationService
    participant ST as JsonStateStore
    participant D as DecisionEngine
    Note over S: 入口：effectiveMode=ONE_TO_ONE，质量已通过，now 已在请求内固定
    alt ticketCode 为空
        Note over S: REJECT / TICKET_REQUIRED
    else ticketCode 非空
        S->>ST: 按 ticketCode 找 enrollment（含 REVOKED）
        ST-->>S: enrollment 或 null
        alt enrollment 不存在或 status == REVOKED
            Note over S: REJECT / TICKET_NOT_ENROLLED
        else enrollment 为 ACTIVE
            alt now 早于 validFrom
                Note over S: REJECT / TICKET_NOT_YET_VALID
            else now 晚于 validTo
                Note over S: REJECT / TICKET_EXPIRED
            else entriesUsed 达到 maxEntries
                Note over S: REJECT / TICKET_EXHAUSTED
            else 有效
                S->>D: cosine(capture.embedding, enrollment.embedding)
                D-->>S: score；candidateEnrollmentId = enrollmentId
                alt score ≥ oneToOneAccept
                    Note over S: PASS / MATCH
                else score ≥ oneToOneReview
                    Note over S: MANUAL_REVIEW / REVIEW_BAND
                else 其他
                    Note over S: REJECT / NO_MATCH
                end
            end
        end
    end
    Note over S,ST: 所有分支都写 VerificationRecord；只有 PASS 时 entriesUsed 加 1
```

- 判定与拒绝原因的顺序严格按契约 §4.2：缺票号 → 未找到/已 REVOKED → 未到有效期 → 已过期 → 次数用尽 → 计算分数。
- 阈值边界：`score ≥ accept` 才是 PASS；`review ≤ score < accept` 为 MANUAL_REVIEW / REVIEW_BAND；低于 review 为 REJECT / NO_MATCH。
- 1:1 的 `candidateEnrollmentId` 等于按票号定位到的 enrollment id（契约 §4.2）。
- 票务状态类拒绝均不比对、不改次数，但必须写核验记录；`score`/`secondScore` 为 null（契约 §5.3：“score/secondScore/... 在未比对时为 null”）。阈值回显按 `03-api-spec.md` [A-2] 的选型（未比对也按 effectiveMode 填），待 Lead 确认。

### 3.4 1:N 分支（ONE_TO_N，或 AUTO 无票码）

```mermaid
sequenceDiagram
    autonumber
    participant S as VerificationService
    participant P as 有效票池查询
    participant D as DecisionEngine
    participant ST as JsonStateStore
    Note over S: 入口：effectiveMode=ONE_TO_N，质量已通过，ticketCode 不参与查找
    S->>P: eligible(now)
    P->>ST: 过滤 status=ACTIVE 且 validFrom≤now≤validTo 且 entriesUsed<maxEntries
    ST-->>P: enrollment 列表
    P-->>S: eligible enrollments
    alt eligible 为空
        Note over S: REJECT / NO_MATCH（没有候选可算分）
    else eligible 非空
        S->>D: 对每个候选算 cosine(capture.embedding, e.embedding)，取 best 与 second
        D-->>S: best、second（不足两个则 null）、best 对应 enrollment
        alt best ≥ oneToNAccept 且（second == null 或 best−second ≥ oneToNMargin）
            Note over S: PASS / MATCH
            S->>ST: best 的 entriesUsed+1 与 VerificationRecord 原子持久化
        else best ≥ oneToNAccept 且 best−second < oneToNMargin
            Note over S: MANUAL_REVIEW / MARGIN_TOO_SMALL
        else best ≥ oneToNReview
            Note over S: MANUAL_REVIEW / REVIEW_BAND
        else 其他
            Note over S: REJECT / NO_MATCH
        end
    end
    Note over S,ST: 除 PASS 外不改 entriesUsed；所有分支都写 VerificationRecord
```

- 候选集合**只有有效票池**（§5）；`REVOKED`、未到有效期、已过期、已用尽的模板不参与打分。
- `best` 与 `second` 是有效池中的最高与第二高余弦分数（不足两个候选时 `secondScore=null`）。平分时 `best−second=0`，而 margin 必须大于 0，因此不会 PASS，而会落到 `MANUAL_REVIEW / MARGIN_TOO_SMALL`。
- 契约只明确 1:1 的 `candidateEnrollmentId`；1:N 时把 best 对应的 enrollmentId 写入该字段、`score=best`、`secondScore=second` 是自然读法，但需契约/测试固定 **[待确认]**。
- 1:N 的 MANUAL_REVIEW 不消耗次数；人工判定后如需放行，v0.1 没有“核销/补登”API。
- 搜索“有效票池”不需要对每个候选重新判断一次配置；配置快照与 now 在同一次请求内固定。

## 4. 模式开关、阈值、版本与审计

### 4.1 模式解析表

| configuredMode | 请求 ticketCode | effectiveMode | 模板来源 |
|---|---|---|---|
| `ONE_TO_ONE` | 任意 | `ONE_TO_ONE` | 按 ticketCode 定位；为空 → `REJECT / TICKET_REQUIRED` |
| `ONE_TO_N` | 忽略（可传） | `ONE_TO_N` | 有效票池 |
| `AUTO` | 非空 | `ONE_TO_ONE` | 按 ticketCode 定位，无效不回退 |
| `AUTO` | 空 | `ONE_TO_N` | 有效票池 |

模式是**全局配置**（GET/PUT `/api/admin/config`），不是按闸机/按游客设置；`gateId` 仅记录用途（契约 §2、§5.3）。

### 4.2 阈值（初始值，未标定）

| 字段 | 初始默认 | 用途 |
|---|---|---|
| `oneToOneAccept` | 0.40 | 1:1 `score ≥` 此值 → `PASS / MATCH` |
| `oneToOneReview` | 0.30 | 1:1 `review ≤ score < accept` → `MANUAL_REVIEW / REVIEW_BAND` |
| `oneToNAccept` | 0.50 | 1:N best 达到此值且 margin 足够 → `PASS / MATCH` |
| `oneToNReview` | 0.35 | 1:N `review ≤ best < accept` → `MANUAL_REVIEW / REVIEW_BAND` |
| `oneToNMargin` | 0.08 | 1:N `best − second ≥` 此值才可 PASS（没有 second 视为满足） |

初始配置：`mode=ONE_TO_ONE`，`version=1`，`updatedBy=system`；启动时的初始配置不算审计（契约 §5.4）。分数是 SFace 特征余弦相似度，范围 -1..1，越大越像。阈值是占位默认值，**未经景区现场数据标定**，不是性能结论。

阈值校验：mode 合法；1:1 与 1:N 各自的 `0≤review≤accept≤1`；margin 属于 `[0,1]` 且大于 0。PUT 可以只带任意子集，必须**先与当前配置合并**再校验（例如只改 accept 时仍要满足与旧 review 的关系）；校验失败为 400，version、配置和审计都不应变化。

**PUT 成功就 version+1 并追加审计**（契约原文）。因此即使提交值与当前值相同，也按成功更新处理、version+1 并留审计；若要 no-op 不记账，需先改契约。

### 4.3 配置变更 / 版本 / 审计时序

```mermaid
sequenceDiagram
    autonumber
    actor A as 管理员 / 静态 UI
    participant C as AdminController
    participant S as ConfigService
    participant ST as JsonStateStore
    A->>C: PUT /api/admin/config（任意子集：mode 和/或 thresholds）
    C->>S: update(patch)
    S->>S: 与当前配置合并后校验 mode 与阈值约束
    alt 校验失败
        S-->>C: 400 VALIDATION_ERROR
        C-->>A: 失败响应；config、version、audit 均不变
    else 校验通过
        S->>ST: 新配置（version+1, updatedAt, updatedBy）+ 一条 CONFIG_UPDATED 审计
        ST-->>S: 原子写成功
        S-->>C: 新配置
        C-->>A: 200 新配置，含 version
    end
    A->>C: GET /api/admin/audit?limit=50
    C-->>A: items 最新在前，含刚才的 CONFIG_UPDATED
```

审计与版本要点：

- 审计条目形状：`{id: "aud_...", at, action: "CONFIG_UPDATED", message}`；message 是中文可读文本（示例：“模式由 ONE_TO_ONE 切换为 AUTO”）。每次成功的配置 PUT 恰好追加一条审计；失败 PUT 不留审计、不增版本。
- `GET /api/admin/audit?limit=50` 最新在前；`GET/PUT /api/admin/config` 返回当前配置和 version。
- 审计只覆盖配置修改；**不覆盖**读取、建档、吊销、核验查看。核验有 VerificationRecord，但不叫审计，也不记录管理员读取行为。
- 审计没有结构化的 before/after、没有操作者认证、没有配置 version 字段；`message` 是文本，不能可靠回放历史。契约也没有历史配置查询或回滚接口。**[设计建议] 未来增加 version、actor、结构化差异，并用不可篡改存储。**
- **`updatedBy` 不是身份依据**：没有登录；PUT 请求体也不含该字段；它只能是一个服务端填充的展示值（默认 system）。不能拿它做责任归属。
- version 是单调递增的配置代际，但**契约的核验响应/VerificationRecord 不含 configVersion**；记录里回显的 accept/review/margin 阈值可部分说明当时规则。若需要“哪版配置采纳了该判定”的追溯，应扩展字段（需改契约）。**[待确认]**
- 未规定 PUT 的 `If-Match`/expectedVersion 乐观并发控制。原型约定：单进程内配置变更串行原子写；多个管理员并发 PUT 的“后写覆盖”可能发生。生产化需加并发控制。
- **质量阈值是另一套东西**：`app.quality.*` 在 `application.yml`/环境变量中，改它要改配置并重启；不经过 `/api/admin/config`，不增 config.version、不写 admin 审计。`quality.policyVersion` 是质量策略版本；改质量阈值应同步升级 policyVersion **[设计建议]**。

## 5. 有效票池模型与放量演进

### 5.1 定义与生命周期

有效票池是**查询时派生**的集合（不是一个单独持久化的布尔字段）：

```text
Eligible(now) = { e ∈ Enrollments |
    e.status == ACTIVE
    ∧ e.validFrom ≤ now ≤ e.validTo
    ∧ e.entriesUsed < e.maxEntries }
```

- 三个条件必须同时满足。1:N 的来源只取这个集合；1:1 先用 ticketCode 查到 enrollment（包括 REVOKED/过期/用尽以区分原因），再按相同的有效期与次数谓词校验。
- `now` 在请求开始时取一次。边界相等算有效：`now==validFrom` 可以开始用，`now==validTo` 仍有效；`now<validFrom` 才是 not yet valid，`now>validTo` 才是 expired。
- 票被吊销 → `REVOKED`，立即不在池中；到期或用尽不需要改 status（status 仍可为 ACTIVE），只是不满足谓词，管理列表还能看到。
- 有效期内 PASS → `entriesUsed+1`；若达到 `maxEntries`，下一次查询自然不在池中。REJECT / MANUAL_REVIEW 不改次数。
- “一个 ticketCode 至多一份 ACTIVE enrollment”只防重复建档；DELETE 后该票号再建档（新的 ACTIVE）是允许的（因为唯一的约束是已有 ACTIVE → 409）。注意过期、用尽**不会**把 status 改成非 ACTIVE，因此仍会以 409 阻止同票号重新建档，需先 DELETE（`03-api-spec.md` [A-14] 按契约字面选此解释，待 Lead 确认）。

| 时点 / 事件 | status | entriesUsed | 是否在有效票池 |
|---|---|---|---|
| 建档通过且正在有效期内 | ACTIVE | 0 | 是 |
| 建档通过但 `now < validFrom` | ACTIVE | 0 | 否（保存了但尚未生效） |
| PASS | ACTIVE | +1 | 仅当仍 `< maxEntries` |
| REJECT / MANUAL_REVIEW | 不变 | 不变 | 若此前合法则在 |
| now 越过 validTo | 不变（可仍 ACTIVE） | 不变 | 否 |
| `DELETE /api/enrollments/{id}` | REVOKED | 不变 | 否（记录保留） |
| `DELETE` 不存在的 id | — | — | 404 `ENROLLMENT_NOT_FOUND` |

### 5.2 面对“注册人数不确定”的原则

- 契约**没有注册总量上限**这个业务参数；原型不假设人数，也不引入抽签/先到先得之类的容量策略。单个 enrollment 的 maxEntries 只约束该票的使用次数。
- 正确性优先：v0.1 在有效池上**全量过滤 + 逐个计算余弦相似度**，不做近似召回，因此不存在“ANN 漏掉真候选导致错误拒绝”的问题。1:N 的计算量随有效池人数 N 线性增长（O(N·d)，d 为 embedding 维度）；这是复杂度描述，不是性能实测。
- JSON 状态是整体加载、每次变更原子写整个文件；文件体积随 enrollment/记录数增长，写入成本随状态总量增长。对“能撑多少人/多快”的答案必须等实测，不在本阶段承诺。
- 要在放量前先量清楚：注册总量、同时有效池大小、高峰核验次数、决策时延预算、错误接受/错误拒绝成本、设备与部署条件。在这些数据到位前，**不要预设 ANN、分片或向量库的规格，也不要引用性能数字**。
- 演进时保留“先按 status/有效期/次数过滤，再做向量召回，最后用原始 SFace 余弦分数做精确判定”的规则；任何近似都必须能与精确基线对照。

### 5.3 放量后的演进路线（全部仅设计，v0.1 未实现）

**E1. 事务存储替换 JSON（先做）**：enrollment/config/audit/verification 存数据库，embedding 放向量列或独立向量存储。用部分唯一约束保证同一 ticketCode 至多一个 ACTIVE；用 `(status, validFrom, validTo, entriesUsed)` 等索引支撑池过滤。次数消耗用条件更新原子完成，例如等价的 `UPDATE ... SET entries_used=entries_used+1 WHERE id=? AND status=ACTIVE AND entries_used<max_entries AND valid_from≤now≤valid_to`；影响 0 行说明名额已失，要重新评估而不是仍报 PASS。同时补幂等键（见 §7.4）和可备份的审计。

**E2. 分片**：
- 分片键必须贴合查询：1:N 需要查遍所有可能含有有效候选的分片，因此可按景区/闸机群或**有效期时间窗（按入园日/批次）**分区，先按 `now` 做分区裁剪，再在各相关分片内过滤和打分。不要按 ticketCode 哈希后让每次 1:N 都广播全部分片。
- 1:1 的按票号点查可用 ticketCode 哈希/索引，与 1:N 的候选分区解耦；1:1 不需要向量搜索。
- 各分片返回 top 候选，服务端合并全局 best 与 second（去重 enrollmentId）；迁移期避免把同一 enrollment 当两个候选，需有版本/归属标记并做对账。
- 配额跨分片必须原子：以数据库条件更新或等价机制“扣一次名额”，再出 PASS；或者使用唯一幂等键防重复扣减。

**E3. ANN / 向量库**：
- ANN 只做**召回**：取 topK 候选后，用精确 SFace 余弦重新计算并排序，最终 `score`/`secondScore` 仍来自精确计算，保证阈值语义与 v0.1 一致。
- 必须做**过滤感知**的检索：先过滤（或分片预筛）ACTIVE/有效/未用尽，再在剩余向量里找。不能先 ANN 取 topK 再丢掉无效者，否则 K 个都无效时会漏掉有效候选。若召回数量不足或 best/second 靠近阈值，扩大召回或回退全量精确对比。
- `REVOKED`、到期、用尽要有 tombstone/删除/过滤与压实（compaction）策略，重建与增量写入要一致。
- 只对同一 `modelVersion` 的 embedding 建索引/比较；换模型要么重新建档，要么按模型版本分索引并路由。
- 上线 ANN 的条件：用离线样本对照暴力精确基线，量出召回率及错误放行/拒绝影响，重新校准阈值并经评审。未测之前不引入 ANN 作为默认。

**E4. 边缘同步**：
- 云端（景区中心）是模板和票务的权威；向边缘闸机节点发布带版本的快照/增量，字段含 `snapshotVersion`、`publishedAt`、失效时间、`configVersion`、`modelVersion`，以及足以覆盖下一次同步间隔的有效池成员与有效期。只同步判定必需的最小字段（embedding、有效期、配额等），不传原图。
- 边缘只对快照内 ACTIVE 且有效且未超租约的 enrollment 做 1:1/1:N；同步新增、吊销、到期、计数变化；每个事件有版本号，可重放/去重。
- 离线期间要有限额地消耗配额：云端把名额以**租约**方式预分配给边缘（边缘本地扣减，未用部分到期归还）；重连后用幂等键对账、补偿。被吊销票在同步延迟内可能仍被边缘接受，这是必须与业务确认的残余风险；超过最大离线时长/心跳时限应关闭 1:N 自动放行，降级为人工或 1:1（视业务确认）。
- 时间：边缘判定依赖有效的本地时间（NTP/可信时间）；时钟不可信或快照过期时，不应把旧数据当作仍有效。
- 模式、阈值、质量策略、模型版本的变更都要随版本同步并留审计；边缘产生的核验记录与本地审计事件需回传，避免形成“孤岛审计”。

## 6. 景区部署建议

### 6.1 v0.1 原型部署（本机演示）

- 形态：**单机、单 JVM 实例**。Java 21 + Spring Boot 3.5.16（契约 §7），默认端口 8080；静态 UI 由同一进程托管，无外网 CDN、无构建步骤；`pom.xml` 只声明了 `windows-x86_64` 的 OpenCV/JavaCPP/OpenBLAS native 分类器，所以原型部署以 x86_64 Windows 主机为准，换平台需重新验证本机库。
- 模型文件在本地 `models/`（YuNet 与 SFace ONNX），由脚本提前取得；推理在本进程内，不依赖外网推理服务。`GET /api/health` 可探活并返回版本、engine、modelVersion、livenessChecked=false。
- 状态固定用 `./data/state.json`：从确定的启动工作目录运行；**同一状态文件只允许一个进程写**（多实例会把彼此更新覆盖掉）。提交前备份/保留状态副本；不要手工并发改文件。v0.1 没有锁文件的跨进程保护约定。
- 网络与权限：原型无认证、无 TLS。仅在本机回环或隔离演示网段使用（如 `server.address` 绑回环或主机防火墙限制来源，这是运维建议，不是契约保证）；**不要直接接真实闸机或暴露到互联网**。
- 缺省配置模式是 `ONE_TO_ONE`，阈值是未标定默认值；演示数据与真实游客照片不得混用。演示前用 `GET /api/admin/config`、`/api/health` 确认是演示环境，UI 的 “不能用于真实放行” 提示必须可见。

### 6.2 目标形态：云 + 边（设计，未实现）

```mermaid
flowchart TB
    subgraph CLOUD[云端或景区中心：主数据与权威（设计，未实现）]
        ENR[建档服务 + 模板主库 + 向量索引]
        TIX[真实票务适配器]
        ADM[配置与审计]
        SYN[快照发布 / 增量同步服务]
    end
    subgraph SITE[景区现场（设计，未实现）]
        EDGE[边缘节点 / 闸机工控机<br/>抓拍质量 + 本地 1:1 / 1:N]
        CACHE[(受限有效票池快照<br/>embedding + 有效期 + 配额租约)]
        CAM[抓拍摄像头]
        CTRL[闸机控制器 / 执行机构]
        STAFF[现场人员 / 人工通道]
    end
    TICKET[真实票务系统] --> TIX
    TIX --> ENR
    ENR --> SYN --> CACHE
    ADM --> SYN
    CACHE --> EDGE
    CAM --> EDGE
    EDGE -->|"仅 PASS：开闸信号（适配器待做）"| CTRL
    EDGE -.->|"MANUAL_REVIEW：转人工，不开闸"| STAFF
    EDGE -.->|"核验记录 / 计数 / 审计回传"| SYN
```

- **云端/景区中心**负责建档、模板与有效票池的权威状态、真实票务核验与核销、配置和审计；**现场边缘**只保留必要的受限快照，做抓拍质量、特征比对、配额本地扣减、结果上送；**闸机控制器**只接受来自适配器的明确 PASS 信号。
- 先试点再上量：单景区单闸机旁路（不接真实开闸）验证质量、阈值与人工流程，取得数据后再决定是否上边缘、ANN 和分片。原型 JSON 文件不能被多节点共享，云边部署的前提是数据层替换（§5.3 E1）。
- 建议从源头最小化：云端存模板不是存原图；边缘同步只带判定字段；吊销/删除与留存按合规要求做（§8）。

### 6.3 离线降级（原型 vs 设计）

- **原型**：所有能力都在同一 JVM 和本地模型/本地文件里；但对调用方而言，“断网”“服务未启动”“进程崩溃”都等价于**拿不到判定 → 不开闸、转人工**。没有任何离线核验模式、离线队列、云边缓存或自动重试；超时/5xx 不得当作 PASS。
- **目标边缘（设计）**：预先同步“有效票池快照 + 配置/模型版本”，离线期间只在快照和租约允许的范围内本地判定；只接受尚未吊销/未过期/仍有配额且模型/质量策略版本匹配的 enrollment。判定记录落本地队列，重连后幂等回传与对账。
- **停机阈值**：必须定义最大离线时长、快照新鲜度上限、租约上限和时钟可信条件（需要业务/安全共同定，不在本阶段杜撰数字）。任一不满足即降级为 `fail-closed`：1:N 停止自动放行，转人工或只保留被明确允许的 1:1；不允许“离线所以全放”。
- 离线 1:N 的吊销延迟、离线并发配额、云端和边缘双写冲突，都需要版本/租约/幂等协议与对账任务；这些机制 v0.1 都没有。

### 6.4 闸机硬件假设（待现场确认，均非既定规格）

1. **摄像与画面**：摄像头能提供可被解码的单帧图片（JPEG/PNG 等等价输入）；现场光照、距离、角度、角度变化、遮挡要使单张人脸可检测；多脸/过小/过暗/模糊时质量门禁会拒绝。具体分辨率、照度、安装距离、角度均未定，不引用未测数字。
2. **终端与 OS**：闸机端有可运行 Java 21 与本地 OpenCV native 的 x86_64 主机/工控机（当前 native 分类器为 Windows x86_64）；具备到服务的局域网连通与固定时钟（建议 NTP）。若选 ARM/Linux，需另做 native 适配和验证，不是 v0.1 承诺。
3. **抓拍/上传链路**：闸机客户端能按 multipart 调 `POST /api/verifications`（image 必填，ticketCode/gateId 可选），并能可靠展示/记录 `decision`、`reasonCode`、`recordId`；客户端在超时/异常时按不开闸处理。
4. **开闸执行**：原型**不输出电信号、不接继电器/串口/厂商 SDK**。真实开闸需要有资质/责任的闸机控制器集成适配器：仅 PASS 出闸、MANUAL_REVIEW/REJECT 不开，需定义断线、重复触发、超时与人工开启的流程。
5. **人工与兜底**：现场有人员处理 MANUAL_REVIEW、系统故障、无手机/无码游客；必须有可用的手工验票通道。v0.1 只返回状态，没有人工工单界面。
6. **物理与运维**：稳定供电/UPS、网络、机柜与备份、现场运维责任人；这些是部署假设，原型没有监控、看门狗或自动故障转移。

## 7. 失败模式与降级

**总原则：fail-closed。** 只有契约定义出的 `PASS` 才允许开闸；`MANUAL_REVIEW` 不开闸转人工；`REJECT`、超时、无响应、500、启动/加载失败一律不开闸。

### 7.1 质量、比对与票务（契约已规定）

| 场景 | v0.1 结果 / reasonCode | 记账与后续 |
|---|---|---|
| 建档参数不合法（缺 ticketCode、validTo≤validFrom、maxEntries 不在 1..100 等） | 400 `VALIDATION_ERROR` | 不建档 |
| 建档 consent 非 true / 缺 consent | 400 `CONSENT_REQUIRED` | 不建档 |
| 建档质量不通过 | HTTP 200 `accepted:false`，`enrollmentId:null`，quality.issues 有 code + 中文重拍提示 | 不保存 enrollment；游客重拍 |
| 建档 ticketCode 已有 ACTIVE | 409 `TICKET_ALREADY_ENROLLED` | 不保存 |
| 核验质量不通过 | 200 `REJECT / QUALITY_REJECTED`，仍写 VerificationRecord（stage=CAPTURE） | 无比对、不改次数；重拍/人工 |
| 1:1 票号为空 | 200 `REJECT / TICKET_REQUIRED` | 不比对、不改次数 |
| 1:1 无 enrollment 或 REVOKED | 200 `REJECT / TICKET_NOT_ENROLLED` | 同上 |
| 1:1 `now < validFrom` | 200 `REJECT / TICKET_NOT_YET_VALID` | 同上 |
| 1:1 `now > validTo` | 200 `REJECT / TICKET_EXPIRED` | 同上 |
| 1:1 `entriesUsed ≥ maxEntries` | 200 `REJECT / TICKET_EXHAUSTED` | 同上 |
| 1:1 分数落在中间带 | 200 `MANUAL_REVIEW / REVIEW_BAND` | 不改次数、不开闸、转人工 |
| 1:1 分数低于 review | 200 `REJECT / NO_MATCH` | 不改次数 |
| 1:N 无候选，或 best 低于 review | 200 `REJECT / NO_MATCH` | 不改次数 |
| 1:N best 达 accept 且 margin 不足（含平分） | 200 `MANUAL_REVIEW / MARGIN_TOO_SMALL` | 不改次数、不开闸、转人工 |
| 1:N best 达 accept 且 margin 足够或没有 second | 200 `PASS / MATCH` | best 的 entriesUsed+1；写记录 |
| 1:N best 达 review 但未达 accept | 200 `MANUAL_REVIEW / REVIEW_BAND` | 不改次数 |

### 7.2 运行层面：超时、异常与降级

| 场景 | 原型行为 / 要求 | 处理 |
|---|---|---|
| 图片缺失 | 400 `IMAGE_REQUIRED` | 不开闸 |
| 图片无法解码 `IMAGE_UNREADABLE` | 契约 §6 明示“不是质量检查内部，可 400 也可”作为 issue，因此存在两种允许口径 **[待确认]**；必须实现中固定一种并测到 | 400 或质量拒绝都不得 PASS；见 §7.3 |
| 引擎异常（模型缺失/加载失败、OpenCV 异常、推理报错等） | 归入 500 `INTERNAL_ERROR`，前端不泄露堆栈；不得当 PASS。此路径是否/如何写 VerificationRecord 契约未明 **[待确认]** | fail-closed；运维告警、人工 |
| 状态写入失败/磁盘满 | 归入 500 `INTERNAL_ERROR`，**不能对外返回 PASS**（PASS 必须以成功持久化条目为前提）**[设计约束/验收项]** | 不开闸；检查磁盘与备份 |
| 进程重启 | 启动加载 `state.json`；契约只说“启动加载、每次变更原子写” | 重启期间不可用；无高可用 |
| 网络中断 / 调不通服务 | 客户端拿不到响应；没有离线模式 | **超时=不开闸**；转人工；见 §6.3 |
| 启动时 state.json 不存在/损坏 | 契约未定义“损坏时怎么办” **[待确认]**；[设计建议] 不存在可空初始态，损坏则拒绝启动并保留现场，不能静默当空库丢失模板与次数 | 人工排障 |
| 客户端重试 / 响应丢失 | 原型**没有幂等键**。PASS 已落盘但响应丢失后重试，可能再消耗一次 entriesUsed；PASS 后闸机未实际打开也没有补回/撤销 API | 高风险，见 §7.4；人工处理 |
| 时间回拨/校时错误 | 只用服务端时钟做 validFrom/validTo 判定，可能错判 | 建议 NTP/时间监控 **[设计]** |
| 并发请求（两路同时刷票） | 单进程内须串行化“重查资格→扣次数→写记录”；否则可能超用次数。是否完全原子需代码/测试验证 | 失败要重新评估、不得绕过名额 |
| 多实例共享同一 state.json | 不支持；互相覆盖 | 只有一个 JVM 写该文件 |

### 7.3 契约歧义与待定行为（历史讨论；2026-12-23 已由 Lead 裁决）

> 本节保留架构评审时的原始提问。Lead 已于 2026-12-23 逐条裁决全部 18 项（见 `03-api-spec.md` 附录 A 与 `00-scope-and-contract.md`；实现/测试已按裁决对齐）。下文“待确认/待 Lead 裁决”的措辞指裁决之前的状态。

- **IMAGE_UNREADABLE**：契约 §6 明确允许两口径（400 或 issue），但一旦选定会影响统计和 API 客户端；需在实现与测试中固定并同步文档。
- **质量失败时字段**：契约说未比对时 `score/secondScore/...` 为 null，但没有逐字段讲 `effectiveMode`、阈值回显在质量短路时的取值。`03-api-spec.md` 的 [A-2] 选择：质量失败仍解析 `effectiveMode` 并回填 `acceptThreshold`/`reviewThreshold`/`marginThreshold`（1:1 的 margin 仍 null），只有 `candidateEnrollmentId`、`score`、`secondScore` 可 null；需 Lead 裁决并与实现/测试统一 **[待确认]**。
- **空白 ticketCode** 是“非空”还是“空”的判定（AUTO 路由依赖它）需统一；`03-api-spec.md` [A-9] 选择 trim 后判空，待 Lead 裁决。
- **1:N 的 candidateEnrollmentId** 契约只对 1:1 明确；建议按 best 的记录 ID 固定 **[待确认]**。
- **质量失败与重复票号**：质量门禁在重复检查前（§3.1），需测试确认不会在质量失败时返回 409。
- **引擎 500 是否留核验记录**：契约要求“每次核验都记”，但推理异常时未必有质量/分数可记；需要定义最小失败记录（如 recordId + 错误码 + 时间）或不记录。

### 7.4 结构性风险（v0.1 未解决）

- **无幂等键/请求去重**：闸机/调用方超时重试可能造成重复计数；需要引入 `requestId`/`idempotencyKey`，服务端按键去重返回同一结果（未来契约）。
- **无次数回滚/撤销**：PASS 后游客未过闸、设备故障、投诉退款等都没有补偿 API；只能人工处理。
- **MANUAL_REVIEW 没有闭环**：只返回状态和记录；没有待办队列、审核决定、复核后放行/扣次接口与界面，需线下人工通道。
- **单文件无备份/日志**：原子写能防写一半，但不提供历史版本、事务日志或异地备份；需运维复制并测试恢复。
- **没有集群/高可用**：单进程停止则全闸停服，fail-closed；降级只能靠人工通道。

## 8. 安全与信任边界（原型缺口）

### 8.1 信任边界图

```mermaid
flowchart LR
    subgraph LOW[不可信 / 低可信区]
        U[游客上传照片 · 调用任何 API]
        G[闸机客户端]
        AD[管理员浏览器]
    end
    subgraph HOST[单主机信任域 · 原型假设]
        APP[Spring Boot /api + 静态 UI<br/>HTTP，无鉴权]
        FACE[OpenCV 本地推理]
        STATE[(data/state.json 明文<br/>embedding · 票号 · 核验记录)]
        MODEL[(models/ 本地模型)]
        PROPS[application.yml 质量阈值]
    end
    subgraph FUTURE[未来才有的信任根 · v0.1 不存在]
        AUTH[身份认证 / 授权]
        TLS[TLS / mTLS]
        TIX[真实票务核销]
        PAD[活体检测]
        SIEM[不可篡改审计 / 监控]
    end
    U -->|"无认证"| APP
    G -->|"无认证"| APP
    AD -->|"无鉴权：改配置 / 看审计与核验记录"| APP
    APP --> FACE
    APP --> STATE
    FACE --> MODEL
    APP --> PROPS
    AUTH -.-> APP
    TLS -.-> APP
    TIX -.-> APP
    PAD -.-> APP
    SIEM -.-> STATE
```

### 8.2 原型缺口（不得在验收/对外材料中省略）

1. **无认证、无授权**：`/api/enrollments`、`/api/verifications`、`/api/admin/config`、`/api/admin/audit` 与列表接口都可被能访问端口的人调用。`gateId` 只是被记录，不参与鉴权；`updatedBy` 不是可信身份。`pom.xml` 依赖里没有 Spring Security 等安全组件；没有任何角色/租户隔离。
2. **无传输安全**：原生是明文 HTTP，没有 TLS、mTLS、证书/签名校验，也没有 CSRF/CORS 安全策略约定；只适合回环/隔离演示，不能直接暴露给不可信网络。
3. **票务信任是空的**：ticketCode 是调用方可传的任意字符串；建档时的 `validFrom`/`validTo`/`maxEntries` 也由调用方指定或取默认。没有发票方签名、没有外部票务校验；一个能调用 API 的人可以编造票号并设很长的有效期/很大的次数。唯一性约束只防同一票号重复 ACTIVE。
4. **没有活体/实名/人证一致**：`livenessChecked` 永远 false；照片、屏幕翻拍、面具等呈现攻击没有防护；建档照片是不是本人也未验证。UI 的“不能用于真实放行”只是警示，不是安全控制。
5. **生物特征数据的保护不足**：`data/state.json` 是本地明文，含 embedding、票号、质量快照与核验记录；没有加密、密钥管理（KMS）、字段脱敏或访问审计。`04-data-model.md` 要求上传/抓拍原图只在请求内存中、不写入 state.json、日志或临时文件（默认 OFIQ provider 的请求内临时文件例外见 [10](10-ofiq-integration.md) §8；实现是否遵守需核对，§10.3）；即使不存原图，embedding 仍是敏感生物特征信息。`DELETE` 是 `REVOKED`，**不是删除**：embedding 与历史仍在文件里，没有物理删除/留存到期清理/被遗忘权流程。`consent=true` 只是布尔请求字段，没有可靠同意凭证、告知文本版本审计或撤回流程（`consentVersion` 只是默认/入参）。
6. **审计不防篡改**：审计与业务数据在同一 JSON 文件里，本机可编辑；没有签名、哈希链、WORM 或外部留存；没有认证操作者、没有结构化 before/after。它只覆盖配置修改；不覆盖读取、导出、建档/吊销。
7. **可被滥用/打满**：没有认证、限流、并发限制、排队或超时策略；`application.yml` 设置了 multipart 单文件 10MB、整请求 12MB 的上限（Lead 2026-12-23 裁决，见 API 规范 [A-13]；超限按 400），且不限定格式（按能否解码）。原生图片解码/模型推理直接处理不可信上传，存在资源耗尽与解析器攻击面。OpenCV native 库与模型来自本地文件，未规定供应链哈希/签名校验。
8. **输入与错误处理**：契约要求未知异常不向客户端泄露堆栈（必须遵守）；日志中如何避免 PII 没有规定。`IMAGE_UNREADABLE` 等边界行为二义（§7.3）也可能被用来制造不一致审计。
9. **时间和部署假设**：判定依赖主机时钟与时钟时区设置；未要求 NTP/时间完整性证明。状态文件所在主机/OS 的本地管理员被视为可信；任何拿到文件的人都能读/改数据。

### 8.3 使用建议（不属于已实现控制）

- 演示期只绑回环或隔离网段，加上防火墙；绝不在接真实闸机的网络上运行；材料里显著标明“不能用于真实放行”。
- 在进入任何真实游客场景前至少需要：认证授权 + TLS、票务权威校验与核销、活体 PAD、加密与权限化存储、可验证审计、留存/删除与同意管理、限流/上传限制、备份恢复与幂等设计。这些均为 **[设计]**，v0.1 未实现；更完整的合规分析见 `docs/05-privacy-compliance.md`，本文不构成合规结论。

## 9. 未来集成点与 OFIQ 接入

> 2026-12-23：OFIQ 1.0.3 已接入为默认质量 provider（§9.2）；以下其他方向仍为设计、未实现。

| 方向 | v0.1 现状 | 建议的接入点 | 迁就与重标定 |
|---|---|---|---|
| 真实票务 | ticketCode 由调用方传入；有效期/次数可入参；无外部核销 | TicketAuthority 端口：建档校验归属与资格，核验前查票，PASS 时原子核销 | 外部核销是 PASS 的组成部分；失败不开闸；令牌化票号 |
| OFIQ 质量评估 | **2026-12-23 已接入**为默认 `app.quality.provider=ofiq`：旧启发式 hard gate + OFIQ 1.0.3（子进程 + CSV） | `QualityService` → `OfiqClient` → `OfiqQualityGate` 合并 `score`/`issues`/`ofiq` | 独立于匹配分与活体；阈值未标定；详见 [10](10-ofiq-integration.md) |
| SmartJavaAI | OpenCV Java（YuNet + SFace）经 FaceEngine 接口 | 新的 FaceEngine 适配器：同输入/输出语义，给对齐的 metrics 与 embedding | 特征空间变了必须重新建档/分版本；阈值重新标定 |
| 活体检测 | 无；`livenessChecked` 永远 false | 闸机抓拍后的 LivenessDetector 端口，在比对前判定 | 失败要拒/人工并新增 reasonCode；契约扩展；需硬件/攻击测试 |

### 9.1 真实票务

- 现状局限：票号、有效期与次数都可被调用方自述，次数只在本地 JSON 里；没有退票、退款、跨通道核销（人工检票、其他闸机）的概念。
- 未来建议定义服务端口（名称示意，未实现）`TicketAuthority`：按 ticketCode 取权威票信息（票种、validFrom/validTo、允许次数/人数、状态 issued/refunded/voided、关联的游客或同行子码、团体票拆子码）；建档时确认该票有权绑定，核验前确认仍有效；**PASS 时原子核销一次**。如果核销失败/超时，不能仍返回可开闸的 PASS（可以是失败、人工或重试结果，按契约扩展）。
- 本地 `entriesUsed` 应由权威计数取代或变成缓存；同时处理并发闸机、人工通道、退票与撤销；为请求加 `idempotencyKey`/使用 `recordId` 关联外部核销，便于重试与对账。所有外部调用要有超时、错误映射、审计与关联 ID。
- 真实票务到位后，「未建档」与「票无效/已退」的区分更细，需新增/映射 reasonCode（例如票不存在、已退款、次数已用尽但本地未建档等），并更新用户提示与人工流程。

### 9.2 OFIQ 质量评估（2026-12-23 已接入）

- 现状：默认 `app.quality.provider=ofiq`。`QualityService` 先跑旧启发式 hard gate（旧阈值与 11 个旧 issue 全部保留），再调 `OfiqClient.analyze(bytes)` 运行 `OFIQSampleApp.exe` 并解析 CSV，`OfiqQualityGate.merge(...)` 追加 4 个 `OFIQ_*` issue（UQS 50/40、IED 50/30、SFP<100、任一 scalar 无效→`OFIQ_NOT_ASSESSABLE`）。`passed = heuristic.passed && OFIQ issues empty`；UQS 合法时 `score=UQS.scalar`；`policyVersion=ofiq-1.0.3-policy-v1`；`metrics` 仍为旧 9 字段；`quality.ofiq` 可选。`--app.quality.provider=heuristic` 可切回 `quality-v1`。详见 [10](10-ofiq-integration.md)。
- 接入边界：`ofiq/OfiqClient.java` 只负责运行子进程与 CSV 解析（失败抛 `OfiqException` → 500 `INTERNAL_ERROR`、不写记录、不静默回退）；`ofiq/OfiqQualityGate.java` 只做合并；`QualityService` 是业务适配层。OFIQ 结果用于**图像质量**，不是身份匹配分，不是活体结果。
- 仍必须：对 ENROLLMENT/CAPTURE 两套阈值分别用现场数据标定；用景区终端采集的样图评估分布与公平性；旧 `quality-v1` 分数不能与 OFIQ 分数混比；阈值集中配置与版本化；临时文件合规（[10](10-ofiq-integration.md) §8）。

### 9.3 SmartJavaAI

- 现状：`face` 包的 FaceEngine 已隔离视觉实现：OpenCV Java、YuNet（检测）+ SFace（128 维特征）；`modelVersion` 目前串为 `yunet-2023mar+sface-2021dec`（契约 health 示例）。质量规则、比对规则都不在 face 包，便于替换引擎。
- 接入方式：实现一个 FaceEngine 适配器（把 SmartJavaAI 的检测/对齐/特征结果映射成 FaceAnalysis：faceCount、faceConfidence、faceWidthPx/Ratio、亮度均值、对比度、清晰度、embedding）。接入前要验证该库能否在目标平台本地提供全部所需度量；不能提供时，要么补算（保持语义清晰），要么改 FaceAnalysis 契约（需评审）。
- 兼容性：模型/特征的维度和归一化可能不同，余弦分数分布也会变；`modelVersion` 要改，enrollment 的旧模板不能混用，必须重新建档或按模型版本双存/路由；全部阈值需重新标定。对新旧引擎用同一图片集做一致性/对比测试（检测、对齐、分数），并核查依赖许可、native 部署、离线可用性与资源占用。v0.1 不承诺直接兼容 SmartJavaAI。

### 9.4 活体检测

- 现状：不做任何活体/防伪；每条记录 `livenessChecked=false`；UI 必须提示不能用于真实放行（契约 §9）。
- 接入点：闸机抓拍并解码后、比对前调用 LivenessDetector 端口；结果要有 `passed`、方法/版本、命中信息，并写入核验质量之外单独的字段（可新增 `liveness` 快照）。只有真正做过检测时才能把 `livenessChecked` 置 true。检测失败/超时的处理不能默认通过；建议 `REJECT` 并新增 `LIVENESS_FAILED` 之类的 reasonCode（**当前契约没有任何活体错误码，需扩展**），或按业务转人工。
- 建档环节也可做活体/本人一致性校验（否则“照片上传”可能不是本人）；需要另行规定与实名/证件的组合。可选技术路线（被动单目、深度/红外摄像头、挑战动作等）与硬件强相关；需用现场攻击样本做 PAD 评价，记录方法/版本；性能数据不能引用未测数字。

### 9.5 其他后续接口（简）

- 闸机控制器适配器：把 `PASS` 映射为一次开闸信号并确认；处理重复、超时、人工开闸；原型无实现。
- 实名/身份核验、游客端登录与票绑定：把 consent 变成可审计的同意记录，确保票与人对应。
- 可观测性：健康检查之外，后续加指标（延迟、拒绝原因分布、有效池大小等）、告警、审计导出、配置版本与核验关联；原型只有 `/api/health` 和查询列表。

## 10. 原型已实现 vs 设计但未实现（实现边界）

### 10.1 原型 v0.1 已实现（截至 10:05 快照 + 2026-12-23 OFIQ 接入）

状态用词：“已实现”只表示在契约和 §10.3 的代码/测试报告快照中可找到对应实现；最终验收仍以 Lead 的验收记录为准。未来方案写“设计但未实现”。本文的框图/时序图不作为运行证据。

| 能力 | 状态 | 契约依据 |
|---|---|---|
| Spring Boot 3.5.16 / Java 21 单进程服务；静态 UI 同源托管；默认端口 8080；`/api/health` | 已实现（代码/报告快照） | §5.1、§7 |
| `POST/GET/DELETE /api/enrollments`：consent 校验、默认值、质量门禁、ACTIVE 票号唯一、DELETE 置 REVOKED、列表不含 embedding | 已实现（代码/报告快照） | §4.3、§5.2 |
| heuristic provider（`quality-v1`）的两种质量策略 + 启发式指标 + 11 个 issue code；阈值在 `app.quality.*`，可环境变量覆盖 | 已实现（代码/报告快照）；仅 `provider=heuristic` 时作为完整门禁 | §6 |
| OFIQ 1.0.3 默认 provider：旧启发式 hard gate + OFIQ UQS/IED/SFP 检查、4 个 `OFIQ_*` issue、`quality.ofiq`、子进程 CSV 解析、失败 500 不回退 | 已实现（代码/测试，2026-12-23；[10](10-ofiq-integration.md)） | §6 |
| FaceEngine：OpenCV Java、YuNet + SFace ONNX（128 维 embedding）、模型版本；接口/分析记录已在源码 | 已实现（代码/报告快照） | §6、§7；当前 `face/FaceEngine.java` 等 |
| `POST /api/verifications`：质量门禁 → 模式解析（ONE_TO_ONE / ONE_TO_N / AUTO）→ 阈值与 margin → PASS / REJECT / MANUAL_REVIEW；每次记录；仅 PASS 计数 | 已实现（代码/报告快照） | §4.1、§4.2、§5.3 |
| 配置：GET/PUT mode 与五个阈值、约束校验、成功 version+1、CONFIG_UPDATED 审计；GET audit | 已实现（代码/报告快照） | §5.4 |
| JSON 状态：启动加载 `./data/state.json`，每次变更原子写；列表查询 | 已实现（代码/报告快照） | §7 |
| 统一错误体；错误码 VALIDATION_ERROR、CONSENT_REQUIRED、TICKET_ALREADY_ENROLLED、ENROLLMENT_NOT_FOUND、IMAGE_REQUIRED、INTERNAL_ERROR；500 不泄露堆栈 | 已实现（代码/报告快照） | §5.5 |
| 静态 UI：建档/核验/配置/审计的演示与 `livenessChecked=false` 显著警示 | 已实现（代码/报告快照） | §0、§7、§9 |

### 10.2 明确未实现（设计或未来）

- 真实活体检测/防伪、本人身份/实名核验、`livenessChecked=true` 的任何路径；真实票务接入与核销、退款、跨通道共享次数。
- SmartJavaAI 替换、任何已标定的现场阈值/性能数字；OFIQ 的常驻 worker/JNI 降延迟、可选 EyesVisible/FaceOcclusionPrevention 门限（S2）尚未实现。OFIQ 1.0.3 已接入（§9.2），但不等同于 ISO/IEC 29794-5 认证。
- 生产认证/鉴权、TLS、多租户、限流、审计防篡改/不可抵赖、加密存储、留存删除/撤回同意流程。
- 集群/高可用、数据库/向量库、ANN、分片、云边同步、离线核验、配额租约、幂等键/请求去重、次数撤销/补偿、人工复核工作台、闸机开闸控制适配器。
- 所有标注 **[设计]** 或 **[待确认]** 的条目、以及在 §7.4/§8.2 中列出的原型缺口。

### 10.3 代码/环境证据（最终快照：2026-12-23 10:05，Asia/Shanghai）

- **文档**：`docs/00-scope-and-contract.md`（已含 maxEntries 1..100 的 Lead 裁决）、`03-api-spec.md`、`04-data-model.md`、`05-privacy-compliance.md`、`06-evaluation-and-thresholds.md`、`07-open-questions-and-roadmap.md`、`openapi-v0.1.yaml`、`README.md`、`NOTICE.md` 已在工作区。本文不修改它们；接口未明点的选型见 §10.4。
- **构建/运行基础**：`pom.xml` 为 Java 21、Spring Boot 3.5.16、OpenCV / JavaCPP / OpenBLAS（`windows-x86_64` native 分类器），没有 `spring-security` 依赖；`scripts/` 有 fetch-models.mjs、build.cmd、run.cmd；`application.yml` 有 `app.quality.*`、`app.state-file=./data/state.json`、multipart 单文件 10MB / 整请求 12MB。
- **已见实现代码**（按源码存在性确认）：`web/` 有 EnrollmentController、VerificationController、AdminController、HealthController、GlobalExceptionHandler 等；`service/` 有 EnrollmentService、VerificationService、DecisionEngine、QualityService、ConfigService、EnrollmentLookup；`store/StateStore`；`face/` 有 FaceEngine、OpenCvFaceEngine（YuNet + SFace，128 维，内部对 analyze/close 串行化）与 FaceAnalysis；`config/`、`model/` 及 `ScenicFaceGateApplication`。`src/main/resources/static/` 的 index.html、styles.css、app.js 和 `application.yml` 已落盘，UI 中可见“活体检测未接入 / 不可用于真实放行”的提示。
- **读源码确认的关键行为**：`VerificationService.verify` 在 `StateStore.transaction` 内串联质量判断、模式解析、1:1 / 1:N 判定、PASS 的 `entriesUsed+1` 与 VerificationRecord，再 `save()`；`StateStore` 用对象 monitor 串行读取/事务，先深拷贝、失败回滚，写同目录临时文件 + `FileChannel.force(true)` + `ATOMIC_MOVE`（不支持时退回 `REPLACE_EXISTING`）。`DecisionEngine` 是纯函数（AUTO 在 trim 后判 ticketCode 是否为空）；`ConfigService` 合并后校验、`version+1`、`updatedBy=admin`、写 CONFIG_UPDATED 审计；`EnrollmentService` 按 A-10 顺序（同意 → 参数 → 质量 → 409）并执行 Lead 裁决的 maxEntries 1..100。代码采用 A-1（IMAGE_UNREADABLE 走质量失败 200 并记录）、A-2（质量失败仍解析 effectiveMode 并回填阈值）、A-3（候选 ID 口径）、A-9（trim）、A-11（1:N 同分按 createdAt、enrollmentId 排序），与 `03-api-spec.md` 的对应选择一致。
- **测试证据（旧快照）**：`src/test` 下有 6 个测试类（DecisionEngineTest、OpenCvFaceEngineTest、GateApiMockMvcTest、GateFlowServiceTest、QualityServiceTest、ScenicFaceGateApplicationTests）及辅助类；本快照的 `target/surefire-reports` 显示共 58 个用例，Failures 0、Errors 0、Skipped 0。这里只是读取报告快照，不是本文独立复跑；最终验收以 Lead 的记录为准。**2026-12-23 OFIQ 接入后的最新 Lead 记录：默认 81 run / 0 fail / 1 skipped（integration 跳过）；`OFIQ_INTEGRATION=true` 为 81 / 0 / 0，约 44 s；见 [10](10-ofiq-integration.md) §9。**
- 本文件 9 个 Mermaid 代码块已用 Mermaid 11 解析器逐个解析（9/9 通过）；只是语法检查，不是运行证据。

### 10.4 契约未明点与实现选型（建议 Lead 在契约/验收中固化）

以下各点契约没有逐字钉死；括号内是当前实现的选择（对应 `03-api-spec.md` 的 [A-n]，源码可核对），建议 Lead 在契约或验收记录中正式确认。

1. `IMAGE_UNREADABLE`：当前实现按 [A-1] 走 200 质量失败（建档 `accepted:false`；核验 `REJECT / QUALITY_REJECTED`）并写核验记录，不走 400。
2. 质量失败核验的字段：当前实现按 [A-2] 先解析 `effectiveMode` 并回填三个阈值，`score` / `secondScore` 仍为 null；并按 [A-10] 先质量门禁再检查重复票号。
3. AUTO 下的空白 ticketCode：当前实现按 [A-9] trim 后判空；所有文本字段统一 trim。
4. 1:N 的 `candidateEnrollmentId`：当前实现按 [A-3] 取 best（即使最终 NO_MATCH / REVIEW）；1:1 的有效期/用尽拒绝也给出已找到的 enrollment id。
5. 引擎 500 仍不落核验记录（`VerificationService` 在 `analyze` 抛出非 `IMAGE_UNREADABLE` 的异常时直接退出）；状态文件损坏时 `StateStore` 启动抛 `IllegalStateException`，不会静默当空库。两者需验收确认。
6. 无幂等键（[A-15]）：同一请求重发是新的一次；PASS 后响应丢失的客户端重试可能再次消耗次数，也没有撤销/补偿 API。
7. 审计/核验记录缺少 configVersion、actor、结构化 before/after；审计只覆盖配置修改，`message` 是文本。是否接受当前范围、是否扩充契约需评审。
8. 并发与原子性：当前 `StateStore` 用 monitor 串行化 read/transaction，失败回滚；PASS 的 +1 与记录写入在同一事务后 `save()`。仍需 Lead 验收其测试覆盖并考虑并发/写失败压测。

---

**一句话边界**：v0.1 证明的是“质量门禁 → 模板建档 → 有效票池内 1:1/1:N/AUTO 判定 → 审计”的本地可运行链路；它不是可用于真实放行的安全系统，也不含已经标定的容量、精度或性能承诺。
