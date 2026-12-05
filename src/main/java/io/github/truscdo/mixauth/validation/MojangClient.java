package io.github.truscdo.mixauth.validation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.AuthLogger;
import io.github.truscdo.mixauth.AuthServerConfig;
import io.github.truscdo.mixauth.compat.ProfileCompat;
import io.github.truscdo.mixauth.LogUtil;
import io.github.truscdo.mixauth.RateLimitedLog;
import io.github.truscdo.mixauth.localization.AuthLocalizedText;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Mojang API 网络层。共享单个 {@link HttpClient} 以复用 TCP/TLS 连接，
 * 提供正版 profile 预检查与 hasJoined 会话校验。
 *
 * <p>
 * 所有阻塞 HTTP 均在本类内置的<b>专用有界执行器</b>上运行，绝不提交到
 * {@code ForkJoinPool.commonPool()}——否则阻塞式 {@code HttpClient.send}
 * 会占满共享池、饿死所有依赖 commonPool 的组件（参考 vanilla：每次 hasJoined
 * 独立新建 "User Authenticator" 守护线程。
 *
 * <p>
 * 依据 Mojang 官方限流（per-IP 200 请求/2 分钟；profile 端点约 400 请求/10 秒），
 * 合法并发需求很低，小核心数 + 有界队列 + AbortPolicy 已足够；队列满时 fail-fast。
 */
public final class MojangClient {
    private static final AuthLogger LOGGER = LogUtil.getLogger(MojangClient.class);
    private static final RateLimitedLog EXECUTOR_SATURATED_LOG = LogUtil.rateLimited();

    private static final String EXPECTED_PROFILE_LOOKUP_PATH_SUFFIX = "/minecraft/profile/lookup/name/";
    private static final String EXPECTED_HAS_JOINED_PATH_SUFFIX = "/session/minecraft/hasJoined";

    /**
     * Mojang profile lookup URL。默认指向生产 API；测试经 JVM system property
     * {@code mixauth.profile_lookup_url} 覆盖指向本地 mock（生产行为零变化）。
     * 自定义覆盖 URL 须保留 {@code /minecraft/profile/lookup/name/} 结尾，
     * 且 404 须返回含匹配 {@code path} 字段的 {@code application/json} 对象。
     */
    private static final String PROFILE_LOOKUP_BY_NAME_URL = System.getProperty(
            "mixauth.profile_lookup_url",
            "https://api.minecraftservices.com/minecraft/profile/lookup/name/");

    /**
     * Mojang session server hasJoined URL。默认指向生产 API；测试经 JVM system property
     * {@code mixauth.has_joined_url} 覆盖指向本地 mock（生产行为零变化）。
     * 自定义覆盖 URL 须保留 {@code /session/minecraft/hasJoined} 结尾。
     */
    private static final String HAS_JOINED_URL = System.getProperty(
            "mixauth.has_joined_url",
            "https://sessionserver.mojang.com/session/minecraft/hasJoined");

    static {
        if (!isValidProfileLookupBaseUrl(PROFILE_LOOKUP_BY_NAME_URL)) {
            LOGGER.error("Invalid Mojang profile lookup endpoint URL configured: {}", PROFILE_LOOKUP_BY_NAME_URL);
        }
        if (!isValidHasJoinedBaseUrl(HAS_JOINED_URL)) {
            LOGGER.error("Invalid Mojang hasJoined endpoint URL configured: {}", HAS_JOINED_URL);
        }
    }

    /** 延迟初始化共享 HttpClient：连接复用，且避免纯单元测试未加载 ModConfig 时触发静态初始化失败。 */
    private static final class DefaultHttpClientHolder {
        private static final HttpClient INSTANCE = HttpClient.newBuilder()
                .connectTimeout(AuthServerConfig.mojangConnectTimeout())
                .build();
    }

    /**
     * Mojang HTTP 专用有界执行器：固定少量线程 + 有界队列，队列满时
     * {@link ThreadPoolExecutor.AbortPolicy} 立即拒绝（fail-fast），
     * 洪水只影响本执行器排队，不扩散到 commonPool 或主线程。
     */
    private static final ExecutorService HTTP_EXECUTOR = createHttpExecutor();

    private static final ProfileLookupRateLimiter DEFAULT_PROFILE_LOOKUP_RATE_LIMITER =
            new ProfileLookupRateLimiter();

