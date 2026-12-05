package io.github.truscdo.mixauth.validation;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.truscdo.mixauth.compat.ProfileCompat;
import io.github.truscdo.mixauth.validation.MojangClient.HasJoinedResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("MojangClient — hasJoined 会话校验与 IP 参数传递")
class MojangClientHasJoinedTest {

    private static final String USERNAME = "OnlinePlayer";
    private static final String SERVER_HASH = "-1234567890abcdef";
    private static final UUID PROFILE_UUID = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private HttpServer server;
    private HttpClient httpClient;
    private AtomicInteger requestCount;
    private AtomicReference<URI> lastRequestUri;
    private AtomicReference<ResponseSpec> nextResponse;

    private record ResponseSpec(int statusCode, String contentType, String body) {
    }

    @BeforeEach
    void setUp() throws IOException {
        requestCount = new AtomicInteger(0);
        lastRequestUri = new AtomicReference<>();
        String undashed = PROFILE_UUID.toString().replace("-", "");
        nextResponse = new AtomicReference<>(new ResponseSpec(
                200,
                "application/json",
                "{\"id\":\"" + undashed + "\",\"name\":\"" + USERNAME + "\",\"properties\":[]}"));
        httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleRequest);
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        lastRequestUri.set(exchange.getRequestURI());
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

    private String hasJoinedUrl() {
        return baseUrl("/session/minecraft/hasJoined");
    }

