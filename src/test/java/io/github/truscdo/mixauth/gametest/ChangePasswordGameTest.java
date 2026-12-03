package io.github.truscdo.mixauth.gametest;

import io.github.truscdo.mixauth.localization.AuthTranslations;
import io.github.truscdo.mixauth.offline.OfflineAuthService;
import io.github.truscdo.mixauth.offline.OfflineAuthSessionService;
import io.github.truscdo.mixauth.online.OnlineAuthService;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestInfo;
import net.neoforged.testframework.annotation.TestHolder;
import net.neoforged.testframework.gametest.EmptyTemplate;
import net.neoforged.testframework.gametest.GameTestPlayer;

import java.util.UUID;

/**
 * 玩家自助改密（{@code /auth changepassword}）测试。
 */
public class ChangePasswordGameTest extends AuthGameTestBase {

    public ChangePasswordGameTest(GameTestInfo info) {
        super(info);
    }

    private static final String CHANGE_IP = "203.0.113.81";
    private static final String MISMATCH_IP = "203.0.113.82";
    private static final String UNREGISTERED_IP = "203.0.113.83";
    private static final String UNICODE_IP = "203.0.113.106";
    private static final String EMPTY_USAGE_IP = "203.0.113.107";
    private static final String UNREGISTERED_EMPTY_IP = "203.0.113.108";

    /**
     * 预置注册密码后进服并登录成功，得到一个已认证（无待认证）的玩家。
     */
    private static GameTestPlayer joinAuthenticated(AuthGameTestBase helper, String username, UUID uuid, String ip) {
        helper.resetPlayerData(uuid);
        helper.registerPassword(uuid, "oldpass123");
        GameTestPlayer player = helper.joinServer(username, uuid, OnlineAuthService.LoginMode.OFFLINE, ip);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);
        helper.runCommand(player, "/login oldpass123");
        return player;
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "已认证玩家改密成功：新密码生效、旧密码失效、免密记录被清除" })
    static void changePasswordSuccess(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("ChangeOk");
        GameTestPlayer player = joinAuthenticated(helper, "ChangeOk", uuid, CHANGE_IP);
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertNoPending(player);
                    helper.runCommand(player, "/auth changepassword newpass123 newpass123");
                })
                .thenExecuteAfter(20, () -> {
                    String lang = AuthTranslations.resolveLanguage(player);
                    helper.assertAnyMessage(player, "auth.command.password_change.success",
                            OfflineAuthService.describeTrustedLoginWindow(lang));
                    helper.assertTrue(!OfflineAuthService.verifyOfflinePassword(uuid, "oldpass123"),
                            "expected old password to be invalid after change");
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, "newpass123"),
                            "expected new password to be valid after change");
                    helper.assertTrue(!helper.hasTrustedIp(uuid, CHANGE_IP),
                            "expected trusted login records cleared after password change");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "改密两次密码不一致：提示错误，密码不变" })
    static void changePasswordMismatch(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("ChangeMismatch");
        GameTestPlayer player = joinAuthenticated(helper, "ChangeMismatch", uuid, MISMATCH_IP);
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertNoPending(player);
                    helper.runCommand(player, "/auth changepassword aaa bbb");
                    helper.assertAnyMessage(player, "auth.error.password_mismatch");
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, "oldpass123"),
                            "expected password unchanged after mismatch");
                    helper.assertNoPending(player);
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "未注册离线密码的玩家（ONLINE 模式）改密：提示先注册，不落库" })
    static void changePasswordNotRegistered(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("ChangeUnreg");
        helper.resetPlayerData(uuid);
        GameTestPlayer player = helper.joinServer("ChangeUnreg", uuid, OnlineAuthService.LoginMode.ONLINE,
                UNREGISTERED_IP);
        helper.assertNoPending(player);
        helper.runCommand(player, "/auth changepassword pw123456 pw123456");
        helper.assertAnyMessage(player, "auth.error.no_offline_password_register");
        helper.assertTrue(!OfflineAuthService.isOfflineRegistered(uuid), "expected no password to be registered");
        helper.succeed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "已认证玩家使用 Unicode、特殊符号与 Emoji 改密成功" })
    static void changePasswordUnicodeSymbolEmojiSuccess(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("ChangeUnicode");
        String newPassword = "新密码!@#\uD83D\uDE00";
        GameTestPlayer player = joinAuthenticated(helper, "ChangeUnicode", uuid, UNICODE_IP);
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertNoPending(player);
                    helper.runCommand(player, "/auth changepassword " + newPassword + " " + newPassword);
                })
                .thenExecuteAfter(20, () -> {
                    String lang = AuthTranslations.resolveLanguage(player);
                    helper.assertAnyMessage(player, "auth.command.password_change.success",
                            OfflineAuthService.describeTrustedLoginWindow(lang));
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, newPassword),
                            "expected new Unicode password valid after change");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "已认证玩家无参或单尾随空格执行 /auth changepassword 返回格式引导" })
    static void changePasswordEmptyAndTrailingSpaceShowUsage(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("ChangeUsage");
        GameTestPlayer player = joinAuthenticated(helper, "ChangeUsage", uuid, EMPTY_USAGE_IP);
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertNoPending(player);
                    helper.runCommand(player, "/auth changepassword");
                    helper.assertLastMessage(player, "auth.error.usage.changepassword");
                    helper.runCommand(player, "/auth changepassword ");
                    helper.assertLastMessage(player, "auth.error.usage.changepassword");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "未注册离线密码玩家无参执行 /auth changepassword 时优先提示先注册" })
    static void changePasswordZeroArgsUnregisteredPromptsRegister(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("ChangeUnregZero");
        helper.resetPlayerData(uuid);
        GameTestPlayer player = helper.joinServer("ChangeUnregZero", uuid, OnlineAuthService.LoginMode.ONLINE,
                UNREGISTERED_EMPTY_IP);
        helper.assertNoPending(player);
        helper.runCommand(player, "/auth changepassword");
        helper.assertAnyMessage(player, "auth.error.no_offline_password_register");
        helper.succeed();
    }
}
