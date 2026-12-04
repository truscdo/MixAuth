package io.github.truscdo.mixauth.validation;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.OptionalLong;

/**
 * Mojang 预检查（profile lookup）HTTP 429 限流冷却与半开单飞探测状态机。
 *
 * <p>
 * 仅在单把锁下维护全部状态，避免多变量原子序及 TOCTOU 竞态；所有到期判定均使用
 * 单调时钟差值 {@code (nowNanos - cooldownUntilNanos) >= 0L}，兼容负值与零点回绕。
 */
final class ProfileLookupRateLimiter {
    static final long MAX_RETRY_AFTER_COOLDOWN_SECONDS = 300L;
    static final int MAX_BACKOFF_SHIFT = 4;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    interface TimeSource {
        long monotonicNanos();

        Instant wallClock();

        TimeSource SYSTEM = new TimeSource() {
            @Override
            public long monotonicNanos() {
                return System.nanoTime();
            }

            @Override
            public Instant wallClock() {
                return Instant.now();
            }
        };
    }

    enum Decision {
        PROCEED_NORMAL,
        PROCEED_PROBE,
        SHORT_CIRCUIT_FALLBACK
    }

    record AcquireResult(Decision decision, long generation) {
        boolean isProbe() {
            return decision == Decision.PROCEED_PROBE;
        }

        boolean isShortCircuit() {
            return decision == Decision.SHORT_CIRCUIT_FALLBACK;
        }
    }

    record RateLimitRecordResult(
            boolean shouldLogWarn,
            long cooldownSeconds,
            int consecutive429Count,
            boolean usedRetryAfter) {
    }

    private final Object lock = new Object();
    private final TimeSource timeSource;

    private boolean cooldownActive;
    private long cooldownUntilNanos;
    private int consecutive429Count;
    private boolean probeInFlight;
    private long generation;

    ProfileLookupRateLimiter() {
        this(TimeSource.SYSTEM);
    }

    ProfileLookupRateLimiter(TimeSource timeSource) {
        this.timeSource = Objects.requireNonNull(timeSource, "timeSource");
    }

    /** 重置全部冷却与探测状态，并递增代际号以隔离旧在途请求。 */
    void reset() {
        synchronized (lock) {
            resetLocked();
        }
    }

    AcquireResult tryAcquire(boolean fallbackOnRateLimit, int baseCooldownSeconds) {
        synchronized (lock) {
            if (!fallbackOnRateLimit || baseCooldownSeconds <= 0) {
                resetLocked();
                return new AcquireResult(Decision.PROCEED_NORMAL, generation);
            }
            if (!cooldownActive) {
                return new AcquireResult(Decision.PROCEED_NORMAL, generation);
            }
            long nowNanos = timeSource.monotonicNanos();
            if ((nowNanos - cooldownUntilNanos) < 0L) {
                return new AcquireResult(Decision.SHORT_CIRCUIT_FALLBACK, generation);
            }
            if (!probeInFlight) {
                probeInFlight = true;
                return new AcquireResult(Decision.PROCEED_PROBE, generation);
            }
            return new AcquireResult(Decision.SHORT_CIRCUIT_FALLBACK, generation);
        }
    }

    RateLimitRecordResult recordRateLimited(
            AcquireResult permit,
            int baseCooldownSeconds,
            String retryAfterHeader) {
        synchronized (lock) {
            if (baseCooldownSeconds <= 0) {
                resetLocked();
                return new RateLimitRecordResult(true, 0L, 0, false);
            }
            if (permit == null || permit.generation() != generation) {
                return new RateLimitRecordResult(false, 0L, consecutive429Count, false);
            }
            if (permit.isProbe()) {
                probeInFlight = false;
            }

            OptionalLong parsedRetryAfter = parseRetryAfterSeconds(retryAfterHeader, timeSource.wallClock());
            long nowNanos = timeSource.monotonicNanos();

            // 并发突发保护：同批 PROCEED_NORMAL 命中 429 时不重复推进退避阶梯，仅在有更长 Retry-After 时顺延截止时间。
            if (permit.decision() == Decision.PROCEED_NORMAL && cooldownActive) {
                long extendedSeconds = 0L;
                if (parsedRetryAfter.isPresent()) {
                    extendedSeconds = clampRetryAfter(parsedRetryAfter.getAsLong());
                    long candidateUntil = nowNanos + extendedSeconds * NANOS_PER_SECOND;
                    if ((candidateUntil - cooldownUntilNanos) > 0L) {
                        cooldownUntilNanos = candidateUntil;
                    }
                }
                return new RateLimitRecordResult(
                        false,
                        extendedSeconds,
                        consecutive429Count,
                        parsedRetryAfter.isPresent());
            }

            int nextStreak = consecutive429Count == Integer.MAX_VALUE
                    ? Integer.MAX_VALUE
                    : consecutive429Count + 1;
            consecutive429Count = nextStreak;

            long cooldownSeconds;
            boolean usedRetryAfter;
            if (parsedRetryAfter.isPresent()) {
                cooldownSeconds = clampRetryAfter(parsedRetryAfter.getAsLong());
                usedRetryAfter = true;
            } else {
                cooldownSeconds = computeExponentialBackoffSeconds(baseCooldownSeconds, nextStreak);
                usedRetryAfter = false;
            }

            cooldownActive = true;
            cooldownUntilNanos = nowNanos + cooldownSeconds * NANOS_PER_SECOND;
            return new RateLimitRecordResult(true, cooldownSeconds, nextStreak, usedRetryAfter);
        }
    }

