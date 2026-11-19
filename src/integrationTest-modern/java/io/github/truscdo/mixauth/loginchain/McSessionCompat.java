package io.github.truscdo.mixauth.loginchain;

import org.geysermc.mcprotocollib.network.ClientSession;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.factory.ClientNetworkSessionFactory;
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol;

/**
 * 1.21.5+（含 26.x）会话兼容适配层。
 */
public final class McSessionCompat {

    private McSessionCompat() {
    }

    public static Session createClientSession(String host, int port, MinecraftProtocol protocol) {
        return ClientNetworkSessionFactory.factory()
                .setAddress(host, port)
                .setProtocol(protocol)
                .create();
    }

    public static void connect(Session session, boolean wait) {
        ((ClientSession) session).connect(wait);
    }

    public static void installCompatFixes(Session session, MinecraftProtocol protocol) {
        // 1.21.5+ 库内置已正确处理 CONFIGURATION 阶段断线包
    }
}
