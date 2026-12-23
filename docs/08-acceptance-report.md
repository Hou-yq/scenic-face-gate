# 08 — v0.1 独立验收报告

- 验收日期：2026-12-23（Asia/Shanghai；动态验收窗口约 10:17:30–10:18:40）
- 验收人：独立 QA subagent（qa）
- 依据：`docs/00-scope-and-contract.md`（契约）、`docs/03-api-spec.md`（API 规范）
- 写入范围：仅本文件；未修改 `src/`、`pom.xml` 或其他 `docs/` 文件；未执行 git commit。
- **结论：通过（v0.1 原型，无阻塞性缺陷）。** 仍有若干低优先级偏差与风险，见 §6。

> **OFIQ 更新（2026-12-23 后）**：本报告是 OFIQ 接入前的验收快照（当时质量 provider=heuristic，59 tests 等）。OFIQ 1.0.3 已接入为默认质量 provider（旧启发式 hard gate 保留）；最新事实与测试（默认 81 run / 0 fail / 1 skipped；`OFIQ_INTEGRATION=true` 时 81 / 0 / 0，约 44 s）见 [10](10-ofiq-integration.md)。下文的“质量是启发式”“quality-v1”“59 tests”等仅描述该快照。

## 1. 环境与工件

| 项 | 实际值 |
|---|---|
| OS | Microsoft Windows 11 专业版 Insider Preview，10.0.26320（build 26320） |
| JDK | `D:\Softwares\Java\microsoft-jdk-21\jdk-21.0.13.1+2`；OpenJDK 21.0.13.1 2026-11-17 LTS，Microsoft-16142612，build 21.0.13.1+2-LTS |
| 被测 jar | `target\scenic-face-gate-0.1.0.jar`，109,618,875 B，2026-12-23 10:16:11，SHA-256 `191df8ceee6fcd0b5e0d8f7a4b0ed023d327228f679827cdf9098ed49dc1fbcc` |
| 运行 jar | `D:\Documents\temp\qa-scenic-face-gate-0.1.0.jar`（同上 SHA-256 的副本，防并行构建清 target） |
| 端口/状态 A | 18081 → `target\qa-state-20261223021730-a.json`（PID 30456） |
| 端口/状态 B | 18082 → `target\qa-state-20261223021730-b.json`（PID 36744） |
| 启动参数（两实例相同） | `-Djava.io.tmpdir=D:\Documents\temp -Dorg.bytedeco.javacpp.cachedir=D:\Documents\projects\scenic-face-gate\.javacpp-cache -jar <运行jar> --server.port=<18081/18082> --app.state-file=<上述状态> --app.models-dir=./models`，工作目录为项目根 |
| 模型 | `models/face_detection_yunet_2023mar.onnx` (232,589 B)、`models/face_recognition_sface_2021dec.onnx` (38,696,353 B)；health 自报 `modelVersion=yunet-2023mar+sface-2021dec` |
| 样例 | `sample-data/obama1.jpg`、`obama2.jpg`、`biden1.jpg`、`biden2.jpg`、`obama-240p.jpg`（未改） |
| 原始记录 | `target\qa-http-log-20261223021730.json`（41 次请求及实际响应）、`target\qa-state-20261223021730-a.snapshot.json` / `-b.snapshot.json`、`target\qa-20261223021730-{a,b}.exit.log` / `.err.log` |
| 收尾 | 已 `Stop-Process` 30456/36744；复查 18081/18082 无监听、两 PID 不存在 |

说明：

- 10:16:07 Lead 做 `clean package -DskipTests` 清空了 target（QA 先前的两个实例和早期 surefire 文本一起被清掉），随后 QA 用 10:16:11 重建的 jar 重新启动并完成全部验收；为保证不再被并行 clean 影响，运行的是同 SHA-256 的 temp 副本。动态验收使用 Node v24.22.3 内置 fetch / FormData。
- 启动偏差（已纠正）：第一次用 PowerShell `Start-Process -ArgumentList` 数组拼接时，`--server.port= 18081` 被拆开，java 短暂落到默认 8080（约 10:13:58–10:14:20）。发现后立即终止该进程；**正式验收全程只用 18081/18082**，未向 8080 发业务请求，未读写 `./data/state.json`（项目根也没有 `data/` 目录）。
- QA 自身有一次手写 PUT 漏了 `Content-Type: application/json`（以 text/plain 发送）得到 400 `VALIDATION_ERROR`，补头后 200；属 QA 请求不符合规范，不计为缺陷。

