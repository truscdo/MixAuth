package io.github.truscdo.mixauth.loginchain;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.geysermc.mcprotocollib.auth.GameProfile;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.ConnectedEvent;
import org.geysermc.mcprotocollib.network.event.session.DisconnectedEvent;
import org.geysermc.mcprotocollib.network.event.session.PacketErrorEvent;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.MinecraftConstants;
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol;
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundPingPacket;
import org.geysermc.mcprotocollib.protocol.packet.common.serverbound.ServerboundPongPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundLoginPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundSystemChatPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundChatCommandPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.clientbound.ClientboundCustomQueryPacket;
import org.geysermc.mcprotocollib.protocol.packet.login.serverbound.ServerboundCustomQueryAnswerPacket;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 基于 MCProtocolLib 的纯 Java 无头客户端驱动，替代外部 MCC 进程。
 */
public final class McClientDriver {

    private static final String YGGDRASIL_PASSWORD = "test-password";
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private McClientDriver() {
    }

    public static ClientRun launchOffline(String id, String username) throws IOException {
        return launchOffline(id, username, (Consumer<Session>) null);
    }

    public static ClientRun launchOffline(String id, String username, Consumer<Session> sessionCustomizer)
            throws IOException {
        Processes.log("  Client start (offline): " + id + " user=" + username);
        MinecraftProtocol protocol = new MinecraftProtocol(username);
        return connectClient(id, protocol, false, sessionCustomizer);
    }

    public static ClientRun launchOffline(String id, String username, UUID clientUuid) throws IOException {
        return launchOffline(id, username, clientUuid, null);
    }

    public static ClientRun launchOffline(
            String id,
            String username,
            UUID clientUuid,
            Consumer<Session> sessionCustomizer) throws IOException {
        Processes.log("  Client start (offline uuid=" + clientUuid + "): " + id + " user=" + username);
        MinecraftProtocol protocol = new MinecraftProtocol(new GameProfile(clientUuid, username), null);
        return connectClient(id, protocol, false, sessionCustomizer);
    }

    public static ClientRun launchYggdrasil(String id, String username) throws IOException {
        return launchYggdrasil(id, username, null);
    }

    public static ClientRun launchYggdrasil(
            String id,
            String username,
            Consumer<Session> sessionCustomizer) throws IOException {
        Processes.log("  Client start (yggdrasil): " + id + " user=" + username);
        AuthResult auth = authenticateWithMock(username);
        MinecraftProtocol protocol = new MinecraftProtocol(
                new GameProfile(auth.profileUuid(), username), auth.accessToken());
        return connectClient(id, protocol, true, sessionCustomizer);
    }

    private static ClientRun connectClient(
            String id,
            MinecraftProtocol protocol,
            boolean yggdrasil,
            Consumer<Session> sessionCustomizer) throws IOException {
        Path base = LoginChainRunDir.clientBase();
        Files.createDirectories(base);
        Path out = outLog(id);
        Files.deleteIfExists(out);
        Files.writeString(out, "", StandardCharsets.UTF_8);

        Session session = McSessionCompat.createClientSession("127.0.0.1", LctConfig.SPORT, protocol);
        if (yggdrasil) {
            session.setFlag(MinecraftConstants.SESSION_SERVICE_KEY, new MockYggdrasilSessionService());
        }
        McSessionCompat.installCompatFixes(session, protocol);
        if (sessionCustomizer != null) {
            sessionCustomizer.accept(session);
        }

        ClientRun run = new ClientRun(id, out, session);
        run.attachListener();
        McSessionCompat.connect(session, false);
        return run;
    }

    public static Path outLog(String id) {
        return LoginChainRunDir.clientBase().resolve(id + ".out.log");
    }

    private static AuthResult authenticateWithMock(String username) throws IOException {
        URI endpoint = URI.create("http://127.0.0.1:" + LctConfig.MOCK_PORT + "/authserver/authenticate");
        String body = GSON.toJson(Map.of(
                "username", username,
                "password", YGGDRASIL_PASSWORD,
                "clientToken", UUID.randomUUID().toString()));

        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while authenticating with mock", e);
        }

        if (response.statusCode() != 200) {
            throw new IOException("Mock authenticate returned HTTP " + response.statusCode() + ": " + response.body());
        }

