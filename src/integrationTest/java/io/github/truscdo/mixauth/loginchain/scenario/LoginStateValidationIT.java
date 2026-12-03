package io.github.truscdo.mixauth.loginchain.scenario;

import io.github.truscdo.mixauth.loginchain.LoginChainITBase;
import io.github.truscdo.mixauth.loginchain.McClientDriver;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundHelloPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundHelloPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundKeyPacket;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("online")
public class LoginStateValidationIT extends LoginChainITBase {

    private static UUID yggdrasilUuid(String username) {
        return UUID.nameUUIDFromBytes(
                ("YggdrasilTest:" + username).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("登录校验：含空格、颜色符与中文的非法用户名全部被拒绝")
    public void invalidUsernamesRejected() throws Exception {
        assertTrue(mock.setMode("404", "online"), "mock /_mock/mode switch failed");
        String[] invalidNames = {"Bad Name", "§aColorUser", "中文玩家"};
        for (int i = 0; i < invalidNames.length; i++) {
            String name = invalidNames[i];
            try (McClientDriver.ClientRun r = McClientDriver.launchOffline("INVALID-" + i, name)) {
                assertTrue(r.awaitDisconnectReason("The client did not provide a valid username.", 60),
                        () -> failMsg("invalid username '" + name + "'",
                                "The client did not provide a valid username.", r));
            }
        }
    }

    @Test
    @DisplayName("登录校验：异步预检窗口期内重复发送 Login Start 立即断连且不投毒第二身份")
    public void duplicateHelloRejectedAndDoesNotPoisonVictim() throws Exception {
        String firstUser = "HelloFirstProbe";
        String victimUser = "HelloVictim";
        UUID firstUuid = UUID.randomUUID();
        UUID victimUuid = yggdrasilUuid(victimUser);
        UUID victimCanonicalOffline = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + victimUser).getBytes(StandardCharsets.UTF_8));
        server.rcon("/auth remove " + victimUuid);
        server.rcon("/auth remove " + victimCanonicalOffline);

        try {
            assertTrue(mock.setMode("slow404", "online"), "mock /_mock/mode switch failed");
            AtomicBoolean duplicateSent = new AtomicBoolean(false);
            try (McClientDriver.ClientRun r = McClientDriver.launchOffline("DUP-HELLO", firstUser, firstUuid,
                    session -> session.addListener(new SessionAdapter() {
                        @Override
                        public void packetSent(Session s, Packet packet) {
                            if (packet instanceof ServerboundHelloPacket
                                    && duplicateSent.compareAndSet(false, true)) {
                                s.send(new ServerboundHelloPacket(victimUser, victimUuid));
                            }
                        }
                    }))) {
                assertTrue(r.awaitDisconnectReason("", 60),
                        () -> failMsg("duplicate hello client", "disconnect", r));
                assertTrue(r.awaitServerLog("Duplicate Login Start packet", 30),
                        () -> failMsgServer("Duplicate Login Start packet", r));
            }

            // 验证受害正版玩家首次正常登录仍路由至 ONLINE 而非被投毒成离线 alias
            assertTrue(mock.setMode("online", "online"), "mock /_mock/mode switch failed");
            try (McClientDriver.ClientRun victim = McClientDriver.launchYggdrasil("VICTIM-CHECK", victimUser)) {
                assertTrue(victim.awaitJoin(90),
                        () -> failMsg("victim online login", "Server was successfully joined", victim));
                assertTrue(victim.awaitServerLog("auth validation continuing online login for " + victimUser, 30),
                        () -> failMsgServer("auth validation continuing online login for " + victimUser, victim));
            }
        } finally {
            server.rcon("/auth remove " + firstUuid);
            server.rcon("/auth remove " + victimUuid);
            server.rcon("/auth remove " + victimCanonicalOffline);
        }
    }

    @Test
    @DisplayName("登录校验：无待验证握手时发送 Key 包直接断开")
    public void unexpectedKeyPacketWithoutPendingHandshakeDisconnects() throws Exception {
        assertTrue(mock.setMode("404", "online"), "mock /_mock/mode switch failed");
        KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
        keyPairGenerator.initialize(1024);
        KeyPair dummyKeyPair = keyPairGenerator.generateKeyPair();
        KeyGenerator aesGenerator = KeyGenerator.getInstance("AES");
        aesGenerator.init(128);
        SecretKey dummySecret = aesGenerator.generateKey();

        AtomicBoolean sent = new AtomicBoolean(false);
        try (McClientDriver.ClientRun r = McClientDriver.launchOffline("UNEXP-KEY", "UnexpKeyUser", UUID.randomUUID(),
                session -> session.addListener(new SessionAdapter() {
                    @Override
                    public void packetSent(Session s, Packet packet) {
                        if (packet instanceof ServerboundHelloPacket && sent.compareAndSet(false, true)) {
                            s.send(new ServerboundKeyPacket(dummyKeyPair.getPublic(), dummySecret, new byte[]{1, 2, 3, 4}));
                        }
                    }
                }))) {
            assertTrue(r.awaitDisconnectReason("multiplayer.disconnect.invalid_packet", 60),
                    () -> failMsg("unexpected key packet", "multiplayer.disconnect.invalid_packet", r));
            assertTrue(r.awaitServerLog("auth unexpected key packet from", 30),
                    () -> failMsgServer("auth unexpected key packet from", r));
        }
    }

    @Test
    @DisplayName("登录校验：等待 hasJoined 期间重复发送 Key 包被原子拦截且无通道冲突")
    public void duplicateKeyPacketDuringHasJoinedDisconnectsCleanly() throws Exception {
        String username = "DupKeyOnlineUser";
        UUID profileUuid = yggdrasilUuid(username);
        server.rcon("/auth remove " + profileUuid);

        try {
            assertTrue(mock.setMode("online", "slow"), "mock /_mock/mode switch failed");
            AtomicReference<ClientboundHelloPacket> helloRef = new AtomicReference<>();
            AtomicBoolean duplicateKeySent = new AtomicBoolean(false);
            KeyGenerator aesGenerator = KeyGenerator.getInstance("AES");
            aesGenerator.init(128);
            SecretKey extraSecret = aesGenerator.generateKey();

            try (McClientDriver.ClientRun r = McClientDriver.launchYggdrasil("DUP-KEY", username,
                    session -> session.addListener(new SessionAdapter() {
                        @Override
                        public void packetReceived(Session s, Packet packet) {
                            if (packet instanceof ClientboundHelloPacket hello) {
                                helloRef.set(hello);
                            }
                        }

                        @Override
                        public void packetSent(Session s, Packet packet) {
                            if (packet instanceof ServerboundKeyPacket
                                    && helloRef.get() != null
                                    && duplicateKeySent.compareAndSet(false, true)) {
                                ClientboundHelloPacket hello = helloRef.get();
                                s.send(new ServerboundKeyPacket(
                                        hello.getPublicKey(), extraSecret, hello.getChallenge()));
                            }
                        }
                    }))) {
                assertTrue(r.awaitDisconnectReason("multiplayer.disconnect.invalid_packet", 90),
                        () -> failMsg("duplicate key packet", "multiplayer.disconnect.invalid_packet", r));
                assertTrue(r.awaitServerLog("Duplicate key packet from " + username, 30),
                        () -> failMsgServer("Duplicate key packet from " + username, r));
                assertFalse(r.awaitServerLog("Duplicate handler name", 1),
                        () -> failMsgServer("must not contain Duplicate handler name", r));
            }
        } finally {
            server.rcon("/auth remove " + profileUuid);
        }
    }
}
