package io.github.truscdo.mixauth.command;

import io.github.truscdo.mixauth.compat.WhitelistEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("AuthWhitelistCommand — 按模式隔离的用户名与 UUID 前缀补全")
class AuthWhitelistCommandTest {

    private record SuggestionItem(String text, String tooltip) {
    }

    private static List<SuggestionItem> collect(
            List<WhitelistEntry> entries,
            WhitelistMode mode,
            String remaining) {
        List<SuggestionItem> items = new ArrayList<>();
        AuthWhitelistCommand.collectModeTargetSuggestions(
                entries, mode, remaining, (text, tooltip) -> items.add(new SuggestionItem(text, tooltip)));
        return items;
    }

    @Test
    void suggestsAllOnEmptyPrefixAndQuotesNonAscii() {
        UUID steveUuid = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        UUID cjkUuid = UUID.fromString("11111111-2222-3333-4444-555555555555");
        UUID blankUuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        List<WhitelistEntry> entries = List.of(
                new WhitelistEntry(steveUuid, "Steve"),
                new WhitelistEntry(cjkUuid, "中文白名"),
                new WhitelistEntry(blankUuid, ""));

        List<SuggestionItem> all = collect(entries, WhitelistMode.OFFLINE, "");
        assertEquals(List.of("Steve", "\"中文白名\"", blankUuid.toString()),
                all.stream().map(SuggestionItem::text).toList());
        assertEquals("Steve [OFFLINE] (" + steveUuid + ")", all.get(0).tooltip());
        assertEquals("<unknown> [OFFLINE] (" + blankUuid + ")", all.get(2).tooltip());

        assertEquals(List.of("\"中文白名\""),
                collect(entries, WhitelistMode.OFFLINE, "中文").stream().map(SuggestionItem::text).toList());
        assertEquals(List.of("\"中文白名\""),
                collect(entries, WhitelistMode.OFFLINE, "\"中文").stream().map(SuggestionItem::text).toList());
        assertEquals(List.of("\"中文白名\""),
                collect(entries, WhitelistMode.OFFLINE, "'中文").stream().map(SuggestionItem::text).toList());
    }

    @Test
    void suggestsUuidWhenTypingUuidPrefixIncludingDuplicateNames() {
        UUID alexUpperUuid = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID alexLowerUuid = UUID.fromString("22222222-2222-2222-2222-222222222222");
        List<WhitelistEntry> entries = List.of(
                new WhitelistEntry(alexUpperUuid, "Alex"),
                new WhitelistEntry(alexLowerUuid, "alex"));

        // 输入同名玩家前缀时仍建议各自转义名，Tooltip 附带 UUID 区分
        List<SuggestionItem> byName = collect(entries, WhitelistMode.OFFLINE, "al");
        assertEquals(List.of("Alex", "alex"), byName.stream().map(SuggestionItem::text).toList());
        assertTrue(byName.get(0).tooltip().contains(alexUpperUuid.toString()));
        assertTrue(byName.get(1).tooltip().contains(alexLowerUuid.toString()));

        // 按重复提示改用 UUID 前缀补全时，必须建议对应的完整 UUID 而非覆盖回玩家名
        List<SuggestionItem> byUuid = collect(entries, WhitelistMode.OFFLINE, "2222");
        assertEquals(List.of(alexLowerUuid.toString()), byUuid.stream().map(SuggestionItem::text).toList());
        assertEquals("alex [OFFLINE] (" + alexLowerUuid + ")", byUuid.get(0).tooltip());
    }
}