        JsonObject json = GSON.fromJson(response.body(), JsonObject.class);
        String accessToken = json.get("accessToken").getAsString();
        String rawId = json.getAsJsonObject("selectedProfile").get("id").getAsString();
        return new AuthResult(parseUndashedOrStandardUuid(rawId), accessToken);
    }

    private static UUID parseUndashedOrStandardUuid(String raw) {
        if (raw.contains("-")) {
            return UUID.fromString(raw);
        }
        if (raw.length() != 32) {
            throw new IllegalArgumentException("Invalid UUID hex length: " + raw);
        }
        String dashed = raw.substring(0, 8) + "-"
                + raw.substring(8, 12) + "-"
                + raw.substring(12, 16) + "-"
                + raw.substring(16, 20) + "-"
                + raw.substring(20, 32);
        return UUID.fromString(dashed);
    }

    private record AuthResult(UUID profileUuid, String accessToken) {
    }

    /** 一个运行中的 MCProtocolLib 客户端会话句柄，提供同步等待与双通道日志断言能力。 */
    public static final class ClientRun implements AutoCloseable {

        private final String id;
        private final Path out;
        private final Session session;
        private final int serverLogStartOffset;

        private final Object stateLock = new Object();
        private final List<String> chatMessages = new ArrayList<>();
        private int chatCursor = 0;
        private boolean joined = false;
        private boolean disconnected = false;
        private String disconnectReason = "";

        ClientRun(String id, Path out, Session session) {
            this.id = id;
            this.out = out;
            this.session = session;
            // 在发起网络连接前快照服务器日志长度，确保只断言本次会话新增的日志。
            this.serverLogStartOffset = LogMatcher.currentLength(LoginChainRunDir.serverLog());
        }

        void attachListener() {
            session.addListener(new SessionAdapter() {
                @Override
                public void connected(ConnectedEvent event) {
                    appendLog("[CONNECT] Connected to server");
                }

                @Override
                public void packetReceived(Session s, Packet packet) {
                    if (!joined && !(packet instanceof org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundKeepAlivePacket)) {
                        appendLog("[PKT] " + packet.getClass().getSimpleName());
                    }
                    if (packet instanceof ClientboundLoginPacket) {
                        synchronized (stateLock) {
                            joined = true;
                            stateLock.notifyAll();
                        }
                        appendLog("[JOIN] Server was successfully joined");
                    } else if (packet instanceof ClientboundSystemChatPacket chat) {
                        String text = AdventureTextUtil.toPlainText(chat.getContent());
                        synchronized (stateLock) {
                            chatMessages.add(text);
                            stateLock.notifyAll();
                        }
                        appendLog("[CHAT] " + text);
                    } else if (packet instanceof ClientboundPingPacket ping) {
                        s.send(new ServerboundPongPacket(ping.getId()));
                    } else if (packet instanceof ClientboundCustomQueryPacket query) {
                        appendLog("[QUERY] Responding empty to custom query id=" + query.getMessageId());
                        s.send(new ServerboundCustomQueryAnswerPacket(query.getMessageId(), null));
                    }
                }

                @Override
                public void packetError(PacketErrorEvent event) {
                    Throwable cause = event.getCause();
                    appendLog("[PACKET_ERROR] " + (cause != null ? cause.toString() : "unknown"));
                }

                @Override
                public void disconnected(DisconnectedEvent event) {
                    String reason = AdventureTextUtil.toPlainText(event.getReason());
                    if ((reason == null || reason.isEmpty()) && event.getCause() != null) {
                        Throwable cause = event.getCause();
                        reason = cause.getClass().getSimpleName()
                                + (cause.getMessage() != null ? ": " + cause.getMessage() : "");
                    }
                    if (reason == null) {
                        reason = "";
                    }
                    synchronized (stateLock) {
                        disconnectReason = reason;
                        disconnected = true;
                        stateLock.notifyAll();
                    }
                    appendLog("[DISCONNECT] " + reason);
                }
            });
        }

        public String id() {
            return id;
        }

        public Path out() {
            return out;
        }

        /** 等待客户端成功入服；若在入服前被踢出或断线则立即唤醒并返回 false。 */
        public boolean awaitJoin(int timeoutSec) {
            long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
            synchronized (stateLock) {
                while (!joined && !disconnected) {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        return false;
                    }
                    try {
                        stateLock.wait(remain);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                return joined;
            }
        }

        /**
         * 游标式等待新的聊天消息包含指定子串；匹配成功后推进游标，
         * 避免连续步骤重复命中历史消息。
         */
        public boolean awaitNewChat(String substring, int timeoutSec) {
            long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
            synchronized (stateLock) {
                while (true) {
                    for (int i = chatCursor; i < chatMessages.size(); i++) {
                        if (chatMessages.get(i).contains(substring)) {
                            chatCursor = i + 1;
                            return true;
                        }
                    }
                    if (disconnected) {
                        return false;
                    }
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        return false;
                    }
                    try {
                        stateLock.wait(remain);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
        }

        /** 等待客户端断线，并校验断线原因包含指定子串。 */
        public boolean awaitDisconnectReason(String substring, int timeoutSec) {
            long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
            synchronized (stateLock) {
                while (!disconnected) {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        return false;
                    }
                    try {
                        stateLock.wait(remain);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                return disconnectReason.contains(substring);
            }
        }

        /** 在服务器 latest.log 中等待本次客户端连接启动后新增的指定模式。 */
        public boolean awaitServerLog(String pat, int timeoutSec) {
            return LogMatcher.waitForPatternFrom(
                    LoginChainRunDir.serverLog(), pat, serverLogStartOffset, timeoutSec);
        }

        /** 发送游戏内指令（自动剥离前导 '/'）。 */
        public void sendCommand(String command) {
            String normalized = command.startsWith("/") ? command.substring(1) : command;
            appendLog("[CMD] /" + normalized);
            session.send(new ServerboundChatCommandPacket(normalized));
        }

        public List<String> clientLogTail(int n) {
            return LogMatcher.tail(out, n);
        }

        public List<String> serverLogTail(int n) {
            return LogMatcher.tail(LoginChainRunDir.serverLog(), n);
        }

        public void dumpClientLog() {
            LogMatcher.dumpLog(out);
        }

        @Override
        public void close() {
            if (session.isConnected()) {
                session.disconnect("test finished");
            }
            long deadline = System.currentTimeMillis() + 5000L;
            synchronized (stateLock) {
                while (!disconnected) {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        break;
                    }
                    try {
                        stateLock.wait(remain);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }

        private synchronized void appendLog(String line) {
            try {
                Files.writeString(out, line + System.lineSeparator(),
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ignored) {
            }
        }
    }
}
