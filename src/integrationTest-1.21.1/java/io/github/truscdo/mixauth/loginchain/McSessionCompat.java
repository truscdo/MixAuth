package io.github.truscdo.mixauth.loginchain;

import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.network.tcp.TcpClientSession;
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol;
import org.geysermc.mcprotocollib.protocol.data.ProtocolState;
import org.geysermc.mcprotocollib.protocol.packet.common.clientbound.ClientboundDisconnectPacket;

/**
 * 1.21.1（MCProtocolLib 1.21-SNAPSHOT）会话兼容适配层。
 */
public final class McSessionCompat {

    private McSessionCompat() {
    }

    public static Session createClientSession(String host, int port, MinecraftProtocol protocol) {
        return new TcpClientSession(host, port, protocol);
    }

    public static void connect(Session session, boolean wait) {
        session.connect(wait);
    }

    /**
     * 1.21-1 的 ClientListener 在 CONFIGURATION 阶段未转发 ClientboundDisconnectPacket，
     * 此处补充监听器在收到断线包时主动断开会话。
     */
    public static void installCompatFixes(Session session, MinecraftProtocol protocol) {
        session.addListener(new SessionAdapter() {
            @Override
            public void packetReceived(Session s, Packet packet) {
                if (packet instanceof ClientboundDisconnectPacket disconnect
                        && protocol.getInboundState() == ProtocolState.CONFIGURATION) {
                    s.disconnect(disconnect.getReason());
                }
            }
        });
    }
}