## 2. 自动测试结果（引用 Lead 结果，QA 未重复执行）

QA 在 clean 前直接读取过 `target/surefire-reports/*.txt`：

| 测试类 | Tests | Failures | Errors | Skipped | Time elapsed (s) |
|---|---:|---:|---:|---:|---:|
| DecisionEngineTest | 6 | 0 | 0 | 0 | 0.090 |
| GateApiMockMvcTest | 10 | 0 | 0 | 0 | 1.153 |
| GateFlowServiceTest | 25 | 0 | 0 | 0 | 0.803 |
| QualityServiceTest | 8 | 0 | 0 | 0 | 0.006 |
| ScenicFaceGateApplicationTests | 1 | 0 | 0 | 0 | 2.066 |
| face.OpenCvFaceEngineTest | 9 | 0 | 0 | 0 | 21.59 |
| **合计** | **59** | **0** | **0** | **0** | — |

这 6 份报告约 10:16 被上述 clean 清掉；Lead 表示 QA 完成后会重跑全量测试并重新生成 `target/surefire-reports`。**QA 没有重复执行 `scripts\build.cmd test`**；本表是 QA 在 clean 前读到的摘要。

## 3. 静态走查（只读）

逐项比对了契约 / API 规范与实现；关键文件：`DecisionEngine`、`QualityService`、`EnrollmentService`、`VerificationService`、`StateStore`、`ConfigService`、4 个 web controller、`GlobalExceptionHandler`、`MultipartSupport`、`OpenCvFaceEngine`、各 model record，以及 `application.yml`、`app.js` / `index.html`。

- **DecisionEngine**：模式解析（ONE_TO_ONE 恒 1:1，ONE_TO_N 恒 1:N，AUTO 按非空票码 → 1:1 / 否则 1:N）；1:1 的 `>= accept` / `>= review` 阈值分流、1:N 的 best−second ≥ margin（无 second 直接过）与 review 区间与契约 §4.2 一致；cosine 做了 [-1,1] 钳制与零向量处理。
- **VerificationService**：质量 → effectiveMode → 1:1 检查顺序（缺票 → 无 ACTIVE 建档 → 未生效 → 过期 → 用尽 → 打分）与 1:N 有效票池过滤（ACTIVE ∧ validFrom≤now≤validTo ∧ entriesUsed<maxEntries）正确；一次核验只取一个 `now`；只有 PASS 才把 `entriesUsed+1`，且在与记录同一次 `store.transaction` 和 `save()` 中完成；所有结果（含 QUALITY_REJECTED）都会写 VerificationRecord；阈值按 effectiveMode 取，1:1 的 marginThreshold=null；质量失败仍解析 mode 和阈值（A-2）。
- **EnrollmentService**：顺序为 consent → ticketCode/字段 → ENROLLMENT 质量 → 重复票码 → 保存（A-10）；质量不通过返回 200 / `accepted:false` / enrollmentId=null / createdAt=null 且不保存；`maxEntries` 1..100、validTo>validFrom、默认 validFrom=now、validTo=now+24h（不是 validFrom+24h）；文本 trim、consent 去空白后忽略大小写比较 `true`。
- **QualityService（接入前快照，heuristic provider）**：issue 由配置阈值推导，passed ⇔ issues 为空；score 为 0..100 的扣分启发式展示分（非 OFIQ）；ENROLLMENT 与 CAPTURE 两套策略；`IMAGE_UNREADABLE` 走 200 质量失败（score=null）。OFIQ 接入后的语义见 [10](10-ofiq-integration.md)。
- **StateStore**：`synchronized read/transaction`、事务前 Jackson 深拷贝并在异常时回滚、临时文件 + `ATOMIC_MOVE` 覆盖写；持久化模型只含 embedding（float[]）、质量快照、票务/同意元数据，不含原图字节。
- **ConfigService**：PUT 只接受 mode / thresholds 子集，合并后校验整体阈值；成功 version+1、updatedBy=admin 并追加一条 CONFIG_UPDATED；无实际变化的成功 PUT 也 +1 并审计；失败不改版本不写审计。
- **OpenCvFaceEngine**：YuNet 检测 + SFace 128 维特征，模型版本常量正确；图片不可解码抛 IMAGE_UNREADABLE；无脸不是异常。
- **Web / 异常**：9 个端点齐全；缺 image、非法 limit、超限等走统一 error envelope；未知异常 500 不返回栈。

