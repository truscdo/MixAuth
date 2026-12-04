# MixAuth 测试指南

按运行时依赖从轻到重分为三层：**单元测试**（纯 JUnit，跨版本）、**GameTest**（真实服务器内集成）、**真实服务器登录链**（黑盒 E2E，跨版本 + 可选 mock）。各层覆盖不同粒度，共同守住整体质量。

---

## 1. 分层总览

| 层 | 位置 | 运行时依赖 | 版本策略 | 测试目标 |
| --- | --- | --- | --- | --- |
| **① 单元测试** | `src/test/java/.../`（除 `gametest` 包） | 无（编译期引用 MC classpath，运行期不需要） | 版本无关，可跨版本编译运行 | 纯逻辑/无状态单元 |
| **② GameTest** | `src/test/java/.../gametest/` | 完整 MC + NeoForge 运行时 | dev 单版本（1.21.1） | 服务器内事件总线与登录状态机集成 |
| **③ 真实服务器登录链** | `src/integrationTest` + `matrix-it.bat` | 真实服务器 + MCProtocolLib 纯 Java 客户端 | 跨 7 版本 + mock（在线预检） | 完整登录链黑盒 E2E |

---

## 2. 层①：单元测试

对不依赖 Minecraft 运行时的**纯逻辑、无状态**组件做单元测试，作为日常改动后的快速回归。

### 单元测试覆盖范围

- **密码处理**：BCrypt 往返、盐随机性、cost 编码、fail-closed（含超 72 字节不抛异常拒绝）、UTF-8 多字节及组合 Emoji 密码往返。
- **策略校验**：Unicode 码点长度边界、BCrypt 72 字节互斥报错（`TOO_LONG` / `TOO_MANY_BYTES`）、黑名单命中。
- **用户名与密码过滤器**：`UsernameFilter`（原版 `StringUtil.isValidPlayerName` ASCII 校验、Unicode UTF-16 长度与不可见/控制/`§`/格式字符拦截、`ALLOW`/`LEGACY_ONLY`/`BLOCK` 三态策略）与 `PasswordCharacterFilter`（`0x00`–`0x80` ASCII 边界、非 ASCII 拒绝与非法字符优先级）。
- **命令解析与目标补全**：`PasswordCommandParser` 单/双密码解析、ASCII/Unicode 模式与三态策略路由、全角空格/零宽/双向控制符/孤立代理项/`§`/CGJ/非字符拒绝及 ZWJ 放行；`PlayerTargetResolver` 前导引号剥离与自动转义建议。
- **多语言一致性**：5 套语言文件（`zh_cn`/`en_us`/`es_es`/`pt_br`/`ru_ru`）键集合、非空及 `%s` 占位符数量一致性。
- **缓存与密钥**：内存占用估算、RSA 密钥对预生成缓存（补货、阻塞、互不相同）。
- **离线 UUID 检测**：标准/PCL/正版 UUID 及边界输入。
- **profile 解析与预检查限流回退**：字段回退、非法结构兜底、`parseUndashedUuid`（含 1.21.11 不可变 properties 回归）；`MojangClientRateLimitFallbackTest` 覆盖开关关闭/开启、前置校验优先、`Retry-After` / 指数退避与单调时钟边界、冷却期异步短路、到期单飞半开探测及热重载重置。

### 单元测试运行方式

```bat
gradlew.bat test                                    REM dev 1.21.1 全量
gradlew.bat test --tests "io.github.truscdo.mixauth.validation.MojangProfileParserTest"
gradlew.bat test -Pminecraft_version=1.21.11 -Pneo_version=21.11.45   REM 跨版本
```

- 跨版本时**两个 `-P` 必须同时传**（源集与 classpath 才能匹配），否则编译错。
- 报告：`build/reports/tests/test/index.html`。

---

## 3. 层②：GameTest

在真实 Minecraft 服务器内（`gameTestServer`）验证登录链的事件驱动逻辑：进服路由、认证/注册流程、未登录隔离、缓存与 DB 一致性等运行时交互。

### 机制

- 由测试专用 mod `mixauth_tests` 承载，仅 test 源集编译，不污染生产代码。
- 用 `@TestHolder` + `@GameTest` + `@EmptyTemplate` 声明用例；基类 `AuthGameTestBase` 封装 mock 玩家（触发真实 `PlayerLoggedInEvent`）、假 IP、模式预置、断言与命令。
- 独立运行目录 `run-gametest/`（git 忽略），配置来自 `gametest-template/`，由 `syncGameTestTemplate` 自动同步。

