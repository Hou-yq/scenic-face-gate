# 景区刷脸通行原型 · scenic-face-gate

v0.1（2026-12-23）｜ Java 21 · Spring Boot 3.5.16 · OpenCV (bytedeco) YuNet + SFace

一个**本地可运行的原型**，验证这条链路：

> 游客上传照片 → 人脸质量门禁（通过才建档）→ 闸机抓拍 → 再检质量 → 比对（1:1 / 1:N / AUTO，后台可切换）→ PASS / REJECT / MANUAL_REVIEW

> ⚠️ **仅供原型演示，不能用于真实放行。** 当前没有活体检测（`livenessChecked=false`）；阈值未用现场数据标定；**默认质量 provider 为 OFIQ 1.0.3（旧启发式 hard gate 仍保留）**，接入不代表 ISO/IEC 29794-5 认证；无鉴权、单实例 JSON 存储。上线前必须关闭 [docs/05-privacy-compliance.md](docs/05-privacy-compliance.md) 的 blocker。

## 现在能做什么

- **游客建档** `POST /api/enrollments`：上传图 → OpenCV YuNet 检脸 + SFace 特征 → 质量门禁（默认 OFIQ 1.0.3 + 旧启发式 hard gate；不通过 200 `accepted:false` + 原因）→ 通过后保存 embedding（持久层**不保存原图**）绑定 `ticketCode` → 默认有效期 now + 24h、可用 1 次（可传 `validFrom` / `validTo` / `maxEntries`，均为占位）。
- **闸机核验** `POST /api/verifications`：可带 `ticketCode`；模式 `ONE_TO_ONE` / `ONE_TO_N` / `AUTO` 由后台配置决定。每次核验（含被拒绝）写记录；**只有 PASS 才扣次数、才允许开闸**；`MANUAL_REVIEW` 不开闸、转人工。
- **后台配置** `GET/PUT /api/admin/config`：切换模式、修改阈值；version 自增并写审计记录；`GET /api/admin/audit`。
- **演示 UI**：`/`（游客建档 / 闸机核验 / 后台设置 三个 Tab，无外网依赖）。
- **健康检查** `GET /api/health` → 汇报 engine、modelVersion、`livenessChecked:false`。

## 快速开始（本机 Windows）

环境（本机已放好）：

