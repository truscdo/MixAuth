package io.github.truscdo.mixauth;

import org.slf4j.Logger;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * MixAuth 日志门面：按 {@link AuthLogSettings} 进行阈值门控，并按需将 {@code DEBUG} 映射为底层 {@code INFO}。
 */
public final class AuthLogger {
    static final String DEBUG_TO_INFO_PREFIX = "[DEBUG] ";

    private final Logger delegate;

    AuthLogger(Logger delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    public String getName() {
        return delegate.getName();
    }

    public boolean isEnabled(AuthLogLevel level) {
        if (level == null) {
            return false;
        }
        return switch (level) {
            case OFF -> false;
            case ERROR -> isErrorEnabled();
            case WARN -> isWarnEnabled();
            case INFO -> isInfoEnabled();
            case DEBUG -> isDebugEnabled();
        };
    }

    public boolean isErrorEnabled() {
        return AuthLogSettings.isEnabled(AuthLogLevel.ERROR) && delegate.isErrorEnabled();
    }

    public boolean isWarnEnabled() {
        return AuthLogSettings.isEnabled(AuthLogLevel.WARN) && delegate.isWarnEnabled();
    }

    public boolean isInfoEnabled() {
        return AuthLogSettings.isEnabled(AuthLogLevel.INFO) && delegate.isInfoEnabled();
    }

    public boolean isDebugEnabled() {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.DEBUG)) {
            return false;
        }
        return AuthLogSettings.isDebugToInfo() ? delegate.isInfoEnabled() : delegate.isDebugEnabled();
    }

    public void error(String msg) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.ERROR)) {
            return;
        }
        delegate.error(msg);
    }

    public void error(String format, Object arg) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.ERROR)) {
            return;
        }
        delegate.error(format, arg);
    }

    public void error(String format, Object arg1, Object arg2) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.ERROR)) {
            return;
        }
        delegate.error(format, arg1, arg2);
    }

    public void error(String format, Object... arguments) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.ERROR)) {
            return;
        }
        delegate.error(format, arguments);
    }

    public void error(String msg, Throwable throwable) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.ERROR)) {
            return;
        }
        delegate.error(msg, throwable);
    }

    public void error(Supplier<String> messageSupplier) {
        if (!isErrorEnabled()) {
            return;
        }
        delegate.error(Objects.requireNonNull(messageSupplier, "messageSupplier").get());
    }

    public void error(Supplier<String> messageSupplier, Throwable throwable) {
        if (!isErrorEnabled()) {
            return;
        }
        delegate.error(Objects.requireNonNull(messageSupplier, "messageSupplier").get(), throwable);
    }

    public void warn(String msg) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.WARN)) {
            return;
        }
        delegate.warn(msg);
    }

    public void warn(String format, Object arg) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.WARN)) {
            return;
        }
        delegate.warn(format, arg);
    }

    public void warn(String format, Object arg1, Object arg2) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.WARN)) {
            return;
        }
        delegate.warn(format, arg1, arg2);
    }

    public void warn(String format, Object... arguments) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.WARN)) {
            return;
        }
        delegate.warn(format, arguments);
    }

    public void warn(String msg, Throwable throwable) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.WARN)) {
            return;
        }
        delegate.warn(msg, throwable);
    }

    public void warn(Supplier<String> messageSupplier) {
        if (!isWarnEnabled()) {
            return;
        }
        delegate.warn(Objects.requireNonNull(messageSupplier, "messageSupplier").get());
    }

    public void warn(Supplier<String> messageSupplier, Throwable throwable) {
        if (!isWarnEnabled()) {
            return;
        }
        delegate.warn(Objects.requireNonNull(messageSupplier, "messageSupplier").get(), throwable);
    }

    public void info(String msg) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.INFO)) {
            return;
        }
        delegate.info(msg);
    }

    public void info(String format, Object arg) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.INFO)) {
            return;
        }
        delegate.info(format, arg);
    }

    public void info(String format, Object arg1, Object arg2) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.INFO)) {
            return;
        }
        delegate.info(format, arg1, arg2);
    }

    public void info(String format, Object... arguments) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.INFO)) {
            return;
        }
        delegate.info(format, arguments);
    }

    public void info(String msg, Throwable throwable) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.INFO)) {
            return;
        }
        delegate.info(msg, throwable);
    }

    public void info(Supplier<String> messageSupplier) {
        if (!isInfoEnabled()) {
            return;
        }
        delegate.info(Objects.requireNonNull(messageSupplier, "messageSupplier").get());
    }

    public void info(Supplier<String> messageSupplier, Throwable throwable) {
        if (!isInfoEnabled()) {
            return;
        }
        delegate.info(Objects.requireNonNull(messageSupplier, "messageSupplier").get(), throwable);
    }

    public void debug(String msg) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.DEBUG)) {
            return;
        }
        if (AuthLogSettings.isDebugToInfo()) {
            delegate.info(withDebugPrefix(msg));
        } else {
            delegate.debug(msg);
        }
    }

    public void debug(String format, Object arg) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.DEBUG)) {
            return;
        }
        if (AuthLogSettings.isDebugToInfo()) {
            delegate.info(withDebugPrefix(format), arg);
        } else {
            delegate.debug(format, arg);
        }
    }

    public void debug(String format, Object arg1, Object arg2) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.DEBUG)) {
            return;
        }
        if (AuthLogSettings.isDebugToInfo()) {
            delegate.info(withDebugPrefix(format), arg1, arg2);
        } else {
            delegate.debug(format, arg1, arg2);
        }
    }

    public void debug(String format, Object... arguments) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.DEBUG)) {
            return;
        }
        if (AuthLogSettings.isDebugToInfo()) {
            delegate.info(withDebugPrefix(format), arguments);
        } else {
            delegate.debug(format, arguments);
        }
    }

    public void debug(String msg, Throwable throwable) {
        if (!AuthLogSettings.isEnabled(AuthLogLevel.DEBUG)) {
            return;
        }
        if (AuthLogSettings.isDebugToInfo()) {
            delegate.info(withDebugPrefix(msg), throwable);
        } else {
            delegate.debug(msg, throwable);
        }
    }

    public void debug(Supplier<String> messageSupplier) {
        if (!isDebugEnabled()) {
            return;
        }
        String msg = Objects.requireNonNull(messageSupplier, "messageSupplier").get();
        if (AuthLogSettings.isDebugToInfo()) {
            delegate.info(withDebugPrefix(msg));
        } else {
            delegate.debug(msg);
        }
    }

    public void debug(Supplier<String> messageSupplier, Throwable throwable) {
        if (!isDebugEnabled()) {
            return;
        }
        String msg = Objects.requireNonNull(messageSupplier, "messageSupplier").get();
        if (AuthLogSettings.isDebugToInfo()) {
            delegate.info(withDebugPrefix(msg), throwable);
        } else {
            delegate.debug(msg, throwable);
        }
    }

    private static String withDebugPrefix(String message) {
        return message == null ? DEBUG_TO_INFO_PREFIX : DEBUG_TO_INFO_PREFIX + message;
    }
}
