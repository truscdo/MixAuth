package io.github.truscdo.mixauth.offline;

import io.github.truscdo.mixauth.UnicodePolicy;
import net.minecraft.util.StringUtil;

import java.util.function.Predicate;

/**
 * 独立的玩家用户名过滤器（纯逻辑，不依赖配置系统）。
 *
 * <p>
 * ASCII 模式直接委托原版 {@link StringUtil#isValidPlayerName(String)}；
 * Unicode 模式限制 UTF-16 长度为 1–16，并拦截空白、控制字符、{@code §}、孤立代理项、
 * 全部格式字符（含零宽与双向控制符）以及常见不可见占位字符。
 * 用户名不做 NFC 规范化，以保持与客户端计算 {@code OfflinePlayer:<username>} 离线 UUID 时的一致性。
 * </p>
 */
public final class UsernameFilter {
    /** 与 Minecraft {@code ServerboundHelloPacket}（{@code buf.readUtf(16)}）一致的 UTF-16 长度上限。 */
    public static final int MAX_USERNAME_LENGTH = 16;

    private static final int SECTION_SIGN = 0x00A7;
    private static final int COMBINING_GRAPHEME_JOINER = 0x034F;
    private static final int HANGUL_CHOSEONG_FILLER = 0x115F;
    private static final int HANGUL_JUNGSEONG_FILLER = 0x1160;
    private static final int KHMER_VOWEL_AQ = 0x17B4;
    private static final int KHMER_VOWEL_AA = 0x17B5;
    private static final int BRAILLE_PATTERN_BLANK = 0x2800;
    private static final int HANGUL_FILLER = 0x3164;
    private static final int HALFWIDTH_HANGUL_FILLER = 0xFFA0;
    private static final int VARIATION_SELECTOR_FIRST = 0xFE00;
    private static final int VARIATION_SELECTOR_LAST = 0xFE0F;
    private static final int VARIATION_SELECTOR_SUPP_FIRST = 0xE0100;
    private static final int VARIATION_SELECTOR_SUPP_LAST = 0xE01EF;
    private static final int NONCHARACTER_BLOCK_FIRST = 0xFDD0;
    private static final int NONCHARACTER_BLOCK_LAST = 0xFDEF;

    private UsernameFilter() {
    }

    /**
     * 原版 ASCII 用户名校验：显式拦截 null 与空字符串后，直接委托原版 {@link StringUtil#isValidPlayerName(String)}。
     */
    public static boolean isValidAsciiUsername(String username) {
        return username != null && !username.isEmpty() && StringUtil.isValidPlayerName(username);
    }

    /**
     * Unicode 用户名安全校验：长度 1–16（UTF-16 码元）且不含任何非法或不可见伪装字符。
     */
    public static boolean isValidUnicodeUsername(String username) {
        if (username == null || username.isEmpty() || username.length() > MAX_USERNAME_LENGTH) {
            return false;
        }
        if (isValidAsciiUsername(username)) {
            return true;
        }
        int length = username.length();
        for (int index = 0; index < length;) {
            int codePoint = username.codePointAt(index);
            index += Character.charCount(codePoint);
            if (isIllegalUnicodeUsernameCodePoint(codePoint)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 按配置策略判断用户名是否允许进入服务器。
     */
    public static boolean isAllowedUsername(
            String username,
            UnicodePolicy policy,
            Predicate<String> isRegisteredLegacyUser) {
        if (username == null || username.isEmpty()) {
            return false;
        }
        if (isValidAsciiUsername(username)) {
            return true;
        }
        UnicodePolicy effectivePolicy = policy == null ? UnicodePolicy.BLOCK : policy;
        return switch (effectivePolicy) {
            case BLOCK -> false;
            case ALLOW -> isValidUnicodeUsername(username);
            case LEGACY_ONLY -> isValidUnicodeUsername(username)
                    && isRegisteredLegacyUser != null
                    && isRegisteredLegacyUser.test(username);
        };
    }

    static boolean isIllegalUnicodeUsernameCodePoint(int codePoint) {
        if (Character.isWhitespace(codePoint)
                || Character.isSpaceChar(codePoint)
                || Character.isISOControl(codePoint)) {
            return true;
        }
        if (codePoint == SECTION_SIGN) {
            return true;
        }
        int type = Character.getType(codePoint);
        if (type == Character.SURROGATE
                || type == Character.FORMAT
                || type == Character.UNASSIGNED
                || type == Character.PRIVATE_USE) {
            return true;
        }
        if (isUnicodeNoncharacter(codePoint)) {
            return true;
        }
        return isInvisibleFillerOrVariationSelector(codePoint);
    }

    private static boolean isUnicodeNoncharacter(int codePoint) {
        return (codePoint >= NONCHARACTER_BLOCK_FIRST && codePoint <= NONCHARACTER_BLOCK_LAST)
                || (codePoint & 0xFFFF) >= 0xFFFE;
    }

    private static boolean isInvisibleFillerOrVariationSelector(int codePoint) {
        return codePoint == COMBINING_GRAPHEME_JOINER
                || codePoint == HANGUL_CHOSEONG_FILLER
                || codePoint == HANGUL_JUNGSEONG_FILLER
                || codePoint == KHMER_VOWEL_AQ
                || codePoint == KHMER_VOWEL_AA
                || codePoint == BRAILLE_PATTERN_BLANK
                || codePoint == HANGUL_FILLER
                || codePoint == HALFWIDTH_HANGUL_FILLER
                || (codePoint >= VARIATION_SELECTOR_FIRST && codePoint <= VARIATION_SELECTOR_LAST)
                || (codePoint >= VARIATION_SELECTOR_SUPP_FIRST && codePoint <= VARIATION_SELECTOR_SUPP_LAST);
    }
}
