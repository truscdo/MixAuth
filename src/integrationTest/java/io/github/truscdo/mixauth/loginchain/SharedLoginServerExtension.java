// ============================================================================
// 套件级共享 NeoForge 服务端扩展：首个有效测试类启动一次服务器与 mock，
// 配置签名一致的后续测试类直接复用同一实例；全部测试结束后统一停服并归档 1 份日志。
// ============================================================================
package io.github.truscdo.mixauth.loginchain;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.commons.annotation.Testable;
import org.junit.platform.commons.support.AnnotationSupport;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class SharedLoginServerExtension implements BeforeAllCallback {

    private static final ExtensionContext.Namespace NAMESPACE =
            ExtensionContext.Namespace.create(SharedLoginServerExtension.class);
    private static final String STORE_KEY = "shared-login-server";

    @Override
    public void beforeAll(ExtensionContext context) throws Exception {
        Class<?> testClass = context.getRequiredTestClass();
        String scenarioName = testClass.getSimpleName();
        if (allTestsDisabled(testClass)) {
            Processes.log("=== " + scenarioName + ": all tests @Disabled - skipping shared server ===");
            return;
        }

        LoginChainITBase base = context.getTestInstance()
                .filter(LoginChainITBase.class::isInstance)
                .map(LoginChainITBase.class::cast)
                .orElseThrow(() -> new IllegalStateException(
                        "SharedLoginServerExtension requires @TestInstance(PER_CLASS) on LoginChainITBase"));

        boolean useMock = base.useMock();
        boolean trusted = LctConfig.TRUSTED;
        boolean fallbackOnRateLimit = base.fallbackOnRateLimit();
        int rateLimitCooldownSeconds = base.rateLimitCooldownSeconds();
        boolean preventProxyConnections = base.preventProxyConnections();

        ExtensionContext.Store rootStore = context.getRoot().getStore(NAMESPACE);
        SharedLoginHandle handle = rootStore.getOrComputeIfAbsent(
                STORE_KEY, k -> new SharedLoginHandle(), SharedLoginHandle.class);
        handle.ensureStarted(
                scenarioName,
                useMock,
                trusted,
                fallbackOnRateLimit,
                rateLimitCooldownSeconds,
                preventProxyConnections);
        base.bindSharedHandle(handle);
    }

    private static boolean allTestsDisabled(Class<?> testClass) {
        if (AnnotationSupport.isAnnotated(testClass, Disabled.class)) {
            return true;
        }
        Class<?> c = testClass;
        while (c != null && c != Object.class) {
            for (Method m : c.getDeclaredMethods()) {
                if (AnnotationSupport.isAnnotated(m, Testable.class)
                        && !AnnotationSupport.isAnnotated(m, Disabled.class)) {
                    return false;
                }
            }
            c = c.getSuperclass();
        }
        return true;
    }

    public static final class SharedLoginHandle implements ExtensionContext.Store.CloseableResource {

        private volatile IntegrationServerManager server;
        private volatile MockServerManager mock;
        private volatile Path serverLog;
        private boolean started;
        private boolean built;
        private boolean activeUseMock;
        private boolean activeTrusted;
        private boolean activeFallbackOnRateLimit;
        private int activeRateLimitCooldownSeconds;
        private boolean activePreventProxyConnections;
        private int restartArchiveIndex;

        public IntegrationServerManager server() {
            return server;
        }

        public MockServerManager mock() {
            return mock;
        }

        public Path serverLog() {
            return serverLog;
        }

        synchronized void ensureStarted(
                String scenarioName,
                boolean useMock,
                boolean trusted,
                boolean fallbackOnRateLimit,
                int rateLimitCooldownSeconds,
                boolean preventProxyConnections)
                throws IOException, InterruptedException {
            if (started
                    && activeUseMock == useMock
                    && activeTrusted == trusted
                    && activeFallbackOnRateLimit == fallbackOnRateLimit
                    && activeRateLimitCooldownSeconds == rateLimitCooldownSeconds
                    && activePreventProxyConnections == preventProxyConnections
                    && server != null && server.isAlive()
                    && (!useMock || (mock != null && mock.isAlive()))) {
                Processes.log("=== " + scenarioName + " reusing shared server ===");
                return;
            }

            if (started) {
                Processes.log("=== " + scenarioName + " restarting shared server (signature changed or exited) ===");
                stopProcesses();
                archiveLogsTo("shared-server-prev-" + (++restartArchiveIndex) + "-before-" + scenarioName);
            } else {
                Processes.log("=== " + scenarioName + " starting shared server ===");
            }

            try {
                server = new IntegrationServerManager();
                if (!built) {
                    if (!LctConfig.NO_BUILD) {
                        if (!server.build()) {
                            throw new RuntimeException(
                                    "gradle prepareServerRun/classes failed (see "
                                            + LctConfig.BUILD_DIR + "/gradle-run.log)");
                        }
                    } else {
                        Processes.log("skip build");
                    }
                    built = true;
                }

                LoginChainRunDir.prepare(
                        trusted, fallbackOnRateLimit, rateLimitCooldownSeconds, preventProxyConnections);
                if (useMock) {
                    mock = new MockServerManager();
                    if (!mock.start()) {
                        throw new RuntimeException("mock startup failed");
                    }
                } else {
                    mock = null;
                }
                if (!server.start(useMock)) {
                    throw new RuntimeException("server startup failed");
                }
                if (!server.waitReady()) {
                    throw new RuntimeException("server not ready within 180s");
                }
                if (!server.rconProbe()) {
                    throw new RuntimeException("RCON not ready within 15s");
                }
                serverLog = LoginChainRunDir.serverLog();
                activeUseMock = useMock;
                activeTrusted = trusted;
                activeFallbackOnRateLimit = fallbackOnRateLimit;
                activeRateLimitCooldownSeconds = rateLimitCooldownSeconds;
                activePreventProxyConnections = preventProxyConnections;
                started = true;
                Processes.log("=== Shared login server ready ===");
            } catch (IOException | RuntimeException e) {
                stopProcesses();
                throw e;
            }
        }

        private void stopProcesses() {
            try {
                if (server != null) {
                    server.stop();
                }
            } catch (Exception e) {
                Processes.log("  stop server error: " + e);
            }
            try {
                if (mock != null) {
                    mock.stop();
                }
            } catch (Exception e) {
                Processes.log("  stop mock error: " + e);
            }
            started = false;
        }

        @Override
        public synchronized void close() {
            Processes.log("=== Shared login server teardown ===");
            try {
                stopProcesses();
            } finally {
                archiveSharedLogs();
            }
        }

        private void archiveSharedLogs() {
            archiveLogsTo("shared-server");
        }

        private void archiveLogsTo(String dirName) {
            try {
                Path dest = LctConfig.ARTIFACTS_DIR.resolve(dirName);
                Files.createDirectories(dest);
                Path latest = LoginChainRunDir.serverLog();
                if (Files.exists(latest)) {
                    Files.copy(latest, dest.resolve("latest.log"), StandardCopyOption.REPLACE_EXISTING);
                }
                Path outStd = LoginChainRunDir.serverOut();
                if (Files.exists(outStd)) {
                    Files.copy(outStd, dest.resolve(outStd.getFileName().toString()),
                            StandardCopyOption.REPLACE_EXISTING);
                }
                Path mockLog = LoginChainRunDir.mockLog();
                if (Files.exists(mockLog)) {
                    Files.copy(mockLog, dest.resolve("mock.log"), StandardCopyOption.REPLACE_EXISTING);
                }
                Path clientDir = LoginChainRunDir.clientBase();
                if (Files.exists(clientDir)) {
                    try (var walk = Files.walk(clientDir)) {
                        walk.filter(Files::isRegularFile)
                                .filter(p -> p.toString().endsWith(".out.log"))
                                .forEach(p -> {
                                    try {
                                        Files.copy(p, dest.resolve(p.getFileName().toString()),
                                                StandardCopyOption.REPLACE_EXISTING);
                                    } catch (IOException ignored) {
                                    }
                                });
                    }
                }
                Processes.log("  artifacts archived: " + dest);
            } catch (IOException e) {
                Processes.log("  artifact archive skipped: " + e);
            }
        }
    }
}
