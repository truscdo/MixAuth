package io.github.truscdo.mixauth.command;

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
    private static final char SECTION_SIGN = '\u00A7';
    private static final int ZWJ_CODE_POINT = 0x200D;
    /** Emoji tag 序列（如苏格兰/英格兰旗帜）使用的 TAG 字符范围 U+E0020–U+E007F。 */
    private static final int TAG_FIRST = 0xE0020;
    private static final int TAG_LAST = 0xE007F;

    public enum FailureReason {
        EMPTY,
        ILLEGAL_CHARACTER,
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
     * 解析单密码参数（如 {@code /login <password>}）。
     */
    public static SingleResult parseSingle(String rawInput) {
        String trimmed = normalize(trimAsciiSpaces(rawInput));
        if (trimmed.isEmpty()) {
            return new SingleResult.Failure(FailureReason.EMPTY);
        }
        if (containsIllegalCharacter(trimmed)) {
            return new SingleResult.Failure(FailureReason.ILLEGAL_CHARACTER);
        }
        List<String> segments = splitByAsciiSpaces(trimmed);
        if (segments.size() != 1) {
            return new SingleResult.Failure(FailureReason.INVALID_SEGMENT_COUNT);
        }
        return new SingleResult.Success(segments.get(0));
    }

    /**
     * 解析双密码参数（如 {@code /register}、{@code /auth changepassword}、{@code /auth setpassword}）。
     */
    public static PairResult parsePair(String rawInput) {
        String trimmed = normalize(trimAsciiSpaces(rawInput));
        if (trimmed.isEmpty()) {
            return new PairResult.Failure(FailureReason.EMPTY);
        }
        if (containsIllegalCharacter(trimmed)) {
            return new PairResult.Failure(FailureReason.ILLEGAL_CHARACTER);
        }
        List<String> segments = splitByAsciiSpaces(trimmed);
        if (segments.size() != 2) {
            return new PairResult.Failure(FailureReason.INVALID_SEGMENT_COUNT);
        }
        return new PairResult.Success(segments.get(0), segments.get(1));
    }

    /**
     * 逐码点检查输入中是否包含禁止用于密码的字符（忽略作为参数分隔符的 ASCII 半角空格 U+0020）。
     */
    public static boolean containsIllegalCharacter(String input) {
        if (input == null || input.isEmpty()) {
            return false;
        }
        int length = input.length();
        for (int index = 0; index < length;) {
            int codePoint = input.codePointAt(index);
            index += Character.charCount(codePoint);
            if (codePoint == ASCII_SPACE) {
                continue;
            }
            if (isIllegalPasswordCodePoint(codePoint)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIllegalPasswordCodePoint(int codePoint) {
        if (Character.isWhitespace(codePoint)
                || Character.isSpaceChar(codePoint)
                || Character.isISOControl(codePoint)) {
            return true;
        }
        int type = Character.getType(codePoint);
        if (type == Character.SURROGATE) {
            return true;
        }
        if (codePoint == SECTION_SIGN) {
            return true;
        }
        return type == Character.FORMAT
                && codePoint != ZWJ_CODE_POINT
                && (codePoint < TAG_FIRST || codePoint > TAG_LAST);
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
