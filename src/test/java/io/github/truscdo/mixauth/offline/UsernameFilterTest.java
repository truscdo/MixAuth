package io.github.truscdo.mixauth.offline;

import io.github.truscdo.mixauth.UnicodePolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("UsernameFilter — ASCII 与 Unicode 用户名过滤器")
class UsernameFilterTest {

    @Nested
    @DisplayName("ASCII 用户名过滤（原版 StringUtil.isValidPlayerName）")
    class AsciiFilter {

        @Test
        void acceptsValidPrintableAsciiUsernames() {
            assertTrue(UsernameFilter.isValidAsciiUsername("a"));
            assertTrue(UsernameFilter.isValidAsciiUsername("Steve_123"));
            assertTrue(UsernameFilter.isValidAsciiUsername("Abcdefgh12345678"));
            assertTrue(UsernameFilter.isValidAsciiUsername("!~valid_Name09"));
        }

        @Test
        void rejectsNullEmptyTooLongAndIllegalAscii() {
            assertFalse(UsernameFilter.isValidAsciiUsername(null));
            assertFalse(UsernameFilter.isValidAsciiUsername(""));
            assertFalse(UsernameFilter.isValidAsciiUsername(" "));
            assertFalse(UsernameFilter.isValidAsciiUsername("12345678901234567"));
            assertFalse(UsernameFilter.isValidAsciiUsername("Bad Name"));
            assertFalse(UsernameFilter.isValidAsciiUsername("Tab\tName"));
            assertFalse(UsernameFilter.isValidAsciiUsername("Del\u007fChar"));
            assertFalse(UsernameFilter.isValidAsciiUsername("§aColor"));
            assertFalse(UsernameFilter.isValidAsciiUsername("中文玩家"));
        }
    }

    @Nested
    @DisplayName("Unicode 用户名过滤与边界")
    class UnicodeFilter {

        @Test
        void isStrictSupersetOfValidPrintableAscii() {
            for (int cp = 0x00; cp <= 0x80; cp++) {
                String candidate = "A" + new String(Character.toChars(cp)) + "Z";
                boolean asciiValid = UsernameFilter.isValidAsciiUsername(candidate);
                boolean unicodeValid = UsernameFilter.isValidUnicodeUsername(candidate);
                if (asciiValid) {
                    assertTrue(unicodeValid, "Unicode filter must accept valid ASCII char 0x" + Integer.toHexString(cp));
                }
                if (cp >= 0x21 && cp <= 0x7E) {
                    assertTrue(asciiValid, "Vanilla ASCII should accept 0x" + Integer.toHexString(cp));
                    assertTrue(unicodeValid);
                } else {
                    assertFalse(asciiValid, "Vanilla ASCII must reject 0x" + Integer.toHexString(cp));
                    assertFalse(unicodeValid, "Unicode filter must reject ASCII/C0/DEL/0x80 char 0x"
                            + Integer.toHexString(cp));
                }
            }
        }

        @Test
        void enforcesUtf16LengthBounds() {
            assertFalse(UsernameFilter.isValidUnicodeUsername(null));
            assertFalse(UsernameFilter.isValidUnicodeUsername(""));

            // 1 与 16 个 BMP 字符
            assertTrue(UsernameFilter.isValidUnicodeUsername("我"));
            assertTrue(UsernameFilter.isValidUnicodeUsername("一二三四五六七八九十一二三四五六")); // 16 chars
            assertFalse(UsernameFilter.isValidUnicodeUsername("一二三四五六七八九十一二三四五六七")); // 17 chars

            // 增补字符各占 2 个 UTF-16 码元（协议 buf.readUtf(16) 上限为 16 个码元）
            String eightEmojis = "\uD83D\uDE00".repeat(8); // 8 code points = 16 UTF-16 units
            String nineEmojis = "\uD83D\uDE00".repeat(9); // 9 code points = 18 UTF-16 units
            String fifteenAsciiPlusSupplementary = "123456789012345\uD83D\uDE00"; // 17 UTF-16 units
            assertTrue(UsernameFilter.isValidUnicodeUsername(eightEmojis));
            assertFalse(UsernameFilter.isValidUnicodeUsername(nineEmojis));
            assertFalse(UsernameFilter.isValidUnicodeUsername(fifteenAsciiPlusSupplementary));
        }

        @Test
        void acceptsLegitimateScriptsAndCombiningMarks() {
            String[] validUsernames = {
                    "中文玩家",
                    "プレイヤー",
                    "パピプNFD\u3099", // 假名 + 组合浊音符
                    "한국어유저",
                    "Игрок_RU",
                    "Παίκτης",
                    "لاعب",
                    "ผู้เล่นไทย", // 泰文合法组合元音/声调符号
                    "खिलाड़ी", // 天城文合法组合符号
                    "Jos\u00E9", // NFC 拉丁重音
                    "Jose\u0301", // NFD 拉丁重音
                    "玩家\uD83D\uDE00", // 基础增补字符 Emoji
                    "\u2B50Star" // BMP 符号
            };
            for (String username : validUsernames) {
                assertTrue(UsernameFilter.isValidUnicodeUsername(username),
                        "Expected valid Unicode username: " + username);
            }
        }

