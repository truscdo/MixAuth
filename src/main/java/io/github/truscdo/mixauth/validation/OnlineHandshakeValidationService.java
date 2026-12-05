package io.github.truscdo.mixauth.validation;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.localization.AuthLocalizedText;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.login.ClientboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundKeyPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Crypt;
import net.minecraft.util.CryptException;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class OnlineHandshakeValidationService {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private OnlineHandshakeValidationService() {
    }

    public static boolean shouldIntercept(MinecraftServer server) {
        return !server.usesAuthentication();
    }

    /**
     * 开始正版握手。复用服务端启动时生成的全局静态 RSA-1024 密钥对（与原版一致），
     * 登记待处理握手并构造加密请求报文。
     */
    public static ClientboundHelloPacket beginValidation(
            MinecraftServer server,
            Connection connection,
            ServerboundHelloPacket packet,
            String serverId) {
        Objects.requireNonNull(server, "server");
        KeyPair keyPair = Objects.requireNonNull(server.getKeyPair(), "server keyPair");
        return buildHello(connection, packet, serverId, keyPair);
    }

    static ClientboundHelloPacket buildHello(
            Connection connection,
            ServerboundHelloPacket packet,
            String serverId,
            KeyPair keyPair) {
        PendingHandshakeRegistry.cleanupExpiredEntries();

        byte[] challenge = new byte[4];
        SECURE_RANDOM.nextBytes(challenge);

        PendingHandshakeRegistry.put(
                connection,
                packet.name(),
                packet.profileId(),
                keyPair,
                challenge,
                serverId);

        return new ClientboundHelloPacket(serverId, keyPair.getPublic().getEncoded(), challenge, true);
    }

    public static ValidationResult handleKey(
            Connection connection,
            ServerboundKeyPacket packet) throws CryptException {
        PendingHandshakeRegistry.PendingHandshake pendingHandshake = PendingHandshakeRegistry.remove(connection);
        if (pendingHandshake == null) {
            PendingHandshakeRegistry.cleanupExpiredEntries();
            return ValidationResult.missingPending();
        }

        if (PendingHandshakeRegistry.isExpired(pendingHandshake, System.currentTimeMillis())) {
            PendingHandshakeRegistry.cleanupExpiredEntries();
            return ValidationResult.handshakeTimedOut(pendingHandshake.username());
        }

        SecretKey secretKey = packet.getSecretKey(pendingHandshake.keyPair().getPrivate());
        boolean challengeValid = packet.isChallengeValid(
                pendingHandshake.challenge(),
                pendingHandshake.keyPair().getPrivate());
        if (!challengeValid) {
            return ValidationResult.invalidChallenge(pendingHandshake.username());
        }

        Cipher decryptCipher = Crypt.getCipher(Cipher.DECRYPT_MODE, secretKey);
        Cipher encryptCipher = Crypt.getCipher(Cipher.ENCRYPT_MODE, secretKey);
        connection.setEncryptionKey(decryptCipher, encryptCipher);

        String serverHash = new BigInteger(
                Crypt.digestData(
                        pendingHandshake.serverId(),
                        pendingHandshake.keyPair().getPublic(),
                        secretKey))
                .toString(16);

        return ValidationResult.readyForHasJoined(
                pendingHandshake.username(),
                pendingHandshake.profileId(),
                serverHash,
                pendingHandshake.createdAt());
    }

    /**
     * 根据服务端 {@code prevent-proxy-connections} 配置解析待传递给 Mojang {@code hasJoined}
     * 的客户端 IP（与原版 {@code ServerLoginPacketListenerImpl} 一致）。
     */
    static InetAddress resolveClientAddress(boolean preventProxyConnections, SocketAddress remoteAddress) {
        if (preventProxyConnections && remoteAddress instanceof InetSocketAddress inetSocketAddress) {
            return inetSocketAddress.getAddress();
        }
        return null;
    }

    /** 委托网络层发起 hasJoined 会话校验，按服务端代理检测配置附带客户端 IP。 */
    public static CompletableFuture<MojangClient.HasJoinedResult> requestHasJoined(
            MinecraftServer server,
            Connection connection,
            ValidationResult result) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(result, "result");
        InetAddress clientAddress = resolveClientAddress(
                server.getPreventProxyConnections(),
                connection.getRemoteAddress());
        return MojangClient.requestHasJoined(result.username(), result.serverHash(), clientAddress);
    }

    /** 委托网络层发起 hasJoined 会话校验（不附带客户端 IP）。 */
    public static CompletableFuture<MojangClient.HasJoinedResult> requestHasJoined(ValidationResult result) {
        return MojangClient.requestHasJoined(result.username(), result.serverHash(), null);
    }

    public static GameProfile createOfflineProfile(String username) {
        return UUIDUtil.createOfflineProfile(username);
    }

    public static void clear(Connection connection) {
        PendingHandshakeRegistry.clear(connection);
    }

    public record ValidationResult(
            String username,
            UUID profileId,
            String serverHash,
            Status status,
            AuthLocalizedText failureReason,
            long createdAt) {
        public boolean ready() {
            return status == Status.READY;
        }

        public static ValidationResult readyForHasJoined(
                String username,
                UUID profileId,
                String serverHash,
                long createdAt) {
            return new ValidationResult(username, profileId, serverHash, Status.READY, null, createdAt);
        }

        public static ValidationResult invalidChallenge(String username) {
            return new ValidationResult(
                    username,
                    null,
                    "",
                    Status.INVALID_CHALLENGE,
                    AuthLocalizedText.of("auth.validation.reason.client_verification_failed"),
                    0L);
        }

        public static ValidationResult handshakeTimedOut(String username) {
            return new ValidationResult(
                    username,
                    null,
                    "",
                    Status.HANDSHAKE_TIMED_OUT,
                    AuthLocalizedText.of("auth.validation.reason.handshake_timed_out"),
                    0L);
        }

        public static ValidationResult missingPending() {
            return new ValidationResult(
                    "",
                    null,
                    "",
                    Status.MISSING_PENDING,
                    null,
                    0L);
        }

        public enum Status {
            READY,
            MISSING_PENDING,
            HANDSHAKE_TIMED_OUT,
            INVALID_CHALLENGE
        }
    }
}
