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
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("MojangClient — 429 限流回退与冷却窗口状态机")
class MojangClientRateLimitFallbackTest {

    private static final String USERNAME = "FallbackTester";
    private static final UUID CLIENT_UUID = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private HttpServer server;
    private HttpClient httpClient;
    private AtomicInteger requestCount;
    private AtomicReference<ResponseSpec> nextResponse;
    private AtomicReference<CountDownLatch> requestArrivedLatch;
    private AtomicReference<CountDownLatch> responseGate;
    private FakeTimeSource timeSource;
    private ProfileLookupRateLimiter rateLimiter;

    private record ResponseSpec(int statusCode, String contentType, String body, String retryAfter) {
        ResponseSpec(int statusCode, String contentType, String body) {
            this(statusCode, contentType, body, null);
        }
    }

    private static final class FakeTimeSource implements ProfileLookupRateLimiter.TimeSource {
        private final AtomicLong nanos = new AtomicLong(1_000_000_000_000L);
        private final AtomicReference<Instant> wall = new AtomicReference<>(Instant.parse("2026-12-04T06:00:00Z"));

        @Override
        public long monotonicNanos() {
            return nanos.get();
        }

        @Override
        public Instant wallClock() {
            return wall.get();
        }

        void setMonotonicNanos(long value) {
            nanos.set(value);
        }

        void advanceSeconds(long seconds) {
            nanos.addAndGet(seconds * 1_000_000_000L);
            wall.updateAndGet(instant -> instant.plusSeconds(seconds));
        }

        void setWallClock(Instant instant) {
            wall.set(instant);
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        requestCount = new AtomicInteger(0);
        nextResponse = new AtomicReference<>(new ResponseSpec(500, "application/json", "{\"error\":\"unset\"}"));
        requestArrivedLatch = new AtomicReference<>();
        responseGate = new AtomicReference<>();
        timeSource = new FakeTimeSource();
        rateLimiter = new ProfileLookupRateLimiter(timeSource);
        httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleRequest);
        server.setExecutor(Executors.newCachedThreadPool());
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
        CountDownLatch arrived = requestArrivedLatch.get();
        if (arrived != null) {
            arrived.countDown();
        }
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
        if (spec.retryAfter() != null) {
            exchange.getResponseHeaders().set("Retry-After", spec.retryAfter());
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

    private String lookupUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/minecraft/profile/lookup/name/";
    }

    private PreLoginCheckResult syncCheck(boolean fallbackOnRateLimit, int cooldownSeconds) {
        return MojangClient.syncPreLoginCheck(
                httpClient,
                lookupUrl(),
                TIMEOUT,
                USERNAME,
                CLIENT_UUID,
                fallbackOnRateLimit,
                cooldownSeconds,
                rateLimiter);
    }

    private static ResponseSpec rateLimit429() {
        return new ResponseSpec(429, "application/json", "{\"error\":\"TooManyRequests\"}");
    }

    private static ResponseSpec rateLimit429(String retryAfter) {
        return new ResponseSpec(429, "application/json", "{\"error\":\"TooManyRequests\"}", retryAfter);
    }

    private static ResponseSpec valid404() {
        return new ResponseSpec(404, "application/json", "{\"path\":\"/minecraft/profile/lookup/name/" + USERNAME + "\"}");
    }

    private static ResponseSpec valid200() {
        String undashed = CLIENT_UUID.toString().replace("-", "");
        return new ResponseSpec(200, "application/json",
                "{\"id\":\"" + undashed + "\",\"name\":\"" + USERNAME + "\"}");
    }

    private static void assertDisconnect(PreLoginCheckResult result, String expectedKey) {
        PreLoginCheckResult.Disconnect disconnect = assertInstanceOf(PreLoginCheckResult.Disconnect.class, result);
        assertEquals(expectedKey, disconnect.reason().translationKey());
    }

    private static void assertFallback(PreLoginCheckResult result) {
        PreLoginCheckResult.RateLimitedFallback fallback =
                assertInstanceOf(PreLoginCheckResult.RateLimitedFallback.class, result);
        assertEquals(USERNAME, fallback.username());
        assertEquals(CLIENT_UUID, fallback.requestedProfileId());
    }

    // ================================================================ 1. 开关关闭与基本回退边界

