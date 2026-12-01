// ============================================================================
// 极简 Minecraft RCON 客户端：开启 TCP_NODELAY，使用哨兵包即时定界响应，
// 并支持长连接复用，供集成测试控制服务器使用。
// ============================================================================
package io.github.truscdo.mixauth.loginchain;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class RconClient implements Closeable {

    private static final int TYPE_AUTH = 3;
    private static final int TYPE_AUTH_RESPONSE = 2;
    private static final int TYPE_COMMAND = 2;
    private static final int TYPE_SENTINEL = 0;

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private int requestId;

    public RconClient(String host, int port, String password) throws IOException {
        socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(10_000);
            in = new DataInputStream(socket.getInputStream());
            out = new DataOutputStream(socket.getOutputStream());
            if (!authenticate(password)) {
                throw new IOException("RCON auth failed");
            }
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    public boolean isOpen() {
        return socket.isConnected() && !socket.isClosed();
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    public synchronized String sendCommand(String command) throws IOException {
        String normalized = command == null ? "" : command.trim();
        int cmdId = ++requestId;
        sendPacket(cmdId, TYPE_COMMAND, command);
        Packet first = readPacket();
        boolean isStop = "stop".equalsIgnoreCase(normalized) || "/stop".equalsIgnoreCase(normalized);
        if (first == null) {
            if (isStop) {
                return "";
            }
            throw new EOFException("RCON connection closed while waiting for response");
        }
        if (first.requestId() != cmdId) {
            throw new IOException("Unexpected RCON response id " + first.requestId() + ", expected " + cmdId);
        }

        StringBuilder result = new StringBuilder(first.body());
        if (isStop) {
            return result.toString().trim();
        }

        // 长响应可能拆分为多个分片包；收到首包后再发一个未知 type=0 的空哨兵包，
        // 服务端会按协议原样回传对应 endId，从而无需等待 socket 超时即可立即定界。
        // 注意：必须在收到首包后发送，不能与命令包同时连发（MC RCON 每次 read 仅处理单个请求）。
        int endId = ++requestId;
        sendPacket(endId, TYPE_SENTINEL, "");
        while (true) {
            Packet next = readPacket();
            if (next == null) {
                throw new EOFException("RCON connection closed before sentinel response");
            }
            if (next.requestId() == endId) {
                break;
            }
            if (next.requestId() != cmdId) {
                throw new IOException("Unexpected RCON response id " + next.requestId() + ", expected " + cmdId);
            }
            result.append(next.body());
        }
        return result.toString().trim();
    }

    private boolean authenticate(String password) throws IOException {
        int loginId = ++requestId;
        sendPacket(loginId, TYPE_AUTH, password);
        while (true) {
            Packet p = readPacket();
            if (p == null) {
                return false;
            }
            if (p.type() == TYPE_AUTH_RESPONSE) {
                return p.requestId() != -1 && p.requestId() == loginId;
            }
        }
    }

    private void sendPacket(int id, int type, String body) throws IOException {
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        int length = 4 + 4 + payload.length + 2;
        ByteArrayOutputStream buf = new ByteArrayOutputStream(length + 4);
        DataOutputStream dos = new DataOutputStream(buf);
        dos.writeInt(Integer.reverseBytes(length));
        dos.writeInt(Integer.reverseBytes(id));
        dos.writeInt(Integer.reverseBytes(type));
        dos.write(payload);
        dos.writeShort(0);
        dos.flush();
        // 一次性写入整包，避免 Nagle/分片拆包
        out.write(buf.toByteArray());
        out.flush();
    }

    private Packet readPacket() throws IOException {
        int length;
        try {
            length = Integer.reverseBytes(in.readInt());
        } catch (EOFException e) {
            return null;
        }
        if (length < 10 || length > 1024 * 1024) {
            throw new IOException("Invalid RCON packet length: " + length);
        }
        int id = Integer.reverseBytes(in.readInt());
        int type = Integer.reverseBytes(in.readInt());
        int payloadLen = length - 8;
        if (payloadLen > 0) {
            byte[] payloadBytes = new byte[payloadLen];
            in.readFully(payloadBytes);
            int realLen = payloadLen;
            while (realLen > 0 && payloadBytes[realLen - 1] == 0) {
                realLen--;
            }
            return new Packet(id, type, new String(payloadBytes, 0, realLen, StandardCharsets.UTF_8));
        }
        return new Packet(id, type, "");
    }

    record Packet(int requestId, int type, String body) {
    }
}
