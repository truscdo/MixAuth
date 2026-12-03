package io.github.truscdo.mixauth.gametest;

import io.github.truscdo.mixauth.PasswordHasher;
import io.github.truscdo.mixauth.offline.OfflineAuthService;
import io.github.truscdo.mixauth.offline.OfflineAuthSessionService;
import io.github.truscdo.mixauth.online.OnlineAuthService;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.GameType;
import net.neoforged.testframework.annotation.TestHolder;
import net.neoforged.testframework.gametest.EmptyTemplate;
import net.neoforged.testframework.gametest.GameTestPlayer;

import java.util.UUID;

/**
 * 注册流程测试。
 * <p>
 * 覆盖 {@code RegisterCommand} 的 P0 分支与特殊密码输入边界：REGISTER 阶段注册成功
 * （含 Unicode/符号/Emoji 密码）、两次密码不一致、空参/多余空格/非法字符/72 字节超限提示、
 * 以及阶段检查前置行为。
 */
public class RegisterFlowGameTest extends AuthGameTestBase {

    public RegisterFlowGameTest(GameTestInfo info) {
        super(info);
    }

    /** RG-01 专用 IP：注册成功会记录信任窗口，须与其他用例隔离避免共享 IP 干扰。 */
    private static final String REGISTER_IP = "203.0.113.41";
    private static final String FAKE_IP = "203.0.113.1";
    private static final String UNICODE_IP = "203.0.113.103";
    private static final String ERR_IP = "203.0.113.104";
    private static final String LOGIN_STAGE_IP = "203.0.113.105";

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "REGISTER 阶段注册成功：密码落库、待认证清除、恢复原游戏模式与失明、自动登录" })
    static void registerSuccess(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("RegisterOk");
        helper.resetPlayerData(uuid);
        GameTestPlayer player = helper.joinServer("RegisterOk", uuid, OnlineAuthService.LoginMode.OFFLINE,
                REGISTER_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.REGISTER);
        helper.runCommand(player, "/register pw123456 pw123456");
        // BCrypt 哈希为异步：等待完成（落库 + 自动登录）后再断言。
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(OfflineAuthService.isOfflineRegistered(uuid),
                            "expected offline password to be registered");
                    helper.assertNoPending(player);
                    // 隔离解除后恢复为进服时的原游戏模式（gameTestServer 默认为创造模式），即不再处于旁观者。
                    helper.assertTrue(player.gameMode.getGameModeForPlayer() != GameType.SPECTATOR,
                            "expected original game mode restored after login, but still spectator");
                    helper.assertTrue(!player.hasEffect(MobEffects.BLINDNESS),
                            "expected blindness removed after login");
                    // 等待期间并行测试的进服/离开广播可能混入，故断言「存在」而非「最后一条」。
                    helper.assertAnyMessage(player, "auth.message.register_success_auto_login");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "两次密码不一致：注册失败提示，密码不落库，保持 REGISTER 待认证" })
    static void passwordMismatch(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("RegisterMismatch");
        helper.resetPlayerData(uuid);
        GameTestPlayer player = helper.joinServer("RegisterMismatch", uuid, OnlineAuthService.LoginMode.OFFLINE,
                FAKE_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.REGISTER);
        helper.runCommand(player, "/register pw123456 pw654321");
        helper.assertTrue(!OfflineAuthService.isOfflineRegistered(uuid), "expected password NOT to be registered");
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.REGISTER);
        helper.assertLastMessage(player, "auth.error.password_mismatch");
        helper.succeed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "REGISTER 阶段使用 Unicode、特殊符号与 Emoji 密码注册成功并自动登录" })
    static void registerUnicodeSymbolEmojiSuccess(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("RegisterUnicode");
        helper.resetPlayerData(uuid);
        String password = "密码!@#\uD83D\uDE00";
        GameTestPlayer player = helper.joinServer("RegisterUnicode", uuid, OnlineAuthService.LoginMode.OFFLINE,
                UNICODE_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.REGISTER);
        helper.runCommand(player, "/register " + password + " " + password);
        helper.startSequence()
                .thenExecuteAfter(20, () -> {
                    helper.assertTrue(OfflineAuthService.isOfflineRegistered(uuid),
                            "expected Unicode offline password registered");
                    helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, password),
                            "expected Unicode password verifiable");
                    helper.assertNoPending(player);
                    helper.assertAnyMessage(player, "auth.message.register_success_auto_login");
                })
                .thenSucceed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "REGISTER 阶段空参、多余空格、全角空格及 72 字节超限均返回精准提示" })
    static void registerValidationErrors(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("RegisterErr");
        helper.resetPlayerData(uuid);
        GameTestPlayer player = helper.joinServer("RegisterErr", uuid, OnlineAuthService.LoginMode.OFFLINE, ERR_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.REGISTER);

        helper.runCommand(player, "/register");
        helper.assertLastMessage(player, "auth.error.usage.register");

        helper.runCommand(player, "/register ");
        helper.assertLastMessage(player, "auth.error.usage.register");

        helper.runCommand(player, "/register onlyone");
        helper.assertLastMessage(player, "auth.error.usage.register");

        helper.runCommand(player, "/register a b c");
        helper.assertLastMessage(player, "auth.error.usage.register");

        helper.runCommand(player, "/register 密码\u3000密码");
        helper.assertLastMessage(player, "auth.error.password_illegal_characters");

        String tooManyBytes = "中".repeat(25);
        helper.runCommand(player, "/register " + tooManyBytes + " " + tooManyBytes);
        helper.assertLastMessage(player, "auth.error.password_policy.too_many_bytes", PasswordHasher.MAX_INPUT_BYTES);

        helper.assertTrue(!OfflineAuthService.isOfflineRegistered(uuid), "expected password NOT registered");
        helper.succeed();
    }

    @GameTest
    @EmptyTemplate
    @TestHolder(description = { "LOGIN 阶段 /register 先校验格式：格式错误提示用法，格式合法才提示已注册登录" })
    static void registerInLoginStageValidatesFormatFirst(AuthGameTestBase helper) {
        UUID uuid = offlineUuid("RegisterStage");
        helper.resetPlayerData(uuid);
        helper.registerPassword(uuid, "pw123456");
        GameTestPlayer player = helper.joinServer("RegisterStage", uuid, OnlineAuthService.LoginMode.OFFLINE,
                LOGIN_STAGE_IP);
        helper.assertPendingStage(player, OfflineAuthSessionService.OfflineAuthStage.LOGIN);
        helper.runCommand(player, "/register");
        helper.assertLastMessage(player, "auth.error.usage.register");
        helper.runCommand(player, "/register Zq9xkLmW Zq9xkLmW");
        helper.assertAnyMessage(player, "auth.error.account_already_registered_login");
        helper.assertTrue(OfflineAuthService.verifyOfflinePassword(uuid, "pw123456"),
                "existing password must stay unchanged");
        helper.succeed();
    }
}