        @Test
        void rejectsWhitespaceControlSectionSurrogatesFormatFillersAndNoncharacters() {
            String[] illegalUsernames = {
                    // 空白字符
                    "Bad Name",
                    " Leading",
                    "Trailing ",
                    "ab\tcd",
                    "ab\ncd",
                    "ab\rcd",
                    "ab\u000Bcd",
                    "ab\u000Ccd",
                    "ab\u00A0cd", // NBSP
                    "ab\u1680cd",
                    "ab\u2000cd",
                    "ab\u200Acd",
                    "ab\u2028cd", // Line separator
                    "ab\u2029cd", // Paragraph separator
                    "ab\u202Fcd", // Narrow NBSP
                    "ab\u205Fcd", // Medium mathematical space
                    "ab\u3000cd", // 全角空格
                    // 控制字符与 §
                    "ab\0cd",
                    "ab\u001Bcd",
                    "ab\u007Fcd",
                    "ab\u0080cd",
                    "ab\u0085cd",
                    "ab\u009Fcd",
                    "§aName",
                    "Name§",
                    // 孤立或反转代理项
                    "ab\uD83Dcd",
                    "ab\uDE00cd",
                    "ab\uDE00\uD83Dcd",
                    // 格式字符 Cf（用户名严禁任何 Cf，包括密码放行的 ZWJ 与 Emoji TAG）
                    "ab\u00ADcd", // Soft hyphen
                    "ab\u061Ccd", // Arabic letter mark
                    "ab\u180Ecd", // Mongolian vowel separator
                    "ab\u200Bcd", // ZWSP
                    "ab\u200Ccd", // ZWNJ
                    "ab\u200Dcd", // ZWJ
                    "ab\u200Ecd", // LRM
                    "ab\u200Fcd", // RLM
                    "ab\u202Acd", // LRE
                    "ab\u202Ecd", // RLO
                    "ab\u2060cd", // Word joiner
                    "ab\u2061cd", // Function application
                    "ab\u2066cd", // LRI
                    "ab\u2069cd", // PDI
                    "ab\uFEFFcd", // BOM
                    "\uD83C\uDFF4\uDB40\uDC67", // Emoji TAG
                    // 非 Cf 类隐形填充/变体/非字符/未分配/私用区
                    "ab\u034Fcd", // CGJ
                    "ab\u115Fcd", // Hangul Choseong Filler
                    "ab\u1160cd", // Hangul Jungseong Filler
                    "ab\u17B4cd", // Khmer Vowel Inherent Aq
                    "ab\u17B5cd", // Khmer Vowel Inherent Aa
                    "ab\u2800cd", // Braille Pattern Blank
                    "ab\u3164cd", // Hangul Filler
                    "ab\uFFA0cd", // Halfwidth Hangul Filler
                    "\u2764\uFE0F", // Variation Selector-16
                    "ab\uFE00cd", // Variation Selector-1
                    "ab\uDB40\uDD00cd", // Variation Selector Supplement U+E0100
                    "ab\uFDD0cd", // Noncharacter
                    "ab\uFDEFcd", // Noncharacter
                    "ab\uFFFEcd", // Noncharacter
                    "ab\uFFFFcd", // Noncharacter
                    "ab\uD83F\uDFFEcd", // Supplementary noncharacter U+1FFFE
                    "ab\uE000cd", // Private Use
                    "ab\u0378cd" // Unassigned
            };
            for (String username : illegalUsernames) {
                assertFalse(UsernameFilter.isValidUnicodeUsername(username),
                        "Expected illegal Unicode username to be rejected");
            }
        }
    }

    @Nested
    @DisplayName("三态策略组合（ALLOW / LEGACY_ONLY / BLOCK）")
    class PolicyMatrix {

        @Test
        void asciiNamesAlwaysAllowedRegardlessOfPolicy() {
            for (UnicodePolicy policy : new UnicodePolicy[] {
                    UnicodePolicy.BLOCK, UnicodePolicy.LEGACY_ONLY, UnicodePolicy.ALLOW, null }) {
                assertTrue(UsernameFilter.isAllowedUsername("Steve_1", policy, name -> false));
            }
        }

        @Test
        void blockPolicyRejectsValidUnicodeAndDefaultsNullPolicyToBlock() {
            assertFalse(UsernameFilter.isAllowedUsername("中文玩家", UnicodePolicy.BLOCK, name -> true));
            assertFalse(UsernameFilter.isAllowedUsername("中文玩家", null, name -> true));
        }

        @Test
        void allowPolicyAcceptsValidUnicodeWithoutRequiringLegacyRecord() {
            assertTrue(UsernameFilter.isAllowedUsername("中文玩家", UnicodePolicy.ALLOW, name -> false));
        }

        @Test
        void legacyOnlyPermitsOnlyRegisteredValidUnicodeUsers() {
            assertTrue(UsernameFilter.isAllowedUsername("中文玩家", UnicodePolicy.LEGACY_ONLY, "中文玩家"::equals));
            assertFalse(UsernameFilter.isAllowedUsername("新中文玩家", UnicodePolicy.LEGACY_ONLY, "中文玩家"::equals));
            assertFalse(UsernameFilter.isAllowedUsername("中文玩家", UnicodePolicy.LEGACY_ONLY, null));
        }

        @Test
        void legacyOnlyNeverBypassesUnicodeSafetyFilter() {
            AtomicBoolean predicateCalled = new AtomicBoolean(false);
            for (String unsafe : new String[] { "中文§a", "中文 玩家", "中文\u200D", "中文\u3164", "一".repeat(17) }) {
                assertFalse(UsernameFilter.isAllowedUsername(unsafe, UnicodePolicy.LEGACY_ONLY, name -> {
                    predicateCalled.set(true);
                    return true;
                }));
                assertFalse(UsernameFilter.isAllowedUsername(unsafe, UnicodePolicy.ALLOW, name -> true));
            }
            assertFalse(predicateCalled.get(), "Safety filter must reject unsafe names before checking legacy status");
        }
    }
}