### GameTest覆盖范围

- **冒烟**：testframework 加载与测试执行链路。
- **进服路由**：未注册 / OFFLINE→REGISTER / 信任窗口免密 / ONLINE 放行等分支。
- **注册与登录**：成功/失败（含 Unicode/符号/Emoji 密码、空参及单尾随空格、非法字符与 72 字节超限）、格式错不扣重试次数、达上限临时封禁、改密/设密、漏写目标玩家防明文回显及引号目标 Tab 补全。
- **信任窗口**：UUID+IP 窗口内免密直进、窗外回退密码登录。
- **待认证隔离**：旁观者模式、失明、位置锁定、聊天/命令/交互拦截、登出清理。
- **状态机与缓存一致性**：状态迁移、关键/非关键写双通道一致、清表路径。

### GameTest运行方式

```bat
gradlew.bat runGameTestServer
```

- 结果 dump 在 `run-gametest/logs/tests/`（`SUMMARY_DUMP`）；也可游戏内 `/tests` 启停。

### 注意事项

- 新增用例首跑可能因 `TEST_STORE` 欢迎消息顶掉末条消息而失败 → 用 `assertAnyMessage` 或重跑确认。
- H2 DB 跨运行持久化，信任记录残留会触发免密直进 → 用例开头 `resetPlayerData(uuid)`；信任用例用独立假 IP。
- `gameTestServer` 默认 CREATIVE → 断言恢复模式用「≠ SPECTATOR」而非「= SURVIVAL」。
- 偶发 JVM 崩溃（`Chunk::new` malloc 失败）属环境内存压力，重跑即可。

---

## 4. 层③：真实服务器登录链

用**真实服务器 + MCProtocolLib 纯 Java 无头客户端**做黑盒 E2E，覆盖 GameTest 触达不到的联网分支与多版本适配，作为「登录链/适配器不崩」的守门。由 JUnit 5 驱动（独立源集 `src/integrationTest`），基类 `LoginChainITBase`（`PER_CLASS` + `SharedLoginServerExtension`）在套件级共享管理 mock、服务器与客户端会话生命周期，逐场景做客户端/服务器双通道断言。

- **离线注册/登录链**（`OfflineChainIT`，`@Tag offline`，6 次客户端连接按序执行）：mock 的 Mojang profile 预检固定返回 404，然后验证注册提示 → `/register` 自动登录 → 重进 `/login` → 正确密码放行 → 连续错误密码 → 达上限临时封禁断线 → 封禁中重进被拒 → 独立玩家使用 Unicode/符号/Emoji 密码注册与重进登录。
- **在线预检与在线握手**（`OnlinePrefetchIT` / `OnlineHandshakePendingIT` / `RateLimitFallbackIT`，`@Tag online`）：本地 mock 覆盖 Mojang / Yggdrasil URL，验证显式关闭 `fallback_on_rate_limit=false` 时 profile 查询返回 **429（限流）** / **畸形响应（解析失败）** 的严格断开表现、正常在线加密握手入服及 **hasJoined 500** 断线行为；`RateLimitFallbackIT` 验证开启 `fallback_on_rate_limit=true`（默认开启，测试将 `rate_limit_cooldown_seconds` 设为 `4`）时标准离线 UUID 免检入服、随机 UUID 离线玩家触发 429 回退正版握手拒登、冷却期内短路不发 HTTP 请求、冷却到期探针恢复后离线注册以及限流期间正版首登成功。

### 真实服务器运行方式

```bat
matrix-it.bat                          REM 默认两层全跑，全 7 版本（1.21.1/1.21.5/1.21.8/1.21.11/26.1.2/26.2/26.3）
matrix-it.bat -j 2                     REM 2 并发跑完所有 7 个版本（日志输出到 build/mc-<ver>/matrix-it.log）
matrix-it.bat --online                 REM 仅在线预检
matrix-it.bat --offline                REM 仅离线链
matrix-it.bat 1.21.5                   REM 单版本
matrix-it.bat 1.21.5 --online --tests "*OnlinePrefetchIT.prefetch429RateLimited"   REM 单场景
REM 等价直连（按层给 -Plct.layer=online|offline|all）：
gradlew.bat integrationTest -Plct.layer=online -Pminecraft_version=1.21.5 ^
    -Pneo_version=21.5.98 -Pparchment_minecraft_version=1.21.5 ^
    -Pparchment_mappings_version=2025.06.15 -Pminecraft_version_range="[1.21.5]" --tests "*OnlinePrefetchIT.prefetch429RateLimited"
```

