package io.github.truscdo.mixauth.validation;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.truscdo.mixauth.compat.ProfileCompat;
import io.github.truscdo.mixauth.validation.MojangClient.PreLoginCheckResult;
import io.github.truscdo.mixauth.validation.MojangClient.ProfileLookupResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("MojangClient — 管理向 asyncLookupProfileByName 与共享查询原语")
class MojangClientProfileLookupTest {
    private static final UUID MOJANG_UUID = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final String MOJANG_HEX = "069a79f444e94726a5befca90e38aaf5";
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private HttpServer server;
    private HttpClient httpClient;
    private final AtomicReference<ResponsePlan> plan = new AtomicReference<>();
    private final AtomicInteger requestCount = new AtomicInteger();

    private record ResponsePlan(int status, String contentType, String body) {
    }

    @BeforeEach
    void setUp() throws IOException {
        requestCount.set(0);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/minecraft/profile/lookup/name/", this::handleExchange);
        server.start();
        httpClient = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .build();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handleExchange(HttpExchange exchange) throws IOException {
        requestCount.incrementAndGet();
        ResponsePlan current = plan.get();
        if (current == null) {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
            return;
        }
        if (current.contentType() != null) {
            exchange.getResponseHeaders().set("Content-Type", current.contentType());
        }
        byte[] bytes = current.body() == null ? new byte[0] : current.body().getBytes(StandardCharsets.UTF_8);
        if (current.status() == 204 || bytes.length == 0) {
            exchange.sendResponseHeaders(current.status(), -1);
        } else {
            exchange.sendResponseHeaders(current.status(), bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
        exchange.close();
    }

    private String lookupBaseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/minecraft/profile/lookup/name/";
    }

    @Test
    void returnsFoundWithCanonicalNameAndUuidOn200() {
        plan.set(new ResponsePlan(
                200,
                "application/json",
                "{\"id\":\"" + MOJANG_HEX + "\",\"name\":\"Notch\"}"));

        ProfileLookupResult result = MojangClient.syncLookupProfileByName(
                httpClient, lookupBaseUrl(), TIMEOUT, "notch");

        ProfileLookupResult.Found found = assertInstanceOf(ProfileLookupResult.Found.class, result);
        assertEquals(MOJANG_UUID, ProfileCompat.uuid(found.profile()));
        assertEquals("Notch", ProfileCompat.name(found.profile()));
    }

    @Test
    void returnsNotFoundOnValidated404() {
        plan.set(new ResponsePlan(
                404,
                "application/json",
                "{\"path\":\"/minecraft/profile/lookup/name/GhostUser\",\"error\":\"NOT_FOUND\"}"));

        ProfileLookupResult result = MojangClient.syncLookupProfileByName(
                httpClient, lookupBaseUrl(), TIMEOUT, "GhostUser");

        ProfileLookupResult.NotFound notFound = assertInstanceOf(ProfileLookupResult.NotFound.class, result);
        assertEquals("GhostUser", notFound.username());
    }

    @Test
    void rejectsSpoofed404AsUnavailable() {
        plan.set(new ResponsePlan(
                404,
                "text/html",
                "<html>Not Found</html>"));

        ProfileLookupResult result = MojangClient.syncLookupProfileByName(
                httpClient, lookupBaseUrl(), TIMEOUT, "GhostUser");

        assertInstanceOf(ProfileLookupResult.Unavailable.class, result);
    }

    @Test
    void treatsHttp400AsNotFoundInLookupWhilePreLoginStillDisconnects() {
        plan.set(new ResponsePlan(
                400,
                "application/json",
                "{\"error\":\"BadRequestException\",\"errorMessage\":\"Invalid username\"}"));

        ProfileLookupResult lookupResult = MojangClient.syncLookupProfileByName(
                httpClient, lookupBaseUrl(), TIMEOUT, "测试玩家");
        assertInstanceOf(ProfileLookupResult.NotFound.class, lookupResult);

        PreLoginCheckResult preLoginResult = MojangClient.syncPreLoginCheck(
                httpClient, lookupBaseUrl(), TIMEOUT, "测试玩家", UUID.randomUUID());
        assertInstanceOf(PreLoginCheckResult.Disconnect.class, preLoginResult);
    }

    @Test
    void returnsRateLimitedOn429WithoutTouchingPreLoginLimiter() {
        ProfileLookupRateLimiter preLoginLimiter = new ProfileLookupRateLimiter();
        plan.set(new ResponsePlan(429, "application/json", "{\"error\":\"TooManyRequests\"}"));

        // 先让登录限流器进入冷却态
        PreLoginCheckResult preLogin429 = MojangClient.syncPreLoginCheck(
                httpClient, lookupBaseUrl(), TIMEOUT, "PlayerA", UUID.randomUUID(),
                true, 60, preLoginLimiter);
        assertInstanceOf(PreLoginCheckResult.RateLimitedFallback.class, preLogin429);
        assertEquals(1, requestCount.get());

        // 冷却期间登录预检直接短路，不发 HTTP 请求
        PreLoginCheckResult shortCircuit = MojangClient.syncPreLoginCheck(
                httpClient, lookupBaseUrl(), TIMEOUT, "PlayerB", UUID.randomUUID(),
                true, 60, preLoginLimiter);
        assertInstanceOf(PreLoginCheckResult.RateLimitedFallback.class, shortCircuit);
        assertEquals(1, requestCount.get());

        // 管理向 lookup 不被登录冷却短路，仍发出真实 HTTP 请求并返回 RateLimited
        plan.set(new ResponsePlan(200, "application/json", "{\"id\":\"" + MOJANG_HEX + "\",\"name\":\"Notch\"}"));
        ProfileLookupResult adminSuccess = MojangClient.syncLookupProfileByName(
                httpClient, lookupBaseUrl(), TIMEOUT, "Notch");
        assertInstanceOf(ProfileLookupResult.Found.class, adminSuccess);
        assertEquals(2, requestCount.get());

        // 登录预检冷却态未被管理向请求清空或提前解除
        PreLoginCheckResult stillCoolingDown = MojangClient.syncPreLoginCheck(
                httpClient, lookupBaseUrl(), TIMEOUT, "PlayerC", UUID.randomUUID(),
                true, 60, preLoginLimiter);
        assertInstanceOf(PreLoginCheckResult.RateLimitedFallback.class, stillCoolingDown);
        assertEquals(2, requestCount.get());

        // 管理向收到 429 时直接返回 RateLimited
        plan.set(new ResponsePlan(429, "application/json", "{}"));
        ProfileLookupResult admin429 = MojangClient.syncLookupProfileByName(
                httpClient, lookupBaseUrl(), TIMEOUT, "PlayerD");
        ProfileLookupResult.RateLimited rateLimited = assertInstanceOf(
                ProfileLookupResult.RateLimited.class, admin429);
        assertEquals("PlayerD", rateLimited.username());
    }

    @Test
    void returnsUnavailableOn204Malformed500AndBadInputs() {
        plan.set(new ResponsePlan(204, null, null));
        assertInstanceOf(ProfileLookupResult.Unavailable.class,
                MojangClient.syncLookupProfileByName(httpClient, lookupBaseUrl(), TIMEOUT, "Notch"));

        plan.set(new ResponsePlan(200, "application/json", "{\"broken\":true}"));
        assertInstanceOf(ProfileLookupResult.Unavailable.class,
                MojangClient.syncLookupProfileByName(httpClient, lookupBaseUrl(), TIMEOUT, "Notch"));

        plan.set(new ResponsePlan(503, "application/json", "{}"));
        assertInstanceOf(ProfileLookupResult.Unavailable.class,
                MojangClient.syncLookupProfileByName(httpClient, lookupBaseUrl(), TIMEOUT, "Notch"));

        assertInstanceOf(ProfileLookupResult.Unavailable.class,
                MojangClient.syncLookupProfileByName(httpClient, "https://example.com/wrong/", TIMEOUT, "Notch"));
        assertInstanceOf(ProfileLookupResult.Unavailable.class,
                MojangClient.syncLookupProfileByName(httpClient, lookupBaseUrl(), TIMEOUT, "   "));
    }

    @Test
    void asyncLookupFailsFastWhenExecutorRejects() {
        ThreadPoolExecutor saturated = new ThreadPoolExecutor(
                1, 1, 1L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1), new ThreadPoolExecutor.AbortPolicy());
        saturated.shutdownNow();

        CompletableFuture<ProfileLookupResult> future = MojangClient.asyncLookupProfileByName(
                httpClient, lookupBaseUrl(), TIMEOUT, "Notch", saturated);
        assertTrue(future.isCompletedExceptionally());
        CompletionException thrown = assertThrows(CompletionException.class, future::join);
        assertInstanceOf(RejectedExecutionException.class, thrown.getCause());
    }
}

