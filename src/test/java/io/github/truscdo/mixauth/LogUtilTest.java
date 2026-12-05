package io.github.truscdo.mixauth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("LogUtil / AuthLogger — 等级门控、debug_to_info 与节流抑制")
class LogUtilTest {

    private String previousLevelProperty;

    @BeforeEach
    void captureProperty() {
        previousLevelProperty = System.getProperty(AuthLogSettings.LOG_LEVEL_PROPERTY);
        System.clearProperty(AuthLogSettings.LOG_LEVEL_PROPERTY);
        AuthLogSettings.resetFromSystemProperties();
    }

    @AfterEach
    void restoreProperty() {
        if (previousLevelProperty == null) {
            System.clearProperty(AuthLogSettings.LOG_LEVEL_PROPERTY);
        } else {
            System.setProperty(AuthLogSettings.LOG_LEVEL_PROPERTY, previousLevelProperty);
        }
        AuthLogSettings.resetFromSystemProperties();
    }

    @Test
    @DisplayName("Logger 命名归属 MixAuth 命名空间且纯 Java 环境下可直接初始化")
    void loggerNamingFollowsMixAuthNamespaceWithoutMinecraft() {
        AuthLogger classLogger = LogUtil.getLogger(LogUtilTest.class);
        assertEquals(LogUtilTest.class.getName(), classLogger.getName());

        AuthLogger mixinModuleLogger = LogUtil.getLogger("login");
        assertEquals("io.github.truscdo.mixauth.login", mixinModuleLogger.getName());

        AuthLogger alreadyNamespaced = LogUtil.getLogger("io.github.truscdo.mixauth.audit");
        assertEquals("io.github.truscdo.mixauth.audit", alreadyNamespaced.getName());

        assertThrows(IllegalArgumentException.class, () -> LogUtil.getLogger("   "));
        assertThrows(IllegalArgumentException.class, () -> LogUtil.getLogger(".."));
    }

    @Test
    @DisplayName("等级门控按 OFF/ERROR/WARN/INFO/DEBUG 精准拦截且屏蔽未开启级别的 Supplier 求值")
    void levelGatingFiltersLowerLevelsAndSkipsSupplier() {
        RecordingLogger recording = new RecordingLogger("io.github.truscdo.mixauth.test");
        AuthLogger logger = new AuthLogger(recording.proxy());
        AtomicInteger debugEvaluations = new AtomicInteger();
        AtomicInteger infoEvaluations = new AtomicInteger();

        AuthLogSettings.configure(AuthLogLevel.OFF, false, false);
        assertFalse(logger.isErrorEnabled());
        assertFalse(logger.isWarnEnabled());
        assertFalse(logger.isInfoEnabled());
        assertFalse(logger.isDebugEnabled());
        logger.error("err");
        logger.warn("warn");
        logger.info(() -> {
            infoEvaluations.incrementAndGet();
            return "info-supplier";
        });
        logger.debug(() -> {
            debugEvaluations.incrementAndGet();
            return "debug-supplier";
        });
        assertEquals(0, recording.events().size());
        assertEquals(0, infoEvaluations.get());
        assertEquals(0, debugEvaluations.get());

        AuthLogSettings.configure(AuthLogLevel.WARN, false, false);
        assertTrue(logger.isErrorEnabled());
        assertTrue(logger.isWarnEnabled());
        assertFalse(logger.isInfoEnabled());
        assertFalse(logger.isDebugEnabled());
        logger.error("e1");
        logger.warn("w1");
        logger.info("i1");
        logger.info(() -> {
            infoEvaluations.incrementAndGet();
            return "ignored";
        });
        logger.debug("d1");
        assertEquals(List.of("ERROR:e1", "WARN:w1"), recording.summaries());
        assertEquals(0, infoEvaluations.get());

        recording.clear();
        AuthLogSettings.configure(AuthLogLevel.DEBUG, false, false);
        assertTrue(logger.isDebugEnabled());
        logger.info(() -> {
            infoEvaluations.incrementAndGet();
            return "evaluated-info";
        });
        logger.debug(() -> {
            debugEvaluations.incrementAndGet();
            return "evaluated-debug";
        });
        assertEquals(List.of("INFO:evaluated-info", "DEBUG:evaluated-debug"), recording.summaries());
        assertEquals(1, infoEvaluations.get());
        assertEquals(1, debugEvaluations.get());
    }

