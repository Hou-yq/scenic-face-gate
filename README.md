# 景区刷脸通行原型 · scenic-face-gate

v0.1（2026-12-23）｜ Java 21 · Spring Boot 3.5.16 · OpenCV (bytedeco) YuNet + SFace

一个**本地可运行的原型**，验证这条链路：

> 游客上传照片 → 人脸质量门禁（通过才建档）→ 闸机抓拍 → 再检质量 → 比对（1:1 / 1:N / AUTO，后台可切换）→ PASS / REJECT / MANUAL_REVIEW

> ⚠️ **仅供原型演示，不能用于真实放行。** 当前没有活体检测（`livenessChecked=false`）；阈值未用现场数据标定；质量评估是启发式指标、不是 OFIQ / ISO 29794-5；无鉴权、单实例 JSON 存储。上线前必须关闭 [docs/05-privacy-compliance.md](docs/05-privacy-compliance.md) 的 blocker。

## 现在能做什么

- **游客建档** `POST /api/enrollments`：上传图 → OpenCV YuNet 检脸 + SFace 特征 → 启发式质量门禁（不通过 200 `accepted:false` + 原因）→ 通过后保存 embedding（**不保存原图**）绑定 `ticketCode` → 默认有效期 now + 24h、可用 1 次（可传 `validFrom` / `validTo` / `maxEntries`，均为占位）。
- **闸机核验** `POST /api/verifications`：可带 `ticketCode`；模式 `ONE_TO_ONE` / `ONE_TO_N` / `AUTO` 由后台配置决定。每次核验（含被拒绝）写记录；**只有 PASS 才扣次数、才允许开闸**；`MANUAL_REVIEW` 不开闸、转人工。
- **后台配置** `GET/PUT /api/admin/config`：切换模式、修改阈值；version 自增并写审计记录；`GET /api/admin/audit`。
- **演示 UI**：`/`（游客建档 / 闸机核验 / 后台设置 三个 Tab，无外网依赖）。
- **健康检查** `GET /api/health` → 汇报 engine、modelVersion、`livenessChecked:false`。

## 快速开始（本机 Windows）

环境（本机已放好）：

- JDK：`D:\Softwares\Java\microsoft-jdk-21\jdk-21.0.13.1+2`（**要用这个较新的 JDK**：旧 `D:\Softwares\Java\21` 是 21.0.2，自带 msvcp140 14.31 太老，OpenCV JNI 会报 `DLL initialization routine failed`）。
- Maven：`D:\Softwares\maven\apache-maven-3.9.9\bin\mvn.cmd`；项目 `.mvn/maven.config` 把本地仓库放在 `.m2repo/`（不写 C 盘）。
- 磁盘：模型在 `models/`（gitignore）；缓存 `.javacpp-cache/`、状态 `data/`（gitignore）。

```bat
rem 1. 下载模型（约 39MB，已存在会跳过）
node scripts\fetch-models.mjs

rem 2. 清理 → 全量测试 → 打包（约 30 秒；测试包含 OpenCV 引擎）
scripts\build.cmd clean package

rem 3. 启动 → 浏览器打开 http://localhost:8080
scripts\run.cmd
```

两个脚本使用较新的 JDK；JavaCPP 的 native 解包目录被重定向到项目 `.javacpp-cache/`，临时目录为 `D:\Documents\temp`（不占 C 盘）。`scripts\run.cmd` 可用 `set PORT=8090` 覆盖端口。

## 已跑过的验证

- `scripts\build.cmd test` → **59 / 59 通过**（0 fail / 0 error / 0 skipped；含 OpenCvFaceEngineTest 9 个真实模型测试）。
- Lead 在 18088 隔离 state 上做了一轮完整 HTTP E2E：1:1 PASS 0.74365 → `TICKET_EXHAUSTED`；1:N PASS 0.62691 → 用完 → `NO_MATCH`；AUTO 有票 1:1 / 无票 1:N；质量拒绝、409、consent 400、missing image 400、非法 limit 400、DELETE 幂等、坏图 IMAGE_UNREADABLE、审计 2 条、列表不泄 embedding、state 无原图；全部符合契约。
- QA 独立验收：另起 18081/18082 两实例 41 次 HTTP 请求全部通过；详见 [docs/08-acceptance-report.md](docs/08-acceptance-report.md)。
- UI：headless Chrome 实拍 3 个 Tab 截图（见上）；UI agent 用 Chrome CDP 对 mock 后端做 111 条断言通过。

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

