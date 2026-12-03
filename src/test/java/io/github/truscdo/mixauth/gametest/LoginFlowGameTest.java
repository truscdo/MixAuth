package io.github.truscdo.mixauth.gametest;

import io.github.truscdo.mixauth.AuthServerConfig;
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
 * 登录流程测试。
 * <p>
 * 覆盖 {@code LoginCommand} 的 P0 分支与特殊密码输入边界：正确密码登录成功、
 * Unicode/特殊符号/Emoji 登录成功、错误密码提示剩余次数、连续错误达上限触发临时封禁、
 * 以及空输入/多余空格/非法字符不消耗登录重试次数。
 */
public class LoginFlowGameTest extends AuthGameTestBase {

    public LoginFlowGameTest(GameTestInfo info) {
        super(info);
    }

    /** 各用例独立 IP：登录成功会记录信任窗口，共享 IP 会触发跨 UUID 干扰（trusted IP 共享判定）。 */
    private static final String LOGIN_IP = "203.0.113.51";
    private static final String WRONG_IP = "203.0.113.52";
    private static final String BLOCKED_IP = "203.0.113.53";
    private static final String UNICODE_IP = "203.0.113.101";
    private static final String FORMAT_ERR_IP = "203.0.113.102";

    /** 预置注册密码后以 OFFLINE 模式进服（无信任记录 → LOGIN 待认证阶段）。 */
    private static GameTestPlayer joinRegisteredPending(AuthGameTestBase helper, String username, UUID uuid,
            String ip) {
        return joinRegisteredPending(helper, username, uuid, ip, "pw123456");
    }

    private static GameTestPlayer joinRegisteredPending(AuthGameTestBase helper, String username, UUID uuid,
            String ip, String password) {
        helper.resetPlayerData(uuid);
        helper.registerPassword(uuid, password);
        return helper.joinServer(username, uuid, OnlineAuthService.LoginMode.OFFLINE, ip);
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "LOGIN 阶段输入正确密码：待认证清除、记录信任窗口、登录成功文案" })
    static void loginSuccess(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("LoginOk");
        GameTestPlayer player = joinRegisteredPending(helper, "LoginOk", uuid, LOGIN_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);
        helper.runCommand(player, "/login pw123456");
        // BCrypt 校验为异步：等待完成后断言状态与消息。
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertNoPending(player);
                    helper.assertTrue(OfflineAuthService.canBypassOfflineLogin(uuid, LOGIN_IP),
                            "expected trusted login window recorded for the login IP");
                    // 等待期间并行测试的进服/离开广播可能混入，故断言「存在」而非「最后一条」。
                    helper.assertAnyMessage(player, "auth.message.login_success");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "LOGIN 阶段输入错误密码（未达上限）：提示剩余次数，保持待认证" })
    static void wrongPasswordRemaining(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("LoginWrong");
        GameTestPlayer player = joinRegisteredPending(helper, "LoginWrong", uuid, WRONG_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);
        helper.runCommand(player, "/login wrongpassword");
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);
                    int remaining = AuthServerConfig.maxLoginAttempts() - 1;
                    helper.assertAnyMessage(player, "auth.error.password_incorrect_remaining", remaining);
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "连续错误达上限：临时封禁落库、玩家被断开、待认证清除" })
    static void tooManyFailuresBlocked(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("LoginBlocked");
        GameTestPlayer player = joinRegisteredPending(helper, "LoginBlocked", uuid, BLOCKED_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);
        int max = AuthServerConfig.maxLoginAttempts();
        for (int i = 0; i < max; i++) {
            helper.runCommand(player, "/login wrongpassword");
        }
        // 各次失败校验均为异步：等待所有完成（封禁落库 + 断开）后再断言。
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(OfflineAuthService.getOfflineLoginBlockRemainingMillis(uuid) > 0,
                            "expected temporary login block recorded");
                    helper.assertTrue(!player.connection.getConnection().isConnected(),
                            "expected player to be disconnected");
                    helper.assertNoPending(player);
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "LOGIN 阶段使用 Unicode、特殊符号与 Emoji 密码登录成功" })
    static void loginUnicodeSymbolEmojiSuccess(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("LoginUnicode");
        String password = "密码!@#\uD83D\uDE00";
        GameTestPlayer player = joinRegisteredPending(helper, "LoginUnicode", uuid, UNICODE_IP, password);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);
        helper.runCommand(player, "/login " + password);
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertNoPending(player);
                    helper.assertAnyMessage(player, "auth.message.login_success");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "LOGIN 阶段空输入、多余空格与非法字符不扣重试次数" })
    static void loginFormatErrorsDoNotConsumeAttempts(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("LoginFormat");
        GameTestPlayer player = joinRegisteredPending(helper, "LoginFormat", uuid, FORMAT_ERR_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);

        helper.runCommand(player, "/login");
        helper.assertLastMessage(player, "auth.error.password_blank");

        helper.runCommand(player, "/login ");
        helper.assertLastMessage(player, "auth.error.password_blank");

        helper.runCommand(player, "/login pw extra");
        helper.assertLastMessage(player, "auth.error.usage.login");

        helper.runCommand(player, "/login 密\u3000码");
        helper.assertLastMessage(player, "auth.error.password_illegal_characters");

        // 连续超出 maxLoginAttempts 次的格式错误仍不应触发封禁或消耗重试次数
        int max = AuthServerConfig.maxLoginAttempts();
        for (int i = 0; i < max + 2; i++) {
            helper.runCommand(player, "/login ");
        }
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);

        helper.runCommand(player, "/login pw123456");
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertNoPending(player);
                    helper.assertAnyMessage(player, "auth.message.login_success");
                })
                .thenSucceed();
    }
}
