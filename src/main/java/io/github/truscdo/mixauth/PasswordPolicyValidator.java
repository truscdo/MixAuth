package io.github.truscdo.mixauth;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 离线密码策略校验：长度按 Unicode 码点计算，另外强制 BCrypt 的 72 UTF-8 字节上限，并检查黑名单。
 */
public final class PasswordPolicyValidator {

    public enum Error {
        /** 码点数小于最小长度。 */
        TOO_SHORT,
        /** 码点数大于最大长度（优先于 {@link #TOO_MANY_BYTES}，二者互斥）。 */
        TOO_LONG,
        /** 码点数合法但 UTF-8 编码超过 {@link PasswordHasher#MAX_INPUT_BYTES} 字节（多字节字符、Emoji 等）。 */
        TOO_MANY_BYTES,
        /** 命中弱密码黑名单（大小写不敏感）。 */
        BLACKLISTED;
    }

    public record ValidationResult(boolean valid, List<Error> errors) {
    }

    private PasswordPolicyValidator() {
    }

    public static ValidationResult validate(String password) {
        return validate(password, AuthServerConfig.minPasswordLength(), AuthServerConfig.maxPasswordLength());
    }

    /**
     * 带显式长度参数的校验重载，便于在无 Minecraft 环境的单元测试中直接调用。
     *
     * @param password  待校验密码（非空，应为已经 {@code PasswordCommandParser} NFC 规范化的值）
     * @param minLength 最小 Unicode 字符长度
     * @param maxLength 最大 Unicode 字符长度
     */
    public static ValidationResult validate(String password, int minLength, int maxLength) {
        List<Error> errors = new ArrayList<>(4);
        int codePointCount = password.codePointCount(0, password.length());

        if (codePointCount < minLength) {
            errors.add(Error.TOO_SHORT);
        }

        // 字符长度与 BCrypt 72 UTF-8 字节上限拆分互斥报告，避免多字节密码同时触发两条重复超限提示。
        int byteLength = password.getBytes(StandardCharsets.UTF_8).length;
        if (codePointCount > maxLength) {
            errors.add(Error.TOO_LONG);
        } else if (byteLength > PasswordHasher.MAX_INPUT_BYTES) {
            errors.add(Error.TOO_MANY_BYTES);
        }

        if (PasswordBlacklistLoader.isBlacklisted(password)) {
            errors.add(Error.BLACKLISTED);
        }

        return new ValidationResult(errors.isEmpty(), errors);
    }
}
