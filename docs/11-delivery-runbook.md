# 11 — 交付、启动与维护手册（低使用成本）

> 目标：一条命令完成首次环境准备 + 构建 + 启动；后续维护也只需一条命令。  
> 没有削减任何已有功能/质量：OFIQ 1.0.3 仍是默认质量门禁，1:1 / 1:N / AUTO、后台切换、审计、演示 UI 全部保留。

## 0. 三句话上手

1. 把仓库放到任意目录（Windows 10/11 x64），双击 start.cmd，或在仓库根目录运行 start.cmd。
2. 首次运行会自动准备 JDK 21、Maven wrapper、人脸模型和 OFIQ 1.0.3 运行时；装好后自动打包并启动。
3. 浏览器打开 http://localhost:8080；服务窗口按 Ctrl+C 停止。

首次运行需要联网，会下载约 1.3GB（见 §2）；之后同样的命令只做快速检查和增量构建，不再下载。

## 1. 入口命令

    start.cmd                  :: 默认：bootstrap -> build -> run (端口来自 application.yml server.port)
    start.cmd test             :: bootstrap -> 跑测试（默认跳过真实 OFIQ 集成，81 个测试）
    start.cmd build            :: bootstrap -> 打包，不启动
    start.cmd bootstrap        :: 只准备运行环境（JDK/模型/OFIQ）
    start.cmd run [args]       :: 默认模式，[args] 透传给 Spring Boot
    start.cmd --help

- start.cmd 可以在任何当前目录里被调用（内部会 pushd 到项目根）。
- scripts\build.cmd test / scripts\build.cmd -q -DskipTests package 仍可用于开发。
- scripts\run.cmd [args] 只启动（要求已经有 jar 和环境）。
- 常用环境变量：PORT（只有显式设置时才覆盖 application.yml 的 server.port；不设即用 yml）、APP_STATE_FILE（默认 ./data/state.json）、APP_QUALITY_PROVIDER=heuristic（临时切回旧门禁）、OFIQ_INTEGRATION=true（运行真实 OFIQ 集成测试）、SCENIC_JAVA_HOME（用自定义 JDK 目录）。

## 2. 首次运行自动做的事（bootstrap）

scripts\bootstrap.ps1 是幂等的 PowerShell 5.1 脚本，只写项目目录内，不需要管理员权限：

| 资源 | 位置 | 来源 |
|---|---|---|
| JDK 21 | .runtime\jdk | https://aka.ms/download-jdk/microsoft-jdk-21-windows-x64.zip (Microsoft OpenJDK 21.0.13.1, ~202MB zip) |
| YuNet + SFace 模型 | models\ | opencv_zoo (media.githubusercontent.com)，约 39MB |
| OFIQ 1.0.3 runtime | ofiq\win64, ofiq\data\models, ofiq\data\ofiq_config.jaxn | eu-LISA OFIQ-PrecompiledBinaries.zip，约 1.045GB zip |
| Maven 3.9.9 | .runtime\maven-home\wrapper\dists | Maven Wrapper（mvnw.cmd），无需手工装 Maven |
| 临时目录 / native cache | .runtime\tmp、.javacpp-cache | 由 scripts 设置，不写 C 盘 |

- 已有资源会跳过；第二次运行 bootstrap.ps1 不再下载。
- 用 -Force 可强制重下/重解压。
- 离线/已有压缩包：powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -JdkZip <jdk.zip> -OfiqZip <OFIQ-PrecompiledBinaries.zip>；或 start.cmd bootstrap -JdkZip <zip>。
- 首次下载/解压时间取决于网络；如果中断后重跑，已完成文件会复用。
- 默认应用只监听 127.0.0.1（原型无鉴权，避免暴露到局域网）；如需局域网演示，启动前 set SERVER_ADDRESS=0.0.0.0（只在可信网络）。

## 3. 常用维护操作

| 场景 | 操作 |
|---|---|
| 更新代码 | git pull 后再次运行 start.cmd（会增量构建；bootstrap 检查缺失资源） |
| 跑测试 | start.cmd test；结果在 target\surefire-reports\ |
| 跑当前全量测试（含 2 次真实 OFIQ） | set OFIQ_INTEGRATION=true 然后 scripts\build.cmd test（约 44s） |
| 换端口 | set PORT=8090 然后 start.cmd |
| 临时回到启发式质量门禁 | set APP_QUALITY_PROVIDER=heuristic 然后 start.cmd（功能/接口不变，只是质量 provider 切换） |
| 查看健康状态 | curl http://localhost:8080/api/health |
| 清空本机演示状态 | 停服后删除 data\state.json（会丢失建档/记录，请先备份） |
| 重下/重装资源 | powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bootstrap.ps1 -Force |
| 日志 | 默认输出到当前控制台；start.cmd > run.log 2>&1 可落盘（*.log 已 gitignore） |

## 4. 配置速查

- 质量 provider 默认 ofiq：app.quality.provider（application.yml）；Java 类默认是 heuristic（仅为了单元测试不加载 OFIQ）。
- OFIQ 阈值在 application.yml 的 app.quality.ofiq.*：enrollment-min-unified-score=50、capture-min-unified-score=40、enrollment-min-inter-eye-distance=50、capture-min-inter-eye-distance=30；SingleFacePresent.scalar==100 固定。都是未标定占位值。
- 旧启发式 hard gate 阈值在 app.quality.enrollment.* / app.quality.capture.*，仍参与 passed。
- 匹配/决策阈值在运行时 GateConfig 的 Thresholds.defaults() 初值，用 PUT /api/admin/config 修改并持久化（1:1/1:N 单独阈值）。
- OFIQ 的 home、timeout-ms、policy-version 也在 app.quality.ofiq.*。
- **端口单一来源：application.yml 的 server.port（当前 8080）。脚本不再设置默认 8080；只有显式设置 PORT 时 run.cmd 才追加 --server.port=%PORT% 覆盖。**
- 管理界面的模式切换（1:1/1:N/AUTO）与审计属于既有功能，不受 bootstrap 影响。

## 5. 工程化与验证

- Maven Wrapper (mvnw.cmd / mvnw) 固定 Maven 3.9.9，不依赖本机 Maven；.mvn/maven.config 的本地仓库是相对的 .m2repo。
- build.cmd/run.cmd 内没有 D:\... 绝对路径；JDK 固定来自 .runtime\jdk（或 SCENIC_JAVA_HOME）。
- .gitignore 排除 .runtime/、.m2repo/、models/、ofiq/、.javacpp-cache/、data/；仓库只含源码、文档、样例和小型截图。
- GitHub Actions：.github/workflows/ci.yml（windows-latest）下载模型并跑默认测试（真实 OFIQ 测试 opt-in，不下载 500MB OFIQ 运行时）。
- 测试：默认 81 tests / 0 fail / 1 skipped；OFIQ_INTEGRATION=true 时 81/0/0；详见 docs/08-acceptance-report.md 与 docs/10-ofiq-integration.md。
- 架构、契约、API、合规仍见 docs/ 00～10；质量阈值与 OFIQ 语义见 docs/09 / docs/10。

## 6. 仍未解决的（与简化无关的原始限制）

- 未接活体检测（livenessChecked=false）；不能用于真实放行。
- OFIQ/启发式阈值未用现场数据标定。
- 每次 OFIQ 质量评估约 6 秒（每次子进程初始化 ~5.5s）；单进程单实例，无并发队列/缓存。
- 无鉴权（默认只监听 loopback）；JSON 文件存储（data/state.json），无高可用/多实例。