未发现与契约冲突且影响主流程的阻塞性逻辑。实现级小偏差见 §6。

## 4. 独立 HTTP 验收

实际使用 Node v24.22.3 内置 fetch + FormData 发送 multipart，并记录每次 HTTP 状态 / 响应 JSON。下面是等价的 curl 命令（Windows 用 `curl.exe`；`-F name=value` 为文本 part，`-F image=@...` 为文件 part）。`BASE` = 18081（主流程），`BASE2` = 18082（负向）。

```bash
BASE=http://127.0.0.1:18081
curl.exe -sS "$BASE/api/health"
curl.exe -sS "$BASE/api/admin/config"
curl.exe -sS -X POST "$BASE/api/enrollments" -F "image=@sample-data/obama1.jpg" -F "ticketCode=T-QA-OBAMA-001" -F "consent=true"
# 同一票码再建档
curl.exe -sS -X POST "$BASE/api/enrollments" -F "image=@sample-data/obama1.jpg" -F "ticketCode=T-QA-OBAMA-001" -F "consent=true"
# 1:1 核验两次
curl.exe -sS -X POST "$BASE/api/verifications" -F "image=@sample-data/obama2.jpg" -F "ticketCode=T-QA-OBAMA-001"
curl.exe -sS -X POST "$BASE/api/verifications" -F "image=@sample-data/obama2.jpg" -F "ticketCode=T-QA-OBAMA-001"
# 切 1:N，再建档 Biden（2 次），无票核验三次
curl.exe -sS -X PUT "$BASE/api/admin/config" -H "Content-Type: application/json" -d '{"mode":"ONE_TO_N"}'
curl.exe -sS -X POST "$BASE/api/enrollments" -F "image=@sample-data/biden1.jpg" -F "ticketCode=T-QA-BIDEN-001" -F "consent=true" -F "maxEntries=2"
curl.exe -sS -X POST "$BASE/api/verifications" -F "image=@sample-data/biden2.jpg"   # 重复 3 次
# 质量拒绝
curl.exe -sS -X POST "$BASE/api/enrollments" -F "image=@sample-data/obama-240p.jpg" -F "ticketCode=T-QA-LOW-001" -F "consent=true"
# AUTO：新建一个票并分别无票/带票核验
curl.exe -sS -X PUT "$BASE/api/admin/config" -H "Content-Type: application/json" -d '{"mode":"AUTO"}'
curl.exe -sS -X POST "$BASE/api/enrollments" -F "image=@sample-data/obama1.jpg" -F "ticketCode=T-QA-AUTO-001" -F "consent=true" -F "maxEntries=2"
curl.exe -sS -X POST "$BASE/api/verifications" -F "image=@sample-data/obama2.jpg"
curl.exe -sS -X POST "$BASE/api/verifications" -F "image=@sample-data/obama2.jpg" -F "ticketCode=T-QA-AUTO-001"
# 列表与审计
curl.exe -sS "$BASE/api/admin/audit?limit=50"
curl.exe -sS "$BASE/api/enrollments"
curl.exe -sS "$BASE/api/verifications?limit=50"
curl.exe -sS "$BASE/api/verifications?limit=1"

BASE2=http://127.0.0.1:18082
curl.exe -sS -X POST "$BASE2/api/enrollments" -F "image=@sample-data/obama1.jpg" -F "ticketCode=T-QA-NEG-001" -F "consent=false"
curl.exe -sS "$BASE2/api/verifications?limit=0"
curl.exe -sS "$BASE2/api/admin/audit?limit=abc"
# 与 §4.2 对应的附加负向命令（缺 image、maxEntries=0、非法阈值、无票/未知票核验、坏图、DELETE 不存在）
```

