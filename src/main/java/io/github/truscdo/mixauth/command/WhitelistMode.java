package io.github.truscdo.mixauth.command;

import java.util.Locale;

/**
 * `/auth whitelist` 命令显式指定的玩家身份模式。
 */
public enum WhitelistMode {
    ONLINE,
    OFFLINE;

    /**
     * 大小写不敏感解析白名单身份模式；无法识别时返回 {@code null}。
     */
    public static WhitelistMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "ONLINE" -> ONLINE;
            case "OFFLINE" -> OFFLINE;
            default -> null;
        };
    }

    /** 对应既有登录模式的本地化翻译键。 */
    public String localizationKey() {
        return this == ONLINE ? "auth.login_mode.online" : "auth.login_mode.offline";
    }
}

