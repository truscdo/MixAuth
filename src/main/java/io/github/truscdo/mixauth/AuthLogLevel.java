package io.github.truscdo.mixauth;

import java.util.Locale;

/**
 * MixAuth 模块级日志阈值。
 */
public enum AuthLogLevel {
    OFF(0),
    ERROR(1),
    WARN(2),
    INFO(3),
    DEBUG(4);

    private final int priority;

    AuthLogLevel(int priority) {
        this.priority = priority;
    }

    /**
     * 判断当前阈值是否允许输出指定级别的日志。
     */
    public boolean allows(AuthLogLevel messageLevel) {
        return messageLevel != null
                && messageLevel != OFF
                && this.priority >= messageLevel.priority;
    }

    /**
     * 将字符串解析为日志等级；为空或非法值时返回 {@code null}。
     */
    public static AuthLogLevel parseOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (AuthLogLevel value : values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }
        return null;
    }

    /**
     * 将字符串解析为日志等级；为空或非法值时回退到 {@code fallback}。
     */
    public static AuthLogLevel parse(String raw, AuthLogLevel fallback) {
        AuthLogLevel parsed = parseOrNull(raw);
        if (parsed != null) {
            return parsed;
        }
        return fallback != null ? fallback : INFO;
    }
}