### 质量分 quality-v1（启发式，非 OFIQ）

`score = clamp(100 − Σ固定扣分, 0, 100)`；无 issue 时 100；`IMAGE_UNREADABLE` 时 `null`。
扣分：`NO_FACE` 60、`MULTIPLE_FACES` 25、`IMAGE_TOO_SMALL` 20、`FACE_TOO_SMALL` 20、`FACE_TOO_LARGE` 20、`LOW_FACE_CONFIDENCE` 15、`TOO_DARK` 20、`TOO_BRIGHT` 20、`LOW_CONTRAST` 15、`BLURRY` 20。
阈值集中在 `application.yml` 的 `app.quality.enrollment.*` / `app.quality.capture.*`（可用环境变量覆盖）；除契约列出的度量外还有 `max-face-count=1`、`max-face-width-px=4096` 两个附加门限。它们和上面的比对阈值完全独立。

### 界面截图

[建档台](docs/ui-home.png) · [闸机核验](docs/ui-verify.png) · [后台设置](docs/ui-admin.png)（1440×1100，headless Chrome 实拍自本机 18089 实例）。

## 已知限制与未完成事项

- **无活体检测**；返回中 `livenessChecked:false`，不具备反照片/视频攻击能力。
- **阈值没有用景区现场数据标定**（当前只用公开样例观察了区分度）；上线前按 [docs/06-evaluation-and-thresholds.md](docs/06-evaluation-and-thresholds.md) 采集数据、标定。
- 质量门禁是启发式（分辨率/人脸框大小/亮度/对比度/清晰度/检测置信度/人脸数），**不是 OFIQ / ISO/IEC 29794-5**；OFIQ 后续可通过 FaceEngine 边界接入。
- **票务是模拟的**：ticketCode 只是调用方传的字符串，有效期与次数由建档入参或默认值给，不接真实票务系统。
- **无鉴权**（后台接口完全开放）、单实例内存状态 + `data/state.json`、无集群/限流/备份。
- 上传者是否为本人未校验；游客上传原图是否来自本人照片当前无法保证。
- 原型不存原图（只存 embedding 与质量快照）；合规与数据留存要求见 docs/05。
- 过期/用尽的记录 status 仍是 ACTIVE：同票码要重建档需先 DELETE 撤销（v0.1 的简化约定）。

## 项目结构

```
docs/                 00 契约 · 02 架构 · 03 API · 04 数据模型 · 05 合规 · 06 评测 · 07 未知项与路线图 · openapi-v0.1.yaml
src/main/java/com/scenicface/gate/
  face/               FaceEngine 接口 + OpenCV YuNet/SFace 实现
  web/ service/ store/ model/ config/  Spring Boot 原型
src/main/resources/static/   演示 UI（index.html / styles.css / app.js）
src/test/java/        单元测试 + MockMvc 测试
scripts/              fetch-models.mjs · build.cmd · run.cmd
sample-data/          6 张公开样例（仅测试/演示，见 NOTICE.md）
models/               onnx 模型（gitignore，由 fetch-models 下载）
```

## 文档导航

- [docs/00-scope-and-contract.md](docs/00-scope-and-contract.md) — 范围、契约、决策规则（实现以它为准）
- [docs/02-architecture.md](docs/02-architecture.md) — 架构、时序、模式切换、放量路线
- [docs/03-api-spec.md](docs/03-api-spec.md) / [docs/04-data-model.md](docs/04-data-model.md) / [docs/openapi-v0.1.yaml](docs/openapi-v0.1.yaml)
- [docs/05-privacy-compliance.md](docs/05-privacy-compliance.md) — 合规差距与上线 blocker（**必读**）
- [docs/06-evaluation-and-thresholds.md](docs/06-evaluation-and-thresholds.md) — 之后有现场数据怎么标定
- [docs/07-open-questions-and-roadmap.md](docs/07-open-questions-and-roadmap.md) — 未知项与三阶段路线图
- [docs/08-acceptance-report.md](docs/08-acceptance-report.md) — QA 独立验收报告（动态 HTTP 验收 + 风险）
- [NOTICE.md](NOTICE.md) — 模型、样例与依赖的许可