    @Test
    @DisplayName("-Dmixauth.log_level 解析覆盖配置，非法值安全兜底回退")
    void systemPropertyParsingAndFallback() {
        assertEquals(AuthLogLevel.DEBUG, AuthLogLevel.parse(" debug ", AuthLogLevel.INFO));
        assertEquals(AuthLogLevel.WARN, AuthLogLevel.parse("WARN", AuthLogLevel.INFO));
        assertEquals(AuthLogLevel.INFO, AuthLogLevel.parse("INVALID_LEVEL", AuthLogLevel.INFO));
        assertEquals(AuthLogLevel.INFO, AuthLogLevel.parse("", AuthLogLevel.INFO));

        System.setProperty(AuthLogSettings.LOG_LEVEL_PROPERTY, "debug");
        AuthLogSettings.resetFromSystemProperties();
        assertEquals(AuthLogLevel.DEBUG, AuthLogSettings.level());

        // 合法系统属性在同步 TOML 配置时优先保留覆盖
        AuthLogSettings.applyConfig(AuthLogLevel.ERROR, true, true);
        assertEquals(AuthLogLevel.DEBUG, AuthLogSettings.level());
        assertTrue(AuthLogSettings.isDebugToInfo());
        assertTrue(AuthLogSettings.isAuditLogin());

        // 非法系统属性回退使用配置值或默认 INFO
        System.setProperty(AuthLogSettings.LOG_LEVEL_PROPERTY, "VERBOSE");
        AuthLogSettings.resetFromSystemProperties();
        assertEquals(AuthLogLevel.INFO, AuthLogSettings.level());

        AuthLogSettings.applyConfig(AuthLogLevel.WARN, false, false);
        assertEquals(AuthLogLevel.WARN, AuthLogSettings.level());
    }

    @Test
    @DisplayName("debug_to_info 开启时将 DEBUG 经底层 INFO 并加 [DEBUG] 前缀输出，且受总阈值约束")
    void debugToInfoRoutesDebugThroughInfoPrefix() {
        RecordingLogger recording = new RecordingLogger("io.github.truscdo.mixauth.test");
        recording.setDelegateDebugEnabled(false);
        AuthLogger logger = new AuthLogger(recording.proxy());

        // level=INFO 时即使 debug_to_info=true 也仍拦截 DEBUG
        AuthLogSettings.configure(AuthLogLevel.INFO, true, false);
        assertFalse(logger.isDebugEnabled());
        logger.debug("hidden");
        assertEquals(0, recording.events().size());

        // level=DEBUG + debug_to_info=true 时即使底层 delegate 未开 DEBUG 也可经 INFO 输出
        AuthLogSettings.configure(AuthLogLevel.DEBUG, true, false);
        assertTrue(logger.isDebugEnabled());
        logger.debug("route {}", "Alice");
        logger.debug("two {} {}", "a", "b");
        logger.debug(() -> "from-supplier");

        assertEquals(
                List.of(
                        "INFO:[DEBUG] route {}|[Alice]",
                        "INFO:[DEBUG] two {} {}|[a, b]",
                        "INFO:[DEBUG] from-supplier"),
                recording.summaries());

        // debug_to_info=false 时恢复走 delegate.debug
        recording.clear();
        recording.setDelegateDebugEnabled(true);
        AuthLogSettings.configure(AuthLogLevel.DEBUG, false, false);
        assertTrue(logger.isDebugEnabled());
        logger.debug("native-debug");
        assertEquals(List.of("DEBUG:native-debug"), recording.summaries());
    }