    @Test
    @DisplayName("开关关闭时 429 返回 Disconnect 且不触发冷却短路")
    void fallbackDisabledNeverShortCircuitsAndLegacyOverloadUnchanged() {
        nextResponse.set(rateLimit429("60"));

        assertDisconnect(syncCheck(false, 30), "auth.validation.reason.mojang_api_unavailable");
        assertDisconnect(syncCheck(false, 30), "auth.validation.reason.mojang_api_unavailable");
        assertDisconnect(
                MojangClient.syncPreLoginCheck(httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID),
                "auth.validation.reason.mojang_api_unavailable");
        assertEquals(3, requestCount.get(), "disabled fallback must issue real HTTP calls every time");
    }

    @Test
    @DisplayName("开关开启仅对 429 回退；204/非法 404/畸形 200/500/超时仍严格断开")
    void fallbackEnabledOnlyAppliesTo429() {
        nextResponse.set(rateLimit429());
        assertFallback(syncCheck(true, 0));

        nextResponse.set(new ResponseSpec(204, null, null));
        assertDisconnect(syncCheck(true, 0), "auth.validation.reason.mojang_api_unavailable");

        nextResponse.set(new ResponseSpec(404, "text/html", "<html>404</html>"));
        assertDisconnect(syncCheck(true, 0), "auth.validation.reason.mojang_api_unavailable");

        nextResponse.set(new ResponseSpec(200, "application/json", "{ malformed"));
        assertDisconnect(syncCheck(true, 0), "auth.validation.reason.mojang_data_error");

        nextResponse.set(new ResponseSpec(500, "application/json", "{\"error\":\"boom\"}"));
        assertDisconnect(syncCheck(true, 0), "auth.validation.reason.mojang_api_unavailable");

        CountDownLatch gate = new CountDownLatch(1);
        responseGate.set(gate);
        try {
            PreLoginCheckResult timeoutResult = MojangClient.syncPreLoginCheck(
                    httpClient, lookupUrl(), Duration.ofMillis(80), USERNAME, CLIENT_UUID,
                    true, 0, rateLimiter);
            assertDisconnect(timeoutResult, "auth.validation.reason.mojang_api_unavailable");
        } finally {
            responseGate.set(null);
            gate.countDown();
        }
    }

    @Test
    @DisplayName("冷却期内非法入参或误配端点仍优先校验并返回 Disconnect")
    void preValidationPrecedesCooldownShortCircuit() {
        nextResponse.set(rateLimit429());
        assertFallback(syncCheck(true, 30));
        assertEquals(1, requestCount.get());

        // 此时处于活跃冷却期；合法入参会走短路，但非法入参/URL 必须先返回 Disconnect。
        assertDisconnect(
                MojangClient.syncPreLoginCheck(httpClient, lookupUrl(), TIMEOUT, "  ", CLIENT_UUID, true, 30, rateLimiter),
                "auth.validation.reason.missing_username");
        assertDisconnect(
                MojangClient.syncPreLoginCheck(httpClient, lookupUrl(), TIMEOUT, USERNAME, null, true, 30, rateLimiter),
                "auth.validation.reason.server_internal_error");
        assertDisconnect(
                MojangClient.syncPreLoginCheck(
                        httpClient,
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/wrong/path/",
                        TIMEOUT,
                        USERNAME,
                        CLIENT_UUID,
                        true,
                        30,
                        rateLimiter),
                "auth.validation.reason.mojang_api_unavailable");
        assertEquals(1, requestCount.get(), "pre-validation failures must not hit HTTP server");
    }

    // ================================================================ 2. 冷却窗口、Retry-After 与单调时钟