    /**
     * 记录已确认的合法成功响应（有效 200 或合法 Mojang 404）。
     *
     * @return 仅当本次为半开探针恢复并清除了活跃冷却状态时返回 {@code true}
     */
    boolean recordValidSuccess(AcquireResult permit) {
        synchronized (lock) {
            if (permit == null || permit.generation() != generation) {
                return false;
            }
            if (permit.isProbe()) {
                probeInFlight = false;
                boolean wasActive = cooldownActive;
                cooldownActive = false;
                cooldownUntilNanos = 0L;
                consecutive429Count = 0;
                return wasActive;
            }
            if (!cooldownActive) {
                consecutive429Count = 0;
            }
            return false;
        }
    }

    void recordOtherFailure(AcquireResult permit) {
        synchronized (lock) {
            if (permit == null || permit.generation() != generation) {
                return;
            }
            if (permit.isProbe()) {
                probeInFlight = false;
                cooldownActive = false;
                cooldownUntilNanos = 0L;
            }
        }
    }

    void releaseProbeOnDispatchFailure(AcquireResult permit) {
        synchronized (lock) {
            if (permit != null && permit.isProbe() && permit.generation() == generation) {
                probeInFlight = false;
            }
        }
    }

    private void resetLocked() {
        cooldownActive = false;
        cooldownUntilNanos = 0L;
        consecutive429Count = 0;
        probeInFlight = false;
        generation++;
    }

    private static long clampRetryAfter(long seconds) {
        return Math.max(1L, Math.min(seconds, MAX_RETRY_AFTER_COOLDOWN_SECONDS));
    }

    private static long computeExponentialBackoffSeconds(int baseCooldownSeconds, int streak) {
        long base = baseCooldownSeconds;
        int shift = Math.min(Math.max(streak - 1, 0), MAX_BACKOFF_SHIFT);
        long cap = Math.max(base, MAX_RETRY_AFTER_COOLDOWN_SECONDS);
        long scaled = base > (Long.MAX_VALUE >>> shift) ? cap : (base << shift);
        return Math.min(scaled, cap);
    }

    static OptionalLong parseRetryAfterSeconds(String retryAfterHeader, Instant wallClockNow) {
        if (retryAfterHeader == null) {
            return OptionalLong.empty();
        }
        String trimmed = retryAfterHeader.trim();
        if (trimmed.isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            long seconds = Long.parseLong(trimmed);
            return seconds > 0L ? OptionalLong.of(seconds) : OptionalLong.empty();
        } catch (NumberFormatException ignored) {
            // 非纯整数（或整数溢出）：尝试 RFC-1123 HTTP 日期。
        }

        if (wallClockNow == null) {
            return OptionalLong.empty();
        }
        try {
            Instant retryInstant = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            Duration delta = Duration.between(wallClockNow, retryInstant);
            if (delta.isZero() || delta.isNegative()) {
                return OptionalLong.empty();
            }
            if (delta.getSeconds() >= MAX_RETRY_AFTER_COOLDOWN_SECONDS) {
                return OptionalLong.of(MAX_RETRY_AFTER_COOLDOWN_SECONDS);
            }
            long deltaMillis = delta.getSeconds() * 1000L + (delta.getNano() / 1_000_000L);
            if (deltaMillis <= 0L) {
                return OptionalLong.empty();
            }
            return OptionalLong.of((deltaMillis + 999L) / 1000L);
        } catch (DateTimeParseException | ArithmeticException ignored) {
            return OptionalLong.empty();
        }
    }
}
