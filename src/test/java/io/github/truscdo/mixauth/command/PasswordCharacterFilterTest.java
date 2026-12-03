package io.github.truscdo.mixauth.command;

import io.github.truscdo.mixauth.command.PasswordCharacterFilter.CheckResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("PasswordCharacterFilter — Unicode 与可见 ASCII 密码字符过滤器")
class PasswordCharacterFilterTest {

    @Test
    void handlesNullAndEmptyWithoutThrowing() {
        assertEquals(CheckResult.VALID, PasswordCharacterFilter.check(null, true));
        assertEquals(CheckResult.VALID, PasswordCharacterFilter.check("", true));
        assertEquals(CheckResult.VALID, PasswordCharacterFilter.check(null, false));
        assertEquals(CheckResult.VALID, PasswordCharacterFilter.check("", false));
    }

    @Test
    void enforcesExactAsciiCodePointBoundaries() {
        for (int cp = 0x00; cp <= 0x80; cp++) {
            String sample = "a" + new String(Character.toChars(cp)) + "b";
            CheckResult unicodeMode = PasswordCharacterFilter.check(sample, true);
            CheckResult asciiMode = PasswordCharacterFilter.check(sample, false);
            if (cp == ' ' || (cp >= 0x21 && cp <= 0x7E)) {
                assertEquals(CheckResult.VALID, unicodeMode, "Unicode mode should accept 0x" + Integer.toHexString(cp));
                assertEquals(CheckResult.VALID, asciiMode, "ASCII mode should accept 0x" + Integer.toHexString(cp));
            } else {
                assertEquals(CheckResult.ILLEGAL_CHARACTER, unicodeMode,
                        "Unicode mode must mark control char 0x" + Integer.toHexString(cp) + " as ILLEGAL_CHARACTER");
                assertEquals(CheckResult.ILLEGAL_CHARACTER, asciiMode,
                        "ASCII mode must mark control char 0x" + Integer.toHexString(cp) + " as ILLEGAL_CHARACTER");
            }
        }
    }

    @Nested
    @DisplayName("Unicode 模式（allowUnicode = true）")
    class UnicodeMode {

        @Test
        void acceptsPrintableUnicodeZwjAndEmojiTagSequences() {
            String[] valid = {
                    "Abc123!@#$%^&*()_+-=[]{}|;:'\",.<>?/\\~",
                    "中文密码",
                    "Пароль123",
                    "café",
                    "ａｂｃ１２３",
                    "\uD83D\uDE00\uD83D\uDD10",
                    "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67",
                    "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC73\uDB40\uDC63\uDB40\uDC74\uDB40\uDC7F"
            };
            for (String input : valid) {
                assertEquals(CheckResult.VALID, PasswordCharacterFilter.check(input, true));
            }
        }

        @Test
        void rejectsWhitespaceControlsSectionSurrogatesFormatCgjAndNoncharacters() {
            String[] illegal = {
                    "ab\u3000cd",
                    "ab\u00A0cd",
                    "ab\tcd",
                    "ab\ncd",
                    "ab\0cd",
                    "ab\u00A7cd",
                    "ab\u200Bcd",
                    "ab\u200Ccd",
                    "ab\uFEFFcd",
                    "ab\u202Ecd",
                    "ab\u034Fcd",
                    "ab\uFDD0cd",
                    "ab\uFDEFcd",
                    "ab\uFFFEcd",
                    "ab\uFFFFcd",
                    "ab\uD83F\uDFFEcd",
                    "ab\uD83Dcd",
                    "ab\uDE00cd"
            };
            for (String input : illegal) {
                CheckResult result = assertDoesNotThrow(() -> PasswordCharacterFilter.check(input, true));
                assertEquals(CheckResult.ILLEGAL_CHARACTER, result);
            }
        }
    }

    @Nested
    @DisplayName("ASCII 模式（allowUnicode = false）")
    class AsciiOnlyMode {

        @Test
        void rejectsNonAsciiWithNonAsciiNotAllowed() {
            String[] nonAscii = {
                    "中文密码",
                    "Пароль",
                    "café",
                    "ａｂｃ１２３",
                    "\uD83D\uDE00",
                    "\uD83D\uDC68\u200D\uD83D\uDC69"
            };
            for (String input : nonAscii) {
                assertEquals(CheckResult.NON_ASCII_NOT_ALLOWED, PasswordCharacterFilter.check(input, false));
            }
        }

        @Test
        void illegalCharactersTakePrecedenceOverNonAscii() {
            String[] mixedIllegal = {
                    "密码\u3000密码",
                    "密码§1",
                    "密码\u200B1",
                    "密码\n1",
                    "密码\u034F1",
                    "密码\uFFFF1",
                    "密码\uD83D1"
            };
            for (String input : mixedIllegal) {
                CheckResult result = assertDoesNotThrow(() -> PasswordCharacterFilter.check(input, false));
                assertEquals(CheckResult.ILLEGAL_CHARACTER, result);
            }
        }
    }
}
