// ============================================================================
// mock sessionserver 的子进程管理：负责启动/停止本次测试自带的模拟 Mojang
// 服务，并支持在运行中通过 /_mock/mode 切换响应模式。
// ============================================================================
package io.github.truscdo.mixauth.loginchain;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public final class MockServerManager {

    private Process mockProc;
    private boolean started;

    public boolean start() throws IOException {
        cleanupStaleMock();
        Processes.log("=== start mock sessionserver ===");
        // mock 位于 integrationTest 源集，直接用本测试 JVM 的 classpath
        // 在子 JVM 中启动其主类。
        List<String> cmd = List.of(LctConfig.JAVA_BIN,
                "-Xmx64m",
                "-XX:+TieredCompilation",
                "-XX:TieredStopAtLevel=1",
                "-XX:ActiveProcessorCount=1",
                "-cp", System.getProperty("java.class.path"),
                "io.github.truscdo.mixauth.loginchain.testmock.MockSessionServer",
                "--port", String.valueOf(LctConfig.MOCK_PORT),
                "--profile-mode", "online",
                "--hasjoined-mode", "online");
        mockProc = Processes.startProc(cmd, null, LoginChainRunDir.mockLog(), null);
        Processes.log("  mock launched (port=" + LctConfig.MOCK_PORT + ")");
        for (int i = 0; i < 100 && !Processes.portListening(LctConfig.MOCK_PORT); i++) {
            if (!mockProc.isAlive()) {
                Processes.log("  FAIL: mock exited prematurely (exitCode=" + mockProc.exitValue() + ")");
                LogMatcher.dumpLog(LoginChainRunDir.mockLog());
                return false;
            }
            Processes.waitOrSleep(mockProc, 50);
        }
        if (!Processes.portListening(LctConfig.MOCK_PORT)) {
            Processes.log("  FAIL: mock not listening on " + LctConfig.MOCK_PORT);
            LogMatcher.dumpLog(LoginChainRunDir.mockLog());
            Processes.kill(mockProc);
            return false;
        }
        try {
            Files.writeString(LoginChainRunDir.runDir().resolve("mock.pid"),
                    String.valueOf(mockProc.pid()), StandardCharsets.US_ASCII);
        } catch (IOException ignored) {
        }
        started = true;
        return true;
    }

    public boolean isAlive() {
        return started && mockProc != null && mockProc.isAlive();
    }

    private void cleanupStaleMock() {
        Path pidFile = LoginChainRunDir.runDir().resolve("mock.pid");
        try {
            if (Files.exists(pidFile)) {
                String pidText = Files.readString(pidFile, StandardCharsets.US_ASCII).trim();
                if (!pidText.isEmpty()) {
                    long pid = Long.parseLong(pidText);
                    ProcessHandle.of(pid).ifPresent(handle -> {
                        String commandLine = handle.info().commandLine().orElse("");
                        if (commandLine.contains("MockSessionServer")) {
                            Processes.log("  stopping stale mock process " + pid);
                            handle.destroy();
                            for (int i = 0; i < 20 && handle.isAlive(); i++) {
                                Processes.sleepMs(100);
                            }
                            if (handle.isAlive()) {
                                handle.destroyForcibly();
                            }
                        }
                    });
                }
                Files.deleteIfExists(pidFile);
            }
        } catch (Exception e) {
            Processes.log("  stale mock cleanup skipped: " + e.getMessage());
        }
    }

    public void stop() {
        if (!started) {
            Processes.log("  stop mock: not started, skip");
            return;
        }
        Processes.kill(mockProc);
        if (mockProc != null) {
            Processes.waitExit(mockProc, 5);
        }
        try {
            Path pidFile = LoginChainRunDir.runDir().resolve("mock.pid");
            if (Files.exists(pidFile)) {
                String pid = Files.readString(pidFile, StandardCharsets.US_ASCII).trim();
                if (!pid.isEmpty()) {
                    ProcessHandle.of(Long.parseLong(pid)).ifPresent(handle -> {
                        handle.destroyForcibly();
                        for (int i = 0; i < 50 && handle.isAlive(); i++) {
                            Processes.sleepMs(50);
                        }
                    });
                }
            }
        } catch (IOException ignored) {
        }
        for (int i = 0; i < 100 && Processes.portListening(LctConfig.MOCK_PORT); i++) {
            Processes.sleepMs(50);
        }
        try {
            Files.deleteIfExists(LoginChainRunDir.runDir().resolve("mock.pid"));
        } catch (IOException ignored) {
        }
        mockProc = null;
        started = false;
    }

    /** 运行中切换 mock 的响应模式：GET /_mock/mode?profile=..&hasjoined=.. */
    public boolean setMode(String profile, String hasjoined) {
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            HttpRequest req = HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + LctConfig.MOCK_PORT
                            + "/_mock/mode?profile=" + profile + "&hasjoined=" + hasjoined))
                    .timeout(Duration.ofSeconds(5)).GET().build();
            HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
            return res.statusCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }
}
