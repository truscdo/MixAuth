// ============================================================================
// 服务器生命周期管理：直接用 devlaunch 启动服务器（不走 `gradlew runServer`）。
//   在线预检层：通过 -Dmixauth.profile_lookup_url / -Dmixauth.has_joined_url
//   注入 mock sessionserver 的地址；离线层不注入。统一使用
//   -Dfml.modFolders=mixauth%%... 指定 mod 的编译产物与资源目录。
//
// RCON 采用持久化长连接复用与哨兵包定界；waitReady/rconProbe/stop 采用
// 100~150ms 高频探活并在服务器进程崩溃时快速失败。
// ============================================================================
package io.github.truscdo.mixauth.loginchain;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class IntegrationServerManager {

    private Process serverProc;
    private RconClient rconClient;
    private boolean started;

    /** 为当前选中的版本运行 Gradle 准备任务，生成服务器启动所需的 moddev 产物。 */
    public boolean build() throws IOException, InterruptedException {
        Processes.log("=== build: " + LctConfig.MC + " / " + LctConfig.NEO + " ===");
        Path gradlewBat = LctConfig.PROJECT.resolve("gradlew.bat");
        Path gradlew = LctConfig.PROJECT.resolve("gradlew");
        List<String> base;
        if (Files.exists(gradlewBat)) {
            base = new ArrayList<>(List.of("cmd", "/c", gradlewBat.toString()));
        } else if (Files.exists(gradlew)) {
            if (LctConfig.IS_WINDOWS) {
                Processes.log("ERROR: only ./gradlew found on Windows; use gradlew.bat");
                return false;
            }
            base = new ArrayList<>(List.of(gradlew.toString()));
        } else {
            Processes.log("ERROR: gradlew.bat or gradlew not found in " + LctConfig.PROJECT);
            return false;
        }

        // 仅在显式开启 CLEAN_BUILD（非隔离目录且非外层预构建）时执行兜底清理
        if (LctConfig.CLEAN_BUILD) {
            Processes.deleteRecursive(LctConfig.BUILD_DIR.resolve("classes"));
            Processes.deleteRecursive(LctConfig.BUILD_DIR.resolve("libs"));
            Processes.deleteRecursive(LctConfig.BUILD_DIR.resolve("resources"));
            for (String f : List.of("serverRunClasspath.txt", "serverRunVmArgs.txt",
                    "serverRunProgramArgs.txt", "serverLegacyClasspath.txt", "serverLog4j2.xml",
                    "runServer.cmd", "minecraft_assets.properties")) {
                try {
                    Files.deleteIfExists(LctConfig.BUILD_DIR.resolve("moddev/" + f));
                } catch (IOException ignored) {
                }
            }
        }

        List<String> cmd = new ArrayList<>(base);
        cmd.addAll(List.of(
                "prepareServerRun", "classes", "createServerLaunchScript",
                "--no-configuration-cache", "--console=plain", "-q",
                "-Pminecraft_version=" + LctConfig.MC,
                "-Pneo_version=" + LctConfig.NEO,
                "-Pparchment_minecraft_version=" + LctConfig.PARCHMENT_MC,
                "-Pparchment_mappings_version=" + LctConfig.PARCHMENT_MAP,
                "-Pminecraft_version_range=" + LctConfig.MC_RANGE));
        if (LctConfig.IS_VERSIONED_BUILD_DIR) {
            cmd.add("-PversionedBuildDir=true");
        }
        Processes.log("  gradle: " + Processes.commandLine(cmd));
        Process p = Processes.startProc(cmd, LctConfig.PROJECT,
                LctConfig.BUILD_DIR.resolve("gradle-run.log"), null);
        boolean ok = Processes.waitExit(p, 600);
        return ok && p.exitValue() == 0;
    }

    /**
     * 以 devlaunch 方式启动服务器（携带 -Dfml.modFolders）。仅当
     * {@code withMock} 为 true 时注入 mock sessionserver 的地址；离线
     * 注册/登录链不查询 Mojang，因此不注入。
     */
    public boolean start(boolean withMock) throws IOException {
        Processes.log("=== start server ===");
        Path moddir = LctConfig.BUILD_DIR.resolve("moddev");
        String classesDir = LctConfig.BUILD_DIR.resolve("classes/java/main").toString();
        String resourcesDir = LctConfig.BUILD_DIR.resolve("resources/main").toString();

        List<String> cmd = new ArrayList<>();
        cmd.add(LctConfig.JAVA_BIN);
        if (!LctConfig.SERVER_XMX.isEmpty()) {
            cmd.add("-Xmx" + LctConfig.SERVER_XMX);
        }
        cmd.add("-XX:+TieredCompilation");
        cmd.add("-XX:TieredStopAtLevel=1");
        if (LctConfig.SERVER_CPUS > 0) {
            cmd.add("-XX:ActiveProcessorCount=" + LctConfig.SERVER_CPUS);
        }
        if (withMock) {
            // 注入 mock 地址参数（mockArgs() 里的两个 -D 参数需拆分后逐个添加）
            for (String token : mockArgs().split(" (?=-D)"))
                cmd.add(token);
        }
        cmd.add("@" + moddir.resolve("serverRunClasspath.txt"));
        cmd.add("@" + moddir.resolve("serverRunVmArgs.txt"));
        cmd.add("-Dfml.modFolders=mixauth%%" + classesDir + ";mixauth%%" + resourcesDir);
        cmd.add("net.neoforged.devlaunch.Main");
        cmd.add("@" + moddir.resolve("serverRunProgramArgs.txt"));

        Path out = LoginChainRunDir.serverOut();
        Processes.log("  server cmd: " + Processes.commandLine(cmd));
        serverProc = Processes.startProc(cmd, LoginChainRunDir.runDir(), out, null);
        try {
            Files.writeString(LoginChainRunDir.runDir().resolve("server.pid"),
                    String.valueOf(serverProc.pid()), StandardCharsets.US_ASCII);
        } catch (IOException ignored) {
        }
        Processes.log("  server launched (pid=" + serverProc.pid()
                + ", sport=" + LctConfig.SPORT + ", rcon=" + LctConfig.RCON_PORT + ")");
        started = true;
        return true;
    }

    public boolean isAlive() {
        return started && serverProc != null && serverProc.isAlive();
    }

    /** 等待服务器就绪：日志出现 "Done" 且游戏端口可连接（150ms 高频探活，进程崩溃即快断）。 */
    public boolean waitReady() {
        Processes.log("=== wait server ready ===");
        long startNs = System.nanoTime();
        long deadline = startNs + 180_000_000_000L; // 180s
        while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
            ensureServerAlive("startup");
            if (LogMatcher.contains(LoginChainRunDir.serverLog(), "Done")
                    && Processes.portListening(LctConfig.SPORT)) {
                String elapsed = String.format(Locale.ROOT, "%.1fs", (System.nanoTime() - startNs) / 1e9);
                Processes.log("  server ready after " + elapsed
                        + " (server-port=" + LctConfig.SPORT
                        + ", rcon.port=" + LctConfig.RCON_PORT
                        + ", mock.port=" + LctConfig.MOCK_PORT + ")");
                return true;
            }
            Processes.waitOrSleep(serverProc, 150);
        }
        ensureServerAlive("startup timeout");
        Processes.log("  server not ready after timeout (" + LoginChainRunDir.serverLog() + ")");
        return false;
    }

    /** 通过 RCON 执行 list 探测服务器可用性并建立长连接（100ms 步长，最长 15 秒）。 */
    public boolean rconProbe() {
        Processes.log("=== RCON probe ===");
        long deadline = System.nanoTime() + 15_000_000_000L;
        while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
            ensureServerAlive("RCON probe");
            String out = rcon("list");
            if (!out.isEmpty()) {
                Processes.log("  RCON ready: " + out.trim());
                return true;
            }
            Processes.waitOrSleep(serverProc, 100);
        }
        ensureServerAlive("RCON probe timeout");
        Processes.log("  RCON not ready");
        return false;
    }

    /** 发送 RCON 指令：复用持久化连接，若已有连接异常断开则自动重连并重试一次。 */
    public synchronized String rcon(String command) {
        String normalized = command == null ? "" : command.trim();
        boolean isStop = "stop".equalsIgnoreCase(normalized) || "/stop".equalsIgnoreCase(normalized);
        for (int attempt = 0; attempt < 2; attempt++) {
            boolean wasOpen = rconClient != null && rconClient.isOpen();
            try {
                if (!wasOpen) {
                    closeRcon();
                    rconClient = new RconClient("127.0.0.1", LctConfig.RCON_PORT, LctConfig.RCON_PW);
                }
                String out = rconClient.sendCommand(command);
                if (isStop) {
                    closeRcon();
                }
                return out;
            } catch (IOException e) {
                closeRcon();
                if (!wasOpen || isStop || attempt == 1) {
                    return "";
                }
            }
        }
        return "";
    }

    /** 停止服务器：RCON 停服 → 150ms 高频轮询退出 → 超时时采集 jstack 并强杀兜底。 */
    public void stop() {
        if (!started) {
            Processes.log("  stop server: not started, skip");
            return;
        }
        Processes.log("=== stop server ===");
        long serverPid = serverProc == null ? -1 : serverProc.pid();
        rcon("stop");
        closeRcon();

        long deadline = System.nanoTime() + 45_000_000_000L;
        while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
            boolean procDead = serverProc == null || !serverProc.isAlive();
            if (procDead && !Processes.portListening(LctConfig.SPORT)) {
                break;
            }
            if (procDead) {
                Processes.sleepMs(150);
            } else {
                Processes.waitOrSleep(serverProc, 150);
            }
        }

        boolean exited = serverProc == null || !serverProc.isAlive() || Processes.waitExit(serverProc, 1);
        if (!exited || Processes.portListening(LctConfig.SPORT)) {
            captureThreadDump(serverPid);
            Processes.log("  stop timeout, killing " + (serverPid > 0 ? serverPid : "?"));
            Processes.kill(serverProc);
        } else {
            Processes.log("  server stopped");
        }
        started = false;
    }

    private synchronized void closeRcon() {
        if (rconClient != null) {
            rconClient.close();
            rconClient = null;
        }
    }

    private void ensureServerAlive(String phase) {
        if (serverProc == null || serverProc.isAlive()) {
            return;
        }
        List<String> tail = LogMatcher.tail(LoginChainRunDir.serverOut(), 30);
        String tailText = tail.isEmpty() ? "" : "\n--- server-stdout tail ---\n" + String.join("\n", tail);
        throw new IllegalStateException("Server JVM exited prematurely during " + phase
                + " (pid=" + serverProc.pid() + ", exitCode=" + serverProc.exitValue() + ")" + tailText);
    }

    private void captureThreadDump(long serverPid) {
        if (serverPid <= 0)
            return;
        Path jstack = LoginChainRunDir.runDir().resolve("logs/stop-jstack.txt");
        try {
            Files.deleteIfExists(jstack);
            List<String> cmd = List.of(LctConfig.JCMD_BIN, String.valueOf(serverPid), "Thread.print");
            Process p = Processes.startProc(cmd, null, jstack, null);
            p.waitFor(8, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    static String mockArgs() {
        return "-Dmixauth.profile_lookup_url=http://127.0.0.1:" + LctConfig.MOCK_PORT
                + "/minecraft/profile/lookup/name/ "
                + "-Dmixauth.has_joined_url=http://127.0.0.1:" + LctConfig.MOCK_PORT
                + "/session/minecraft/hasJoined";
    }
}
