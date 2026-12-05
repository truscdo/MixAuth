// 在线加密握手与 hasJoined 返回 500 场景。
package io.github.truscdo.mixauth.loginchain.scenario;

import io.github.truscdo.mixauth.loginchain.LogMatcher;
import io.github.truscdo.mixauth.loginchain.LoginChainITBase;
import io.github.truscdo.mixauth.loginchain.LoginChainRunDir;
import io.github.truscdo.mixauth.loginchain.McClientDriver;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundHelloPacket;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("online")
public class OnlineHandshakePendingIT extends LoginChainITBase {

    private static UUID yggdrasilUuid(String username) {
        return UUID.nameUUIDFromBytes(
                ("YggdrasilTest:" + username).getBytes(StandardCharsets.UTF_8));
    }

    private void clearKnownPlayer(String username) {
        UUID profileUuid = yggdrasilUuid(username);
        String out = server.rcon("/auth remove " + profileUuid);
        assertTrue(out != null && out.contains(profileUuid.toString()),
                () -> "clear known player failed for " + username + "; rcon out: " + out);
    }

    @Test
    @DisplayName("在线握手：正常在线握手 → 以 Online 模式入服")
    public void onlineHandshakeM1() throws Exception {
        String username = "OnlineTester";
        clearKnownPlayer(username);
        try {
            assertTrue(mock.setMode("online", "online"), "mock /_mock/mode switch failed");
            try (McClientDriver.ClientRun r = McClientDriver.launchYggdrasil("M1", username)) {
                assertTrue(r.awaitJoin(90),
                        () -> failMsg("online handshake client", "Server was successfully joined", r));
                assertTrue(r.awaitServerLog("auth validation continuing online login", 30),
                        () -> failMsgServer("auth validation continuing online login", r));
            }
        } finally {
            clearKnownPlayer(username);
        }
    }

    @Test
    @DisplayName("在线握手：连续两次握手复用全局静态 RSA 公钥且默认不向 hasJoined 传 ip")
    public void onlineHandshakesReuseStaticKeyPairAndOmitIpByDefault() throws Exception {
        String user1 = "StaticKeyUser1";
        String user2 = "StaticKeyUser2";
        clearKnownPlayer(user1);
        clearKnownPlayer(user2);
        try {
            assertTrue(mock.setMode("online", "online"), "mock /_mock/mode switch failed");
            int mockOffset = LogMatcher.currentLength(LoginChainRunDir.mockLog());

            AtomicReference<byte[]> pubKey1 = new AtomicReference<>();
            try (McClientDriver.ClientRun r1 = McClientDriver.launchYggdrasil("KEY-REUSE-1", user1,
                    session -> session.addListener(new SessionAdapter() {
                        @Override
                        public void packetReceived(Session s, Packet packet) {
                            if (packet instanceof ClientboundHelloPacket hello) {
                                pubKey1.compareAndSet(null, hello.getPublicKey().getEncoded());
                            }
                        }
                    }))) {
                assertTrue(r1.awaitJoin(90),
                        () -> failMsg("key reuse client 1", "Server was successfully joined", r1));
            }

            AtomicReference<byte[]> pubKey2 = new AtomicReference<>();
            try (McClientDriver.ClientRun r2 = McClientDriver.launchYggdrasil("KEY-REUSE-2", user2,
                    session -> session.addListener(new SessionAdapter() {
                        @Override
                        public void packetReceived(Session s, Packet packet) {
                            if (packet instanceof ClientboundHelloPacket hello) {
                                pubKey2.compareAndSet(null, hello.getPublicKey().getEncoded());
                            }
                        }
                    }))) {
                assertTrue(r2.awaitJoin(90),
                        () -> failMsg("key reuse client 2", "Server was successfully joined", r2));
            }

            assertNotNull(pubKey1.get(), "first handshake must receive server RSA public key");
            assertNotNull(pubKey2.get(), "second handshake must receive server RSA public key");
            assertTrue(pubKey1.get().length > 0, "server RSA public key must not be empty");
            assertArrayEquals(pubKey1.get(), pubKey2.get(),
                    "consecutive online handshakes must reuse the server's static RSA key pair");

            assertTrue(LogMatcher.waitForPatternFrom(
                            LoginChainRunDir.mockLog(), "[mock] hasJoined username=" + user2, mockOffset, 5),
                    "expected mock hasJoined log for second client");
            assertFalse(LogMatcher.containsFrom(LoginChainRunDir.mockLog(), " ip=", mockOffset),
                    "hasJoined must not send ip parameter when prevent-proxy-connections=false");
        } finally {
            clearKnownPlayer(user1);
            clearKnownPlayer(user2);
        }
    }

    @Test
    @DisplayName("在线握手：hasJoined 返回 500 → 断线且不回退离线")
    public void hasJoined500Disconnects() throws Exception {
        String username = "HasJoinedTester";
        clearKnownPlayer(username);
        try {
            assertTrue(mock.setMode("online", "500"), "mock /_mock/mode switch failed");
            try (McClientDriver.ClientRun r = McClientDriver.launchYggdrasil("M4", username)) {
                assertTrue(r.awaitDisconnectReason("Online authentication failed: Internal server authentication error.", 90),
                        () -> failMsg("hasJoined500 client",
                                "Online authentication failed: Internal server authentication error.", r));
                assertTrue(r.awaitServerLog("auth validation failed after online handshake", 30),
                        () -> failMsgServer("auth validation failed after online handshake", r));
            }
        } finally {
            clearKnownPlayer(username);
        }
    }
}