- JDK：`D:\Softwares\Java\microsoft-jdk-21\jdk-21.0.13.1+2`（**要用这个较新的 JDK**：旧 `D:\Softwares\Java\21` 是 21.0.2，自带 msvcp140 14.31 太老，OpenCV JNI 会报 `DLL initialization routine failed`）。
- Maven：`D:\Softwares\maven\apache-maven-3.9.9\bin\mvn.cmd`；项目 `.mvn/maven.config` 把本地仓库放在 `.m2repo/`（不写 C 盘）。
- 磁盘：模型在 `models/`（gitignore）；缓存 `.javacpp-cache/`、状态 `data/`（gitignore）；OFIQ 运行文件在 `ofiq/`（gitignore，约 500 MB）。
- OFIQ 1.0.3：下载 [eu-LISA OFIQ-PrecompiledBinaries.zip](https://resources.eulisa.europa.eu/research/OFIQ-PrecompiledBinaries.zip)，解压到项目 `ofiq/`，需有 `ofiq/win64/OFIQSampleApp.exe`、`ofiq/data/ofiq_config.jaxn`、`ofiq/data/models/`。缺失时默认 OFIQ provider 的质量请求返回 500 `INTERNAL_ERROR`，不会静默回退。

```bat
rem 0. 先按上条把 OFIQ 1.0.3 解压到 ofiq/（首次；目录已 gitignore）

rem 1. 下载模型（约 39MB，已存在会跳过）
node scripts\fetch-models.mjs

rem 2. 清理 → 全量测试 → 打包（默认测试跳过 OFIQ 真实集成，约 30 秒）
scripts\build.cmd clean package

rem 3. 启动 → 浏览器打开 http://localhost:8080
scripts\run.cmd
```

两个脚本使用较新的 JDK；JavaCPP 的 native 解包目录被重定向到项目 `.javacpp-cache/`，临时目录为 `D:\Documents\temp`（不占 C 盘）。`scripts\run.cmd` 可用 `set PORT=8090` 覆盖端口。

默认 `provider=ofiq` 下每次建档/核验都会启动一次 `OFIQSampleApp.exe`：**单请求约 6 s**（约 5.5 s 模型初始化 + 0.4–0.6 s 评估；`timeout-ms` 默认 120000）。需要快但旧语义时，可 `--app.quality.provider=heuristic` 或 `APP_QUALITY_PROVIDER=heuristic` 切回旧启发式门禁。真实 OFIQ 集成测试：装好 `ofiq/` 后设 `OFIQ_INTEGRATION=true`（或 `-Dofiq.integration=true`）再跑 `scripts\build.cmd test`。

## 已跑过的验证

- `scripts\build.cmd test` → 默认 **81 run / 0 fail / 1 skipped**（跳过 OFIQ 真实集成；含 OpenCV 引擎）；设 `OFIQ_INTEGRATION=true` 后 **81 / 0 / 0，约 44 s**。OFIQ 1.0.3 在 4 张 conformance 图上与 `ofiq/win64/table.csv` 数值一致（仅 assessment_time 例外）。（OFIQ 接入前旧快照为 59/59。）
- （OFIQ 接入前快照）Lead 在 18088 隔离 state 上做了一轮完整 HTTP E2E：1:1 PASS 0.74365 → `TICKET_EXHAUSTED`；1:N PASS 0.62691 → 用完 → `NO_MATCH`；AUTO 有票 1:1 / 无票 1:N；质量拒绝、409、consent 400、missing image 400、非法 limit 400、DELETE 幂等、坏图 IMAGE_UNREADABLE、审计 2 条、列表不泄 embedding、state 无原图；全部符合契约。
- （OFIQ 接入前快照）QA 独立验收：另起 18081/18082 两实例 41 次 HTTP 请求全部通过；详见 [docs/08-acceptance-report.md](docs/08-acceptance-report.md)。
- （OFIQ 接入前快照）UI：headless Chrome 实拍 3 个 Tab 截图（见上）；UI agent 用 Chrome CDP 对 mock 后端做 111 条断言通过。

### 命令行快速验证（curl）

```bat
curl -s http://localhost:8080/api/health
curl -s -X POST http://localhost:8080/api/enrollments -F "image=@sample-data\obama1.jpg" -F "ticketCode=T-DEMO-001" -F "consent=true"
curl -s -X POST http://localhost:8080/api/verifications -F "image=@sample-data\obama2.jpg" -F "ticketCode=T-DEMO-001"
curl -s -X PUT http://localhost:8080/api/admin/config -H "Content-Type: application/json" -d "{\"mode\":\"ONE_TO_N\"}"
curl -s -X POST http://localhost:8080/api/verifications -F "image=@sample-data\obama2.jpg"
```

完整端点、枚举、错误码、示例见 [docs/03-api-spec.md](docs/03-api-spec.md)；OpenAPI 在 [docs/openapi-v0.1.yaml](docs/openapi-v0.1.yaml)。

## 决策规则（简版）

| 模式 | 行为 |
|---|---|
| `ONE_TO_ONE` | 必须 ticketCode；取该票 ACTIVE 建档模板 → 相似度与 `oneToOneAccept` / `oneToOneReview` 比 → PASS / MANUAL_REVIEW / REJECT |
| `ONE_TO_N` | 只在「ACTIVE 且 validFrom≤now≤validTo 且 entriesUsed<maxEntries」的有效票池里搜；best 过 `oneToNAccept` 且 best−second ≥ `oneToNMargin`（或没有 second）才 PASS；best 过 `oneToNReview` 否则 REVIEW_BAND → MANUAL_REVIEW；其余 NO_MATCH |
| `AUTO` | 带非空 ticketCode → 1:1；否则 → 1:N（**不会**在 1:1 失败后自动回退 1:N） |

先检质量（建档用严格策略 ENROLLMENT，闸机用抓拍策略 CAPTURE）；质量不通过一律不比对、不扣次数。1:1 的 ticket 未生效 / 过期 / 用尽分别返回 `TICKET_NOT_YET_VALID` / `TICKET_EXPIRED` / `TICKET_EXHAUSTED`。`PASS` 时 entriesUsed +1 并持久化。详细规则见契约 §4。

默认阈值（**初始占位，未标定**；初值在 `Thresholds.defaults()` 中定义并写入运行时 GateConfig，之后用 `PUT /api/admin/config` 修改并持久化到 state.json）：
`oneToOneAccept=0.40`、`oneToOneReview=0.30`、`oneToNAccept=0.50`、`oneToNReview=0.35`、`oneToNMargin=0.08`。

### 质量门禁：默认 OFIQ 1.0.3（+ 旧启发式 hard gate）

默认 `app.quality.provider=ofiq`。每次评估先跑旧启发式 hard gate（上节 11 个旧 issue 全保留），再跑 OFIQ 1.0.3（`OFIQSampleApp.exe` 子进程，约 6 s）；`passed = heuristic.passed && OFIQ issues empty`。OFIQ 追加：

| issue | 触发（初始值，未标定） |
|---|---|
| `OFIQ_LOW_UNIFIED_QUALITY_SCORE` | UnifiedQualityScore.scalar < 本 stage 阈值 |
| `OFIQ_LOW_INTER_EYE_DISTANCE` | InterEyeDistance.scalar < 本 stage 阈值 |
| `OFIQ_SINGLE_FACE_PRESENT_FAILED` | SingleFacePresent.scalar < 100 |
| `OFIQ_NOT_ASSESSABLE` | 任一 scalar 为 -1 / 无效 |

| stage | UQS.scalar 下限 | IED.scalar 下限 |
|---|---:|---:|
| ENROLLMENT | 50 | 50 |
| CAPTURE | 40 | 30 |

UQS 合法时 `quality.score=UnifiedQualityScore.scalar`（0–100、越高越好、不是概率），否则 `null`；`policyVersion=ofiq-1.0.3-policy-v1`；`metrics` 仍为旧 9 字段；新增可选 `quality.ofiq`（`libraryVersion`/`version`/`unifiedQualityScore`/`componentScores`/`assessmentTimeMs`/`failed`）。OFIQ 进程缺失 / 超时 / 非零退出 / CSV 无效 → 500 `INTERNAL_ERROR`、不写记录、不回退。切回 heuristic：`--app.quality.provider=heuristic` 或 `APP_QUALITY_PROVIDER=heuristic`。完整字段、示例、隐私注意见 [docs/10-ofiq-integration.md](docs/10-ofiq-integration.md)；政策上游见 [docs/09-ofiq-policy-research.md](docs/09-ofiq-policy-research.md)。

**heuristic provider（切回后）** 仍是旧 `quality-v1`：`score = clamp(100 − Σ固定扣分, 0, 100)`；无 issue 时 100；`IMAGE_UNREADABLE` 时 `null`。扣分：`NO_FACE` 60、`MULTIPLE_FACES` 25、`IMAGE_TOO_SMALL` 20、`FACE_TOO_SMALL` 20、`FACE_TOO_LARGE` 20、`LOW_FACE_CONFIDENCE` 15、`TOO_DARK` 20、`TOO_BRIGHT` 20、`LOW_CONTRAST` 15、`BLURRY` 20。阈值集中在 `application.yml` 的 `app.quality.enrollment.*` / `app.quality.capture.*`（可用环境变量覆盖）；除契约列出的度量外还有 `max-face-count=1`、`max-face-width-px=4096` 两个附加门限。它们和上面的比对阈值完全独立。**OFIQ provider 下旧阈值 / 旧 issue 仍参与 hard gate**，只是 score、policyVersion 与 issue 列表变成合并后的形态。

### 界面截图

[建档台](docs/ui-home.png) · [闸机核验](docs/ui-verify.png) · [后台设置](docs/ui-admin.png)（1440×1100，headless Chrome 实拍自本机 18089 实例）。

## 已知限制与未完成事项

- **无活体检测**；返回中 `livenessChecked:false`，不具备反照片/视频攻击能力。
- **所有阈值都没有用景区现场数据标定**（含 OFIQ 的 UQS 50/40、IED 50/30；当前只用公开样例观察了区分度）；上线前按 [docs/06-evaluation-and-thresholds.md](docs/06-evaluation-and-thresholds.md) 采集数据、标定。
- 默认质量门禁 = 旧启发式 hard gate + OFIQ 1.0.3（UQS/IED/SFP）。OFIQ 接入不等于 ISO/IEC 29794-5 认证；每次子进程约 6 s，尚无常驻 worker/JNI；EyesVisible / FaceOcclusionPrevention 等可选 gate 未实现。
- **票务是模拟的**：ticketCode 只是调用方传的字符串，有效期与次数由建档入参或默认值给，不接真实票务系统。
- **无鉴权**（后台接口完全开放）、单实例内存状态 + `data/state.json`、无集群/限流/备份。
- 上传者是否为本人未校验；游客上传原图是否来自本人照片当前无法保证。
- 持久层不存原图（只存 embedding、质量快照与 `ofiq` 明细）。默认 OFIQ provider 的临时文件：每次请求会写 `java.io.tmpdir/scenic-ofiq-*`（upload / CSV / log），`finally` 删除（best-effort、非持久化）；合规与数据留存要求见 docs/05 与 [docs/10](docs/10-ofiq-integration.md) §8。
- 过期/用尽的记录 status 仍是 ACTIVE：同票码要重建档需先 DELETE 撤销（v0.1 的简化约定）。

## 项目结构

```
docs/                 00 契约 · 02 架构 · 03 API · 04 数据模型 · 05 合规 · 06 评测 · 07 未知项 · 08 验收 · 09/10 OFIQ · openapi-v0.1.yaml
src/main/java/com/scenicface/gate/
  face/               FaceEngine 接口 + OpenCV YuNet/SFace 实现
  ofiq/               OFIQ 1.0.3 子进程客户端 + 合并门禁（OfiqClient / OfiqQualityGate）
  web/ service/ store/ model/ config/  Spring Boot 原型
src/main/resources/static/   演示 UI（index.html / styles.css / app.js）
src/test/java/        单元测试 + MockMvc 测试
scripts/              fetch-models.mjs · build.cmd · run.cmd
sample-data/          6 张公开样例（仅测试/演示，见 NOTICE.md）
models/               onnx 模型（gitignore，由 fetch-models 下载）
ofiq/                 OFIQ 1.0.3 运行时（gitignore；win64/ + data/，下载与布局见 docs/10）
```

## 文档导航

- [docs/00-scope-and-contract.md](docs/00-scope-and-contract.md) — 范围、契约、决策规则（实现以它为准）
- [docs/02-architecture.md](docs/02-architecture.md) — 架构、时序、模式切换、放量路线
- [docs/03-api-spec.md](docs/03-api-spec.md) / [docs/04-data-model.md](docs/04-data-model.md) / [docs/openapi-v0.1.yaml](docs/openapi-v0.1.yaml)
- [docs/05-privacy-compliance.md](docs/05-privacy-compliance.md) — 合规差距与上线 blocker（**必读**）
- [docs/06-evaluation-and-thresholds.md](docs/06-evaluation-and-thresholds.md) — 之后有现场数据怎么标定
- [docs/07-open-questions-and-roadmap.md](docs/07-open-questions-and-roadmap.md) — 未知项与三阶段路线图
- [docs/08-acceptance-report.md](docs/08-acceptance-report.md) — QA 独立验收报告（OFIQ 接入前快照）
- [docs/09-ofiq-policy-research.md](docs/09-ofiq-policy-research.md) — OFIQ 政策 / 阈值研究（接入前建议稿）
- [docs/10-ofiq-integration.md](docs/10-ofiq-integration.md) — OFIQ 1.0.3 接入说明（默认 provider、阈值表、切换、失败语义、隐私注意）
- [NOTICE.md](NOTICE.md) — 模型、样例与依赖的许可
