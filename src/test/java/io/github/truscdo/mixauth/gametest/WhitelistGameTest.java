package io.github.truscdo.mixauth.gametest;

import io.github.truscdo.mixauth.KnownPlayerService;
import io.github.truscdo.mixauth.command.AuthWhitelistService;
import io.github.truscdo.mixauth.command.WhitelistMode;
import io.github.truscdo.mixauth.compat.WhitelistCompat;
import io.github.truscdo.mixauth.compat.WhitelistEntry;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import io.github.truscdo.mixauth.offline.PlayerIdentityService;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.server.MinecraftServer;
import net.neoforged.testframework.annotation.TestHolder;
import net.neoforged.testframework.gametest.EmptyTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * `/auth whitelist` 命令（{@code add} / {@code remove} / {@code list}、Tab 补全及原版白名单交互）集成测试。
 */
public class WhitelistGameTest extends AuthGameTestBase {

    public WhitelistGameTest(GameTestInfo info) {
        super(info);
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "/auth whitelist add OFFLINE / list / remove OFFLINE 全程不写库且兼容中文用户名" })
    static void offlineAddListRemoveWithoutTouchingDatabase(AuthGameTestBase helper) {
        MinecraftServer server = helper.getLevel().getServer();
        String name = "测试白名单";
        UUID expectedUuid = PlayerIdentityService.resolvePlayerUuid(name);
        helper.resetPlayerData(expectedUuid);
        WhitelistCompat.removeByUuid(server, expectedUuid);

        try {
            List<String> addMsgs = helper.runCommandAsAdminCapturing("/auth whitelist add OFFLINE \"" + name + "\"");
            helper.assertTrue(addMsgs.stream().anyMatch(m -> m.contains(expectedUuid.toString())),
                    "expected add confirmation with offline uuid, got " + addMsgs);

            List<WhitelistEntry> entries = WhitelistCompat.entries(server);
            WhitelistEntry added = entries.stream()
                    .filter(e -> expectedUuid.equals(e.uuid()))
                    .findFirst()
                    .orElse(null);
            helper.assertTrue(added != null, "expected entry in vanilla UserWhiteList");
            helper.assertTrue(name.equals(added.name()), "expected preserved username");
            helper.assertTrue(AuthWhitelistService.classify(added) == WhitelistMode.OFFLINE,
                    "expected OFFLINE classification");

            // 严禁读写项目数据库
            helper.assertTrue(KnownPlayerService.findKnownPlayer(expectedUuid) == null,
                    "whitelist add must NOT write KnownPlayerService/AuthStore");

            // 重复添加拦截
            List<String> dupMsgs = helper.runCommandAsAdminCapturing("/auth whitelist add offline \"" + name + "\"");
            helper.assertTrue(dupMsgs.stream().anyMatch(m -> m.contains(expectedUuid.toString())),
                    "expected duplicate message, got " + dupMsgs);

            // list 正常显示（含模式与 UUID）
            List<String> listMsgs = helper.runCommandAsAdminCapturing("/auth whitelist list");
            helper.assertTrue(listMsgs.stream().anyMatch(m -> m.contains(name) && m.contains(expectedUuid.toString())),
                    "expected list entry containing name and uuid, got " + listMsgs);

            // 移除后从 UserWhiteList 消失且仍无 DB 数据
            List<String> removeMsgs = helper.runCommandAsAdminCapturing("/auth whitelist remove OFFLINE \"" + name + "\"");
            helper.assertTrue(removeMsgs.stream().anyMatch(m -> m.contains(expectedUuid.toString())),
                    "expected remove confirmation with uuid, got " + removeMsgs);
            helper.assertTrue(WhitelistCompat.entries(server).stream().noneMatch(e -> expectedUuid.equals(e.uuid())),
                    "expected entry removed from UserWhiteList");
            helper.assertTrue(KnownPlayerService.findKnownPlayer(expectedUuid) == null,
                    "whitelist remove must NOT touch KnownPlayerService/AuthStore");
        } finally {
            WhitelistCompat.removeByUuid(server, expectedUuid);
            helper.resetPlayerData(expectedUuid);
        }
        helper.succeed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "同名 ONLINE/OFFLINE 共存、按模式过滤 Tab 补全与引号非 ASCII 补全" })
    static void dualModeCoexistenceAndFilteredTabCompletion(AuthGameTestBase helper) {
        MinecraftServer server = helper.getLevel().getServer();
        String name = "DualWhiteUser";
        String unicodeOfflineName = "中文白名";
        UUID offlineUuid = PlayerIdentityService.resolvePlayerUuid(name);
        UUID onlineUuid = UUID.nameUUIDFromBytes("MockMojang:DualWhiteUser".getBytes(StandardCharsets.UTF_8));
        UUID unicodeUuid = PlayerIdentityService.resolvePlayerUuid(unicodeOfflineName);

        WhitelistCompat.removeByUuid(server, offlineUuid);
        WhitelistCompat.removeByUuid(server, onlineUuid);
        WhitelistCompat.removeByUuid(server, unicodeUuid);

        try {
            helper.runCommandAsConsole("/auth whitelist add OFFLINE " + name);
            helper.runCommandAsConsole("/auth whitelist add OFFLINE \"" + unicodeOfflineName + "\"");
            helper.assertTrue(WhitelistCompat.addEntry(server, onlineUuid, name),
                    "expected direct online seed to succeed");

            // 模式参数补全
            List<String> modeSuggestions = helper.completeCommandAsAdmin("/auth whitelist add ");
            helper.assertTrue(modeSuggestions.contains("ONLINE") && modeSuggestions.contains("OFFLINE"),
                    "expected ONLINE & OFFLINE mode suggestions, got " + modeSuggestions);

            // remove OFFLINE 仅建议离线条目（含带引号非 ASCII），且不混入其他模式无谓项
            List<String> offlineTargets = helper.completeCommandAsAdmin("/auth whitelist remove OFFLINE ");
            helper.assertTrue(offlineTargets.contains(name),
                    "expected offline DualWhiteUser in " + offlineTargets);
            helper.assertTrue(offlineTargets.contains("\"" + unicodeOfflineName + "\""),
                    "expected escaped CJK name in " + offlineTargets);

            List<String> unquotedCjkTargets = helper.completeCommandAsAdmin("/auth whitelist remove OFFLINE 中文");
            helper.assertTrue(unquotedCjkTargets.contains("\"" + unicodeOfflineName + "\""),
                    "expected escaped CJK suggestion for unquoted prefix, got " + unquotedCjkTargets);

            // remove ONLINE 仅建议正版条目（不包含 unicodeOfflineName），且支持按 UUID 前缀补全 UUID 本身
            List<String> onlineTargets = helper.completeCommandAsAdmin("/auth whitelist remove ONLINE ");
            helper.assertTrue(onlineTargets.contains(name),
                    "expected online DualWhiteUser in " + onlineTargets);
            helper.assertTrue(!onlineTargets.contains("\"" + unicodeOfflineName + "\""),
                    "offline-only entry must not appear in ONLINE remove suggestions: " + onlineTargets);

            String onlinePrefix = onlineUuid.toString().substring(0, 8);
            List<String> onlineUuidTargets = helper.completeCommandAsAdmin(
                    "/auth whitelist remove ONLINE " + onlinePrefix);
            helper.assertTrue(onlineUuidTargets.contains(onlineUuid.toString()),
                    "expected UUID completion for UUID prefix, got " + onlineUuidTargets);

            // 移除 OFFLINE 同名条目不得误删 ONLINE 条目
            helper.runCommandAsConsole("/auth whitelist remove OFFLINE " + name);
            helper.assertTrue(WhitelistCompat.entries(server).stream().noneMatch(e -> offlineUuid.equals(e.uuid())),
                    "expected offline entry removed");
            helper.assertTrue(WhitelistCompat.entries(server).stream().anyMatch(e -> onlineUuid.equals(e.uuid())),
                    "online same-name entry must remain intact");

            // 移除 ONLINE 本地命中条目
            helper.runCommandAsConsole("/auth whitelist remove ONLINE " + name);
            helper.assertTrue(WhitelistCompat.entries(server).stream().noneMatch(e -> onlineUuid.equals(e.uuid())),
                    "expected online entry removed");
        } finally {
            WhitelistCompat.removeByUuid(server, offlineUuid);
            WhitelistCompat.removeByUuid(server, onlineUuid);
            WhitelistCompat.removeByUuid(server, unicodeUuid);
        }
        helper.succeed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "/auth whitelist 各级父节点缺参及单尾随空格输出对应用法提示" })
    static void parentNodesAndTrailingSpacesShowUsage(AuthGameTestBase helper) {
        String rootUsage = AuthTranslations.textForConfiguredLanguage("auth.error.usage.whitelist");
        String addUsage = AuthTranslations.textForConfiguredLanguage("auth.error.usage.whitelist.add");
        String removeUsage = AuthTranslations.textForConfiguredLanguage("auth.error.usage.whitelist.remove");

        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist").contains(rootUsage),
                "expected whitelist root usage");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist ").contains(rootUsage),
                "expected whitelist root usage on trailing space");

        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist add").contains(addUsage),
                "expected whitelist add usage");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist add ").contains(addUsage),
                "expected whitelist add usage on trailing space");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist add  ").contains(addUsage),
                "expected whitelist add usage on multiple trailing spaces");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist add ONLINE").contains(addUsage),
                "expected whitelist add usage when missing player");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist add ONLINE ").contains(addUsage),
                "expected whitelist add usage on mode trailing space");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist add ONLINE  ").contains(addUsage),
                "expected whitelist add usage on multiple mode trailing spaces");

        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist remove").contains(removeUsage),
                "expected whitelist remove usage");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist remove ").contains(removeUsage),
                "expected whitelist remove usage on trailing space");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist remove  ").contains(removeUsage),
                "expected whitelist remove usage on multiple trailing spaces");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist remove OFFLINE").contains(removeUsage),
                "expected whitelist remove usage when missing target");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist remove OFFLINE ").contains(removeUsage),
                "expected whitelist remove usage on mode trailing space");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist remove OFFLINE  ").contains(removeUsage),
                "expected whitelist remove usage on multiple mode trailing spaces");

        String emptyListMsg = AuthTranslations.textForConfiguredLanguage("auth.whitelist.list.empty");
        helper.assertTrue(helper.runCommandAsAdminCapturing("/auth whitelist list  ").contains(emptyListMsg),
                "expected whitelist list to succeed on trailing spaces");

        helper.succeed();
    }
}
