package io.github.truscdo.mixauth.loginchain.scenario;

import io.github.truscdo.mixauth.loginchain.LogMatcher;
import io.github.truscdo.mixauth.loginchain.LoginChainITBase;
import io.github.truscdo.mixauth.loginchain.LoginChainRunDir;
import io.github.truscdo.mixauth.loginchain.McClientDriver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("online")
public class PreventProxyConnectionsIT extends LoginChainITBase {

    @Override
    protected boolean preventProxyConnections() {
        return true;
    }

    private static UUID yggdrasilUuid(String username) {
        return UUID.nameUUIDFromBytes(
                ("YggdrasilTest:" + username).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("代理检查：prevent-proxy-connections=true 时 hasJoined 请求附带客户端 IP")
    public void hasJoinedIncludesClientIpWhenPreventProxyEnabled() throws Exception {
        String username = "ProxyIpTester";
        UUID profileUuid = yggdrasilUuid(username);
        server.rcon("/auth remove " + profileUuid);

        try {
            assertTrue(mock.setMode("online", "online"), "mock /_mock/mode switch failed");
            int mockOffset = LogMatcher.currentLength(LoginChainRunDir.mockLog());
            try (McClientDriver.ClientRun r = McClientDriver.launchYggdrasil("PROXY-IP", username)) {
                assertTrue(r.awaitJoin(90),
                        () -> failMsg("prevent-proxy-connections client", "Server was successfully joined", r));
                assertTrue(r.awaitServerLog("auth validation continuing online login for " + username, 30),
                        () -> failMsgServer("auth validation continuing online login for " + username, r));
            }

            assertTrue(LogMatcher.waitForPatternFrom(
                            LoginChainRunDir.mockLog(), "[mock] hasJoined username=" + username, mockOffset, 5),
                    "expected mock hasJoined log for " + username);
            assertTrue(LogMatcher.containsFrom(LoginChainRunDir.mockLog(), "ip=127.0.0.1", mockOffset),
                    "hasJoined request must include client ip=127.0.0.1 when prevent-proxy-connections=true");
        } finally {
            server.rcon("/auth remove " + profileUuid);
        }
    }
}
