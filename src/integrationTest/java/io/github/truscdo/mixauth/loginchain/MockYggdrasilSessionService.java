package io.github.truscdo.mixauth.loginchain;

import com.google.gson.Gson;
import org.geysermc.mcprotocollib.auth.GameProfile;
import org.geysermc.mcprotocollib.auth.SessionService;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * 覆写 {@link SessionService#joinServer}，将客户端在线验证请求定向到本地 MockSessionServer。
 */
public final class MockYggdrasilSessionService extends SessionService {

    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Override
    public void joinServer(GameProfile profile, String authenticationToken, String serverId) throws IOException {
        URI endpoint = URI.create("http://127.0.0.1:" + LctConfig.MOCK_PORT + "/sessionserver/session/minecraft/join");
        String body = GSON.toJson(Map.of(
                "accessToken", authenticationToken,
                "selectedProfile", profile.getId().toString(),
                "serverId", serverId));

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
            throw new IOException("Interrupted while calling mock joinServer", e);
        }

        int code = response.statusCode();
        if (code != 200 && code != 204) {
            throw new IOException("Mock joinServer returned HTTP " + code + ": " + response.body());
        }
    }
}