### 4.1 任务必测项 — 实际观察

| # | 检查 | 实际观察（HTTP 状态与关键响应值） | 结果 |
|---:|---|---|---|
| 1 | GET /api/health | 200；status=UP, service=scenic-face-gate, version=0.1.0, engine=opencv-yunet-sface, modelVersion=yunet-2023mar+sface-2021dec, livenessChecked=false, time=2026-12-23T02:17:50.257779400Z | PASS |
| 2 | GET /api/admin/config（初始） | 200；mode=ONE_TO_ONE；thresholds: oneToOneAccept=0.4, oneToOneReview=0.3, oneToNAccept=0.5, oneToNReview=0.35, oneToNMargin=0.08；version=1, updatedBy=system, updatedAt=2026-12-23T02:17:24.577710100Z | PASS |
| 3 | 建档 obama1.jpg | 200；accepted=true；enrollmentId=enr_1a39dfb925e14808bcc61ecb186767d5；ticketCode=T-QA-OBAMA-001；quality.passed=true，quality.score=100，stage=ENROLLMENT，policyVersion=quality-v1，issues=[]；metrics: 910×1137、faceCount=1、faceConfidence=0.9452390670776367、faceWidthPx=231.65725708007812、faceWidthRatio=0.25456841437371225、brightnessMean=79.00977026491539、contrastStd=60.39735185887251、sharpnessLaplacianVar=499.70768223074174；validFrom=createdAt=2026-12-23T02:17:53.446542800Z，validTo=2026-12-24T02:17:53.446542800Z（正好 +24h）；maxEntries=1，entriesUsed=0，modelVersion=yunet-2023mar+sface-2021dec | PASS |
| 4 | 同票码重复建档 | 409；error.code=TICKET_ALREADY_ENROLLED；message=该票码已有生效中的建档，如需重新建档请先撤销原建档；列表仍只有 1 条 | PASS |
| 5 | 1:1 verify obama2.jpg | 200；decision=PASS，reasonCode=MATCH；configuredMode=effectiveMode=ONE_TO_ONE；gateId=GATE-001；candidateEnrollmentId=enr_1a39dfb925e14808bcc61ecb186767d5；score=0.7436547226662474（≈0.7437）；secondScore=null；acceptThreshold=0.4，reviewThreshold=0.3，marginThreshold=null；quality.passed=true/score=100/stage=CAPTURE；livenessChecked=false；latencyMs=58；createdAt=2026-12-23T02:17:55.116398200Z | PASS |
| 6 | 同票再次 verify | 200；decision=REJECT，reasonCode=TICKET_EXHAUSTED；candidateEnrollmentId 同上；score=null，secondScore=null；latencyMs=52；随后 GET /api/enrollments 该条 entriesUsed=1 / maxEntries=1 | PASS |
| 7 | 切 ONE_TO_N 并建档 biden1.jpg（maxEntries=2） | PUT 200：mode=ONE_TO_N，version=2（原 1），updatedBy=admin，updatedAt=2026-12-23T02:17:59.384614800Z，阈值不变；建档 200：accepted=true，enrollmentId=enr_83b0bb20c2b24e6e8e38478aa9550dd9，maxEntries=2，entriesUsed=0，quality score=100 | PASS |
| 8 | ONE_TO_N：verify biden2.jpg（无票） | 200；PASS/MATCH；configuredMode=ONE_TO_N，effectiveMode=ONE_TO_N；ticketCode=null；candidateEnrollmentId=enr_83b0bb20c2b24e6e8e38478aa9550dd9；score=0.626907711684435（≈0.6269）；secondScore=null；acceptThreshold=0.5，reviewThreshold=0.35，marginThreshold=0.08；quality.passed=true/score=100/stage=CAPTURE；latencyMs=97 | PASS |
| 9 | 再 verify biden2.jpg（第二次） | 200；PASS/MATCH，同一 score=0.626907711684435；GET /api/enrollments → entriesUsed=2 / maxEntries=2 | PASS |
| 10 | 第三次 verify biden2.jpg | 200；REJECT/NO_MATCH；candidateEnrollmentId=null，score=null，secondScore=null；entriesUsed 仍为 2（未增加）→ 有效票池已空（Obama 1/1 也已用尽） | PASS |
| 11 | 质量拒绝：enroll obama-240p.jpg | 200；accepted=false；enrollmentId=null；quality.passed=false，quality.score=40，stage=ENROLLMENT，issues=[IMAGE_TOO_SMALL, FACE_TOO_SMALL, TOO_DARK]（各带中文 message）；createdAt=null，entriesUsed=0，maxEntries=1；metrics: 427×240、faceCount=1、faceConfidence=0.9295927882194519、faceWidthPx=53.96702194213867、faceWidthRatio=0.1263864682485683、brightnessMean=38.62762490241998、contrastStd=58.82786656343872、sharpnessLaplacianVar=913.6892964959824；GET /api/enrollments 不含 T-QA-LOW-001（当时仍 2 条） | PASS |
| 12 | AUTO + 带票/无票 effectiveMode | PUT 200：mode=AUTO，version=3（原 2），updatedBy=admin；随后建档 T-QA-AUTO-001 → accepted，enr_31e5ebbd623044089c976aabb3a34f34，maxEntries=2。无票 verify：200 PASS/MATCH，configuredMode=AUTO，effectiveMode=ONE_TO_N，thresholds=0.5/0.35/0.08，candidate=enr_31e5ebbd623044089c976aabb3a34f34，score=0.7436547226662474，secondScore=null。带票（T-QA-AUTO-001）verify：200 PASS/MATCH，configuredMode=AUTO，effectiveMode=ONE_TO_ONE，thresholds=0.4/0.3/null，score 相同；之后 entriesUsed=2/2 | PASS |
| 13 | consent=false → 400 | 18082：400；error.code=CONSENT_REQUIRED；error.message=必须同意告知后才能提交 | PASS |
| 14 | 无效 limit → 400 | 18082：GET /api/verifications?limit=0 → 400 VALIDATION_ERROR；limit=501 → 400 VALIDATION_ERROR；GET /api/admin/audit?limit=abc → 400 VALIDATION_ERROR（message=limit 必须是 1..500 的整数） | PASS |
| 15 | GET /api/admin/audit | 200；items 2 条（最新在前）：[0] id=aud_f468a2f75b584de381da9bdda7940a54, at=2026-12-23T02:18:07.510874800Z, action=CONFIG_UPDATED, message=模式由 ONE_TO_N 切换为 AUTO；[1] id=aud_1b4c8a5c0ae840d5a7d210815cbb186a, at=2026-12-23T02:17:59.384614800Z, message=模式由 ONE_TO_ONE 切换为 ONE_TO_N；初始配置无审计 | PASS |
| 16 | GET /api/enrollments 不含 embedding | 200；items 3 条（最新在前）；每项恰为 enrollmentId, ticketCode, status, createdAt, validFrom, validTo, maxEntries, entriesUsed, qualityScore, modelVersion 这 10 个字段；响应全文不含 embedding 或 consentVersion | PASS |
| 17 | state JSON 无原图数据 | A 状态文件 13,186 B；3 条 enrollment，每条 embedding 为 128 个有限 number 的数组；无 image/imageBytes/photo/base64/data:image 及超长字符串；最长字符串 36；schemaVersion=1；详见 §5 | PASS |
| 18 | UI GET / | 200，text/html；title=景区刷脸通行 · 原型 v0.1；GET /app.js 200（72,458 B），只引用 `/api/...` 相对路径，未发现外网 URL，未出现 embedding | PASS |

