// ============================================================================
// 运行目录（run-login/<mc>/）的准备与常用路径访问器。
// 每个版本使用独立的运行目录，由 LctConfig.RUN_DIR 保证隔离。
// ============================================================================
package io.github.truscdo.mixauth.loginchain;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LoginChainRunDir {

    public static final int TRUSTED_HOURS = 24;

    private LoginChainRunDir() {
    }

    public static Path runDir() {
        return LctConfig.RUN_DIR;
    }

    public static Path serverLog() {
        return runDir().resolve("logs/latest.log");
    }

    public static Path serverOut() {
        return runDir().resolve("logs/" + LctConfig.MC + "-stdout.log");
    }

    public static Path clientBase() {
        return runDir().resolve("client-test");
    }

    public static Path mockLog() {
        return LctConfig.MOCK_LOG;
    }

    public static void prepare(boolean trusted) throws IOException {
        prepare(trusted, true, 30);
    }

    public static void prepare(boolean trusted, boolean fallbackOnRateLimit, int rateLimitCooldownSeconds)
            throws IOException {
        prepare(trusted, fallbackOnRateLimit, rateLimitCooldownSeconds, false);
    }

    public static void prepare(
            boolean trusted,
            boolean fallbackOnRateLimit,
            int rateLimitCooldownSeconds,
            boolean preventProxyConnections)
            throws IOException {
        Path rd = runDir();
        Processes.log("=== prepare run dir: " + rd + " ===");
        Files.createDirectories(rd.resolve("config"));
        Files.createDirectories(rd.resolve("logs"));
        Processes.deleteRecursive(rd.resolve("mixauth"));
        Processes.deleteRecursive(clientBase());
        Files.createDirectories(clientBase());

        Files.deleteIfExists(serverOut());
        Files.deleteIfExists(mockLog());

        Path cfg = LctConfig.PROJECT.resolve("templates");
        Files.copy(cfg.resolve("eula.txt"), rd.resolve("eula.txt"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cfg.resolve("server.properties"), rd.resolve("server.properties"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.copy(cfg.resolve("mixauth-server.toml"), rd.resolve("config/mixauth-server.toml"),
                StandardCopyOption.REPLACE_EXISTING);

        // 追加动态端口、在线模式、RCON 与测试期间降噪/提速参数到 server.properties（追加在后，键重复时后写入的值生效）。
        String props = String.join(System.lineSeparator(),
                "server-port=" + LctConfig.SPORT,
                "online-mode=false",
                "prevent-proxy-connections=" + preventProxyConnections,
                "enforce-secure-profile=false",
                "enable-rcon=true",
                "rcon.port=" + LctConfig.RCON_PORT,
                "rcon.password=" + LctConfig.RCON_PW,
                "sync-chunk-writes=false",
                "spawn-animals=false",
                "spawn-monsters=false",
                "spawn-npcs=false",
                "max-players=10") + System.lineSeparator();
        Files.writeString(rd.resolve("server.properties"), props, StandardCharsets.ISO_8859_1,
                StandardOpenOption.APPEND);

        // 按需改写 mixauth-server.toml 中的信任窗口与 429 限流回退配置（保留原有缩进，避免引入 TOML 依赖）。
        int tw = trusted ? TRUSTED_HOURS : 0;
        Path toml = rd.resolve("config/mixauth-server.toml");
        String content = Files.readString(toml, StandardCharsets.UTF_8);
        content = replaceRequiredTomlSetting(
                content,
                "(?m)^([ \\t]*)trusted_login_window_hours\\s*=\\s*\\d+",
                "$1trusted_login_window_hours = " + tw,
                "trusted_login_window_hours");
        content = replaceRequiredTomlSetting(
                content,
                "(?m)^([ \\t]*)fallback_on_rate_limit\\s*=\\s*(?:true|false)",
                "$1fallback_on_rate_limit = " + fallbackOnRateLimit,
                "fallback_on_rate_limit");
        content = replaceRequiredTomlSetting(
                content,
                "(?m)^([ \\t]*)rate_limit_cooldown_seconds\\s*=\\s*\\d+",
                "$1rate_limit_cooldown_seconds = " + rateLimitCooldownSeconds,
                "rate_limit_cooldown_seconds");
        content = replaceRequiredTomlSetting(
                content,
                "(?m)^([ \\t]*)level\\s*=\\s*\"[^\"]+\"",
                "$1level = \"DEBUG\"",
                "logging.level");
        content = replaceRequiredTomlSetting(
                content,
                "(?m)^([ \\t]*)debug_to_info\\s*=\\s*(?:true|false)",
                "$1debug_to_info = true",
                "logging.debug_to_info");
        Files.writeString(toml, content, StandardCharsets.UTF_8);

        Files.deleteIfExists(serverLog());
        Processes.log("  run dir ready");
    }

    private static String replaceRequiredTomlSetting(
            String content,
            String regex,
            String replacement,
            String keyName) {
        Matcher matcher = Pattern.compile(regex).matcher(content);
        if (!matcher.find()) {
            throw new IllegalStateException("Missing expected TOML key in template: " + keyName);
        }
        return matcher.replaceFirst(replacement);
    }
}
