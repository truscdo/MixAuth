# MixAuth

[English](../../README.md) | 简体中文 | [Español](README.es.md) | [Português (Brasil)](README.pt-br.md) | [Русский](README.ru.md)

为 NeoForge 离线模式服务器提供认证登录能力。

主要功能：

- 在登录握手阶段自动分辨正版和离线玩家。
- 对于正版玩家，使用此 Mod 可以在离线服务器上获得与正版服务器一致的登录体验、账号校验安全性和传输加密。
- 对于离线玩家，提供标准的密码注册与登录功能，未验证时限制移动、拦截交互与聊天并隐藏真实背包，同时提供安全的密码存储、防暴力破解保护以及限时免密登录。

## 运行环境

按游戏版本分别提供适配构建，每个 JAR 仅适配对应的 Minecraft 版本。

| Minecraft | NeoForge | Java |
| --- | --- | --- |
| `1.21.1` | `21.1.1+` | `21+` |
| `1.21.5` | `21.5.74+` | `21+` |
| `1.21.8` | `21.8.9+` | `21+` |
| `1.21.11` | `21.11.42+` | `21+` |
| `26.1.2` | `26.1.2.71+` | `25+` |
| `26.2` | `26.2.0.57+` | `25+` |
| `26.3` | `26.3.0.76+` | `25+` |

## 详细功能介绍

### 1. 玩家模式自动路由

- 玩家首次登录会自动判定属于正版还是离线模式，并记录在已知玩家名单内，这个步骤是在加入服务器时的握手阶段完成的，不会被玩家感知。
- 登录时玩家会按照已知玩家名单路由登录模式，正版玩家会在握手阶段验证，离线玩家会进入服务器注册与登录。
- 管理员可通过 `auth remove <UUID|用户名>` 彻底清除该玩家的所有存储数据（已知名单、离线密码、封禁记录和免密登录记录）。下次加入服务器时将回到首次登录状态。

### 2. 正版玩家登录校验

- 玩家连接服务器时，Mod 会在握手阶段主动发起正版握手与 Mojang 会话校验。
- 如果校验成功，玩家按正版身份进入游戏；如果校验失败，玩家会被拒绝加入服务器，体验与正版服务器一致。
- 登录成功的玩家将会使用正版模式的 UUID 而不是离线服务器自己生成的 UUID，这样依赖正版 UUID 的 mod（例如Figura、FTB Chunks）和正版皮肤都能正常工作。

### 3. 离线玩家注册与密码登录

- 未注册的离线玩家首次进入后，可使用 `register <密码> <确认密码>` 完成注册。
- 已注册的离线玩家可使用 `login <密码>` 登录。
- 已进入游戏的玩家可使用 `auth changepassword <密码> <确认密码>` 修改自己的离线密码。

### 4. 离线玩家免密登录窗口

- 已注册的离线玩家在成功登录后，会记录一次“账号 UUID + IP”的可信登录记录。
- 在配置的时间窗口内，若同一 UUID 继续从同一 IP 登录，可直接跳过密码输入，时间窗口设置为0可以禁止免密登录。
- IP碰撞保护：如果同一 IP 在该时间窗口内关联了多个 UUID，这些 UUID 会失去免密资格，回退为正常密码登录。

### 5. 离线玩家登录状态隔离

离线玩家在完成注册或登录前，会被置于待认证状态。此时 Mod 会：

- 将玩家切换为观察者模式。
- 锁定玩家当前位置并持续施加失明效果。
- 发送空背包视图，隐藏真实背包内容。
- 拦截聊天、攻击、方块交互、容器打开、丢物等操作。
- 只允许使用 `register` 和 `login` 两个认证命令。

### 6. 安全机制

- **BCrypt 加盐哈希存储**：离线密码使用 BCrypt 生成带随机盐的哈希后存入数据库，不保存明文密码。每次生成哈希时使用独立的随机盐，开销因子可配置，默认为 12。
- **密码长度限制**：注册、修改密码和管理员设置密码时，统一检查最小与最大密码长度。
- **密码黑名单**：拒绝使用黑名单中的常见弱密码，匹配时不区分大小写。黑名单文件在首次启动时自动创建，管理员可直接编辑，每行填写一个密码。
- **密码尝试限制与临时封禁**：在单次待登录阶段，密码错误次数达到上限后，会断开连接并临时封禁该账号的离线登录，以限制反复猜测密码。错误次数上限和封禁时长均可配置。
- **登录超时**：已注册的离线玩家必须在规定时间内完成登录，超时后会被断开连接，避免长期停留在待认证状态。
- **免密登录记录失效**：玩家修改离线密码或管理员重置密码后，会清除该玩家已有的可信登录记录，防止旧记录继续用于免密登录。

### 7. 额外的白名单管理命令

在离线模式（`online-mode=false`）下，原版服务端自带的 `/whitelist` 命令存在明显缺陷，导致离线服务器开启白名单后极难维护：

