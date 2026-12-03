package io.github.truscdo.mixauth.command;

import io.github.truscdo.mixauth.UnicodePolicy;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/**
 * 纯 Java 密码命令参数解析器（无 Minecraft 依赖，可在 JUnit 中直接测试）。
 *
 * <p>
 * 仅以 ASCII 半角空格 {@code ' '}（U+0020）裁剪首尾并分段；对所有输入均不抛出异常，
 * 且失败结果不携带任何原始明文，防止错误路径泄露密码。
 * </p>
 */
public final class PasswordCommandParser {
    private static final char ASCII_SPACE = ' ';

    public enum FailureReason {
        EMPTY,
        ILLEGAL_CHARACTER,
        NON_ASCII_NOT_ALLOWED,
        INVALID_SEGMENT_COUNT
    }

    public sealed interface SingleResult permits SingleResult.Success, SingleResult.Failure {
        record Success(String password) implements SingleResult {
        }

        record Failure(FailureReason reason) implements SingleResult {
        }
    }

    public sealed interface PairResult permits PairResult.Success, PairResult.Failure {
        record Success(String password, String confirmPassword) implements PairResult {
        }

        record Failure(FailureReason reason) implements PairResult {
        }
    }

    private PasswordCommandParser() {
    }

    /**
     * 解析单密码参数（如 {@code /login <password>}，默认允许 Unicode 密码）。
     */
    public static SingleResult parseSingle(String rawInput) {
        return parseSingle(rawInput, true);
    }

    /**
     * 解析单密码参数，并按 {@code allowUnicode} 选择 Unicode 或仅可见 ASCII 字符过滤器。
     */
    public static SingleResult parseSingle(String rawInput, boolean allowUnicode) {
        String trimmed = normalize(trimAsciiSpaces(rawInput));
        if (trimmed.isEmpty()) {
            return new SingleResult.Failure(FailureReason.EMPTY);
        }
        FailureReason charFailure = checkCharacters(trimmed, allowUnicode);
        if (charFailure != null) {
            return new SingleResult.Failure(charFailure);
        }
        List<String> segments = splitByAsciiSpaces(trimmed);
        if (segments.size() != 1) {
            return new SingleResult.Failure(FailureReason.INVALID_SEGMENT_COUNT);
        }
        return new SingleResult.Success(segments.get(0));
    }

    /**
     * 解析双密码参数（如 {@code /register}、{@code /auth changepassword}、{@code /auth setpassword}，默认允许 Unicode 密码）。
     */
    public static PairResult parsePair(String rawInput) {
        return parsePair(rawInput, true);
    }

    /**
     * 解析双密码参数，并按 {@code allowUnicode} 选择 Unicode 或仅可见 ASCII 字符过滤器。
     */
    public static PairResult parsePair(String rawInput, boolean allowUnicode) {
        String trimmed = normalize(trimAsciiSpaces(rawInput));
        if (trimmed.isEmpty()) {
            return new PairResult.Failure(FailureReason.EMPTY);
        }
        FailureReason charFailure = checkCharacters(trimmed, allowUnicode);
        if (charFailure != null) {
            return new PairResult.Failure(charFailure);
        }
        List<String> segments = splitByAsciiSpaces(trimmed);
        if (segments.size() != 2) {
            return new PairResult.Failure(FailureReason.INVALID_SEGMENT_COUNT);
        }
        return new PairResult.Success(segments.get(0), segments.get(1));
    }

    /**
     * 判断策略在 {@code /login} 场景是否允许 Unicode 密码（{@code ALLOW} 与 {@code LEGACY_ONLY} 允许，{@code BLOCK} 禁止）。
     */
    public static boolean allowsUnicodeForLogin(UnicodePolicy policy) {
        return policy != UnicodePolicy.BLOCK;
    }

    /**
     * 判断策略在创建或修改密码场景是否允许 Unicode 密码（仅 {@code ALLOW} 允许）。
     */
    public static boolean allowsUnicodeForNewPassword(UnicodePolicy policy) {
        return policy == null || policy == UnicodePolicy.ALLOW;
    }

    /**
     * 逐码点检查输入中是否包含禁止用于密码的字符（忽略作为参数分隔符的 ASCII 半角空格 U+0020）。
     */
    public static boolean containsIllegalCharacter(String input) {
        return PasswordCharacterFilter.check(input, true) == PasswordCharacterFilter.CheckResult.ILLEGAL_CHARACTER;
    }

    private static FailureReason checkCharacters(String input, boolean allowUnicode) {
        return switch (PasswordCharacterFilter.check(input, allowUnicode)) {
            case VALID -> null;
            case ILLEGAL_CHARACTER -> FailureReason.ILLEGAL_CHARACTER;
            case NON_ASCII_NOT_ALLOWED -> FailureReason.NON_ASCII_NOT_ALLOWED;
        };
    }

    /**
     * NFC 规范化，保证同一字符的预组合/分解形式（不同输入法、平台）得到相同的密码字节。
     * 含孤立代理项的非法输入保持原样，交由非法字符检查拒绝。
     */
    private static String normalize(String input) {
        if (input.isEmpty() || Normalizer.isNormalized(input, Normalizer.Form.NFC)) {
            return input;
        }
        return Normalizer.normalize(input, Normalizer.Form.NFC);
    }

    private static String trimAsciiSpaces(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        int start = 0;
        int end = input.length();
        while (start < end && input.charAt(start) == ASCII_SPACE) {
            start++;
        }
        while (end > start && input.charAt(end - 1) == ASCII_SPACE) {
            end--;
        }
        return input.substring(start, end);
    }

    private static List<String> splitByAsciiSpaces(String trimmed) {
        List<String> segments = new ArrayList<>(2);
        int length = trimmed.length();
        int index = 0;
        while (index < length) {
            while (index < length && trimmed.charAt(index) == ASCII_SPACE) {
                index++;
            }
            if (index >= length) {
                break;
            }
            int segmentStart = index;
            while (index < length && trimmed.charAt(index) != ASCII_SPACE) {
                index++;
            }
            segments.add(trimmed.substring(segmentStart, index));
        }
        return segments;
    }
}
