package io.github.truscdo.mixauth.loginchain.scenario;

import io.github.truscdo.mixauth.loginchain.LoginChainITBase;
import io.github.truscdo.mixauth.loginchain.McClientDriver;
import io.github.truscdo.mixauth.loginchain.Processes;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 白名单辅助功能端到端测试：开启原版白名单与 Mock Mojang API 时，验证同名正版/离线仅放行已加白的一方，
 * 且 {@code /auth whitelist remove} 与原版一致，成功移除后按 {@code enforce-whitelist} 踢人。
 */
@Tag("online")
public class WhitelistChainIT extends LoginChainITBase {

    private static final String NOT_WHITELISTED_REASON = "multiplayer.disconnect.not_whitelisted";

    private static UUID offlineUuid(String username) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
    }

    private static UUID mockYggdrasilUuid(String username) {
        return UUID.nameUUIDFromBytes(("YggdrasilTest:" + username).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("白名单 E2E：同名正版与离线玩家仅允许对应模式已加白名单的一方入服")
    public void sameNameOnlineAndOfflineStrictlyIsolatedByWhitelist() throws Exception {
        String username = "WlDualUser";
        String offlineUuidStr = offlineUuid(username).toString();
        String onlineUuidStr = mockYggdrasilUuid(username).toString();

        assertTrue(mock.setMode("online", "online"), "mock /_mock/mode switch failed");
        cleanupPlayerAndWhitelist(username);

        try {
            server.rcon("whitelist on");

            // 未加白名单时正版与离线均被原版白名单拦截
            try (McClientDriver.ClientRun blockedOnline = McClientDriver.launchYggdrasil("WL-BLOCK-ON", username)) {
                assertTrue(blockedOnline.awaitDisconnectReason(NOT_WHITELISTED_REASON, 60),
                        () -> failMsg("unlisted online client", NOT_WHITELISTED_REASON, blockedOnline));
            }
            try (McClientDriver.ClientRun blockedOffline = McClientDriver.launchOffline("WL-BLOCK-OFF", username)) {
                assertTrue(blockedOffline.awaitDisconnectReason(NOT_WHITELISTED_REASON, 60),
                        () -> failMsg("unlisted offline client", NOT_WHITELISTED_REASON, blockedOffline));
            }

            // 仅添加 OFFLINE：离线可入服，同名正版仍被拦截
            server.rcon("/auth whitelist add OFFLINE " + username);
            assertTrue(awaitWhitelistContains(offlineUuidStr, 10),
                    () -> "expected offline UUID in /auth whitelist list: " + server.rcon("/auth whitelist list"));

            try (McClientDriver.ClientRun blockedOnline = McClientDriver.launchYggdrasil("WL-OFF-ONLY-ON", username)) {
                assertTrue(blockedOnline.awaitDisconnectReason(NOT_WHITELISTED_REASON, 60),
                        () -> failMsg("online client rejected when only OFFLINE whitelisted",
                                NOT_WHITELISTED_REASON, blockedOnline));
            }
            try (McClientDriver.ClientRun allowedOffline = McClientDriver.launchOffline("WL-OFF-PASS", username)) {
                assertTrue(allowedOffline.awaitJoin(90),
                        () -> failMsg("offline client allowed when OFFLINE whitelisted",
                                "Server was successfully joined", allowedOffline));
            }

            // 添加 ONLINE 并移除 OFFLINE：正版可入服，离线被拦截
            server.rcon("/auth whitelist add ONLINE " + username);
            assertTrue(awaitWhitelistContains(onlineUuidStr, 15),
                    () -> "expected online Mojang UUID in /auth whitelist list: "
                            + server.rcon("/auth whitelist list"));
            server.rcon("/auth whitelist remove OFFLINE " + username);
            assertTrue(awaitWhitelistMissing(offlineUuidStr, 10),
                    () -> "expected offline UUID removed: " + server.rcon("/auth whitelist list"));

            try (McClientDriver.ClientRun blockedOffline = McClientDriver.launchOffline("WL-ON-ONLY-OFF", username)) {
                assertTrue(blockedOffline.awaitDisconnectReason(NOT_WHITELISTED_REASON, 60),
                        () -> failMsg("offline client rejected after OFFLINE removed",
                                NOT_WHITELISTED_REASON, blockedOffline));
            }
            try (McClientDriver.ClientRun allowedOnline = McClientDriver.launchYggdrasil("WL-ON-PASS", username)) {
                assertTrue(allowedOnline.awaitJoin(90),
                        () -> failMsg("online client allowed when ONLINE whitelisted",
                                "Server was successfully joined", allowedOnline));
            }
            Processes.log("  PASS: 白名单同名正版/离线隔离");
        } finally {
            server.rcon("whitelist off");
            cleanupPlayerAndWhitelist(username);
        }
    }

    @Test
    @DisplayName("白名单 E2E：remove 与原版一致，enforce-whitelist=true 时踢出不在名单上的在线玩家")
    public void removeKicksOnlinePlayerLikeVanilla() throws Exception {
        // 依赖 templates/server.properties 中的 enforce-whitelist=true；注意 1.21.1–1.21.8 原版
        // kickUnlistedPlayers 只判断 enforce-whitelist 而不检查 whitelist 开关（1.21.11+ 才同时检查），
        // 因此各用例须在客户端断开后再调用 cleanupPlayerAndWhitelist，避免误踢仍在线的测试客户端。
        String username = "WlOnlineKick";
        String onlineUuidStr = mockYggdrasilUuid(username).toString();

        assertTrue(mock.setMode("online", "online"), "mock /_mock/mode switch failed");
        cleanupPlayerAndWhitelist(username);

        try {
            server.rcon("whitelist on");
            server.rcon("/auth whitelist add ONLINE " + username);
            assertTrue(awaitWhitelistContains(onlineUuidStr, 15),
                    () -> "expected online UUID in whitelist: " + server.rcon("/auth whitelist list"));

            try (McClientDriver.ClientRun online = McClientDriver.launchYggdrasil("WL-LIVE", username)) {
                assertTrue(online.awaitJoin(90),
                        () -> failMsg("whitelisted online join", "Server was successfully joined", online));

                server.rcon("/auth whitelist remove ONLINE " + username);
                assertTrue(awaitWhitelistMissing(onlineUuidStr, 10),
                        () -> "expected online UUID removed: " + server.rcon("/auth whitelist list"));

                // 与原版 /whitelist remove 一致：enforce-whitelist=true 时踢出已不在白名单中的在线玩家
                assertTrue(online.awaitDisconnectReason(NOT_WHITELISTED_REASON, 15),
                        "removing whitelist entry must kick the now-unlisted online player");
            }

            // 下次重新连接时白名单生效阻止入服
            try (McClientDriver.ClientRun rejoined = McClientDriver.launchYggdrasil("WL-REJOIN", username)) {
                assertTrue(rejoined.awaitDisconnectReason(NOT_WHITELISTED_REASON, 60),
                        () -> failMsg("rejoin after whitelist removal", NOT_WHITELISTED_REASON, rejoined));
            }
            Processes.log("  PASS: 白名单 remove 与原版一致踢出在线玩家");
        } finally {
            server.rcon("whitelist off");
            cleanupPlayerAndWhitelist(username);
        }
    }

    private void cleanupPlayerAndWhitelist(String username) {
        server.rcon("/auth whitelist remove ONLINE " + offlineUuid(username));
        server.rcon("/auth whitelist remove ONLINE " + mockYggdrasilUuid(username));
        server.rcon("/auth whitelist remove OFFLINE " + offlineUuid(username));
        server.rcon("/auth whitelist remove OFFLINE " + mockYggdrasilUuid(username));
        server.rcon("/auth remove " + offlineUuid(username));
        server.rcon("/auth remove " + mockYggdrasilUuid(username));
    }

    private boolean awaitWhitelistContains(String needle, int timeoutSec) {
        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
        while (System.currentTimeMillis() < deadline) {
            String out = server.rcon("/auth whitelist list");
            if (out != null && out.contains(needle)) {
                return true;
            }
            Processes.sleepMs(150);
        }
        return false;
    }

    private boolean awaitWhitelistMissing(String needle, int timeoutSec) {
        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
        while (System.currentTimeMillis() < deadline) {
            String out = server.rcon("/auth whitelist list");
            if (out != null && !out.contains(needle)) {
                return true;
            }
            Processes.sleepMs(150);
        }
        return false;
    }
}