- **默认优先查询 Mojang UUID**：即使服务端处于离线模式，原版 `/whitelist add <玩家名>` 仍会优先通过网络接口向 Mojang 查询正版 UUID（或命中本地 `usercache.json` 缓存）。当离线玩家的名字与任意真实正版账号重名时，原版白名单会错误地写入正版 UUID，结果离线玩家虽被“加入白名单”，入服时仍因离线 UUID 不匹配而被拒绝连接。

MixAuth 提供独立的管理员白名单管理命令 `/auth whitelist`，由管理员显式指定身份模式（`ONLINE` / `OFFLINE`）直接编辑并持久化原版 `whitelist.json`，与原版 `/whitelist on|off|reload` 机制及登录握手流程完全兼容。

## 配置

### 配置文件位置

- 配置文件位于 `config/mixauth-server.toml`。
- NeoForge 会按 `COMMON`（26.3+ 为 `LOCAL`）配置规则从全局 `config/` 目录加载该文件。
- 修改配置后建议重启服务器，使新的认证参数在下一次启动时完整生效。

### 默认配置

```toml
[database]
path = "mixauth/mixauth"

[offline_login]
max_login_attempts = 3
temporary_block_minutes = 5
trusted_login_window_hours = 24
login_timeout_minutes = 5
prompt_interval_seconds = 5
bcrypt_cost = 12
min_password_length = 1
max_password_length = 72
password_blacklist_path = "mixauth/password_blacklist.txt"
unicode_username_policy = "BLOCK"
unicode_password_policy = "ALLOW"

[online_validation]
connect_timeout_seconds = 10
request_timeout_seconds = 10
pending_handshake_ttl_seconds = 120
fallback_on_rate_limit = true
rate_limit_cooldown_seconds = 30

[localization]
default_language = "en_us"
auto_detect_player_language = true

[logging]
level = "INFO"
debug_to_info = false
audit_login = true
```

### 关键配置项说明

| 配置项 | 说明 |
| --- | --- |
| `database.path` | H2 数据库基础路径。相对路径按服务器根目录解析，默认会生成 `mixauth/mixauth.mv.db`。 |
| `offline_login.max_login_attempts` | 单次待登录阶段允许输错密码的最大次数。 |
| `offline_login.temporary_block_minutes` | 达到错误次数上限后的临时封禁时长。 |
| `offline_login.trusted_login_window_hours` | 同 UUID、同 IP 可免密登录的时间窗口。 |
| `offline_login.login_timeout_minutes` | 已注册离线玩家在待登录状态下的超时时间。 |
| `offline_login.prompt_interval_seconds` | 待认证阶段重复提示注册或登录命令的间隔。 |
| `offline_login.bcrypt_cost` | 离线密码哈希使用的 BCrypt 开销因子。 |
| `offline_login.min_password_length` | 最小密码长度（按 Unicode 字符数计算，默认 1，范围 1–72）。超过 72 UTF-8 字节的密码会被 BCrypt 拒绝。 |
| `offline_login.max_password_length` | 最大密码长度（按 Unicode 字符数计算，默认 72，范围 1–72）。超过 72 UTF-8 字节的密码会被 BCrypt 拒绝。 |
| `offline_login.password_blacklist_path` | 外部密码黑名单文件路径。文件格式为每行一个密码，`#` 开头为注释行。文件不存在时首次启动会自动从内置资源创建。相对路径按服务器根目录解析。默认生成 `mixauth/password_blacklist.txt`。 |
| `offline_login.unicode_username_policy` | 非 ASCII（Unicode）离线用户名策略（`ALLOW` / `LEGACY_ONLY` / `BLOCK`，默认 `BLOCK`）。`BLOCK` 仅允许原版可见 ASCII（`StringUtil.isValidPlayerName`）；`LEGACY_ONLY` 仅放行已在 `offline_users` 完成注册且通过 Unicode 安全过滤器的历史用户名；`ALLOW` 允许所有合法的 1–16 UTF-16 码元 Unicode 用户名。注意：用户名不做 NFC 规范化（跨设备/输入法 NFD 与 NFC 差异会生成不同离线 UUID）、原版命令如 `/tp`/`/ban` 需改用 `@a[name="..."]` 或 UUID、且过滤器无法完全杜绝形近字仿冒。 |
| `offline_login.unicode_password_policy` | 非 ASCII（Unicode）离线密码策略（`ALLOW` / `LEGACY_ONLY` / `BLOCK`，默认 `ALLOW`）。`ALLOW` 允许全部命令使用 Unicode 密码；`LEGACY_ONLY` 在 `/register`、`/auth changepassword`、`/auth setpassword` 中仅允许可见 ASCII（`0x21`–`0x7E`），但 `/login` 仍兼容历史 Unicode 密码；`BLOCK` 对 `/login` 也强制仅限可见 ASCII。 |
| `online_validation.connect_timeout_seconds` | 连接 Mojang 服务时的超时时间。 |
| `online_validation.request_timeout_seconds` | 请求 Mojang 服务时的超时时间。 |
| `online_validation.pending_handshake_ttl_seconds` | 登录阶段待完成正版握手的保留时间。 |
| `online_validation.fallback_on_rate_limit` | 当 Mojang 服务遇 HTTP 429 限流时，是否启用回退（默认 `true`）。开启后，本地已确认的离线 UUID 照常进入离线验证，未知 UUID 会直接转入正版握手；关闭（`false`）时遇 429 直接断开。 |
| `online_validation.rate_limit_cooldown_seconds` | 开启 `fallback_on_rate_limit` 且响应未带 `Retry-After` 时，预检查遇 HTTP 429 后的基础冷却秒数（默认 `30`，范围 `0`–`600`）。连续 429 按指数退避至上限 `max(base, 300)` 秒；设为 `0` 关闭冷却缓存。 |
| `localization.default_language` | 默认提示语言，支持 `zh_cn`、`en_us`、`es_es`、`pt_br`、`ru_ru`。 |
| `localization.auto_detect_player_language` | 登录后是否在客户端语言匹配受支持语言时使用对应语言显示提示。 |
| `logging.level` | MixAuth 模块级日志阈值（`OFF` / `ERROR` / `WARN` / `INFO` / `DEBUG`，默认 `INFO`）。低于阈值的日志不会输出；默认 `INFO` 下仅输出启动摘要与异常告警，常规登录流程静默。可通过 JVM 参数 `-Dmixauth.log_level=<LEVEL>` 覆盖。 |
| `logging.debug_to_info` | 当 `logging.level = "DEBUG"` 时，是否将 `DEBUG` 诊断日志附加 `[DEBUG]` 前缀并通过底层 `INFO` 级别输出（默认 `false`），便于无需修改 `log4j2.xml` 直接在控制台和 `latest.log` 排障。 |
| `logging.audit_login` | 是否在玩家最终通过认证进入游戏时输出 1 条精简 `INFO` 审计日志（默认 `true`），记录用户名与认证方式（`ONLINE` 或 `OFFLINE` 的 `password` / `trusted` / `register`）。 |