### 4.2 附加检查（同样为实际观察）

| 检查 | 实际观察 | 结果 |
|---|---|---|
| 建档缺 image | 18082：400，error.code=IMAGE_REQUIRED | PASS |
| 核验缺 image | 18082：400，error.code=IMAGE_REQUIRED | PASS |
| maxEntries=0 | 18082：400，error.code=VALIDATION_ERROR（必须是 1 到 100 的整数） | PASS |
| 1:1 核验无票码（B 初始 ONE_TO_ONE） | 200；REJECT/TICKET_REQUIRED；effectiveMode=ONE_TO_ONE；candidateEnrollmentId=null，score=null | PASS |
| 1:1 未知票码 T-QA-NOPE | 200；REJECT/TICKET_NOT_ENROLLED；ticketCode=T-QA-NOPE | PASS |
| 不可解码图片（字节内容为 this is not a jpeg）建档 T-QA-UNREAD | 200；accepted=false，enrollmentId=null，quality.passed=false，quality.score=null，issues=[IMAGE_UNREADABLE]，stage=ENROLLMENT，policyVersion=quality-v1，createdAt=null，entriesUsed=0，maxEntries=1；B 状态 enrollments=0（未落库） | PASS |
| 非法阈值 PUT：oneToOneAccept=0.2, oneToOneReview=0.3 | 400 VALIDATION_ERROR；随后 GET config 仍 version=1、mode=ONE_TO_ONE、updatedBy=system；GET /api/admin/audit items=[] | PASS |
| DELETE 不存在 ID | 404；error.code=ENROLLMENT_NOT_FOUND | PASS |
| GET /api/verifications?limit=50 | 200；7 条，最新在前，reasonCode 依次为 MATCH, MATCH, NO_MATCH, MATCH, MATCH, TICKET_EXHAUSTED, MATCH（与创建时间倒序一致） | PASS |
| GET /api/verifications?limit=1 | 200；仅 1 条，recordId=ver_c95b7c1dd8ab4e86980fcd002ff4f72b，等于最后一次 AUTO 带票 PASS 的 recordId | PASS |

