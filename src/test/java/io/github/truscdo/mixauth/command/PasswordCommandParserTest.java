package io.github.truscdo.mixauth.command;

import io.github.truscdo.mixauth.UnicodePolicy;
import io.github.truscdo.mixauth.command.PasswordCommandParser.FailureReason;
import io.github.truscdo.mixauth.command.PasswordCommandParser.PairResult;
import io.github.truscdo.mixauth.command.PasswordCommandParser.SingleResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("PasswordCommandParser — 密码命令参数解析")
class PasswordCommandParserTest {

    @Nested
    @DisplayName("单密码解析（/login）")
    class SinglePassword {

        @Test
        void acceptsAsciiUnicodeSymbolsAndEmojis() {
            String[] validInputs = {
                    "pw123456",
                    "中文密码测试",
                    "!@#$%^&*()[]{}|;:'\",.<>?/\\~",
                    "\uD83D\uDE00\uD83D\uDD10",
                    // ZWJ 组合 Emoji（家庭）
                    "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66",
                    // 变体选择符 U+FE0F
                    "\u2764\uFE0F",
                    // 肤色修饰符
                    "\uD83D\uDC4D\uD83C\uDFFD"
            };
            for (String input : validInputs) {
                SingleResult result = PasswordCommandParser.parseSingle(input);
                SingleResult.Success success = assertInstanceOf(SingleResult.Success.class, result,
                        "Expected success for valid single password");
                assertEquals(input, success.password());
            }
        }

        @Test
        void acceptsEmojiTagSequenceFlags() {
            // 🏴 + TAG g b s c t + CANCEL TAG（苏格兰旗）
            String scotland = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC73\uDB40\uDC63\uDB40\uDC74\uDB40\uDC7F";
            SingleResult.Success success = assertInstanceOf(SingleResult.Success.class,
                    PasswordCommandParser.parseSingle(scotland));
            assertEquals(scotland, success.password());
        }

        @Test
        void normalizesToNfcSoComposedAndDecomposedFormsMatch() {
            String composed = "caf\u00E9\uAC00"; // é + 한글 가（预组合）
            String decomposed = "cafe\u0301\u1100\u1161"; // e + 组合重音 + 韩文字母（分解）
            SingleResult.Success a = assertInstanceOf(SingleResult.Success.class,
                    PasswordCommandParser.parseSingle(decomposed));
            assertEquals(composed, a.password());

            PairResult.Success pair = assertInstanceOf(PairResult.Success.class,
                    PasswordCommandParser.parsePair(composed + " " + decomposed));
            assertEquals(pair.password(), pair.confirmPassword());
            assertEquals(composed, pair.password());
        }

        @Test
        void trimsLeadingAndTrailingAsciiSpaces() {
            SingleResult result = PasswordCommandParser.parseSingle("   密码!@#   ");
            SingleResult.Success success = assertInstanceOf(SingleResult.Success.class, result);
            assertEquals("密码!@#", success.password());
        }

        @Test
        void rejectsEmptyAndSpaceOnlyInputs() {
            for (String input : new String[] { null, "", " ", "    " }) {
                SingleResult result = PasswordCommandParser.parseSingle(input);
                SingleResult.Failure failure = assertInstanceOf(SingleResult.Failure.class, result);
                assertEquals(FailureReason.EMPTY, failure.reason());
            }
        }

        @Test
        void rejectsMultipleAsciiSegments() {
            for (String input : new String[] { "a b", "a   b", "a b c" }) {
                SingleResult result = PasswordCommandParser.parseSingle(input);
                SingleResult.Failure failure = assertInstanceOf(SingleResult.Failure.class, result);
                assertEquals(FailureReason.INVALID_SEGMENT_COUNT, failure.reason());
            }
        }
    }

    @Nested
    @DisplayName("双密码解析（/register / changepassword / setpassword）")
    class PairPassword {

        @Test
        void acceptsTwoSegmentsWithMultipleAsciiSpaces() {
            PairResult result = PasswordCommandParser.parsePair("  密码!@#\uD83D\uDE00   密码!@#\uD83D\uDE00  ");
            PairResult.Success success = assertInstanceOf(PairResult.Success.class, result);
            assertEquals("密码!@#\uD83D\uDE00", success.password());
            assertEquals("密码!@#\uD83D\uDE00", success.confirmPassword());
        }

        @Test
        void rejectsEmptyInputs() {
            for (String input : new String[] { null, "", "   " }) {
                PairResult result = PasswordCommandParser.parsePair(input);
                PairResult.Failure failure = assertInstanceOf(PairResult.Failure.class, result);
                assertEquals(FailureReason.EMPTY, failure.reason());
            }
        }

        @Test
        void rejectsWrongSegmentCounts() {
            for (String input : new String[] { "onlyone", "a b c", "a  b  c  d" }) {
                PairResult result = PasswordCommandParser.parsePair(input);
                PairResult.Failure failure = assertInstanceOf(PairResult.Failure.class, result);
                assertEquals(FailureReason.INVALID_SEGMENT_COUNT, failure.reason());
            }
        }
    }

    @Nested
    @DisplayName("非法字符与优先级")
    class IllegalCharacters {