    @Test
    @DisplayName("RateLimitedLog 在 30s 窗口内抑制重复告警并在窗口期满后附带累计抑制次数")
    void rateLimitedLogSuppressesWithinWindowAndReportsSuppressedCount() {
        RecordingLogger recording = new RecordingLogger("io.github.truscdo.mixauth.test");
        AuthLogger logger = new AuthLogger(recording.proxy());
        AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
        RateLimitedLog rateLimited = new RateLimitedLog(Duration.ofSeconds(30), clockNanos::get);

        // 当日志级别关闭 WARN 时不应消耗节流窗口
        AuthLogSettings.configure(AuthLogLevel.ERROR, false, false);
        rateLimited.warn(logger, "Queue full");
        assertEquals(0, recording.events().size());

        // 恢复 WARN 后首次应立即无抑制后缀输出
        AuthLogSettings.configure(AuthLogLevel.INFO, false, false);
        rateLimited.warn(logger, "Queue full: {}", 1);
        clockNanos.addAndGet(Duration.ofSeconds(10).toNanos());
        rateLimited.warn(logger, "Queue full: {}", 2);
        clockNanos.addAndGet(Duration.ofSeconds(19).toNanos());
        rateLimited.warn(logger, "Queue full: {}", 3);
        assertEquals(1, recording.events().size());

        // 满 30s 窗口后放行，并汇总窗口内被抑制的 2 次
        clockNanos.addAndGet(Duration.ofSeconds(1).toNanos());
        rateLimited.warn(logger, "Queue full: {}", 4);
        assertEquals(
                List.of(
                        "WARN:Queue full: {}|[1]",
                        "WARN:Queue full: {} (suppressed 2 similar in last 30s)|[4]"),
                recording.summaries());

        // 再次进入窗口抑制 1 次，超窗后恢复并归零计数
        clockNanos.addAndGet(Duration.ofSeconds(5).toNanos());
        rateLimited.warn(logger, "Queue full: {}", 5);
        clockNanos.addAndGet(Duration.ofSeconds(25).toNanos());
        rateLimited.warn(logger, "Queue full: {}", 6);
        assertEquals(3, recording.events().size());
        assertTrue(recording.summaries().get(2).contains("(suppressed 1 similar in last 30s)"));
    }

    @Test
    @DisplayName("audit_login 默认开启且与 summarizeThrowable 行为符合预期")
    void auditLoginAndThrowableSummary() {
        assertTrue(AuthLogSettings.isAuditLogin());

        AuthLogSettings.configure(AuthLogLevel.INFO, false, false);
        assertFalse(AuthLogSettings.isAuditLogin());

        AuthLogSettings.configure(AuthLogLevel.INFO, false, true);
        assertTrue(AuthLogSettings.isAuditLogin());

        assertEquals("unknown", LogUtil.summarizeThrowable(null));
        assertEquals("IllegalStateException", LogUtil.summarizeThrowable(new IllegalStateException()));
        assertEquals("IllegalArgumentException: bad input",
                LogUtil.summarizeThrowable(new IllegalArgumentException("bad input")));
    }

    private static final class RecordingLogger implements InvocationHandler {
        private final String name;
        private final List<RecordedEvent> events = new ArrayList<>();
        private final AtomicBoolean delegateDebugEnabled = new AtomicBoolean(true);
        private final AtomicBoolean delegateInfoEnabled = new AtomicBoolean(true);

        private RecordingLogger(String name) {
            this.name = name;
        }

        Logger proxy() {
            return (Logger) Proxy.newProxyInstance(
                    Logger.class.getClassLoader(),
                    new Class<?>[]{Logger.class},
                    this);
        }

        void setDelegateDebugEnabled(boolean enabled) {
            delegateDebugEnabled.set(enabled);
        }

        List<RecordedEvent> events() {
            return events;
        }

        void clear() {
            events.clear();
        }

        List<String> summaries() {
            return events.stream().map(RecordedEvent::summary).toList();
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String methodName = method.getName();
            return switch (methodName) {
                case "getName" -> name;
                case "isErrorEnabled", "isWarnEnabled" -> true;
                case "isInfoEnabled" -> delegateInfoEnabled.get();
                case "isDebugEnabled" -> delegateDebugEnabled.get();
                case "isTraceEnabled" -> false;
                case "error", "warn", "info", "debug" -> {
                    record(methodName.toUpperCase(), args);
                    yield null;
                }
                default -> {
                    if (method.getReturnType() == boolean.class) {
                        yield false;
                    }
                    yield null;
                }
            };
        }

        private void record(String level, Object[] args) {
            if (args == null || args.length == 0) {
                events.add(new RecordedEvent(level, "", new Object[0]));
                return;
            }
            String message = String.valueOf(args[0]);
            if (args.length == 1) {
                events.add(new RecordedEvent(level, message, new Object[0]));
                return;
            }
            if (args.length == 2 && args[1] instanceof Object[] varArgs && args[1].getClass().isArray()) {
                events.add(new RecordedEvent(level, message, varArgs));
                return;
            }
            events.add(new RecordedEvent(level, message, Arrays.copyOfRange(args, 1, args.length)));
        }
    }

    private record RecordedEvent(String level, String message, Object[] args) {
        String summary() {
            if (args.length == 0) {
                return level + ":" + message;
            }
            return level + ":" + message + "|" + Arrays.toString(args);
        }
    }
}