### 说明

- **版本隔离与缓存复用**：`matrix-it.bat` / `matrix-it.sh` / `matrix-build.bat` 自动开启 `-PversionedBuildDir=true` 与 `--project-cache-dir .gradle/project-cache/mc-<ver>`，将各版本产物隔离在 `build/mc-<ver>/` 下，切版或复跑可直接命中 `UP-TO-DATE`。
- **套件级共享服务端**：Gradle 在每个版本开始时执行 `prepareServerRun/classes/createServerLaunchScript`；JUnit 扩展 `SharedLoginServerExtension` 在首个有效测试类启动一次 mock + 服务器（devlaunch 直启，注入 mock URL 与 `-Dfml.modFolders`），配置签名一致（`useMock` / `trusted` / `fallbackOnRateLimit` / `rateLimitCooldownSeconds`）的后续测试类直接复用同一进程；全部测试类结束后由 Root Store 自动 RCON 停服（超时采集 jstack 并强杀兜底）并**统一归档 1 份**日志。
- **动态端口与 JDK 解析**：默认通过本地空闲端口动态分配游戏 / RCON / mock 端口（避免 `-j N` 多版本并发冲突），支持 `SPORT` / `RCON_PORT` / `MOCK_PORT` / `RCON_PW` 环境变量显式覆盖；`LctConfig` 优先使用当前测试 JVM 的 `java.home`（自动透传 Gradle Toolchain），其次回退 `JAVA_HOME`。
- **无外部客户端依赖**：客户端由 `org.geysermc.mcprotocollib:protocol` 在测试进程内直接驱动，不依赖外置二进制。
- 报告与归档：矩阵脚本运行时位于 `build/mc-<ver>/reports/integrationTest/`（HTML）与 `build/mc-<ver>/test-results/integrationTest/`（XML），套件结束统一归档位于 `build/mc-<ver>/reports/integrationTest/artifacts/shared-server/`（直接跑 `./gradlew integrationTest` 且未传 `-PversionedBuildDir=true` 时位于 `build/` 对应目录）。
- 统一入口为 `matrix-it.bat` / `matrix-it.sh`（支持 `-j N` / `--parallel [N]` 并发调度）。

---

## 5. 版本矩阵

| MC 版本 | `-Pminecraft_version` | `-Pneo_version` |
| --- | --- | --- |
| 1.21.1（dev） | `1.21.1` | `21.1.1` |
| 1.21.5 | `1.21.5` | `21.5.98` |
| 1.21.8 | `1.21.8` | `21.8.54` |
| 1.21.11 | `1.21.11` | `21.11.45` |
| 26.1.2 | `26.1.2` | `26.1.2.71` |
| 26.2 | `26.2` | `26.2.0.57` |
| 26.3 | `26.3` | `26.3.0.6-beta` |

> 26.1 起无需 Parchment（官方参数名可用），`-Pparchment_*` 传占位符 `-`；
> 各版本的 JDK 主版本由 `version-matrix.txt` 第 6 列（`java`）指定，需 JDK 25 的版本由 `matrix-it.*` / `matrix-build.*` 自动解析：
> `JDK25_HOME` 环境变量优先，其次 `JAVA_HOME`（须为 25），再自动探测常见安装位置。
> 版本矩阵以根目录 `version-matrix.txt` 为单一数据源（`matrix-build.bat` / `matrix-build.sh` / `matrix-it.bat` / `matrix-it.sh` / `LctConfig.java` / `.github/workflows/release.yml` 均从此读取）。

---

## 6. 推荐工作流

1. 日常改动：`gradlew.bat test` 快速回归。
2. 涉及版本适配：跨版本 JUnit，如 `gradlew.bat test -Pminecraft_version=1.21.11 -Pneo_version=21.11.45`。
3. 涉及登录链/事件总线/隔离：`gradlew.bat runGameTestServer`。
4. 涉及适配器：离线链 `matrix-it.bat 1.21.5 --offline`；在线预检 `matrix-it.bat 1.21.5 --online`。
