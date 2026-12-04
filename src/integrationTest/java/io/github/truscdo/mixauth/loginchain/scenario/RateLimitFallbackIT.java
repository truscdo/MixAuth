// ============================================================================
// Mojang profile 预检查 429 限流自动回退场景（fallback_on_rate_limit = true,
// rate_limit_cooldown_seconds = 4）：
//   ① 标准离线 UUID 玩家在 429 限流期间免检直接进入离线验证；
//   ② 随机 UUID 离线玩家触发 429 回退正版握手拒登 → 冷却期内短路不发 HTTP 请求
//      → 冷却到期探针恢复后，同随机 UUID 玩家成功进入离线注册流程；
//   ③ 限流期间正版玩家首次入服直接经正版握手 + hasJoined 成功入服。
// ============================================================================
package io.github.truscdo.mixauth.loginchain.scenario;

import io.github.truscdo.mixauth.loginchain.LogMatcher;
import io.github.truscdo.mixauth.loginchain.LoginChainITBase;
import io.github.truscdo.mixauth.loginchain.LoginChainRunDir;
import io.github.truscdo.mixauth.loginchain.McClientDriver;
import io.github.truscdo.mixauth.loginchain.Processes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("online")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class RateLimitFallbackIT extends LoginChainITBase {

    private static final int COOLDOWN_SECONDS = 4;

    @Override
    protected boolean fallbackOnRateLimit() {
        return true;
    }

    @Override
    protected int rateLimitCooldownSeconds() {
        return COOLDOWN_SECONDS;
    }

    @Test
    @Order(1)
    @DisplayName("限流回退①：标准离线 UUID 在 429 期间免检进入离线验证")
    public void standardOfflineUuidImmuneToRateLimit() throws Exception {
        String username = "RateStdUser";
        UUID standardOfflineUuid = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
        assertTrue(mock.setMode("429", "online"), "mock /_mock/mode switch failed");

        int mockOffset = LogMatcher.currentLength(LoginChainRunDir.mockLog());
        try {
            try (McClientDriver.ClientRun r = McClientDriver.launchOffline("RL-STD", username, standardOfflineUuid)) {
                assertTrue(r.awaitJoin(90),
                        () -> failMsg("standard offline during 429", "Server was successfully joined", r));
                assertTrue(r.awaitServerLog(
                                "Offline UUID confirmed locally for " + username + " (STANDARD_OFFLINE)", 30),
                        () -> failMsgServer("Offline UUID confirmed locally for " + username + " (STANDARD_OFFLINE)", r));
                assertFalse(LogMatcher.containsFrom(
                                LoginChainRunDir.mockLog(), "profile lookup name=" + username, mockOffset),
                        "standard offline UUID must not trigger Mojang profile lookup");
            }
        } finally {
            server.rcon("/auth remove " + standardOfflineUuid);
        }
        Processes.log("  PASS: 限流回退① 标准离线免疫");
    }

    @Test
    @Order(2)
    @DisplayName("限流回退②：随机 UUID 拒登 → 冷却期短路不发请求 → 到期恢复后离线入服")
    public void randomUuidFallbackCooldownShortCircuitAndRecovery() throws Exception {
        String username = "FallbackUser";
        UUID clientUuid = UUID.randomUUID();
        UUID canonicalOfflineUuid = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
        String burstUsername = "FallbackBurst";
        UUID burstClientUuid = UUID.randomUUID();

        try {
            // 阶段 ①：限流触发正版握手拒绝
            assertTrue(mock.setMode("429", "online"), "mock /_mock/mode switch failed");
            int mockOffset1 = LogMatcher.currentLength(LoginChainRunDir.mockLog());
            int serverOffset1 = LogMatcher.currentLength(LoginChainRunDir.serverLog());
            long rateLimitedAtNanos;

            try (McClientDriver.ClientRun r = McClientDriver.launchOffline("RL-REJECT", username, clientUuid)) {
                assertTrue(r.awaitDisconnectReason("UnexpectedEncryptionException", 60),
                        () -> failMsg("429 fallback online handshake reject", "UnexpectedEncryptionException", r));
                rateLimitedAtNanos = System.nanoTime();
                assertTrue(r.awaitServerLog(
                                "routing " + username + " to online handshake via offline-UUID classification fallback",
                                30),
                        () -> failMsgServer(
                                "routing " + username + " to online handshake via offline-UUID classification fallback",
                                r));
                assertTrue(LogMatcher.waitForPatternFrom(
                                LoginChainRunDir.mockLog(), "profile lookup name=" + username, mockOffset1, 5),
                        "expected mock profile lookup log for " + username);
                assertFalse(LogMatcher.containsFrom(
                                LoginChainRunDir.serverLog(), "OfflineGate accepted " + username, serverOffset1),
                        "rejected fallback client must not enter OfflineGate");
            }

            // 阶段 ②：冷却期内立即用另一随机 UUID 未知玩家连接，校验短路不发 HTTP 请求
            int mockOffset2 = LogMatcher.currentLength(LoginChainRunDir.mockLog());
            try (McClientDriver.ClientRun r = McClientDriver.launchOffline("RL-COOLDOWN", burstUsername, burstClientUuid)) {
                assertTrue(r.awaitDisconnectReason("UnexpectedEncryptionException", 60),
                        () -> failMsg("cooldown short-circuit reject", "UnexpectedEncryptionException", r));
                assertTrue(r.awaitServerLog(
                                "routing " + burstUsername + " to online handshake via offline-UUID classification fallback",
                                30),
                        () -> failMsgServer(
                                "routing " + burstUsername + " to online handshake via offline-UUID classification fallback",
                                r));
                assertFalse(LogMatcher.containsFrom(
                                LoginChainRunDir.mockLog(), "profile lookup", mockOffset2),
                        "cooldown short-circuit must not send HTTP profile lookup");
            }

            // 阶段 ③：切换 mock 恢复 404，等待冷却窗口到期后同随机 UUID 离线注册入服
            assertTrue(mock.setMode("404", "online"), "mock /_mock/mode switch failed");
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - rateLimitedAtNanos);
            long waitMillis = (COOLDOWN_SECONDS * 1000L + 500L) - elapsedMillis;
            if (waitMillis > 0L) {
                Processes.sleepMs(waitMillis);
            }

            try (McClientDriver.ClientRun r = McClientDriver.launchOffline("RL-RECOVER", username, clientUuid)) {
                assertTrue(r.awaitJoin(90),
                        () -> failMsg("recovered offline join", "Server was successfully joined", r));
                assertTrue(r.awaitServerLog(
                                "Mojang profile lookup rate-limit probe succeeded for " + username, 30),
                        () -> failMsgServer(
                                "Mojang profile lookup rate-limit probe succeeded for " + username, r));
                assertTrue(r.awaitServerLog("auth precheck routing " + username, 30),
                        () -> failMsgServer("auth precheck routing " + username, r));
                assertTrue(r.awaitServerLog("auth OfflineGate accepted " + username, 30),
                        () -> failMsgServer("auth OfflineGate accepted " + username, r));
                assertTrue(r.awaitNewChat("You are not registered. Use /register", 30),
                        () -> failMsg("recovered register prompt", "You are not registered. Use /register", r));
                r.sendCommand("register " + PASSWORD + " " + PASSWORD);
                assertTrue(r.awaitNewChat("Registration successful. Logged in automatically.", 30),
                        () -> failMsg("recovered register complete", "Registration successful. Logged in automatically.", r));
            }
        } finally {
            server.rcon("/auth remove " + canonicalOfflineUuid);
        }
        Processes.log("  PASS: 限流回退② 拒登/冷却短路/到期恢复");
    }

    @Test
    @Order(3)
    @DisplayName("限流回退③：429 期间正版玩家首次入服成功")
    public void premiumPlayerFirstJoinSucceedsDuringRateLimit() throws Exception {
        String username = "RateOnlineUser";
        UUID yggdrasilUuid = UUID.nameUUIDFromBytes(
                ("YggdrasilTest:" + username).getBytes(StandardCharsets.UTF_8));
        server.rcon("/auth remove " + yggdrasilUuid);

        try {
            assertTrue(mock.setMode("429", "online"), "mock /_mock/mode switch failed");
            try (McClientDriver.ClientRun r = McClientDriver.launchYggdrasil("RL-ONLINE", username)) {
                assertTrue(r.awaitJoin(90),
                        () -> failMsg("premium first join during 429", "Server was successfully joined", r));
                assertTrue(r.awaitServerLog(
                                "routing " + username + " to online handshake via offline-UUID classification fallback",
                                30),
                        () -> failMsgServer(
                                "routing " + username + " to online handshake via offline-UUID classification fallback",
                                r));
                assertTrue(r.awaitServerLog("auth validation continuing online login for " + username, 30),
                        () -> failMsgServer("auth validation continuing online login for " + username, r));
            }
        } finally {
            server.rcon("/auth remove " + yggdrasilUuid);
        }
        Processes.log("  PASS: 限流回退③ 429 期间正版首登");
    }
}
