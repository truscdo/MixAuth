package io.github.truscdo.mixauth;

import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;

/**
 * MixAuth 统一日志工厂。
 * <p>
 * 强制使用显式模块或类命名，避免字节码注入（Mixin）场景下因栈回溯导致 Logger 身份漂移到宿主类名。
 */
public final class LogUtil {
    public static final String NAMESPACE = "io.github.truscdo.mixauth";
    private static final AuthLogger AUDIT_LOGGER = getLogger("audit");

    private LogUtil() {
    }

    /**
     * 仅在启用 {@code logging.audit_login} 且日志级别允许 {@code INFO} 时记录单条认证放行摘要。
     */
    public static void auditLogin(String username, String details) {
        if (AuthLogSettings.isAuditLogin()) {
            AUDIT_LOGGER.info("Authenticated {} ({})", username, details);
        }
    }

    /**
     * 将异常压缩为适合单行 WARN 输出的类型与摘要文本。
     */
    public static String summarizeThrowable(Throwable throwable) {
        if (throwable == null) {
            return "unknown";
        }
        String typeName = throwable.getClass().getSimpleName();
        String message = throwable.getMessage();
        return (message == null || message.isBlank()) ? typeName : typeName + ": " + message;
    }

    /**
     * 为指定类创建受 MixAuth 等级策略控制的 {@link AuthLogger}。
     */
    public static AuthLogger getLogger(Class<?> owner) {
        Objects.requireNonNull(owner, "owner");
        return new AuthLogger(LoggerFactory.getLogger(owner));
    }

    /**
     * 为指定模块名创建 {@link AuthLogger}，自动统一归入 {@value #NAMESPACE} 命名空间。
     */
    public static AuthLogger getLogger(String module) {
        return new AuthLogger(LoggerFactory.getLogger(resolveLoggerName(module)));
    }

    /**
     * 创建默认 30 秒时间窗口的节流日志辅助实例。
     */
    public static RateLimitedLog rateLimited() {
        return new RateLimitedLog();
    }

    /**
     * 创建自定义时间窗口的节流日志辅助实例。
     */
    public static RateLimitedLog rateLimited(Duration window) {
        return new RateLimitedLog(window);
    }

    static String resolveLoggerName(String module) {
        if (module == null || module.isBlank()) {
            throw new IllegalArgumentException("module must not be blank");
        }
        String trimmed = module.trim();
        if (trimmed.equals(NAMESPACE) || trimmed.startsWith(NAMESPACE + ".")) {
            return trimmed;
        }
        while (trimmed.startsWith(".")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("module must not be blank");
        }
        return NAMESPACE + "." + trimmed;
    }
}
