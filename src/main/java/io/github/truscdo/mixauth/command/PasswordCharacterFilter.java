package io.github.truscdo.mixauth.command;

/**
 * 独立的纯 Java 密码字符过滤器（无 Minecraft/配置依赖，可在 JUnit 中直接测试）。
 *
 * <p>
 * 跳过作为命令参数分隔符的 ASCII 半角空格 {@code ' '}（U+0020）；
 * 当 {@code allowUnicode=false} 时仅允许可见 ASCII（U+0021–U+007E），
 * 且非法字符（控制字符、非空格空白、{@code §}、孤立代理项、非 Emoji 格式字符、CGJ、非字符）
 * 优先级高于非 ASCII 拒绝，避免向用户输出误导性提示。
 * </p>
 */
public final class PasswordCharacterFilter {
    private static final int ASCII_SPACE = ' ';
    private static final int PRINTABLE_ASCII_FIRST = 0x21;
    private static final int PRINTABLE_ASCII_LAST = 0x7E;
    private static final int SECTION_SIGN = 0x00A7;
    private static final int COMBINING_GRAPHEME_JOINER = 0x034F;
    private static final int ZWJ_CODE_POINT = 0x200D;
    /** Emoji tag 序列（如苏格兰/英格兰旗帜）使用的 TAG 字符范围 U+E0020–U+E007F。 */
    private static final int TAG_FIRST = 0xE0020;
    private static final int TAG_LAST = 0xE007F;
    private static final int NONCHARACTER_BLOCK_FIRST = 0xFDD0;
    private static final int NONCHARACTER_BLOCK_LAST = 0xFDEF;

    public enum CheckResult {
        VALID,
        ILLEGAL_CHARACTER,
        NON_ASCII_NOT_ALLOWED
    }

    private PasswordCharacterFilter() {
    }

    /**
     * 逐码点检查密码输入中的字符合法性（忽略作为参数分隔符的 ASCII 半角空格 U+0020）。
     */
    public static CheckResult check(String input, boolean allowUnicode) {
        if (input == null || input.isEmpty()) {
            return CheckResult.VALID;
        }
        boolean foundNonAscii = false;
        int length = input.length();
        for (int index = 0; index < length;) {
            int codePoint = input.codePointAt(index);
            index += Character.charCount(codePoint);
            if (codePoint == ASCII_SPACE) {
                continue;
            }
            if (isIllegalPasswordCodePoint(codePoint)) {
                return CheckResult.ILLEGAL_CHARACTER;
            }
            if (!allowUnicode && !isPrintableAscii(codePoint)) {
                foundNonAscii = true;
            }
        }
        return foundNonAscii ? CheckResult.NON_ASCII_NOT_ALLOWED : CheckResult.VALID;
    }

    public static boolean isPrintableAscii(int codePoint) {
        return codePoint >= PRINTABLE_ASCII_FIRST && codePoint <= PRINTABLE_ASCII_LAST;
    }

    public static boolean isIllegalPasswordCodePoint(int codePoint) {
        if (Character.isWhitespace(codePoint)
                || Character.isSpaceChar(codePoint)
                || Character.isISOControl(codePoint)) {
            return true;
        }
        int type = Character.getType(codePoint);
        if (type == Character.SURROGATE) {
            return true;
        }
        if (codePoint == SECTION_SIGN || codePoint == COMBINING_GRAPHEME_JOINER || isUnicodeNoncharacter(codePoint)) {
            return true;
        }
        return type == Character.FORMAT
                && codePoint != ZWJ_CODE_POINT
                && (codePoint < TAG_FIRST || codePoint > TAG_LAST);
    }

    private static boolean isUnicodeNoncharacter(int codePoint) {
        return (codePoint >= NONCHARACTER_BLOCK_FIRST && codePoint <= NONCHARACTER_BLOCK_LAST)
                || (codePoint & 0xFFFF) >= 0xFFFE;
    }
}
