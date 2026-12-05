// ============================================================================
// 登录链集成测试基类（PER_CLASS）：通过 SharedLoginServerExtension 在套件级
// 共享管理服务器、mock sessionserver 与 MCProtocolLib 客户端会话生命周期。
//
//   BeforeAllCallback  首个有效测试类启动 mock + 服务器 → 后续同配置类直接复用
//   每个 @Test         切换 mock 响应模式 → 启动客户端 → 客户端/服务器双通道断言
//   套件结束 Closeable  RCON 停服 → jstack 采样 → 兜底强杀 → 停止 mock
//                      → 统一归档 1 份日志到 artifacts/shared-server/
//
// 约定：
//   - 某类所有 @Test 均 @Disabled 时，不启动服务器，直接整体跳过。
// ============================================================================
package io.github.truscdo.mixauth.loginchain;

import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.file.Path;
import java.util.List;

@ExtendWith(SharedLoginServerExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class LoginChainITBase {

    /** 测试使用的默认密码。 */
    protected static final String PASSWORD = "testpass123";

    /**
     * 是否需要启动 mock sessionserver（模拟 Mojang）。登录链默认启动，
     * 以便对登录前 profile 预检和在线验证提供可控响应。
     */
    protected boolean useMock() {
        return true;
    }

    /** 是否开启登录前预检查 429 自动回退。 */
    protected boolean fallbackOnRateLimit() {
        return true;
    }

    /** 开启 429 自动回退时的基础冷却秒数。 */
    protected int rateLimitCooldownSeconds() {
        return 30;
    }

    /** 是否开启服务端原版 prevent-proxy-connections（向 hasJoined 传入客户端 IP）。 */
    protected boolean preventProxyConnections() {
        return false;
    }

    protected IntegrationServerManager server;
    protected MockServerManager mock;
    protected Path serverLog;

    void bindSharedHandle(SharedLoginServerExtension.SharedLoginHandle handle) {
        this.server = handle.server();
        this.mock = handle.mock();
        this.serverLog = handle.serverLog();
    }

    // ---- 断言失败消息构造：附带客户端/服务器日志尾部，便于定位 ----

    protected static String failMsg(String channel, String expected, McClientDriver.ClientRun r) {
        StringBuilder sb = new StringBuilder();
        sb.append("登录链断言失败: ").append(channel)
                .append("; expected pattern '").append(expected).append("'; client log tail:").append('\n');
        for (String line : r.clientLogTail(20))
            sb.append("    | ").append(line).append('\n');
        return sb.toString();
    }

    protected static String failMsgServer(String expected, McClientDriver.ClientRun r) {
        StringBuilder sb = new StringBuilder();
        sb.append("登录链服务器断言失败；期望模式 '").append(expected)
                .append("'; server log tail:").append('\n');
        for (String line : r.serverLogTail(20))
            sb.append("    | ").append(line).append('\n');
        return sb.toString();
    }

    protected static List<String> tail(Path f, int n) {
        return LogMatcher.tail(f, n);
    }
}
