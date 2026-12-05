# MixAuth 测试指南

按运行时依赖从轻到重分为三层：**单元测试**（纯 JUnit，跨版本）、**GameTest**（真实服务器内集成）、**真实服务器登录链**（黑盒 E2E，跨版本 + 可选 mock），各层覆盖不同粒度。

## 1. 测试分层设计

| 层 | 位置 | 运行时依赖 | 版本策略 | 定位与职责 |
| --- | --- | --- | --- | --- |
| **① 单元测试** | `src/test/java/.../`（除 `gametest` 包） | 无（编译期引用 MC classpath，运行期不需要） | 版本无关，可跨版本编译运行 | 纯逻辑与无状态单元，用于日常快速回归 |
| **② GameTest** | `src/test/java/.../gametest/` | 完整 MC + NeoForge 运行时 | dev 单版本（`1.21.1`） | 服务器内事件总线与登录状态机集成 |
| **③ 真实服务器登录链** | `src/integrationTest` + `matrix-it.bat` | 真实服务器 + MCProtocolLib 纯 Java 客户端 | 跨 7 版本 + mock（在线预检） | 完整登录链黑盒 E2E 与多版本适配器守门 |

### 各层设计说明

- **层①（单元测试）**：验证不依赖 Minecraft 运行时的纯逻辑与无状态组件，启动开销最小，适合日常改动后快速回归。跨版本运行需同时传入 `-Pminecraft_version` 与 `-Pneo_version`，非 `1.21.1` 构建会自动排除 `gametest` 包。
- **层②（GameTest）**：在真实 `gameTestServer` 内验证事件总线、进服路由与状态机等服务端交互；由仅在 `test` 源集编译的测试专用 mod `mixauth_tests` 承载，不污染生产代码。
- **层③（真实服务器登录链）**：使用真实服务端进程与进程内 MCProtocolLib 无头客户端做黑盒 E2E，补足 GameTest 无法触达的联网分支（本地 mock 覆盖 Mojang / Yggdrasil）与多版本适配。分为离线链（`--offline`）与在线链（`--online`），由统一入口 `matrix-it.bat` / `matrix-it.sh` 按根目录 [version-matrix.txt](../version-matrix.txt) 调度，套件级共享服务端进程并按版本隔离构建产物。

## 2. 常用命令

### 单元测试（层①）

```bat
REM dev 1.21.1 全量单元测试
gradlew.bat test

REM 运行指定测试类
gradlew.bat test --tests "*MojangProfileParserTest"

REM 跨版本运行（-Pminecraft_version 与 -Pneo_version 须同时传）
gradlew.bat test -Pminecraft_version=1.21.11 -Pneo_version=21.11.42
```

### GameTest（层②）

```bat
REM 启动 dev 服务器执行服务端内集成测试
gradlew.bat runGameTestServer
```

### 真实服务器登录链（层③）

```bat
REM 串行跑全版本、全链（离线 + 在线）
matrix-it.bat

REM 2 并发跑全版本
matrix-it.bat -j 2

REM 跑指定 MC 版本（可附加 --offline 或 --online 仅跑单链）
matrix-it.bat 1.21.5
matrix-it.bat 1.21.5 --offline
```

> POSIX 环境可将上述命令中的 `gradlew.bat` / `matrix-it.bat` 替换为 `./gradlew` / `./matrix-it.sh`。
