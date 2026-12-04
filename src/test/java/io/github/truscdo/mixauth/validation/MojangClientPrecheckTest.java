package io.github.truscdo.mixauth.validation;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.truscdo.mixauth.validation.MojangClient.PreLoginCheckResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("MojangClient — 预检查 404/204 收紧与端点校验")
class MojangClientPrecheckTest {

    private static final String USERNAME = "NotExist";
    private static final UUID CLIENT_UUID = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");
    private static final UUID OTHER_UUID = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private HttpServer server;
    private HttpClient httpClient;
    private AtomicInteger requestCount;
    private AtomicReference<URI> lastRequestUri;
    private AtomicReference<ResponseSpec> nextResponse;
    private AtomicReference<CountDownLatch> responseGate;

    private record ResponseSpec(int statusCode, String contentType, String body) {
    }

    @BeforeEach
    void setUp() throws IOException {
        requestCount = new AtomicInteger(0);
        lastRequestUri = new AtomicReference<>();
        nextResponse = new AtomicReference<>(new ResponseSpec(500, "application/json", "{\"error\":\"unset\"}"));
        responseGate = new AtomicReference<>();
        httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleRequest);
        server.start();
    }

    @AfterEach
    void tearDown() {
        CountDownLatch gate = responseGate != null ? responseGate.getAndSet(null) : null;
        if (gate != null) {
            gate.countDown();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        lastRequestUri.set(exchange.getRequestURI());
        CountDownLatch gate = responseGate.get();
        if (gate != null) {
            try {
                gate.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interruptedException) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        ResponseSpec spec = nextResponse.get();
        if (spec.contentType() != null) {
            exchange.getResponseHeaders().set("Content-Type", spec.contentType());
        }
        if (spec.body() == null) {
            exchange.sendResponseHeaders(spec.statusCode(), -1);
            exchange.close();
            return;
        }
        byte[] bytes = spec.body().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(spec.statusCode(), bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private String baseUrl(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private String defaultLookupUrl() {
        return baseUrl("/minecraft/profile/lookup/name/");
    }

    private PreLoginCheckResult check(String lookupBaseUrl, String username, UUID clientUuid) {
        return MojangClient.syncPreLoginCheck(httpClient, lookupBaseUrl, TIMEOUT, username, clientUuid);
    }

    private static void assertDisconnect(PreLoginCheckResult result, String expectedKey) {
        PreLoginCheckResult.Disconnect disconnect = assertInstanceOf(PreLoginCheckResult.Disconnect.class, result);
        assertEquals(expectedKey, disconnect.reason().translationKey());
    }

    // ================================================================ 合法 404 → Offline

    @Test
    @DisplayName("Mojang 标准 404 JSON → Offline")
    void validMojang404ReturnsOffline() {
        nextResponse.set(new ResponseSpec(
                404,
                "application/json; charset=utf-8",
                "{\"path\":\"/minecraft/profile/lookup/name/NotExist\",\"errorMessage\":\"Couldn't find any profile with name NotExist\"}"));

        PreLoginCheckResult result = check(defaultLookupUrl(), USERNAME, CLIENT_UUID);
        PreLoginCheckResult.Offline offline = assertInstanceOf(PreLoginCheckResult.Offline.class, result);
        assertEquals(USERNAME, offline.username());
        assertEquals("/minecraft/profile/lookup/name/" + USERNAME, lastRequestUri.get().getRawPath());
    }

    @Test
    @DisplayName("404 JSON 含额外字段（如 error）→ Offline")
    void validMojangGateway404ReturnsOffline() {
        nextResponse.set(new ResponseSpec(
                404,
                "application/json",
                "{\"path\":\"/minecraft/profile/lookup/name/NotExist\",\"error\":\"NOT_FOUND\",\"errorMessage\":\"Not Found\"}"));

        assertInstanceOf(PreLoginCheckResult.Offline.class, check(defaultLookupUrl(), USERNAME, CLIENT_UUID));
    }

    @Test
    @DisplayName("Mock 精简 404 JSON 与大小写不敏感 path → Offline")
    void validMinimalAndCaseInsensitivePath404ReturnsOffline() {
        nextResponse.set(new ResponseSpec(
                404,
                "application/json",
                "{\"path\":\"/minecraft/profile/lookup/name/notexist\"}"));

        assertInstanceOf(PreLoginCheckResult.Offline.class, check(defaultLookupUrl(), USERNAME, CLIENT_UUID));
    }

    @Test
    @DisplayName("代理/mock 返回 Unicode 用户名 404：解码与编码 path 均判定为 Offline")
    void validUnicode404ReturnsOffline() {
        String unicodeUser = "玩家A";
        nextResponse.set(new ResponseSpec(
                404,
                "application/json; charset=utf-8",
                "{\"path\":\"/minecraft/profile/lookup/name/玩家A\"}"));
        assertInstanceOf(PreLoginCheckResult.Offline.class, check(defaultLookupUrl(), unicodeUser, CLIENT_UUID));
        assertEquals("/minecraft/profile/lookup/name/%E7%8E%A9%E5%AE%B6A", lastRequestUri.get().getRawPath());

        nextResponse.set(new ResponseSpec(
                404,
                "application/json; charset=utf-8",
                "{\"path\":\"/minecraft/profile/lookup/name/%E7%8E%A9%E5%AE%B6A\"}"));
        assertInstanceOf(PreLoginCheckResult.Offline.class, check(defaultLookupUrl(), unicodeUser, CLIENT_UUID));
    }

    @Test
    @DisplayName("带前缀反代 URL + 上游透传 Mojang 原始 path → Offline")
    void proxiedUrlWithMojangOriginalPathReturnsOffline() {
        nextResponse.set(new ResponseSpec(
                404,
                "application/json",
                "{\"path\":\"/minecraft/profile/lookup/name/NotExist\"}"));

        PreLoginCheckResult result = check(baseUrl("/proxy/minecraft/profile/lookup/name/"), USERNAME, CLIENT_UUID);
        assertInstanceOf(PreLoginCheckResult.Offline.class, result);
        assertEquals("/proxy/minecraft/profile/lookup/name/" + USERNAME, lastRequestUri.get().getRawPath());
    }

    // ================================================================ 异常 204 / 404 → Disconnect

    @Test
    @DisplayName("HTTP 204 No Content → Disconnect（不再降级为 Offline）")
    void http204ReturnsDisconnect() {
        nextResponse.set(new ResponseSpec(204, null, null));

        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");
    }

    @Test
    @DisplayName("404 + text/html 页面 → Disconnect")
    void html404ReturnsDisconnect() {
        nextResponse.set(new ResponseSpec(404, "text/html; charset=utf-8", "<html>404 Not Found</html>"));

        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");
    }

    @Test
    @DisplayName("404 + 空响应体（含 application/json 或无 Content-Type）→ Disconnect")
    void empty404ReturnsDisconnect() {
        nextResponse.set(new ResponseSpec(404, "application/json", null));
        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");

        nextResponse.set(new ResponseSpec(404, "application/json", "   "));
        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");

        nextResponse.set(new ResponseSpec(404, null, null));
        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");
    }

    @Test
    @DisplayName("404 + 缺 Content-Type（即使 body 为合法 JSON）→ Disconnect")
    void missingContentTypeJson404ReturnsDisconnect() {
        nextResponse.set(new ResponseSpec(
                404,
                null,
                "{\"path\":\"/minecraft/profile/lookup/name/NotExist\"}"));

        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");
    }

    @Test
    @DisplayName("404 + text/plain 伪 JSON → Disconnect")
    void textPlain404ReturnsDisconnect() {
        nextResponse.set(new ResponseSpec(
                404,
                "text/plain",
                "{\"path\":\"/minecraft/profile/lookup/name/NotExist\"}"));

        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");
    }

    @Test
    @DisplayName("404 + 缺 path / 非字符串 path / path 不匹配 / 畸形 JSON → Disconnect")
    void invalidJson404PayloadsReturnDisconnect() {
        String[] badBodies = {
                "{\"error\":\"not found\"}",
                "{\"path\":123}",
                "{\"path\":null}",
                "{\"path\":\"/wrong/path/NotExist\"}",
                "{\"path\":\"/minecraft/profile/lookup/name/OtherUser\"}",
                "{ not valid json"
        };

        for (String body : badBodies) {
            nextResponse.set(new ResponseSpec(404, "application/json", body));
            assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                    "auth.validation.reason.mojang_api_unavailable");
        }
    }

    // ================================================================ 端点误配 → Disconnect 且不发请求

    @Test
    @DisplayName("profile_lookup_url 误配时直接 Disconnect 且不发起任何 HTTP 请求")
    void misconfiguredProfileLookupEndpointDisconnectsWithoutHttpCall() {
        String[] badEndpoints = {
                baseUrl("/minecraft/profile/lookup/name"),
                baseUrl("/wrong/path/"),
                baseUrl("/minecraft/profile/lookup/name/?foo=bar"),
                baseUrl("/minecraft/profile/lookup/name/#frag"),
                "file:///minecraft/profile/lookup/name/",
                "   ",
                "http://exa mple.com/minecraft/profile/lookup/name/",
                baseUrl("/a/../minecraft/profile/lookup/name/")
        };

        for (String endpoint : badEndpoints) {
            assertFalse(MojangClient.isValidProfileLookupBaseUrl(endpoint), "expected invalid: " + endpoint);
            assertDisconnect(check(endpoint, USERNAME, CLIENT_UUID),
                    "auth.validation.reason.mojang_api_unavailable");
        }
        assertEquals(0, requestCount.get(), "misconfigured endpoints must not issue HTTP requests");
    }

    @Test
    @DisplayName("空用户名或 null requestedProfileId 直接 Disconnect 且不发请求")
    void missingUsernameOrNullProfileIdDisconnectsWithoutHttpCall() {
        assertDisconnect(check(defaultLookupUrl(), null, CLIENT_UUID),
                "auth.validation.reason.missing_username");
        assertDisconnect(check(defaultLookupUrl(), "   ", CLIENT_UUID),
                "auth.validation.reason.missing_username");
        assertDisconnect(check(defaultLookupUrl(), USERNAME, null),
                "auth.validation.reason.server_internal_error");
        assertEquals(0, requestCount.get(), "invalid inputs must not issue HTTP requests");
    }

    @Test
    @DisplayName("请求超时（HttpTimeoutException / IOException）→ Disconnect")
    void requestTimeoutReturnsDisconnect() {
        CountDownLatch gate = new CountDownLatch(1);
        responseGate.set(gate);
        try {
            PreLoginCheckResult result = MojangClient.syncPreLoginCheck(
                    httpClient, defaultLookupUrl(), Duration.ofMillis(80), USERNAME, CLIENT_UUID);
            assertDisconnect(result, "auth.validation.reason.mojang_api_unavailable");
        } finally {
            responseGate.set(null);
            gate.countDown();
        }
    }

    @Test
    @DisplayName("isValidHasJoinedBaseUrl 合法与非法边界")
    void hasJoinedEndpointValidation() {
        assertTrue(MojangClient.isValidHasJoinedBaseUrl("https://sessionserver.mojang.com/session/minecraft/hasJoined"));
        assertTrue(MojangClient.isValidHasJoinedBaseUrl("http://127.0.0.1:18080/session/minecraft/hasJoined"));
        assertTrue(MojangClient.isValidHasJoinedBaseUrl("https://proxy.example.com/ygg/session/minecraft/hasJoined"));

        assertFalse(MojangClient.isValidHasJoinedBaseUrl("https://sessionserver.mojang.com/session/minecraft/hasJoined/"));
        assertFalse(MojangClient.isValidHasJoinedBaseUrl("https://sessionserver.mojang.com/wrong"));
        assertFalse(MojangClient.isValidHasJoinedBaseUrl("https://sessionserver.mojang.com/session/minecraft/hasJoined?a=1"));
        assertFalse(MojangClient.isValidHasJoinedBaseUrl("https://sessionserver.mojang.com/session/minecraft/hasJoined#f"));
        assertFalse(MojangClient.isValidHasJoinedBaseUrl("ftp://sessionserver.mojang.com/session/minecraft/hasJoined"));
        assertFalse(MojangClient.isValidHasJoinedBaseUrl("https://sessionserver.mojang.com/x/../session/minecraft/hasJoined"));
        assertFalse(MojangClient.isValidHasJoinedBaseUrl("  "));
    }

    // ================================================================ 200 / 429 / 500 回归

    @Test
    @DisplayName("200 / 429 / 500 既有分类与断开回归")
    void status200AndErrorRegressions() {
        String undashed = CLIENT_UUID.toString().replace("-", "");

        // 200 UUID+name 匹配 → Online
        nextResponse.set(new ResponseSpec(200, "application/json",
                "{\"id\":\"" + undashed + "\",\"name\":\"" + USERNAME + "\"}"));
        assertInstanceOf(PreLoginCheckResult.Online.class, check(defaultLookupUrl(), USERNAME, CLIENT_UUID));

        // 200 UUID 不匹配 → Offline
        assertInstanceOf(PreLoginCheckResult.Offline.class, check(defaultLookupUrl(), USERNAME, OTHER_UUID));

        // 200 name 不匹配 → Offline
        nextResponse.set(new ResponseSpec(200, "application/json",
                "{\"id\":\"" + undashed + "\",\"name\":\"DifferentName\"}"));
        assertInstanceOf(PreLoginCheckResult.Offline.class, check(defaultLookupUrl(), USERNAME, CLIENT_UUID));

        // 200 畸形 JSON → Disconnect(mojang_data_error)
        nextResponse.set(new ResponseSpec(200, "application/json", "{ malformed"));
        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_data_error");

        // 429 → Disconnect
        nextResponse.set(new ResponseSpec(429, "application/json", "{\"error\":\"TooManyRequests\"}"));
        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");

        // 500 → Disconnect
        nextResponse.set(new ResponseSpec(500, "application/json", "{\"error\":\"InternalError\"}"));
        assertDisconnect(check(defaultLookupUrl(), USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");
    }
}
