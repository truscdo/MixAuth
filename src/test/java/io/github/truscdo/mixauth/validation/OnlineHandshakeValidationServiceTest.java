package io.github.truscdo.mixauth.validation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("OnlineHandshakeValidationService — 代理检查客户端 IP 解析")
class OnlineHandshakeValidationServiceTest {

    @Test
    @DisplayName("prevent-proxy-connections=false 时始终返回 null")
    void returnsNullWhenPreventProxyDisabled() throws Exception {
        InetSocketAddress remote = new InetSocketAddress(InetAddress.getByName("203.0.113.10"), 45678);
        assertNull(OnlineHandshakeValidationService.resolveClientAddress(false, remote));
    }

    @Test
    @DisplayName("prevent-proxy-connections=true 且连接为已解析 InetSocketAddress 时返回客户端 IP")
    void returnsClientIpWhenPreventProxyEnabled() throws Exception {
        InetAddress ipv4 = InetAddress.getByName("203.0.113.10");
        assertEquals(ipv4, OnlineHandshakeValidationService.resolveClientAddress(
                true, new InetSocketAddress(ipv4, 45678)));

        InetAddress ipv6 = InetAddress.getByName("2001:db8::1");
        assertEquals(ipv6, OnlineHandshakeValidationService.resolveClientAddress(
                true, new InetSocketAddress(ipv6, 45678)));
    }

    @Test
    @DisplayName("prevent-proxy-connections=true 但地址未解析、非 InetSocketAddress 或为 null 时返回 null")
    void returnsNullForUnresolvedOrNonInetAddresses() {
        InetSocketAddress unresolved = InetSocketAddress.createUnresolved("example.com", 25565);
        SocketAddress customAddress = new SocketAddress() {
        };

        assertNull(OnlineHandshakeValidationService.resolveClientAddress(true, unresolved));
        assertNull(OnlineHandshakeValidationService.resolveClientAddress(true, customAddress));
        assertNull(OnlineHandshakeValidationService.resolveClientAddress(true, null));
    }
}
