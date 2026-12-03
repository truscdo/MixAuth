// ============================================================================
// 离线注册/登录链：
//   整个类共享一次服务器会话（基类 @BeforeAll 只启动一次服务器），因此各
//   步骤共用同一个玩家库并严格按序执行。MCProtocolLib 离线客户端使用随机
//   v4 client UUID，通过 mock 让 Mojang profile 预检稳定返回 404，再进入离线链。
//
// 四次连接顺序：
//   ① 未注册玩家 → 注册提示 → /register 注册并自动登录
//   ② 重进 → 登录提示 → 正确密码放行
//   ③ 重进 → 连续三次错误密码 → 临时封禁并断线
//   ④ 封禁期间重进 → 被拒绝（disconnect）
//
// 运行：matrix-it.bat --offline，或
//   gradlew integrationTest -Plct.layer=offline -Pminecraft_version=1.21.5 ...
// ============================================================================
package io.github.truscdo.mixauth.loginchain.scenario;

import io.github.truscdo.mixauth.loginchain.LoginChainITBase;
import io.github.truscdo.mixauth.loginchain.McClientDriver;
import io.github.truscdo.mixauth.loginchain.Processes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import static org.junit.jupiter.api.Assertions.assertTrue;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Tag("offline")
public class OfflineChainIT extends LoginChainITBase {

    /** 测试使用的离线玩家名。 */
    private static final String USER = "TestPlayer";
    /** Unicode 密码 E2E 测试使用的独立离线玩家名与密码。 */
    private static final String UNICODE_USER = "UnicodeUser";
    private static final String UNICODE_PASSWORD = "密码!@#\uD83D\uDE002026";

    @Override
    protected boolean useMock() {
        return true;
    }

    @BeforeAll
    void configureOfflineProfileLookup() {
        assertTrue(mock.setMode("404", "online"), "mock /_mock/mode switch failed");
    }

    @Test
    @Order(1)
    @DisplayName("离线链①：注册提示 → 注册自动登录")
    public void s1RegisterPromptAndAutoLogin() throws Exception {
        try (McClientDriver.ClientRun r = McClientDriver.launchOffline("S1", USER)) {
            assertTrue(r.awaitJoin(90), () -> failMsg("离线链① 入服", "Server was successfully joined", r));
            assertTrue(r.awaitNewChat("You are not registered. Use /register", 30),
                    () -> failMsg("离线链① 客户端", "You are not registered. Use /register", r));
            assertTrue(r.awaitServerLog("auth precheck routing", 30),
                    () -> failMsgServer("auth precheck routing", r));
            r.sendCommand("register " + PASSWORD + " " + PASSWORD);
            assertTrue(r.awaitNewChat("Registration successful. Logged in automatically.", 30),
                    () -> failMsg("离线链① 客户端", "Registration successful. Logged in automatically.", r));
        }
        Processes.log("  PASS: 离线链①");
    }

    @Test
    @Order(2)
    @DisplayName("离线链②：重进登录提示 → 正确密码放行")
    public void s2RejoinPromptAndLoginCorrect() throws Exception {
        try (McClientDriver.ClientRun r = McClientDriver.launchOffline("S2", USER)) {
            assertTrue(r.awaitJoin(90), () -> failMsg("离线链② 入服", "Server was successfully joined", r));
            assertTrue(r.awaitNewChat("This account is registered. Use /login", 30),
                    () -> failMsg("离线链② 客户端", "This account is registered. Use /login", r));
            assertTrue(r.awaitServerLog("auth precheck routing " + USER, 30),
                    () -> failMsgServer("auth precheck routing " + USER, r));
            r.sendCommand("login " + PASSWORD);
            assertTrue(r.awaitNewChat("Login successful.", 30),
                    () -> failMsg("离线链② 客户端", "Login successful.", r));
        }
        Processes.log("  PASS: 离线链②");
    }

    @Test
    @Order(3)
    @DisplayName("离线链③：三次错误密码 → 临时封禁断线")
    public void s3ThreeWrongPasswordsBlock() throws Exception {
        try (McClientDriver.ClientRun r = McClientDriver.launchOffline("S3", USER)) {
            assertTrue(r.awaitJoin(90), () -> failMsg("离线链③ 入服", "Server was successfully joined", r));
            assertTrue(r.awaitNewChat("This account is registered. Use /login", 30),
                    () -> failMsg("离线链③ 客户端", "This account is registered. Use /login", r));
            r.sendCommand("login wrongpass");
            assertTrue(r.awaitNewChat("Incorrect password. 2 attempts remaining.", 30),
                    () -> failMsg("离线链③ 客户端", "Incorrect password. 2 attempts remaining.", r));
            r.sendCommand("login wrongpass");
            assertTrue(r.awaitNewChat("Incorrect password. 1 attempts remaining.", 30),
                    () -> failMsg("离线链③ 客户端", "Incorrect password. 1 attempts remaining.", r));
            r.sendCommand("login wrongpass");
            assertTrue(r.awaitDisconnectReason("Too many incorrect password attempts.", 30),
                    () -> failMsg("离线链③ 客户端", "Too many incorrect password attempts.", r));
        }
        Processes.log("  PASS: 离线链③");
    }

    @Test
    @Order(4)
    @DisplayName("离线链④：封禁中重进被拒")
    public void s4BlockedRejoin() throws Exception {
        try (McClientDriver.ClientRun r = McClientDriver.launchOffline("S4", USER)) {
            assertTrue(r.awaitDisconnectReason("temporarily blocked from joining", 90),
                    () -> failMsg("离线链④ 客户端", "temporarily blocked from joining", r));
        }
        Processes.log("  PASS: 离线链④");
    }

    @Test
    @Order(5)
    @DisplayName("离线链⑤：Unicode/符号/Emoji 密码注册自动登录")
    public void s5RegisterUnicodePassword() throws Exception {
        try (McClientDriver.ClientRun r = McClientDriver.launchOffline("S5", UNICODE_USER)) {
            assertTrue(r.awaitJoin(90), () -> failMsg("离线链⑤ 入服", "Server was successfully joined", r));
            assertTrue(r.awaitNewChat("You are not registered. Use /register", 30),
                    () -> failMsg("离线链⑤ 客户端", "You are not registered. Use /register", r));
            r.sendCommand("register " + UNICODE_PASSWORD + " " + UNICODE_PASSWORD);
            assertTrue(r.awaitNewChat("Registration successful. Logged in automatically.", 30),
                    () -> failMsg("离线链⑤ 客户端", "Registration successful. Logged in automatically.", r));
        }
        Processes.log("  PASS: 离线链⑤");
    }

    @Test
    @Order(6)
    @DisplayName("离线链⑥：Unicode/符号/Emoji 密码重进登录放行")
    public void s6LoginUnicodePassword() throws Exception {
        try (McClientDriver.ClientRun r = McClientDriver.launchOffline("S6", UNICODE_USER)) {
            assertTrue(r.awaitJoin(90), () -> failMsg("离线链⑥ 入服", "Server was successfully joined", r));
            assertTrue(r.awaitNewChat("This account is registered. Use /login", 30),
                    () -> failMsg("离线链⑥ 客户端", "This account is registered. Use /login", r));
            r.sendCommand("login " + UNICODE_PASSWORD);
            assertTrue(r.awaitNewChat("Login successful.", 30),
                    () -> failMsg("离线链⑥ 客户端", "Login successful.", r));
        }
        Processes.log("  PASS: 离线链⑥");
    }
}
