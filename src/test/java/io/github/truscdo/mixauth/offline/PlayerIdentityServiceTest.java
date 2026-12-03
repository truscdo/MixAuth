package io.github.truscdo.mixauth.offline;

import io.github.truscdo.mixauth.UnicodePolicy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerIdentityServiceTest {

    @Test
    void acceptsValidVisibleAsciiUsernames() {
        assertTrue(PlayerIdentityService.isValidUsername("a"));
        assertTrue(PlayerIdentityService.isValidUsername("Steve_123"));
        assertTrue(PlayerIdentityService.isValidUsername("Abcdefgh12345678"));
        assertTrue(PlayerIdentityService.isValidUsername("!~valid_Name09"));
    }

    @Test
    void rejectsNullEmptyAndTooLongUsernames() {
        assertFalse(PlayerIdentityService.isValidUsername(null));
        assertFalse(PlayerIdentityService.isValidUsername(""));
        assertFalse(PlayerIdentityService.isValidUsername("   "));
        assertFalse(PlayerIdentityService.isValidUsername("12345678901234567"));
    }

    @Test
    void rejectsSpacesControlCharsFormattingCodesAndNonAscii() {
        assertFalse(PlayerIdentityService.isValidUsername("Bad Name"));
        assertFalse(PlayerIdentityService.isValidUsername(" LeadingSpace"));
        assertFalse(PlayerIdentityService.isValidUsername("Trailing "));
        assertFalse(PlayerIdentityService.isValidUsername("Line\nBreak"));
        assertFalse(PlayerIdentityService.isValidUsername("Carriage\rReturn"));
        assertFalse(PlayerIdentityService.isValidUsername("Tab\tName"));
        assertFalse(PlayerIdentityService.isValidUsername("Null\0Byte"));
        assertFalse(PlayerIdentityService.isValidUsername("Ansi\u001b[31m"));
        assertFalse(PlayerIdentityService.isValidUsername("Del\u007fChar"));
        assertFalse(PlayerIdentityService.isValidUsername("§aGreenName"));
        assertFalse(PlayerIdentityService.isValidUsername("中文玩家"));
    }

    @Test
    void delegatesPolicyEvaluationToUsernameFilter() {
        assertFalse(PlayerIdentityService.isAllowedUsername("中文玩家", UnicodePolicy.BLOCK, name -> true));
        assertTrue(PlayerIdentityService.isAllowedUsername("中文玩家", UnicodePolicy.ALLOW, name -> false));
        assertTrue(PlayerIdentityService.isAllowedUsername("中文玩家", UnicodePolicy.LEGACY_ONLY, "中文玩家"::equals));
        assertFalse(PlayerIdentityService.isAllowedUsername("新人", UnicodePolicy.LEGACY_ONLY, "中文玩家"::equals));
        assertFalse(PlayerIdentityService.isAllowedUsername("中文§a", UnicodePolicy.ALLOW, name -> true));
    }
}