    private static ExecutorService createHttpExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                1,
                4,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256),
                runnable -> {
                    Thread thread = new Thread(runnable, "mixauth-mojang-http");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private MojangClient() {
    }

    public static CompletableFuture<HasJoinedResult> requestHasJoined(String username, String serverHash) {
        return requestHasJoined(username, serverHash, null);
    }

    public static CompletableFuture<HasJoinedResult> requestHasJoined(
            String username,
            String serverHash,
            InetAddress clientAddress) {
        try {
            return CompletableFuture.supplyAsync(
                    () -> doRequestHasJoined(username, serverHash, clientAddress),
                    HTTP_EXECUTOR);
        } catch (RejectedExecutionException rejectedExecutionException) {
            EXECUTOR_SATURATED_LOG.warn(LOGGER, "Mojang HTTP executor saturated; rejecting hasJoined for {}", username);
            return CompletableFuture.failedFuture(rejectedExecutionException);
        }
    }

    /**
     * 在专用有界执行器上异步按玩家名查询正版 Mojang profile（供管理命令按需使用）。
     *
     * <p>
     * 该方法不接入登录限流状态机（{@link ProfileLookupRateLimiter}），既不会被登录冷却短路，
     * 也不会污染登录限流退避计数；严格校验通过的 HTTP 404 与 HTTP 400 均视为未找到对应正版玩家。
     *
     * @param username 待查询的玩家名
     * @return profile 查询结果；执行器饱和时以失败 future 返回
     */
    public static CompletableFuture<ProfileLookupResult> asyncLookupProfileByName(String username) {
        return asyncLookupProfileByName(
                DefaultHttpClientHolder.INSTANCE,
                PROFILE_LOOKUP_BY_NAME_URL,
                AuthServerConfig.mojangRequestTimeout(),
                username,
                HTTP_EXECUTOR);
    }

    static CompletableFuture<ProfileLookupResult> asyncLookupProfileByName(
            HttpClient httpClient,
            String profileLookupBaseUrl,
            Duration requestTimeout,
            String username,
            Executor executor) {
        ProfileLookupResult invalidInput = validateLookupInputs(profileLookupBaseUrl, username);
        if (invalidInput != null) {
            return CompletableFuture.completedFuture(invalidInput);
        }
        try {
            return CompletableFuture.supplyAsync(
                    () -> syncLookupProfileByName(httpClient, profileLookupBaseUrl, requestTimeout, username),
                    executor);
        } catch (RejectedExecutionException rejectedExecutionException) {
            EXECUTOR_SATURATED_LOG.warn(LOGGER, "Mojang HTTP executor saturated; rejecting profile lookup for {}", username);
            return CompletableFuture.failedFuture(rejectedExecutionException);
        }
    }

    static ProfileLookupResult syncLookupProfileByName(
            HttpClient httpClient,
            String profileLookupBaseUrl,
            Duration requestTimeout,
            String username) {
        ProfileLookupResult invalidInput = validateLookupInputs(profileLookupBaseUrl, username);
        if (invalidInput != null) {
            return invalidInput;
        }
        return switch (executeProfileLookupHttp(httpClient, profileLookupBaseUrl, requestTimeout, username)) {
            case ProfileLookupHttpOutcome.Success(GameProfile profile) -> new ProfileLookupResult.Found(profile);
            case ProfileLookupHttpOutcome.ValidNotFound ignored -> new ProfileLookupResult.NotFound(username);
            case ProfileLookupHttpOutcome.BadRequest ignored -> {
                LOGGER.debug("Mojang profile lookup returned HTTP 400 for {}; treating as not found", username);
                yield new ProfileLookupResult.NotFound(username);
            }
            case ProfileLookupHttpOutcome.RateLimited ignored -> {
                LOGGER.debug("Mojang profile lookup rate limited for {} (HTTP 429)", username);
                yield new ProfileLookupResult.RateLimited(username);
            }
            case ProfileLookupHttpOutcome.MalformedData ignored -> new ProfileLookupResult.Unavailable(
                    AuthLocalizedText.of("auth.validation.reason.mojang_data_error"));
            case ProfileLookupHttpOutcome.InvalidNotFound ignored -> unavailableLookupResult();
            case ProfileLookupHttpOutcome.ServerError ignored -> unavailableLookupResult();
            case ProfileLookupHttpOutcome.UnexpectedStatus(int statusCode) -> {
                LOGGER.debug("Mojang profile lookup returned unexpected status {} for {}", statusCode, username);
                yield unavailableLookupResult();
            }
            case ProfileLookupHttpOutcome.Interrupted ignored -> unavailableLookupResult();
            case ProfileLookupHttpOutcome.IoFailure ignored -> unavailableLookupResult();
            case ProfileLookupHttpOutcome.UnexpectedFailure ignored -> unavailableLookupResult();
        };
    }

    /**
     * 在专用有界执行器上异步执行 Mojang profile 预检查。
     * 队列满时立即以失败 future 返回（fail-fast），调用方应据此断开客户端。
     *
     * @param username           待检查的玩家名
     * @param requestedProfileId 客户端声称的 profile UUID
     * @return 预检查结果；队列饱和时为异常完成
     */
    public static CompletableFuture<PreLoginCheckResult> asyncPreLoginCheck(String username, UUID requestedProfileId) {
        return asyncPreLoginCheck(
                DefaultHttpClientHolder.INSTANCE,
                PROFILE_LOOKUP_BY_NAME_URL,
                AuthServerConfig.mojangRequestTimeout(),
                username,
                requestedProfileId,
                AuthServerConfig.fallbackOnRateLimit(),
                AuthServerConfig.rateLimitCooldownSeconds(),
                DEFAULT_PROFILE_LOOKUP_RATE_LIMITER,
                HTTP_EXECUTOR);
    }

    static CompletableFuture<PreLoginCheckResult> asyncPreLoginCheck(
            HttpClient httpClient,
            String profileLookupBaseUrl,
            Duration requestTimeout,
            String username,
            UUID requestedProfileId,
            boolean fallbackOnRateLimit,
            int rateLimitCooldownSeconds,
            ProfileLookupRateLimiter rateLimiter,
            Executor executor) {
        PreLoginCheckResult invalidInput = validatePreLoginInputs(profileLookupBaseUrl, username, requestedProfileId);
        if (invalidInput != null) {
            return CompletableFuture.completedFuture(invalidInput);
        }

        ProfileLookupRateLimiter.AcquireResult permit = acquireRateLimitPermit(
                rateLimiter, fallbackOnRateLimit, rateLimitCooldownSeconds);
        if (permit.isShortCircuit()) {
            LOGGER.debug(
                    "Mojang profile lookup short-circuited during rate-limit cooldown for {}; using offline-UUID classification fallback",
                    username);
            return CompletableFuture.completedFuture(
                    new PreLoginCheckResult.RateLimitedFallback(username, requestedProfileId));
        }

        try {
            return CompletableFuture.supplyAsync(
                    () -> executePreLoginHttpCheck(
                            httpClient,
                            profileLookupBaseUrl,
                            requestTimeout,
                            username,
                            requestedProfileId,
                            fallbackOnRateLimit,
                            rateLimitCooldownSeconds,
                            rateLimiter,
                            permit),
                    executor);
        } catch (RejectedExecutionException rejectedExecutionException) {
            if (rateLimiter != null) {
                rateLimiter.releaseProbeOnDispatchFailure(permit);
            }
            EXECUTOR_SATURATED_LOG.warn(LOGGER, "Mojang HTTP executor saturated; rejecting pre-login check for {}", username);
            return CompletableFuture.failedFuture(rejectedExecutionException);
        } catch (RuntimeException | Error dispatchFailure) {
            if (rateLimiter != null) {
                rateLimiter.releaseProbeOnDispatchFailure(permit);
            }
            throw dispatchFailure;
        }
    }

    public static PreLoginCheckResult syncPreLoginCheck(String username, UUID requestedProfileId) {
        return syncPreLoginCheck(
                DefaultHttpClientHolder.INSTANCE,
                PROFILE_LOOKUP_BY_NAME_URL,
                AuthServerConfig.mojangRequestTimeout(),
                username,
                requestedProfileId,
                AuthServerConfig.fallbackOnRateLimit(),
                AuthServerConfig.rateLimitCooldownSeconds(),
                DEFAULT_PROFILE_LOOKUP_RATE_LIMITER);
    }

    static PreLoginCheckResult syncPreLoginCheck(
            HttpClient httpClient,
            String profileLookupBaseUrl,
            Duration requestTimeout,
            String username,
            UUID requestedProfileId) {
        return syncPreLoginCheck(
                httpClient,
                profileLookupBaseUrl,
                requestTimeout,
                username,
                requestedProfileId,
                false,
                0,
                null);
    }

    static PreLoginCheckResult syncPreLoginCheck(
            HttpClient httpClient,
            String profileLookupBaseUrl,
            Duration requestTimeout,
            String username,
            UUID requestedProfileId,
            boolean fallbackOnRateLimit,
            int rateLimitCooldownSeconds,
            ProfileLookupRateLimiter rateLimiter) {
        PreLoginCheckResult invalidInput = validatePreLoginInputs(profileLookupBaseUrl, username, requestedProfileId);
        if (invalidInput != null) {
            return invalidInput;
        }

        ProfileLookupRateLimiter.AcquireResult permit = acquireRateLimitPermit(
                rateLimiter, fallbackOnRateLimit, rateLimitCooldownSeconds);
        if (permit.isShortCircuit()) {
            LOGGER.debug(
                    "Mojang profile lookup short-circuited during rate-limit cooldown for {}; using offline-UUID classification fallback",
                    username);
            return new PreLoginCheckResult.RateLimitedFallback(username, requestedProfileId);
        }

        return executePreLoginHttpCheck(
                httpClient,
                profileLookupBaseUrl,
                requestTimeout,
                username,
                requestedProfileId,
                fallbackOnRateLimit,
                rateLimitCooldownSeconds,
                rateLimiter,
                permit);
    }

    private static ProfileLookupResult validateLookupInputs(String profileLookupBaseUrl, String username) {
        if (username == null || username.isBlank()) {
            LOGGER.warn("lookupProfileByName called with empty username");
            return new ProfileLookupResult.Unavailable(
                    AuthLocalizedText.of("auth.validation.reason.missing_username"));
        }
        if (!isValidProfileLookupBaseUrl(profileLookupBaseUrl)) {
            LOGGER.error("Invalid Mojang profile lookup endpoint URL configured: {}; refusing profile lookup for {}",
                    profileLookupBaseUrl, username);
            return unavailableLookupResult();
        }
        return null;
    }

    private static ProfileLookupResult.Unavailable unavailableLookupResult() {
        return new ProfileLookupResult.Unavailable(
                AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"));
    }

    private static PreLoginCheckResult validatePreLoginInputs(
            String profileLookupBaseUrl,
            String username,
            UUID requestedProfileId) {
        if (username == null || username.isBlank()) {
            LOGGER.warn("syncPreLoginCheck called with empty username, disconnecting");
            return new PreLoginCheckResult.Disconnect(
                    username,
                    requestedProfileId,
                    AuthLocalizedText.of("auth.validation.reason.missing_username"));
        }
        if (requestedProfileId == null) {
            LOGGER.warn("syncPreLoginCheck called with null requestedProfileId for {}, disconnecting", username);
            return new PreLoginCheckResult.Disconnect(
                    username,
                    null,
                    AuthLocalizedText.of("auth.validation.reason.server_internal_error"));
        }
        if (!isValidProfileLookupBaseUrl(profileLookupBaseUrl)) {
            LOGGER.error("Invalid Mojang profile lookup endpoint URL configured: {}; refusing pre-login check for {}",
                    profileLookupBaseUrl, username);
            return new PreLoginCheckResult.Disconnect(
                    username,
                    requestedProfileId,
                    AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"));
        }
        return null;
    }

    private static ProfileLookupRateLimiter.AcquireResult acquireRateLimitPermit(
            ProfileLookupRateLimiter rateLimiter,
            boolean fallbackOnRateLimit,
            int rateLimitCooldownSeconds) {
        if (rateLimiter == null) {
            return new ProfileLookupRateLimiter.AcquireResult(
                    ProfileLookupRateLimiter.Decision.PROCEED_NORMAL, 0L);
        }
        return rateLimiter.tryAcquire(fallbackOnRateLimit, rateLimitCooldownSeconds);
    }

    private static PreLoginCheckResult executePreLoginHttpCheck(
            HttpClient httpClient,
            String profileLookupBaseUrl,
            Duration requestTimeout,
            String username,
            UUID requestedProfileId,
            boolean fallbackOnRateLimit,
            int rateLimitCooldownSeconds,
            ProfileLookupRateLimiter rateLimiter,
            ProfileLookupRateLimiter.AcquireResult permit) {
        boolean outcomeRecorded = false;
        try {
            ProfileLookupHttpOutcome outcome = executeProfileLookupHttp(
                    httpClient, profileLookupBaseUrl, requestTimeout, username);
            return switch (outcome) {
                case ProfileLookupHttpOutcome.ValidNotFound ignored -> {
                    boolean recoveredFromCooldown = rateLimiter != null && rateLimiter.recordValidSuccess(permit);
                    outcomeRecorded = true;
                    if (recoveredFromCooldown) {
                        LOGGER.info(
                                "Mojang profile lookup rate-limit probe succeeded for {} (HTTP 404); normal pre-login checks resumed",
                                username);
                    }
                    yield new PreLoginCheckResult.Offline(username);
                }
                case ProfileLookupHttpOutcome.InvalidNotFound ignored -> {
                    recordPreLoginOtherFailure(rateLimiter, permit);
                    outcomeRecorded = true;
                    yield preLoginUnavailableDisconnect(username, requestedProfileId);
                }
                case ProfileLookupHttpOutcome.RateLimited(String retryAfterHeader) -> {
                    if (!fallbackOnRateLimit) {
                        recordPreLoginOtherFailure(rateLimiter, permit);
                        outcomeRecorded = true;
                        LOGGER.warn("Mojang profile lookup rate limited for {} (HTTP 429)", username);
                        yield preLoginUnavailableDisconnect(username, requestedProfileId);
                    }
                    ProfileLookupRateLimiter.RateLimitRecordResult rateLimitRecord = rateLimiter != null
                            ? rateLimiter.recordRateLimited(permit, rateLimitCooldownSeconds, retryAfterHeader)
                            : new ProfileLookupRateLimiter.RateLimitRecordResult(true, 0L, 1, false);
                    outcomeRecorded = true;
                    if (rateLimitRecord.shouldLogWarn()) {
                        if (rateLimitRecord.cooldownSeconds() > 0L) {
                            LOGGER.warn(
                                    "Mojang profile lookup rate limited for {} (HTTP 429); cooling down for {}s (streak={}, source={})",
                                    username,
                                    rateLimitRecord.cooldownSeconds(),
                                    rateLimitRecord.consecutive429Count(),
                                    rateLimitRecord.usedRetryAfter() ? "Retry-After" : "backoff");
                        } else {
                            LOGGER.warn(
                                    "Mojang profile lookup rate limited for {} (HTTP 429); fallback enabled without cooldown caching",
                                    username);
                        }
                    }
                    yield new PreLoginCheckResult.RateLimitedFallback(username, requestedProfileId);
                }
                case ProfileLookupHttpOutcome.BadRequest ignored -> {
                    recordPreLoginOtherFailure(rateLimiter, permit);
                    outcomeRecorded = true;
                    LOGGER.warn("Mojang profile lookup returned unexpected status {} for {}", 400, username);
                    yield preLoginUnavailableDisconnect(username, requestedProfileId);
                }
                case ProfileLookupHttpOutcome.UnexpectedStatus(int statusCode) -> {
                    recordPreLoginOtherFailure(rateLimiter, permit);
                    outcomeRecorded = true;
                    LOGGER.warn("Mojang profile lookup returned unexpected status {} for {}", statusCode, username);
                    yield preLoginUnavailableDisconnect(username, requestedProfileId);
                }
                case ProfileLookupHttpOutcome.MalformedData ignored -> {
                    recordPreLoginOtherFailure(rateLimiter, permit);
                    outcomeRecorded = true;
                    yield new PreLoginCheckResult.Disconnect(
                            username, requestedProfileId,
                            AuthLocalizedText.of("auth.validation.reason.mojang_data_error"));
                }
                case ProfileLookupHttpOutcome.ServerError ignored -> {
                    recordPreLoginOtherFailure(rateLimiter, permit);
                    outcomeRecorded = true;
                    yield preLoginUnavailableDisconnect(username, requestedProfileId);
                }
                case ProfileLookupHttpOutcome.Interrupted ignored -> {
                    recordPreLoginOtherFailure(rateLimiter, permit);
                    outcomeRecorded = true;
                    yield preLoginUnavailableDisconnect(username, requestedProfileId);
                }
                case ProfileLookupHttpOutcome.IoFailure ignored -> {
                    recordPreLoginOtherFailure(rateLimiter, permit);
                    outcomeRecorded = true;
                    yield preLoginUnavailableDisconnect(username, requestedProfileId);
                }
                case ProfileLookupHttpOutcome.UnexpectedFailure ignored -> {
                    recordPreLoginOtherFailure(rateLimiter, permit);
                    outcomeRecorded = true;
                    yield preLoginUnavailableDisconnect(username, requestedProfileId);
                }
                case ProfileLookupHttpOutcome.Success(GameProfile profile) -> {
                    boolean recoveredFromCooldown = rateLimiter != null && rateLimiter.recordValidSuccess(permit);
                    outcomeRecorded = true;
                    if (recoveredFromCooldown) {
                        LOGGER.info(
                                "Mojang profile lookup rate-limit probe succeeded for {} (HTTP 200); normal pre-login checks resumed",
                                username);
                    }
                    if (!requestedProfileId.equals(ProfileCompat.uuid(profile))) {
                        yield new PreLoginCheckResult.Offline(username);
                    }
                    String resolvedName = ProfileCompat.name(profile);
                    if (resolvedName == null || !resolvedName.equalsIgnoreCase(username)) {
                        yield new PreLoginCheckResult.Offline(username);
                    }
                    yield new PreLoginCheckResult.Online();
                }
            };
        } finally {
            if (!outcomeRecorded && rateLimiter != null) {
                rateLimiter.recordOtherFailure(permit);
            }
        }
    }

    private static void recordPreLoginOtherFailure(
            ProfileLookupRateLimiter rateLimiter,
            ProfileLookupRateLimiter.AcquireResult permit) {
        if (rateLimiter != null) {
            rateLimiter.recordOtherFailure(permit);
        }
    }

    private static PreLoginCheckResult.Disconnect preLoginUnavailableDisconnect(
            String username,
            UUID requestedProfileId) {
        return new PreLoginCheckResult.Disconnect(
                username, requestedProfileId,
                AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"));
    }

    private static ProfileLookupHttpOutcome executeProfileLookupHttp(
            HttpClient httpClient,
            String profileLookupBaseUrl,
            Duration requestTimeout,
            String username) {
        try {
            String encodedUsername = encode(username);
            // URLEncoder 会保留 '.' 字符；若传入 "." / ".." 可能形成路径段解析并被服务端/CDN 拒绝，
            // 此时 404 响应的 path 无法通过 isValidProfileNotFoundResponse 校验，会按 fail-closed 判为 Unavailable。
            URI requestUri = URI.create(profileLookupBaseUrl.trim() + encodedUsername);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(requestUri)
                    .GET()
                    .timeout(requestTimeout)
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            int statusCode = response.statusCode();
            String body = response.body();

            if (statusCode == 404) {
                if (isValidProfileNotFoundResponse(response, requestUri, username, encodedUsername)) {
                    return new ProfileLookupHttpOutcome.ValidNotFound();
                }
                LOGGER.warn(
                        "Mojang profile lookup returned unexpected 404 response for {} (contentType={}); refusing offline classification",
                        username,
                        extractContentTypeMediaType(response));
                return new ProfileLookupHttpOutcome.InvalidNotFound();
            }
            if (statusCode == 400) {
                return new ProfileLookupHttpOutcome.BadRequest();
            }
            if (statusCode == 429) {
                String retryAfterHeader = response.headers().firstValue("Retry-After").orElse(null);
                return new ProfileLookupHttpOutcome.RateLimited(retryAfterHeader);
            }
            if (statusCode >= 500) {
                LOGGER.warn("Mojang profile lookup returned server error {} for {}", statusCode, username);
                return new ProfileLookupHttpOutcome.ServerError(statusCode);
            }
            if (statusCode != 200) {
                return new ProfileLookupHttpOutcome.UnexpectedStatus(statusCode);
            }

            GameProfile profile = MojangProfileParser.parseGameProfile(body, username);
            if (profile == null || ProfileCompat.uuid(profile) == null) {
                LOGGER.warn("Mojang profile lookup returned malformed profile data for {} (HTTP 200, parse failed)",
                        username);
                return new ProfileLookupHttpOutcome.MalformedData();
            }
            return new ProfileLookupHttpOutcome.Success(profile);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logTransientHttpFailure("Interrupted while looking up Mojang profile for " + username, e);
            return new ProfileLookupHttpOutcome.Interrupted();
        } catch (IOException e) {
            logTransientHttpFailure("I/O failure while looking up Mojang profile for " + username, e);
            return new ProfileLookupHttpOutcome.IoFailure();
        } catch (RuntimeException e) {
            LOGGER.error("Unexpected error while looking up Mojang profile for {}", username, e);
            return new ProfileLookupHttpOutcome.UnexpectedFailure();
        }
    }

    static boolean isValidProfileLookupBaseUrl(String rawUrl) {
        return isValidEndpointBaseUrl(rawUrl, EXPECTED_PROFILE_LOOKUP_PATH_SUFFIX);
    }

    static boolean isValidHasJoinedBaseUrl(String rawUrl) {
        return isValidEndpointBaseUrl(rawUrl, EXPECTED_HAS_JOINED_PATH_SUFFIX);
    }

    private static boolean isValidEndpointBaseUrl(String rawUrl, String expectedPathSuffix) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException exception) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            return false;
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return false;
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return false;
        }
        String rawPath = uri.getRawPath();
        String normalizedPath = uri.normalize().getRawPath();
        if (rawPath == null || normalizedPath == null || hasDotPathSegment(rawPath)) {
            return false;
        }
        return rawPath.endsWith(expectedPathSuffix) && normalizedPath.endsWith(expectedPathSuffix);
    }

    private static boolean hasDotPathSegment(String rawPath) {
        int start = 0;
        while (start <= rawPath.length()) {
            int slash = rawPath.indexOf('/', start);
            String segment = slash < 0 ? rawPath.substring(start) : rawPath.substring(start, slash);
            if (".".equals(segment) || "..".equals(segment)) {
                return true;
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        return false;
    }

    static boolean isValidProfileNotFoundResponse(
            HttpResponse<String> response,
            URI requestUri,
            String username,
            String encodedUsername) {
        if (response == null || requestUri == null || username == null || encodedUsername == null) {
            return false;
        }
        String mediaType = extractContentTypeMediaType(response);
        if (!"application/json".equalsIgnoreCase(mediaType)) {
            return false;
        }
        String body = response.body();
        if (body == null || body.isBlank()) {
            return false;
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(body);
        } catch (RuntimeException exception) {
            return false;
        }
        if (!parsed.isJsonObject()) {
            return false;
        }
        JsonObject root = parsed.getAsJsonObject();
        JsonElement pathElement = root.get("path");
        if (pathElement == null || !pathElement.isJsonPrimitive() || !pathElement.getAsJsonPrimitive().isString()) {
            return false;
        }
        String returnedPath = pathElement.getAsString().trim();
        if (returnedPath.isEmpty()) {
            return false;
        }
        return matchesExpectedPath(returnedPath, requestUri.getPath())
                || matchesExpectedPath(returnedPath, requestUri.getRawPath())
                || matchesExpectedPath(returnedPath, EXPECTED_PROFILE_LOOKUP_PATH_SUFFIX + username)
                || matchesExpectedPath(returnedPath, EXPECTED_PROFILE_LOOKUP_PATH_SUFFIX + encodedUsername);
    }

    private static boolean matchesExpectedPath(String returnedPath, String expectedPath) {
        return expectedPath != null && returnedPath.equalsIgnoreCase(expectedPath);
    }

    private static String extractContentTypeMediaType(HttpResponse<?> response) {
        String contentType = response.headers().firstValue("Content-Type").orElse(null);
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        int semicolonIndex = contentType.indexOf(';');
        String mediaType = (semicolonIndex >= 0 ? contentType.substring(0, semicolonIndex) : contentType).trim();
        return mediaType.isEmpty() ? null : mediaType;
    }

    static String buildHasJoinedUrl(
            String hasJoinedBaseUrl,
            String username,
            String serverHash,
            InetAddress clientAddress) {
        StringBuilder url = new StringBuilder(hasJoinedBaseUrl.trim())
                .append("?username=").append(encode(username))
                .append("&serverId=").append(encode(serverHash));
        if (clientAddress != null) {
            String hostAddress = clientAddress.getHostAddress();
            if (hostAddress != null && !hostAddress.isBlank()) {
                url.append("&ip=").append(encode(hostAddress));
            }
        }
        return url.toString();
    }

    private static HasJoinedResult doRequestHasJoined(
            String username,
            String serverHash,
            InetAddress clientAddress) {
        return doRequestHasJoined(
                DefaultHttpClientHolder.INSTANCE,
                HAS_JOINED_URL,
                AuthServerConfig.mojangRequestTimeout(),
                username,
                serverHash,
                clientAddress);
    }

    static HasJoinedResult doRequestHasJoined(
            HttpClient httpClient,
            String hasJoinedBaseUrl,
            Duration requestTimeout,
            String username,
            String serverHash,
            InetAddress clientAddress) {
        if (username == null || username.isBlank() || serverHash == null || serverHash.isBlank()) {
            LOGGER.warn("doRequestHasJoined called with empty username or serverHash");
            return new HasJoinedResult(username, 0, "", false,
                    AuthLocalizedText.of("auth.validation.reason.server_internal_error"), null);
        }
        if (!isValidHasJoinedBaseUrl(hasJoinedBaseUrl)) {
            LOGGER.error("Invalid Mojang hasJoined endpoint URL configured: {}; refusing session validation for {}",
                    hasJoinedBaseUrl, username);
            return new HasJoinedResult(username, 0, "", false,
                    AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"), null);
        }
        String url = buildHasJoinedUrl(hasJoinedBaseUrl, username, serverHash, clientAddress);

        return httpGet(httpClient, requestTimeout, url, response -> {
            int statusCode = response.statusCode();
            String body = response.body();
            boolean success = statusCode == 200;
            GameProfile profile = success ? MojangProfileParser.parseGameProfile(body, username) : null;

            if (!success) {
                LOGGER.warn("Session server returned HTTP {} for {} (expected 200)", statusCode, username);
            }

            if (success && profile == null) {
                LOGGER.warn("Session server returned malformed profile data for {}", username);
                return new HasJoinedResult(username, statusCode, body, false,
                        AuthLocalizedText.of("auth.validation.reason.mojang_data_error"), null);
            }

            return new HasJoinedResult(username, statusCode, body, success, null, profile);
        }, "requesting session validation for " + username,
                type -> switch (type) {
                    case INTERRUPTED -> new HasJoinedResult(username, 0, "", false,
                            AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"), null);
                    case IO_FAILURE -> new HasJoinedResult(username, 0, "", false,
                            AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"), null);
                });
    }

    /** httpGet 传输层错误类型 */
    enum HttpErrorType {
        INTERRUPTED, IO_FAILURE
    }

    @FunctionalInterface
    private interface HttpErrorHandler<T> {
        T apply(HttpErrorType type);
    }

    private static <T> T httpGet(HttpClient httpClient, Duration requestTimeout, String url,
            Function<HttpResponse<String>, T> successHandler,
            String errorContext,
            HttpErrorHandler<T> errorHandler) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .GET()
                    .timeout(requestTimeout)
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return successHandler.apply(response);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            logTransientHttpFailure("Interrupted while " + errorContext, e);
            return errorHandler.apply(HttpErrorType.INTERRUPTED);
        } catch (IOException e) {
            logTransientHttpFailure("I/O failure while " + errorContext, e);
            return errorHandler.apply(HttpErrorType.IO_FAILURE);
        }
    }

    private static void logTransientHttpFailure(String contextMessage, Exception exception) {
        LOGGER.warn("{}: {}", contextMessage, LogUtil.summarizeThrowable(exception));
        LOGGER.debug("{} (stack trace)", contextMessage, exception);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public record HasJoinedResult(
            String username,
            int statusCode,
            String body,
            boolean success,
            AuthLocalizedText failureReason,
            GameProfile profile) {
    }

    private sealed interface ProfileLookupHttpOutcome {
        record Success(GameProfile profile) implements ProfileLookupHttpOutcome {
        }

        record ValidNotFound() implements ProfileLookupHttpOutcome {
        }

        record InvalidNotFound() implements ProfileLookupHttpOutcome {
        }

        record BadRequest() implements ProfileLookupHttpOutcome {
        }

        record RateLimited(String retryAfterHeader) implements ProfileLookupHttpOutcome {
        }

        record ServerError(int statusCode) implements ProfileLookupHttpOutcome {
        }

        record UnexpectedStatus(int statusCode) implements ProfileLookupHttpOutcome {
        }

        record MalformedData() implements ProfileLookupHttpOutcome {
        }

        record Interrupted() implements ProfileLookupHttpOutcome {
        }

        record IoFailure() implements ProfileLookupHttpOutcome {
        }

        record UnexpectedFailure() implements ProfileLookupHttpOutcome {
        }
    }

    public sealed interface ProfileLookupResult {
        record Found(GameProfile profile) implements ProfileLookupResult {
        }

        record NotFound(String username) implements ProfileLookupResult {
        }

        record RateLimited(String username) implements ProfileLookupResult {
        }

        record Unavailable(AuthLocalizedText reason) implements ProfileLookupResult {
        }
    }

    public sealed interface PreLoginCheckResult {
        record Online() implements PreLoginCheckResult {
        }

        record RateLimitedFallback(String username, UUID requestedProfileId) implements PreLoginCheckResult {
        }

        record Offline(String username) implements PreLoginCheckResult {
        }

        record Disconnect(String username, UUID requestedProfileId, AuthLocalizedText reason)
                implements PreLoginCheckResult {
        }
    }
}
