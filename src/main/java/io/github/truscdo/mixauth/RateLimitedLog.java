package io.github.truscdo.mixauth;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 线程安全的时间窗口日志节流器：窗口期内仅放行首次输出，窗口期满后附带期间累计被抑制次数。
 */
public final class RateLimitedLog {
    public static final Duration DEFAULT_WINDOW = Duration.ofSeconds(30);

    private final long windowNanos;
    private final String windowLabel;
    private final LongSupplier nanoClock;

    private boolean hasLogged;
    private long windowStartNanos;
    private long suppressedCount;

    public RateLimitedLog() {
        this(DEFAULT_WINDOW, System::nanoTime);
    }

    public RateLimitedLog(Duration window) {
        this(window, System::nanoTime);
    }

    RateLimitedLog(Duration window, LongSupplier nanoClock) {
        Objects.requireNonNull(window, "window");
        if (window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("window must be positive");
        }
        this.windowNanos = window.toNanos();
        this.windowLabel = formatWindowLabel(window);
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    /**
     * 尝试申请一次输出额度。
     *
     * @return {@code -1} 表示仍在冷却窗口内需抑制；{@code >= 0} 表示允许输出，数值为自上次放行以来被抑制的次数。
     */
    public synchronized long acquire() {
        long now = nanoClock.getAsLong();
        if (!hasLogged) {
            hasLogged = true;
            windowStartNanos = now;
            suppressedCount = 0L;
            return 0L;
        }
        if (now - windowStartNanos >= windowNanos) {
            long suppressed = suppressedCount;
            suppressedCount = 0L;
            windowStartNanos = now;
            return suppressed;
        }
        suppressedCount++;
        return -1L;
    }

    public void warn(AuthLogger logger, String message) {
        emit(AuthLogLevel.WARN, logger, message);
    }

    public void warn(AuthLogger logger, String format, Object... args) {
        emit(AuthLogLevel.WARN, logger, format, args);
    }

    public void error(AuthLogger logger, String message) {
        emit(AuthLogLevel.ERROR, logger, message);
    }

    public void error(AuthLogger logger, String format, Object... args) {
        emit(AuthLogLevel.ERROR, logger, format, args);
    }

    private void emit(AuthLogLevel level, AuthLogger logger, String format, Object... args) {
        if (logger == null || !logger.isEnabled(level)) {
            return;
        }
        long suppressed = acquire();
        if (suppressed < 0L) {
            return;
        }
        String finalMessage = suppressed > 0L
                ? format + " (suppressed " + suppressed + " similar in last " + windowLabel + ")"
                : format;
        boolean hasArgs = args != null && args.length > 0;
        if (level == AuthLogLevel.ERROR) {
            if (hasArgs) {
                logger.error(finalMessage, args);
            } else {
                logger.error(finalMessage);
            }
        } else if (level == AuthLogLevel.WARN) {
            if (hasArgs) {
                logger.warn(finalMessage, args);
            } else {
                logger.warn(finalMessage);
            }
        }
    }

    private static String formatWindowLabel(Duration window) {
        long millis = window.toMillis();
        if (millis >= 1_000L && millis % 1_000L == 0L) {
            return (millis / 1_000L) + "s";
        }
        return millis + "ms";
    }
}