## 5. 状态文件（JSON）检查

- A：`target\qa-state-20261223021730-a.json`，**13,186 B**。顶层键：`schemaVersion`、`enrollments`、`config`、`audits`、`verifications`。计数：enrollments=3、verifications=7、audits=2；config: mode=AUTO，version=3。
- A 的 3 条 enrollment（Obama 票、Biden 票、AUTO 新票）均有 `embedding`：**数组长度 128，全部为有限数值**；另有 quality 快照、consentVersion=v1、consentedAt 等字段，没有图片字节相关字段。
- 原始数据扫描：整个 A 文件最长字符串 36 字符；没有超过 300 项的数组（embedding 128 除外）；不含 `data:image`、不含 `base64`、无 `image` / `imageBytes` / `originalImage` / `photo` 字段。出现的 `imageWidth` / `imageHeight` 是 quality.metrics 的数字，不是图像数据。**结论：没有原图/base64 大字段，只有 embedding 向量。**
- B：`target\qa-state-20261223021730-b.json`，1,979 B：enrollments=0、verifications=2、audits=0、config.version=1（非法 PUT 未修改），符合负向用例后的预期。

## 6. 发现的问题与风险

**阻塞性缺陷：无。**

> Lead 复核（2026-12-23）：① README 阈值位置已改为“初值在 `Thresholds.defaults()`，运行时经 PUT /api/admin/config 修改”；② `03-api-spec.md` 的 response Content-Type 措辞已改为 `application/json` 不带 charset（JSON 正文 UTF-8）；③ 未知路径/方法映射为现有 404/400 码保留为 v0.1 简化、未改代码（不属于 9 个契约端点）。其余容量/恢复/隐私风险为上线前 blocker。