    @Test
    @DisplayName("无 Retry-After 时按 30s -> 60s -> 120s -> 240s -> 300s 指数退避，大基准值按 base 上限封顶")
    void exponentialBackoffProgressionAndCap() {
        nextResponse.set(rateLimit429());

        int[] expectedCooldowns = {30, 60, 120, 240, 300, 300};
        for (int i = 0; i < expectedCooldowns.length; i++) {
            int expectedBeforeCount = i + 1;
            assertFallback(syncCheck(true, 30));
            assertEquals(expectedBeforeCount, requestCount.get(), "probe " + (i + 1) + " should hit server");

            int cooldownSec = expectedCooldowns[i];
            timeSource.advanceSeconds(cooldownSec - 1L);
            assertFallback(syncCheck(true, 30));
            assertEquals(expectedBeforeCount, requestCount.get(),
                    "should still short-circuit 1s before " + cooldownSec + "s expiry");

            timeSource.advanceSeconds(1L);
        }

        // baseCooldown = 400 (> 300) 时上限取 max(base, 300) = 400s
        ProfileLookupRateLimiter customLimiter = new ProfileLookupRateLimiter(timeSource);
        int before = requestCount.get();
        assertFallback(MojangClient.syncPreLoginCheck(
                httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID, true, 400, customLimiter));
        assertEquals(before + 1, requestCount.get());

        timeSource.advanceSeconds(399L);
        assertFallback(MojangClient.syncPreLoginCheck(
                httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID, true, 400, customLimiter));
        assertEquals(before + 1, requestCount.get());

        timeSource.advanceSeconds(1L);
        nextResponse.set(valid404());
        assertInstanceOf(PreLoginCheckResult.Offline.class, MojangClient.syncPreLoginCheck(
                httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID, true, 400, customLimiter));
        assertEquals(before + 2, requestCount.get());
    }

    @Test
    @DisplayName("Retry-After 支持整数秒、RFC-1123 日期毫秒向上取整及 300s 上限夹紧")
    void retryAfterParsingIntegerRfc1123AndClamping() {
        // 1) 整数秒 12s
        nextResponse.set(rateLimit429("12"));
        assertFallback(syncCheck(true, 30));
        assertEquals(1, requestCount.get());
        timeSource.advanceSeconds(11L);
        assertFallback(syncCheck(true, 30));
        assertEquals(1, requestCount.get());
        timeSource.advanceSeconds(1L);

        // 2) RFC-1123 日期：当前墙钟 +10.2s -> 应向上取整为 11s
        Instant wallNow = Instant.parse("2026-12-04T06:00:00.800Z");
        timeSource.setWallClock(wallNow);
        String rfcHeader = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                ZonedDateTime.ofInstant(Instant.parse("2026-12-04T06:00:11Z"), ZoneOffset.UTC));
        nextResponse.set(rateLimit429(rfcHeader));
        assertFallback(syncCheck(true, 30));
        assertEquals(2, requestCount.get());
        timeSource.advanceSeconds(10L);
        assertFallback(syncCheck(true, 30));
        assertEquals(2, requestCount.get());
        timeSource.advanceSeconds(1L);

        // 3) 超过 300s 夹紧到 300s
        nextResponse.set(rateLimit429("9999"));
        assertFallback(syncCheck(true, 30));
        assertEquals(3, requestCount.get());
        timeSource.advanceSeconds(299L);
        assertFallback(syncCheck(true, 30));
        assertEquals(3, requestCount.get());
        timeSource.advanceSeconds(1L);
        nextResponse.set(valid404());
        assertInstanceOf(PreLoginCheckResult.Offline.class, syncCheck(true, 30));
        assertEquals(4, requestCount.get());
    }

    @Test
    @DisplayName("非正数、过去日期、非法及溢出 Retry-After 安全回退到指数退避")
    void invalidRetryAfterFallsBackToExponentialBackoff() {
        String pastRfc = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                ZonedDateTime.ofInstant(timeSource.wallClock().minusSeconds(5), ZoneOffset.UTC));
        String[] badHeaders = {"0", "-5", pastRfc, "not-a-date", "999999999999999999999999999"};

