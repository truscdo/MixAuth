// ============================================================================
// 登录链集成测试的集中配置。
//
// 配置值优先取 Gradle 注入的系统属性（lct.*），其次可由环境变量覆盖
// （JAVA_HOME、RCON_PW、RCON_PORT、SPORT、MOCK_PORT），
// 最后回退到各字段的内置默认值。
//
// JDK 解析：当前测试 JVM java.home 优先，其次 JAVA_HOME（matrix-it.bat 已按版本设置），
// 最后 PATH。
//
// 版本目录覆盖 version-matrix.txt 中的版本；26.3 的 NeoForge 构建当前为 Beta。
// 26.1 起无需 Parchment（官方参数名可用），parchment 字段传占位符 "-"，
// build.gradle 的 26.1/26.2/26.3 分支不读取；此处仅用于 IDE 直跑测试时的目录回退。
// ============================================================================
package io.github.truscdo.mixauth.loginchain;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LctConfig {

    // ---- 支持的版本目录 ----
    public record Version(String neo, String parchmentMc, String parchmentMap, String mcRange) {
    }

    public static final Path PROJECT = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();

    /** 版本矩阵单一数据源：项目根 version-matrix.txt（与 matrix-build.bat / matrix-it.* 共享）。 */
    public static final Map<String, Version> VERSIONS = loadVersions();

    private static Map<String, Version> loadVersions() {
        Map<String, Version> m = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(PROJECT.resolve("version-matrix.txt"))) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#"))
                    continue;
                String[] p = line.split("\\|", -1);
                if (p.length != 5)
                    continue;
                m.put(p[0], new Version(p[1], p[2], p[3], p[4]));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取版本矩阵 version-matrix.txt（cwd=" + PROJECT + "）", e);
        }
        return Map.copyOf(m);
    }

    public static final boolean IS_WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");

    // ---- 实际使用的版本：优先取 lct.* 系统属性，缺失时回退到目录 ----
    public static final String MC = prop("lct.mc", "1.21.1");
    public static final Version CATALOG = VERSIONS.getOrDefault(MC, VERSIONS.get("1.21.1"));
    public static final String NEO = prop("lct.neo", CATALOG.neo());
    public static final String PARCHMENT_MC = prop("lct.parchmentMc", CATALOG.parchmentMc());
    public static final String PARCHMENT_MAP = prop("lct.parchmentMap", CATALOG.parchmentMap());
    public static final String MC_RANGE = prop("lct.mcRange", CATALOG.mcRange());

    // ---- 路径 ----
    public static final Path RUN_DIR = Path.of(prop("lct.runDir",
            PROJECT.resolve("run-login").resolve(MC).toString()));
    public static final Path BUILD_DIR = Path.of(prop("lct.buildDir", PROJECT.resolve("build").toString()));
    public static final Path ARTIFACTS_DIR = BUILD_DIR.resolve("reports/integrationTest/artifacts");
    /** mock sessionserver 的日志路径（按版本放在运行目录下，已被 .gitignore 忽略）。 */
    public static final Path MOCK_LOG = RUN_DIR.resolve("logs/mock.log");

    // ---- 行为开关 ----
    /** 是否跳过嵌套的 Gradle 构建（服务器产物已提前准备好时开启）。 */
    public static final boolean NO_BUILD = Boolean.parseBoolean(prop("lct.noBuild", "false"));
    /**
     * 嵌套构建前是否删除 build/classes|libs|resources（跨版本切换的兜底清理）。
     * 当处于版本隔离目录（build/mc-<ver>）或已由外层 Gradle 任务预构建（NO_BUILD）时默认 false。
     */
    public static final boolean IS_VERSIONED_BUILD_DIR;
    public static final boolean CLEAN_BUILD;
    public static final boolean TRUSTED = Boolean.parseBoolean(prop("lct.trusted", "false"));
    public static final String SERVER_XMX = propOrEnv("lct.serverXmx", "LCT_SERVER_XMX", "1536m");
    public static final int SERVER_CPUS;

    // ---- 端口：环境变量显式指定时使用指定值，否则动态分配互不冲突的本地空闲端口 ----
    public static final int RCON_PORT;
    public static final String RCON_PW = envOr("RCON_PW", "test123");
    public static final int SPORT;
    public static final int MOCK_PORT;

    // ---- JDK 解析：优先当前测试 JVM 的 java.home（自动透传 Gradle Toolchain），
    // 其次 JAVA_HOME，最后回退 PATH ----
    public static final String JAVA_BIN;
    public static final String JCMD_BIN;

    static {
        Path buildDirName = BUILD_DIR.getFileName();
        IS_VERSIONED_BUILD_DIR = buildDirName != null && buildDirName.toString().startsWith("mc-");
        boolean defaultCleanBuild = !NO_BUILD && !IS_VERSIONED_BUILD_DIR;
        CLEAN_BUILD = Boolean.parseBoolean(
                propOrEnv("lct.cleanBuild", "L3_CLEAN_BUILD", String.valueOf(defaultCleanBuild)));

        int[] ports = resolvePorts(
                envOrPositiveInt("SPORT"),
                envOrPositiveInt("RCON_PORT"),
                envOrPositiveInt("MOCK_PORT"));
        SPORT = ports[0];
        RCON_PORT = ports[1];
        MOCK_PORT = ports[2];

        String jdk = resolveJavaBin(System.getProperty("java.home"));
        if (jdk == null) {
            jdk = resolveJavaBin(System.getenv("JAVA_HOME"));
        }
        if (jdk == null || jdk.isEmpty())
            jdk = "java";
        JAVA_BIN = jdk;
        if ("java".equals(jdk)) {
            JCMD_BIN = "jcmd";
        } else {
            Path jdir = Path.of(jdk).getParent();
            JCMD_BIN = jdir.resolve(IS_WINDOWS ? "jcmd.exe" : "jcmd").toString();
        }
        SERVER_CPUS = resolveServerCpus();
    }

    private static int resolveServerCpus() {
        String raw = propOrEnv("lct.serverCpus", "LCT_SERVER_CPUS", "");
        if (!raw.isEmpty()) {
            try {
                int parsed = Integer.parseInt(raw.trim());
                if (parsed >= 0) {
                    return parsed;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    }

    private static String resolveJavaBin(String javaHome) {
        if (javaHome == null || javaHome.isEmpty()) {
            return null;
        }
        Path bin = Path.of(javaHome).resolve(IS_WINDOWS ? "bin\\java.exe" : "bin/java");
        return Files.exists(bin) ? bin.toString() : null;
    }

    private static int envOrPositiveInt(String key) {
        String v = System.getenv(key);
        if (v == null || v.isEmpty()) {
            return -1;
        }
        try {
            int parsed = Integer.parseInt(v.trim());
            return parsed > 0 && parsed <= 65535 ? parsed : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int[] resolvePorts(int... configured) {
        int[] resolved = configured.clone();
        Set<Integer> used = new HashSet<>();
        for (int p : resolved) {
            if (p > 0) {
                used.add(p);
            }
        }
        List<ServerSocket> held = new ArrayList<>();
        try {
            for (int i = 0; i < resolved.length; i++) {
                if (resolved[i] > 0) {
                    continue;
                }
                while (true) {
                    ServerSocket ss = new ServerSocket(0);
                    held.add(ss);
                    int port = ss.getLocalPort();
                    if (used.add(port)) {
                        resolved[i] = port;
                        break;
                    }
                }
            }
            return resolved;
        } catch (IOException e) {
            throw new UncheckedIOException("无法分配本地空闲端口", e);
        } finally {
            for (ServerSocket ss : held) {
                try {
                    ss.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String prop(String key, String def) {
        String v = System.getProperty(key);
        return (v == null || v.isEmpty()) ? def : v;
    }

    private static String propOrEnv(String propKey, String envKey, String def) {
        String v = System.getProperty(propKey);
        if (v != null && !v.isEmpty())
            return v;
        v = System.getenv(envKey);
        return (v == null || v.isEmpty()) ? def : v;
    }

    private static String envOr(String key, String def) {
        String v = System.getenv(key);
        return (v == null || v.isEmpty()) ? def : v;
    }

    private LctConfig() {
    }
}