    private static Map<String, String> parseQuery(URI uri) {
        Map<String, String> map = new HashMap<>();
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            String[] kv = pair.split("=", 2);
            String key = URLDecoder.decode(kv[0], StandardCharsets.UTF_8);
            String value = kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
            map.put(key, value);
        }
        return map;
    }

    @Test
    @DisplayName("buildHasJoinedUrl：clientAddress 为 null 时不附带 ip 参数")
    void buildHasJoinedUrlOmitsIpWhenNull() {
        String url = MojangClient.buildHasJoinedUrl(
                "https://sessionserver.mojang.com/session/minecraft/hasJoined",
                USERNAME,
                SERVER_HASH,
                null);

        assertEquals(
                "https://sessionserver.mojang.com/session/minecraft/hasJoined?username="
                        + USERNAME + "&serverId=" + SERVER_HASH,
                url);
    }

    @Test
    @DisplayName("buildHasJoinedUrl：IPv4 与 IPv6 地址均正确编码并附带 ip 参数")
    void buildHasJoinedUrlEncodesIpv4AndIpv6() throws Exception {
        InetAddress ipv4 = InetAddress.getByName("203.0.113.10");
        String url4 = MojangClient.buildHasJoinedUrl(
                "https://sessionserver.mojang.com/session/minecraft/hasJoined",
                USERNAME,
                SERVER_HASH,
                ipv4);
        assertTrue(url4.endsWith("&ip=203.0.113.10"), "unexpected IPv4 URL: " + url4);

        InetAddress ipv6 = InetAddress.getByName("2001:db8::1");
        String expectedEncodedIpv6 = URLEncoder.encode(ipv6.getHostAddress(), StandardCharsets.UTF_8);
        String url6 = MojangClient.buildHasJoinedUrl(
                "https://sessionserver.mojang.com/session/minecraft/hasJoined",
                USERNAME,
                SERVER_HASH,
                ipv6);
        assertTrue(url6.endsWith("&ip=" + expectedEncodedIpv6), "unexpected IPv6 URL: " + url6);
    }

    @Test
    @DisplayName("buildHasJoinedUrl：对含空格、+、&、= 与非 ASCII 的 username/serverHash 正确编码")
    void buildHasJoinedUrlEncodesSpecialAndNonAsciiParams() {
        String specialUsername = "玩家 A+B&C=D";
        String specialServerHash = "-ab c+d&e=f中文";

        String url = MojangClient.buildHasJoinedUrl(
                "https://sessionserver.mojang.com/session/minecraft/hasJoined",
                specialUsername,
                specialServerHash,
                null);

        String expectedUsername = URLEncoder.encode(specialUsername, StandardCharsets.UTF_8);
        String expectedServerHash = URLEncoder.encode(specialServerHash, StandardCharsets.UTF_8);
        assertEquals(
                "https://sessionserver.mojang.com/session/minecraft/hasJoined?username="
                        + expectedUsername + "&serverId=" + expectedServerHash,
                url);

        Map<String, String> query = parseQuery(URI.create(url));
        assertEquals(2, query.size());
        assertEquals(specialUsername, query.get("username"));
        assertEquals(specialServerHash, query.get("serverId"));
    }

    @Test
    @DisplayName("doRequestHasJoined：clientAddress 为 null 时 HTTP 请求不携带 ip")
    void requestWithoutClientIpOmitsIpQueryParam() {
        HasJoinedResult result = MojangClient.doRequestHasJoined(
                httpClient, hasJoinedUrl(), TIMEOUT, USERNAME, SERVER_HASH, null);

        assertTrue(result.success());
        assertNotNull(result.profile());
        assertEquals(PROFILE_UUID, ProfileCompat.uuid(result.profile()));

        Map<String, String> query = parseQuery(lastRequestUri.get());
        assertEquals(USERNAME, query.get("username"));
        assertEquals(SERVER_HASH, query.get("serverId"));
        assertFalse(query.containsKey("ip"), "ip query param must be absent when clientAddress is null");
    }

    @Test
    @DisplayName("doRequestHasJoined：含空格、+、& 与非 ASCII 参数经 HTTP 请求后可还原为原值")
    void requestEncodesSpecialAndNonAsciiQueryParams() {
        String specialUsername = "玩家 A+B&C=D";
        String specialServerHash = "-ab c+d&e=f中文";

        HasJoinedResult result = MojangClient.doRequestHasJoined(
                httpClient, hasJoinedUrl(), TIMEOUT, specialUsername, specialServerHash, null);

        assertTrue(result.success());
        URI requested = lastRequestUri.get();
        assertNotNull(requested);
        String rawQuery = requested.getRawQuery();
        assertNotNull(rawQuery);
        assertTrue(rawQuery.contains("username=" + URLEncoder.encode(specialUsername, StandardCharsets.UTF_8)));
        assertTrue(rawQuery.contains("serverId=" + URLEncoder.encode(specialServerHash, StandardCharsets.UTF_8)));

        Map<String, String> query = parseQuery(requested);
        assertEquals(2, query.size());
        assertEquals(specialUsername, query.get("username"));
        assertEquals(specialServerHash, query.get("serverId"));
    }

    @Test
    @DisplayName("doRequestHasJoined：携带 IPv4 与 IPv6 客户端地址时 HTTP 请求包含对应 ip 参数")
    void requestWithClientIpSendsIpQueryParam() throws Exception {
        InetAddress ipv4 = InetAddress.getByName("198.51.100.42");
        HasJoinedResult result4 = MojangClient.doRequestHasJoined(
                httpClient, hasJoinedUrl(), TIMEOUT, USERNAME, SERVER_HASH, ipv4);
        assertTrue(result4.success());
        Map<String, String> query4 = parseQuery(lastRequestUri.get());
        assertEquals("198.51.100.42", query4.get("ip"));

        InetAddress ipv6 = InetAddress.getByName("2001:db8::42");
        HasJoinedResult result6 = MojangClient.doRequestHasJoined(
                httpClient, hasJoinedUrl(), TIMEOUT, USERNAME, SERVER_HASH, ipv6);
        assertTrue(result6.success());
        Map<String, String> query6 = parseQuery(lastRequestUri.get());
        assertEquals(ipv6.getHostAddress(), query6.get("ip"));
    }

    @Test
    @DisplayName("doRequestHasJoined：204/404/500 与 200 畸形响应失败处理")
    void errorResponsesFailCleanly() {
        ResponseSpec[] non200Specs = {
                new ResponseSpec(204, null, null),
                new ResponseSpec(404, "application/json", "{\"error\":\"NotFound\"}"),
                new ResponseSpec(500, "application/json", "{\"error\":\"InternalServerError\"}")
        };
        for (ResponseSpec spec : non200Specs) {
            nextResponse.set(spec);
            HasJoinedResult result = MojangClient.doRequestHasJoined(
                    httpClient, hasJoinedUrl(), TIMEOUT, USERNAME, SERVER_HASH, null);
            assertFalse(result.success(), "HTTP " + spec.statusCode() + " must fail");
            assertEquals(spec.statusCode(), result.statusCode());
            assertNull(result.failureReason(), "non-200 HTTP status should keep failureReason null");
            assertNull(result.profile(), "non-200 HTTP status must not return profile");
        }

        nextResponse.set(new ResponseSpec(200, "application/json", "{ malformed"));
        HasJoinedResult malformed = MojangClient.doRequestHasJoined(
                httpClient, hasJoinedUrl(), TIMEOUT, USERNAME, SERVER_HASH, null);
        assertFalse(malformed.success());
        assertEquals(200, malformed.statusCode());
        assertNotNull(malformed.failureReason());
        assertEquals("auth.validation.reason.mojang_data_error", malformed.failureReason().translationKey());
        assertNull(malformed.profile());
    }

    @Test
    @DisplayName("doRequestHasJoined：非法端点 URL 与空白/空入参不发出 HTTP 请求")
    void invalidEndpointAndBlankArgsDoNotIssueHttpCalls() {
        String[] badEndpoints = {
                baseUrl("/wrong"),
                baseUrl("/session/minecraft/hasJoined/"),
                baseUrl("/session/minecraft/hasJoined?a=1"),
                baseUrl("/session/minecraft/hasJoined#frag"),
                baseUrl("/x/../session/minecraft/hasJoined"),
                "ftp://127.0.0.1:" + server.getAddress().getPort() + "/session/minecraft/hasJoined",
                "   "
        };

        int countBeforeInvalid = requestCount.get();
        for (String endpoint : badEndpoints) {
            HasJoinedResult invalidEndpoint = MojangClient.doRequestHasJoined(
                    httpClient, endpoint, TIMEOUT, USERNAME, SERVER_HASH, null);
            assertFalse(invalidEndpoint.success(), "invalid endpoint must fail: " + endpoint);
            assertEquals(0, invalidEndpoint.statusCode());
            assertNotNull(invalidEndpoint.failureReason());
            assertEquals("auth.validation.reason.mojang_api_unavailable",
                    invalidEndpoint.failureReason().translationKey());
            assertNull(invalidEndpoint.profile());
        }
        assertEquals(countBeforeInvalid, requestCount.get(), "invalid endpoints must not issue HTTP calls");

        String[][] badArgs = {
                {null, SERVER_HASH},
                {" ", SERVER_HASH},
                {USERNAME, null},
                {USERNAME, " "}
        };
        for (String[] args : badArgs) {
            HasJoinedResult invalidArgs = MojangClient.doRequestHasJoined(
                    httpClient, hasJoinedUrl(), TIMEOUT, args[0], args[1], null);
            assertFalse(invalidArgs.success());
            assertEquals(0, invalidArgs.statusCode());
            assertNotNull(invalidArgs.failureReason());
            assertEquals("auth.validation.reason.server_internal_error",
                    invalidArgs.failureReason().translationKey());
            assertNull(invalidArgs.profile());
        }
        assertEquals(countBeforeInvalid, requestCount.get(), "blank or null args must not issue HTTP calls");
    }
}