        for (String badHeader : badHeaders) {
            ProfileLookupRateLimiter localLimiter = new ProfileLookupRateLimiter(timeSource);
            int before = requestCount.get();
            nextResponse.set(rateLimit429(badHeader));

            assertFallback(MojangClient.syncPreLoginCheck(
                    httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID, true, 10, localLimiter));
            assertEquals(before + 1, requestCount.get());

            // 回退到 baseCooldown = 10s：9s 时短路，10s 时探测
            timeSource.advanceSeconds(9L);
            assertFallback(MojangClient.syncPreLoginCheck(
                    httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID, true, 10, localLimiter));
            assertEquals(before + 1, requestCount.get());

            timeSource.advanceSeconds(1L);
            nextResponse.set(valid404());
            assertInstanceOf(PreLoginCheckResult.Offline.class, MojangClient.syncPreLoginCheck(
                    httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID, true, 10, localLimiter));
            assertEquals(before + 2, requestCount.get());
        }
    }

    @Test
    @DisplayName("baseCooldown = 0 时彻底关闭冷却并忽略 Retry-After")
    void zeroCooldownDisablesCachingEvenWithRetryAfter() {
        nextResponse.set(rateLimit429("60"));

        assertFallback(syncCheck(true, 0));
        assertFallback(syncCheck(true, 0));
        assertFallback(syncCheck(true, 0));
        assertEquals(3, requestCount.get());
    }

    @Test
    @DisplayName("单调时钟为负值且跨越 0 点时冷却到期判定依然准确")
    void negativeMonotonicClockAcrossZeroBoundary() {
        timeSource.setMonotonicNanos(-10_000_000_000L);
        nextResponse.set(rateLimit429());

        assertFallback(syncCheck(true, 30)); // cooldownUntil = +20s
        assertEquals(1, requestCount.get());

        timeSource.setMonotonicNanos(-5_000_000_000L);
        assertFallback(syncCheck(true, 30));
        assertEquals(1, requestCount.get());

        timeSource.setMonotonicNanos(0L);
        assertFallback(syncCheck(true, 30));
        assertEquals(1, requestCount.get());

        timeSource.setMonotonicNanos(19_999_000_000L);
        assertFallback(syncCheck(true, 30));
        assertEquals(1, requestCount.get());

        timeSource.setMonotonicNanos(20_000_000_000L);
        nextResponse.set(valid404());
        assertInstanceOf(PreLoginCheckResult.Offline.class, syncCheck(true, 30));
        assertEquals(2, requestCount.get());
    }

    // ================================================================ 3. 异步执行器、并发单飞探测与异常迁移

    @Test
    @DisplayName("冷却期内 asyncPreLoginCheck 直接短路完成，不向线程池提交任何任务")
    void asyncShortCircuitDoesNotSubmitToExecutor() throws Exception {
        nextResponse.set(rateLimit429());
        assertFallback(syncCheck(true, 30));
        assertEquals(1, requestCount.get());

        AtomicInteger executorSubmissions = new AtomicInteger(0);
        Executor rejectingExecutor = command -> {
            executorSubmissions.incrementAndGet();
            throw new AssertionError("Executor must not be called during active cooldown");
        };

        CompletableFuture<PreLoginCheckResult> future = MojangClient.asyncPreLoginCheck(
                httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID,
                true, 30, rateLimiter, rejectingExecutor);
        assertTrue(future.isDone());
        assertFallback(future.get());
        assertEquals(0, executorSubmissions.get());
        assertEquals(1, requestCount.get());
    }

    @Test
    @DisplayName("冷却到期后并发请求仅放行 1 个单飞探针，其余并发请求直接回退")
    void singleFlightProbeAllowsOnlyOneRequestOnCooldownExpiry() throws Exception {
        nextResponse.set(rateLimit429());
        assertFallback(syncCheck(true, 10));
        assertEquals(1, requestCount.get());

        timeSource.advanceSeconds(10L);
        CountDownLatch arrived = new CountDownLatch(1);
        CountDownLatch gate = new CountDownLatch(1);
        requestArrivedLatch.set(arrived);
        responseGate.set(gate);
        nextResponse.set(valid404());

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CompletableFuture<PreLoginCheckResult> probeFuture = MojangClient.asyncPreLoginCheck(
                    httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID,
                    true, 10, rateLimiter, pool);
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "probe did not reach server");

            List<CompletableFuture<PreLoginCheckResult>> concurrentFutures = new ArrayList<>();
            for (int i = 0; i < threads - 1; i++) {
                concurrentFutures.add(MojangClient.asyncPreLoginCheck(
                        httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID,
                        true, 10, rateLimiter, pool));
            }

            for (CompletableFuture<PreLoginCheckResult> f : concurrentFutures) {
                assertTrue(f.isDone(), "non-probe concurrent requests should short-circuit immediately");
                assertFallback(f.get());
            }
            assertEquals(2, requestCount.get(), "only 1 probe HTTP request should be in flight");

            gate.countDown();
            assertInstanceOf(PreLoginCheckResult.Offline.class, probeFuture.get(5, TimeUnit.SECONDS));
            assertEquals(2, requestCount.get());
        } finally {
            requestArrivedLatch.set(null);
            responseGate.set(null);
            gate.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("探针提交 Executor 被拒绝时立即释放 probeInFlight，后续请求可正常探测")
    void probeDispatchRejectionReleasesProbeInFlight() throws Exception {
        nextResponse.set(rateLimit429());
        assertFallback(syncCheck(true, 10));
        assertEquals(1, requestCount.get());

        timeSource.advanceSeconds(10L);
        Executor saturatedExecutor = command -> {
            throw new RejectedExecutionException("saturated");
        };

        CompletableFuture<PreLoginCheckResult> rejected = MojangClient.asyncPreLoginCheck(
                httpClient, lookupUrl(), TIMEOUT, USERNAME, CLIENT_UUID,
                true, 10, rateLimiter, saturatedExecutor);
        ExecutionException ex = assertThrows(ExecutionException.class, rejected::get);
        assertInstanceOf(RejectedExecutionException.class, ex.getCause());
        assertEquals(1, requestCount.get());

        // 探针槽位必须已释放，后续同步请求应立即执行探测并恢复
        nextResponse.set(valid404());
        assertInstanceOf(PreLoginCheckResult.Offline.class, syncCheck(true, 10));
        assertEquals(2, requestCount.get());
    }

    @Test
    @DisplayName("探针成功（404/200）清零退避阶梯；探针遇非 429 异常时断开、清冷却并释放探测槽位")
    void probeRecoveryAndNon429FailureTransitions() {
        // 先触发两次 429 使 streak = 2 (next backoff = 20s)，再通过 valid 200 恢复，验证后续 429 重新从 10s 开始
        nextResponse.set(rateLimit429());
        assertFallback(syncCheck(true, 10)); // 10s
        timeSource.advanceSeconds(10L);
        assertFallback(syncCheck(true, 10)); // 20s
        timeSource.advanceSeconds(20L);

        nextResponse.set(valid200());
        assertInstanceOf(PreLoginCheckResult.Online.class, syncCheck(true, 10));

        nextResponse.set(rateLimit429());
        assertFallback(syncCheck(true, 10)); // 应重置回 10s，而非 40s
        int before = requestCount.get();
        timeSource.advanceSeconds(10L);

        // 探针遇 204 / 非法 404 / 畸形 200 / 500 / 超时：返回 Disconnect，且清除 cooldownActive 并释放 probeInFlight
        ResponseSpec[] non429Failures = {
                new ResponseSpec(204, null, null),
                new ResponseSpec(404, "text/html", "not json"),
                new ResponseSpec(200, "application/json", "{bad"),
                new ResponseSpec(500, "application/json", "{\"error\":\"err\"}")
        };
        for (ResponseSpec failure : non429Failures) {
            nextResponse.set(failure);
            PreLoginCheckResult res = syncCheck(true, 10);
            assertInstanceOf(PreLoginCheckResult.Disconnect.class, res);
            assertEquals(++before, requestCount.get());

            // 冷却与 probeInFlight 均已清除，下一请求无需等待即可正常探测
            nextResponse.set(valid404());
            assertInstanceOf(PreLoginCheckResult.Offline.class, syncCheck(true, 10));
            assertEquals(++before, requestCount.get());

            // 再次进入冷却等待下次循环测试
            nextResponse.set(rateLimit429());
            assertFallback(syncCheck(true, 10));
            assertEquals(++before, requestCount.get());
            timeSource.advanceSeconds(10L);
        }

        // 最后验证 I/O 超时场景
        CountDownLatch gate = new CountDownLatch(1);
        responseGate.set(gate);
        try {
            PreLoginCheckResult timeoutRes = MojangClient.syncPreLoginCheck(
                    httpClient, lookupUrl(), Duration.ofMillis(80), USERNAME, CLIENT_UUID,
                    true, 10, rateLimiter);
            assertDisconnect(timeoutRes, "auth.validation.reason.mojang_api_unavailable");
            assertEquals(++before, requestCount.get());
        } finally {
            responseGate.set(null);
            gate.countDown();
        }
        nextResponse.set(valid404());
        assertInstanceOf(PreLoginCheckResult.Offline.class, syncCheck(true, 10));
        assertEquals(before + 1, requestCount.get());
    }

    @Test
    @DisplayName("并发突发多个 PROCEED_NORMAL 命中 429 不重复放大退避；乱序 200/404 不误清活跃冷却")
    void concurrentBurstDoesNotInflateBackoffAndOutOfOrderSuccessDoesNotClearCooldown() {
        ProfileLookupRateLimiter.AcquireResult p1 = rateLimiter.tryAcquire(true, 30);
        ProfileLookupRateLimiter.AcquireResult p2 = rateLimiter.tryAcquire(true, 30);
        ProfileLookupRateLimiter.AcquireResult p3 = rateLimiter.tryAcquire(true, 30);
        assertEquals(ProfileLookupRateLimiter.Decision.PROCEED_NORMAL, p1.decision());
        assertEquals(ProfileLookupRateLimiter.Decision.PROCEED_NORMAL, p2.decision());
        assertEquals(ProfileLookupRateLimiter.Decision.PROCEED_NORMAL, p3.decision());

        // p1 首个命中 429 -> 30s (streak=1)
        ProfileLookupRateLimiter.RateLimitRecordResult r1 = rateLimiter.recordRateLimited(p1, 30, null);
        assertTrue(r1.shouldLogWarn());
        assertEquals(30L, r1.cooldownSeconds());
        assertEquals(1, r1.consecutive429Count());

        // p2 并发命中 429 且携带更长 Retry-After: 45 -> 不递增 streak、不打 WARN，顺延截止时间至 +45s
        ProfileLookupRateLimiter.RateLimitRecordResult r2 = rateLimiter.recordRateLimited(p2, 30, "45");
        assertFalse(r2.shouldLogWarn());
        assertEquals(1, r2.consecutive429Count());

        // p3 在冷却期内乱序返回有效 200/404 -> 不得误清活跃冷却
        assertFalse(rateLimiter.recordValidSuccess(p3));

        timeSource.advanceSeconds(44L);
        assertEquals(ProfileLookupRateLimiter.Decision.SHORT_CIRCUIT_FALLBACK,
                rateLimiter.tryAcquire(true, 30).decision());

        // 45s 到期后探针再次 429 -> streak 应推进到 2（60s），而不是被 p2 提前放大到 3（120s）
        timeSource.advanceSeconds(1L);
        ProfileLookupRateLimiter.AcquireResult probe = rateLimiter.tryAcquire(true, 30);
        assertEquals(ProfileLookupRateLimiter.Decision.PROCEED_PROBE, probe.decision());
        ProfileLookupRateLimiter.RateLimitRecordResult probe429 = rateLimiter.recordRateLimited(probe, 30, null);
        assertTrue(probe429.shouldLogWarn());
        assertEquals(2, probe429.consecutive429Count());
        assertEquals(60L, probe429.cooldownSeconds());
    }

    @Test
    @DisplayName("热重载关闭开关或置 0 递增 generation 后，旧在途请求不得重新激活冷却")
    void hotReloadResetPreventsStaleInFlightReactivation() {
        ProfileLookupRateLimiter.AcquireResult staleNormal = rateLimiter.tryAcquire(true, 30);
        assertEquals(ProfileLookupRateLimiter.Decision.PROCEED_NORMAL, staleNormal.decision());

        // 模拟热重载关闭 fallbackOnRateLimit 或将 cooldown 设为 0（两者均递增 generation）
        ProfileLookupRateLimiter.AcquireResult resetPermit = rateLimiter.tryAcquire(false, 30);
        assertEquals(ProfileLookupRateLimiter.Decision.PROCEED_NORMAL, resetPermit.decision());
        assertTrue(resetPermit.generation() > staleNormal.generation());

        // 旧在途请求此刻才收到 429 试图回写，必须被 generation 校验拦截
        ProfileLookupRateLimiter.RateLimitRecordResult staleRecord =
                rateLimiter.recordRateLimited(staleNormal, 30, "120");
        assertFalse(staleRecord.shouldLogWarn());

        // 重新启用 fallbackOnRateLimit=true 时，状态应为未冷却的正常态
        assertEquals(ProfileLookupRateLimiter.Decision.PROCEED_NORMAL,
                rateLimiter.tryAcquire(true, 30).decision());
    }
}