        @Test
        void fullWidthSpacePrioritizedOverSegmentCountInPair() {
            PairResult result = PasswordCommandParser.parsePair("密码\u3000密码");
            PairResult.Failure failure = assertInstanceOf(PairResult.Failure.class, result);
            assertEquals(FailureReason.ILLEGAL_CHARACTER, failure.reason());
        }

        @Test
        void rejectsWhitespaceControlFormatSurrogatesAndSectionSignWithoutThrowing() {
            String[] illegalInputs = {
                    "ab\u3000cd", // 全角空格
                    "ab\u00A0cd", // NBSP
                    "ab\u2007cd", // Figure space
                    "ab\u202Fcd", // Narrow NBSP
                    "ab\tcd",
                    "ab\ncd",
                    "ab\rcd",
                    "ab\0cd",
                    "ab\u00A7cd", // §
                    "ab\u200Bcd", // ZWSP
                    "ab\u200Ccd", // ZWNJ
                    "ab\uFEFFcd", // BOM
                    "ab\u2060cd", // Word joiner
                    "ab\u180Ecd", // Mongolian vowel separator
                    "ab\u00ADcd", // Soft hyphen
                    "ab\u200Ecd", // LRM
                    "ab\u200Fcd", // RLM
                    "ab\u202Acd", // LRE
                    "ab\u202Ecd", // RLO
                    "ab\u2066cd", // LRI
                    "ab\u2069cd", // PDI
                    "ab\uD83Dcd", // 孤立高代理项
                    "ab\uDE00cd", // 孤立低代理项
                    "ab\uDE00\uD83Dcd", // 反转代理对
                    "ab\uDB40\uDC01cd", // U+E0001 LANGUAGE TAG（TAG 白名单区间外）
                    "ab\u034Fcd", // CGJ
                    "ab\uFDD0cd", // Unicode 非字符
                    "ab\uFFFFcd" // Unicode 非字符
            };
            for (String input : illegalInputs) {
                SingleResult single = assertDoesNotThrow(() -> PasswordCommandParser.parseSingle(input));
                SingleResult.Failure singleFailure = assertInstanceOf(SingleResult.Failure.class, single);
                assertEquals(FailureReason.ILLEGAL_CHARACTER, singleFailure.reason());

                PairResult pair = assertDoesNotThrow(() -> PasswordCommandParser.parsePair(input + " " + input));
                PairResult.Failure pairFailure = assertInstanceOf(PairResult.Failure.class, pair);
                assertEquals(FailureReason.ILLEGAL_CHARACTER, pairFailure.reason());
            }
        }
    }

    @Nested
    @DisplayName("ASCII 过滤模式与三态策略路由")
    class AsciiOnlyAndPolicy {

        @Test
        void asciiModeAcceptsPrintableAsciiAndRejectsNonAscii() {
            SingleResult.Success singleOk = assertInstanceOf(SingleResult.Success.class,
                    PasswordCommandParser.parseSingle("  P@ssw0rd!~  ", false));
            assertEquals("P@ssw0rd!~", singleOk.password());

            PairResult.Success pairOk = assertInstanceOf(PairResult.Success.class,
                    PasswordCommandParser.parsePair("  P@ssw0rd!~   P@ssw0rd!~ ", false));
            assertEquals("P@ssw0rd!~", pairOk.password());
            assertEquals("P@ssw0rd!~", pairOk.confirmPassword());

            SingleResult.Failure singleNonAscii = assertInstanceOf(SingleResult.Failure.class,
                    PasswordCommandParser.parseSingle("中文密码", false));
            assertEquals(FailureReason.NON_ASCII_NOT_ALLOWED, singleNonAscii.reason());

            PairResult.Failure pairNonAscii = assertInstanceOf(PairResult.Failure.class,
                    PasswordCommandParser.parsePair("中文密码 中文密码", false));
            assertEquals(FailureReason.NON_ASCII_NOT_ALLOWED, pairNonAscii.reason());

            PairResult.Failure pairIllegalFirst = assertInstanceOf(PairResult.Failure.class,
                    PasswordCommandParser.parsePair("密码\u3000密码", false));
            assertEquals(FailureReason.ILLEGAL_CHARACTER, pairIllegalFirst.reason());

            PairResult.Failure pairWrongSegments = assertInstanceOf(PairResult.Failure.class,
                    PasswordCommandParser.parsePair("asciiOnly", false));
            assertEquals(FailureReason.INVALID_SEGMENT_COUNT, pairWrongSegments.reason());
        }

        @Test
        void policyHelpersDifferentiateLoginAndNewPasswords() {
            assertTrue(PasswordCommandParser.allowsUnicodeForLogin(UnicodePolicy.ALLOW));
            assertTrue(PasswordCommandParser.allowsUnicodeForLogin(UnicodePolicy.LEGACY_ONLY));
            assertTrue(PasswordCommandParser.allowsUnicodeForLogin(null));
            assertFalse(PasswordCommandParser.allowsUnicodeForLogin(UnicodePolicy.BLOCK));

            assertTrue(PasswordCommandParser.allowsUnicodeForNewPassword(UnicodePolicy.ALLOW));
            assertTrue(PasswordCommandParser.allowsUnicodeForNewPassword(null));
            assertFalse(PasswordCommandParser.allowsUnicodeForNewPassword(UnicodePolicy.LEGACY_ONLY));
            assertFalse(PasswordCommandParser.allowsUnicodeForNewPassword(UnicodePolicy.BLOCK));
        }
    }
}
