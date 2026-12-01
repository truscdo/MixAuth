// ============================================================================
// 容错日志扫描工具，供服务器/客户端双通道断言使用。读取时把非法或畸形
// UTF-8 字节替换为 U+FFFD，避免日志中的脏字节掩盖要匹配的文本。
// ============================================================================
package io.github.truscdo.mixauth.loginchain;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class LogMatcher {

    private LogMatcher() {
    }

    public static String readUtf8(Path f) {
        try {
            if (!Files.exists(f))
                return "";
            var decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE);
            try (InputStream is = Files.newInputStream(f);
                    InputStreamReader reader = new InputStreamReader(is, decoder)) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[8192];
                int n;
                while ((n = reader.read(buf)) != -1)
                    sb.append(buf, 0, n);
                return sb.toString();
            }
        } catch (IOException e) {
            return "";
        }
    }

    /** 返回当前日志文件按 UTF-8 解码后的字符长度（文件不存在时返回 0）。 */
    public static int currentLength(Path f) {
        return readUtf8(f).length();
    }

    public static boolean contains(Path f, String pat) {
        return containsFrom(f, pat, 0);
    }

    /** 仅在日志文件的 {@code [fromIndex, EOF)} 区间内查找指定模式。 */
    public static boolean containsFrom(Path f, String pat, int fromIndex) {
        String content = readUtf8(f);
        int start = Math.max(0, fromIndex);
        return start <= content.length() && content.indexOf(pat, start) >= 0;
    }

    /** 轮询日志文件直到出现指定模式，超时返回 false（每 100ms 探测一次）。 */
    public static boolean waitForPattern(Path file, String pat, int timeoutSec) {
        return waitForPatternFrom(file, pat, 0, timeoutSec);
    }

    /** 轮询日志文件直到在 {@code fromIndex} 之后出现指定模式，超时返回 false（每 100ms 探测一次）。 */
    public static boolean waitForPatternFrom(Path file, String pat, int fromIndex, int timeoutSec) {
        long deadline = System.nanoTime() + timeoutSec * 1_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (containsFrom(file, pat, fromIndex))
                return true;
            Processes.sleepMs(100);
        }
        return false;
    }

    /** 返回文件末尾至多 n 行（去除行尾空白），用于失败消息与日志转储。 */
    public static List<String> tail(Path f, int n) {
        if (!Files.exists(f))
            return List.of();
        String content = readUtf8(f);
        List<String> lines = new ArrayList<>(List.of(content.split("\n", -1)));
        int from = Math.max(0, lines.size() - n);
        List<String> out = new ArrayList<>();
        for (int i = from; i < lines.size(); i++)
            out.add(lines.get(i).stripTrailing());
        return out;
    }

    public static void dumpLog(Path f) {
        for (String line : tail(f, 25))
            Processes.log("    | " + line);
    }
}