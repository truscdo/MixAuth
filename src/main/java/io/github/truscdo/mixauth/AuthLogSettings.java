package io.github.truscdo.mixauth;

import java.util.Objects;

/**
 * 纯 Java 日志运行期设置快照。
 * <p>
 * 严禁引用 {@link AuthServerConfig} 或任何 Minecraft/NeoForge 类，以保证纯 JUnit 单元测试
 * 可在不加载游戏运行时的情况下安全初始化各业务类中的静态 Logger。
 */
public final class AuthLogSettings {
    public static final String LOG_LEVEL_PROPERTY = "mixauth.log_level";

    private static volatile AuthLogLevel level = resolveInitialLevel();
    private static volatile boolean debugToInfo;
    private static volatile boolean auditLogin = true;

    private AuthLogSettings() {
    }

    private static AuthLogLevel resolveInitialLevel() {
        return AuthLogLevel.parse(System.getProperty(LOG_LEVEL_PROPERTY), AuthLogLevel.INFO);
    }

    public static AuthLogLevel level() {
        return level;
    }

    public static boolean isDebugToInfo() {
        return debugToInfo;
    }

    public static boolean isAuditLogin() {
        return auditLogin;
    }

    public static boolean isEnabled(AuthLogLevel messageLevel) {
        return level.allows(messageLevel);
    }

    /**
     * 读取 JVM 系统属性 {@code -Dmixauth.log_level} 的显式覆盖值；未设置或非法时返回 {@code null}。
     */
    public static AuthLogLevel systemPropertyLevelOverride() {
        return AuthLogLevel.parseOrNull(System.getProperty(LOG_LEVEL_PROPERTY));
    }

    /**
     * 显式写入日志配置快照（供测试或底层直接配置使用）。
     */
    public static void configure(AuthLogLevel newLevel, boolean newDebugToInfo, boolean newAuditLogin) {
        level = Objects.requireNonNull(newLevel, "newLevel");
        debugToInfo = newDebugToInfo;
        auditLogin = newAuditLogin;
    }

    /**
     * 同步服务端 TOML 配置到运行时快照；若存在合法 {@code -Dmixauth.log_level} 则保留系统属性覆盖。
     */
    public static void applyConfig(AuthLogLevel configLevel, boolean newDebugToInfo, boolean newAuditLogin) {
        Objects.requireNonNull(configLevel, "configLevel");
        AuthLogLevel override = systemPropertyLevelOverride();
        configure(override != null ? override : configLevel, newDebugToInfo, newAuditLogin);
    }

    /**
     * 重新从系统属性恢复默认快照，主要供单元测试清理上下文。
     */
    public static void resetFromSystemProperties() {
        level = resolveInitialLevel();
        debugToInfo = false;
        auditLogin = true;
    }
}
