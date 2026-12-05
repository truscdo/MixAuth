package io.github.truscdo.mixauth.command;

import io.github.truscdo.mixauth.db.KnownPlayerDao;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@DisplayName("PlayerTargetResolver — 玩家目标前缀与引号补全")
class PlayerTargetResolverTest {

    @Test
    void extractSuggestionPrefixStripsSingleLeadingQuote() {
        assertNull(PlayerTargetResolver.extractSuggestionPrefix(null));
        assertNull(PlayerTargetResolver.extractSuggestionPrefix(""));
        assertNull(PlayerTargetResolver.extractSuggestionPrefix("\""));
        assertNull(PlayerTargetResolver.extractSuggestionPrefix("'"));
        assertEquals("alice", PlayerTargetResolver.extractSuggestionPrefix("Alice"));
        assertEquals("张", PlayerTargetResolver.extractSuggestionPrefix("\"张"));
        assertEquals("steve", PlayerTargetResolver.extractSuggestionPrefix("'Steve"));
    }

    @Test
    void formatSuggestedTargetEscapesAndQuotesOnlyWhenRequired() {
        UUID uuid = UUID.fromString("12345678-1234-1234-1234-123456789abc");

        KnownPlayerDao.KnownPlayerEntry ascii = new KnownPlayerDao.KnownPlayerEntry(uuid, "Steve_01", "OFFLINE");
        assertEquals("Steve_01", PlayerTargetResolver.formatSuggestedTarget(ascii, "steve"));
        assertEquals(uuid.toString(), PlayerTargetResolver.formatSuggestedTarget(ascii, "123456"));
        assertNull(PlayerTargetResolver.formatSuggestedTarget(ascii, "other"));

        KnownPlayerDao.KnownPlayerEntry cjk = new KnownPlayerDao.KnownPlayerEntry(uuid, "玩家A", "OFFLINE");
        assertEquals("\"玩家A\"", PlayerTargetResolver.formatSuggestedTarget(cjk, "玩家"));

        KnownPlayerDao.KnownPlayerEntry spaced = new KnownPlayerDao.KnownPlayerEntry(uuid, "张 三", "OFFLINE");
        assertEquals("\"张 三\"", PlayerTargetResolver.formatSuggestedTarget(spaced, "张"));

        KnownPlayerDao.KnownPlayerEntry special = new KnownPlayerDao.KnownPlayerEntry(uuid, "a\"b\\c", "OFFLINE");
        assertEquals("\"a\\\"b\\\\c\"", PlayerTargetResolver.formatSuggestedTarget(special, "a"));
    }

    @Test
    void stripLeadingQuoteLowerAndEmptyPrefixTargetFormatting() {
        assertEquals("", PlayerTargetResolver.stripLeadingQuoteLower(null));
        assertEquals("", PlayerTargetResolver.stripLeadingQuoteLower(""));
        assertEquals("", PlayerTargetResolver.stripLeadingQuoteLower("\""));
        assertEquals("", PlayerTargetResolver.stripLeadingQuoteLower("'"));
        assertEquals("中文", PlayerTargetResolver.stripLeadingQuoteLower("\"中文"));
        assertEquals("steve", PlayerTargetResolver.stripLeadingQuoteLower("'Steve"));

        UUID uuid = UUID.fromString("12345678-1234-1234-1234-123456789abc");
        assertEquals("Steve_01", PlayerTargetResolver.formatTargetSuggestion("Steve_01", uuid, ""));
        assertEquals("\"玩家A\"", PlayerTargetResolver.formatTargetSuggestion("玩家A", uuid, ""));
        assertEquals(uuid.toString(), PlayerTargetResolver.formatTargetSuggestion("", uuid, ""));
        assertEquals(uuid.toString(), PlayerTargetResolver.formatTargetSuggestion("Steve_01", uuid, "123456"));
        assertNull(PlayerTargetResolver.formatTargetSuggestion("Steve_01", uuid, "other"));
        assertNull(PlayerTargetResolver.formatTargetSuggestion("Steve_01", uuid, null));
    }
}