| 级别 | 项 | 说明 |
|---|---|---|
| 低（文档偏差） | README 阈值配置位置写错 | `README.md:62` 写“默认阈值…都在 application.yml 的 app.gate.thresholds”。实际 `application.yml` 没有 app.gate 段（grep 无匹配），阈值在 `Thresholds.defaults()` 中硬编码，运行时可通过 PUT /api/admin/config 改，但没有 yml/env 初值绑定。建议修文档或补配置绑定。 |
| 低（规范文字偏差） | 响应 Content-Type 未带 charset | API 规范 §1.2 写“HTTP 层面为 application/json;charset=UTF-8”。实际 41 次响应均为 `application/json`（无 charset 参数）；body 是 UTF-8，中文解析正常。若要求字面一致可在响应头补 charset，否则建议更新规范措辞。 |
| 低（边界语义） | 未定义路径/方法的错误码映射 | `GlobalExceptionHandler` 将 NoResourceFoundException 映射为 404 `ENROLLMENT_NOT_FOUND`，将 HttpRequestMethodNotSupportedException 映射为 400 `VALIDATION_ERROR`。不属于契约的 9 个端点，但可能误导客户端/监控。 |
| 中（容量/性能风险） | 全量深拷贝 + 无界历史 | `StateStore.transaction` 每次写都 Jackson 深拷贝整个 state（含全部 embedding），所有读写共用一把 synchronized 锁；verifications / audits 列表没有上限或清理。本次数据很小（13 KB）时 latencyMs 观察到 50–97 ms；长期演示数据增长后内存/延迟/每次写盘 I/O 会放大。建议加保留上限或换存储。 |
| 中（恢复/隐私风险） | 单 JSON、明文 embedding、无备份 | 状态文件损坏/为空时 StateStore 启动即失败（无自动恢复/备份）；embedding 与同意元数据以明文 JSON 落盘。单实例本地原型可接受，但属于上线前必须处理项。 |
| 固有限制（非缺陷） | 不能用于真实放行 | 实测每次响应的 livenessChecked 都是 false；没有活体检测；阈值是未标定的占位值；**接入前快照**质量是启发式（非 OFIQ），现默认 OFIQ 1.0.3 + 旧启发式 hard gate（[10](10-ofiq-integration.md)）；无鉴权。与契约 §2 / §9 一致，只是提醒验收仅针对 v0.1 原型。 |

## 7. 未做 / 未覆盖（如实说明）

- 未重复运行全量自动测试 / 未重新 package（按 Lead 指示引用其 59/59 结果；最终 surefire 归档由 Lead 重跑生成）。
- UI 仅做了 GET / 与 app.js 静态检查（200、标题、相对 API 路径、无外网 URL），**没有**用浏览器操作三个 Tab、上传、切模式或看提示。
- 以下分支本次动态未逐一执行（部分可能被自动测试覆盖，但 QA 没有复核断言）：REVIEW_BAND、MARGIN_TOO_SMALL（需两个近距离候选）、TICKET_NOT_YET_VALID、TICKET_EXPIRED、DELETE 成功/幂等/重新建档、成功的阈值部分更新及其生效、成功 PUT 但值无变化的 version+1、10MB/12MB 上传上限、核验时 IMAGE_UNREADABLE、重启后从状态文件恢复、并发请求/写盘失败回滚、同 createdAt 排序、未知/重复 multipart 字段、validTo 显式覆盖及 consentVersion 非默认值。
- 未做 git 操作；未改 src/pom/docs 其他文件。

## 8. 结论

**独立验收通过。** 在 10:16:11 重建的 v0.1 jar 上，用 18081/18082 与 `target/qa-state-*` 两个隔离实例，按契约与 API 规范完成了任务要求的 18 组 HTTP 检查，全部 PASS；附加的缺 image、非法 maxEntries、1:1 无票/未知票、不可解码图、非法阈值、404、列表与状态检查也全部符合预期；未发现阻塞性缺陷。自动测试方面引用 Lead 的 59/59、0 failures / 0 errors / 0 skipped。

上述 §6 的 3 个低优先级偏差建议顺手修复，容量/恢复/隐私风险属于上线前 blocker，不影响本次原型验收；**本验收不代表可用于真实放行**（livenessChecked=false、阈值未标定、无鉴权）。
