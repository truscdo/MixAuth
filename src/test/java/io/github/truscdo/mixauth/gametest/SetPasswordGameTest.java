package io.github.truscdo.mixauth.gametest;

import io.github.truscdo.mixauth.KnownPlayerService;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import io.github.truscdo.mixauth.offline.OfflineAuthService;
import io.github.truscdo.mixauth.online.OnlineAuthService;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestInfo;
import net.neoforged.testframework.annotation.TestHolder;
import net.neoforged.testframework.gametest.EmptyTemplate;

import java.util.List;
import java.util.UUID;

/**
 * 管理员设密与删除（{@code /auth setpassword} / {@code /auth remove}）测试。
 */
public class SetPasswordGameTest extends AuthGameTestBase {

    public SetPasswordGameTest(GameTestInfo info) {
        super(info);
    }

    private static final String TRUST_IP = "203.0.113.91";

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "管理员按 UUID 为未注册玩家设置离线密码：密码落库且可验证" })
    static void setPasswordSuccessByUuid(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("SetPassUuid");
        helper.resetPlayerData(uuid);
        helper.runCommandAsConsole("/auth setpassword " + uuid + " newpass123 newpass123");
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(OfflineAuthService.isOfflineRegistered(uuid),
                            "expected offline password registered after setpassword");
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, "newpass123"),
                            "expected set password to be valid");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "管理员为已有密码的玩家重置密码：新密码生效、旧密码失效、免密记录清除" })
    static void setPasswordResetsExisting(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("SetPassReset");
        helper.resetPlayerData(uuid);
        helper.registerPassword(uuid, "oldpass123");
        helper.recordTrustedIp(uuid, TRUST_IP);
        helper.runCommandAsConsole("/auth setpassword " + uuid + " newpass123 newpass123");
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(!OfflineAuthService.verifyOfflinePassword(uuid, "oldpass123"),
                            "expected old password to be invalid after reset");
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, "newpass123"),
                            "expected new password to be valid after reset");
                    helper.assertTrue(!helper.hasTrustedIp(uuid, TRUST_IP),
                            "expected trusted login records cleared after password reset");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "管理员按用户名解析已知玩家并设置离线密码" })
    static void setPasswordByUsername(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("SetPassUser");
        helper.resetPlayerData(uuid);
        KnownPlayerService.recordKnownPlayer(uuid, "SetPassUser", OnlineAuthService.LoginMode.OFFLINE);
        helper.runCommandAsConsole("/auth setpassword SetPassUser newpass123 newpass123");
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(OfflineAuthService.isOfflineRegistered(uuid),
                            "expected offline password registered via username resolution");
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, "newpass123"),
                            "expected set password to be valid");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "设密两次密码不一致：提示错误，密码不变" })
    static void setPasswordMismatch(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("SetPassMismatch");
        helper.resetPlayerData(uuid);
        helper.registerPassword(uuid, "oldpass123");
        helper.runCommandAsConsole("/auth setpassword " + uuid + " aaa bbb");
        helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, "oldpass123"),
                "expected password unchanged after mismatch");
        helper.succeed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "管理员使用 Unicode、特殊符号与 Emoji 为玩家设密成功" })
    static void setPasswordUnicodeSymbolEmojiSuccess(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("SetPassUnicode");
        helper.resetPlayerData(uuid);
        String password = "密码!@#\uD83D\uDE00";
        helper.runCommandAsConsole("/auth setpassword " + uuid + " " + password + " " + password);
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(OfflineAuthService.isOfflineRegistered(uuid),
                            "expected Unicode password registered");
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, password),
                            "expected Unicode password verifiable");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "管理员对含中文与空格的用户名加引号执行 setpassword 与 remove" })
    static void setPasswordAndRemoveQuotedNonAsciiAndSpacedUsername(AuthGameTestBase helper) {
        String spacedName = "中文 玩家";
        UUID uuid = offlineUuid(spacedName);
        helper.resetPlayerData(uuid);
        KnownPlayerService.recordKnownPlayer(uuid, spacedName, OnlineAuthService.LoginMode.OFFLINE);
        String password = "密码!@#";

        helper.runCommandAsConsole("/auth setpassword \"中文 玩家\" " + password + " " + password);
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, password),
                            "expected password set via quoted non-ASCII spaced username");
                    helper.runCommandAsConsole("/auth remove \"中文 玩家\"");
                    helper.assertTrue(!OfflineAuthService.isOfflineRegistered(uuid),
                            "expected password removed via quoted non-ASCII spaced username");
                    helper.assertTrue(KnownPlayerService.findKnownPlayer(uuid) == null,
                            "expected known player entry removed");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "/auth remove 无参或单尾随空格时返回格式引导" })
    static void removeEmptyAndTrailingSpaceShowUsage(AuthGameTestBase helper) {
        String expectedUsage = AuthTranslations.textForConfiguredLanguage("auth.error.usage.remove");
        List<String> noArgMsgs = helper.runCommandAsAdminCapturing("/auth remove");
        helper.assertTrue(noArgMsgs.contains(expectedUsage), "expected usage on 0 args, got " + noArgMsgs);
        List<String> trailingSpaceMsgs = helper.runCommandAsAdminCapturing("/auth remove ");
        helper.assertTrue(trailingSpaceMsgs.contains(expectedUsage),
                "expected usage on trailing space, got " + trailingSpaceMsgs);
        helper.succeed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "setpassword 漏写目标玩家时绝不回显密码或触发 player_not_found" })
    static void setPasswordMissingTargetDoesNotEchoPassword(AuthGameTestBase helper) {
        String expectedUsage = AuthTranslations.textForConfiguredLanguage("auth.error.usage.setpassword");
        String expectedMismatch = AuthTranslations.textForConfiguredLanguage("auth.error.password_mismatch");

        List<String> noArgMsgs = helper.runCommandAsAdminCapturing("/auth setpassword");
        helper.assertTrue(noArgMsgs.contains(expectedUsage), "expected usage on 0 args, got " + noArgMsgs);

        List<String> trailingSpaceMsgs = helper.runCommandAsAdminCapturing("/auth setpassword ");
        helper.assertTrue(trailingSpaceMsgs.contains(expectedUsage),
                "expected usage on trailing space, got " + trailingSpaceMsgs);

        List<String> oneSegMsgs = helper.runCommandAsAdminCapturing("/auth setpassword SecretPw");
        helper.assertTrue(oneSegMsgs.contains(expectedUsage), "expected usage on 1 segment, got " + oneSegMsgs);
        helper.assertTrue(oneSegMsgs.stream().noneMatch(msg -> msg.contains("SecretPw")),
                "password must never be echoed in " + oneSegMsgs);

        List<String> oneSegSpaceMsgs = helper.runCommandAsAdminCapturing("/auth setpassword SecretPw ");
        helper.assertTrue(oneSegSpaceMsgs.contains(expectedUsage),
                "expected usage on 1 segment with trailing space, got " + oneSegSpaceMsgs);
        helper.assertTrue(oneSegSpaceMsgs.stream().noneMatch(msg -> msg.contains("SecretPw")),
                "password must never be echoed in " + oneSegSpaceMsgs);

        List<String> twoSegSameMsgs = helper.runCommandAsAdminCapturing("/auth setpassword SecretPw SecretPw");
        helper.assertTrue(twoSegSameMsgs.contains(expectedUsage),
                "expected usage on missing target with 2 identical segments, got " + twoSegSameMsgs);
        helper.assertTrue(twoSegSameMsgs.stream().noneMatch(msg -> msg.contains("SecretPw")),
                "password must never be echoed in " + twoSegSameMsgs);

        List<String> threeSegMismatchMsgs = helper
                .runCommandAsAdminCapturing("/auth setpassword SecretPw aaa bbb");
        helper.assertTrue(threeSegMismatchMsgs.contains(expectedMismatch),
                "expected mismatch before player lookup, got " + threeSegMismatchMsgs);
        helper.assertTrue(threeSegMismatchMsgs.stream().noneMatch(msg -> msg.contains("SecretPw")),
                "password must never be echoed as unknown player in " + threeSegMismatchMsgs);

        helper.succeed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "setpassword 与 remove 的 KNOWN_PLAYERS Tab 补全支持引号与自动转义" })
    static void adminTargetTabCompletionSupportsQuotedAndEscapedNames(AuthGameTestBase helper) {
        UUID asciiUuid = offlineUuid("TabAsciiUser");
        UUID cjkUuid = offlineUuid("中文 空格用户");
        helper.resetPlayerData(asciiUuid);
        helper.resetPlayerData(cjkUuid);
        KnownPlayerService.recordKnownPlayer(asciiUuid, "TabAsciiUser", OnlineAuthService.LoginMode.OFFLINE);
        KnownPlayerService.recordKnownPlayer(cjkUuid, "中文 空格用户", OnlineAuthService.LoginMode.OFFLINE);

        List<String> setAscii = helper.completeCommandAsAdmin("/auth setpassword Tab");
        helper.assertTrue(setAscii.contains("TabAsciiUser"), "expected TabAsciiUser in " + setAscii);

        List<String> removeAscii = helper.completeCommandAsAdmin("/auth remove Tab");
        helper.assertTrue(removeAscii.contains("TabAsciiUser"), "expected TabAsciiUser in " + removeAscii);

        List<String> setUnquotedCjk = helper.completeCommandAsAdmin("/auth setpassword 中文");
        helper.assertTrue(setUnquotedCjk.contains("\"中文 空格用户\""),
                "expected quoted suggestion in " + setUnquotedCjk);

        List<String> removeQuotedCjk = helper.completeCommandAsAdmin("/auth remove \"中文");
        helper.assertTrue(removeQuotedCjk.contains("\"中文 空格用户\""),
                "expected quoted suggestion when prefix starts with quote, got " + removeQuotedCjk);

        helper.resetPlayerData(asciiUuid);
        helper.resetPlayerData(cjkUuid);
        helper.succeed();
    }
}