补充说明：

- 握手阶段无法稳定获得玩家语言，因此这一阶段始终使用 `localization.default_language`。
- 离线玩家的 UUID 强制由服务器基于用户名生成（`OfflinePlayer:<用户名>` 的哈希），保证同一用户每次登录 UUID 一致。
- 修改离线密码或由管理员重置离线密码后，旧的可信登录记录会被清除。
- 当 Mojang 服务接口（Mojang 侧限流约每 IP 每 2 分钟 200 次）触发 HTTP 429 限流且开启 `fallback_on_rate_limit`（默认开启）时，已记录的老玩家与正版玩家均可正常登录；仅部分使用非标准未知 UUID（如随机 UUID）的离线新玩家会被转入正版握手并在验真阶段拒登，且不会写入已知玩家名单，待限流结束后即可正常进入离线模式。

## 命令

### 普通玩家命令

| 命令 | 说明 |
| --- | --- |
| `register <密码> <确认密码>` | 首次注册离线密码；如果玩家已经在线进入游戏但尚未设置离线密码，也可用于创建离线密码。 |
| `login <密码>` | 使用离线密码完成登录。 |
| `auth changepassword <密码> <确认密码>` | 修改自己的离线密码。 |

### 管理员命令

| 命令 | 说明 |
| --- | --- |
| `auth setpassword <UUID\|用户名> <密码> <确认密码>` | 为指定玩家设置或重置离线密码。若用户名包含非 ASCII 字符或空格，请用引号包裹（如 `"中文 玩家"`）；Tab 补全会自动添加引号与转义。 |
| `auth remove <UUID\|用户名>` | 彻底清除指定玩家的所有存储数据（已知名单、离线密码、封禁记录、免密记录）。下次加入服务器时将回到首次登录状态。若用户名包含非 ASCII 字符或空格，请用引号包裹；Tab 补全会自动添加引号与转义。 |
| `auth whitelist add <ONLINE\|OFFLINE> <玩家名>` | 按指定身份模式（正版 `ONLINE` 或离线 `OFFLINE`）将玩家加入原版白名单，绕过原版 `usercache.json` 与正版名抢注冲突。包含非 ASCII 字符的用户名请用英文双引号包裹（如 `"测试玩家"`）。 |
| `auth whitelist remove <ONLINE\|OFFLINE> <UUID\|玩家名>` | 按指定身份模式精准移除原版白名单条目；`ONLINE` 本地未命中时会自动向 Mojang API 查询当前 UUID（适配正版改名）；Tab 补全按模式隔离并自动转义非 ASCII 名称。 |
| `auth whitelist list` | 列出原版白名单全部玩家，并依据标准离线 UUID 标注每条记录属于正版（`ONLINE`）或离线（`OFFLINE`）及其 UUID。 |

## 构建打包

```powershell
./matrix-build.bat
```

Linux / macOS：

```bash
./matrix-build.sh
```

构建产物默认输出到 `dist/`。
