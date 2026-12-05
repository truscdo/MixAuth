package io.github.truscdo.mixauth;

import io.github.truscdo.mixauth.cache.AuthStore;
import io.github.truscdo.mixauth.command.AuthCommandRegistry;
import io.github.truscdo.mixauth.compat.ModConfigCompat;
import io.github.truscdo.mixauth.db.DatabaseSupport;
import io.github.truscdo.mixauth.offline.OfflineAuthSessionService;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

@Mod(AuthMod.MODID)
public final class AuthMod {
    public static final String MODID = "mixauth";

    private static final AuthLogger LOGGER = LogUtil.getLogger(AuthMod.class);

    public AuthMod(IEventBus modBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfigCompat.localConfigType(), AuthServerConfig.SPEC, "mixauth-server.toml");
        modBus.addListener((ModConfigEvent.Loading event) -> syncLoggingSettings(event));
        modBus.addListener((ModConfigEvent.Reloading event) -> syncLoggingSettings(event));

        LOGGER.debug("Loaded mod {}", MODID);

        var bus = NeoForge.EVENT_BUS;
        bus.addListener(AuthServerEvents::onRegisterCommands);
        bus.addListener(AuthServerEvents::onPlayerLoggedIn);
        OfflineAuthSessionService.registerEventHandlers(bus);
        bus.addListener(AuthCommandRegistry::onCommand);
        bus.addListener((ServerAboutToStartEvent event) -> {
            syncLoggingSettings();
            int blacklistCount = PasswordBlacklistLoader.init();
            warnIfOnlineMode(event.getServer());
            MinecraftServer server = event.getServer();
            // 启动时经单 worker 直接读异步全量加载全部认证数据到内存缓存；加载门控在 AuthStore 内自处理。
            // 加载失败 = 认证服务完全不可用，停机（fail-closed）。
            AuthStore.loadAllAsync().whenComplete((unused, throwable) -> {
                if (throwable != null) {
                    LOGGER.error("Auth cache failed to load; auth service is unusable, halting server", throwable);
                    server.halt(false);
                } else {
                    LOGGER.info("MixAuth ready (blacklist={} entries)", blacklistCount);
                }
            });
        });
        bus.addListener((ServerStoppingEvent event) -> {
            // 关服排空 write-behind 队列后再释放连接池
            AuthStore.drainAndShutdown();
            DatabaseSupport.dispose();
        });
    }

    private static void syncLoggingSettings(ModConfigEvent event) {
        if (event.getConfig().getSpec() == AuthServerConfig.SPEC) {
            syncLoggingSettings();
        }
    }

    private static void syncLoggingSettings() {
        AuthLogSettings.applyConfig(
                AuthServerConfig.logLevel(),
                AuthServerConfig.debugToInfo(),
                AuthServerConfig.auditLogin());
    }

    /** MixAuth 仅支持离线模式服务器；正版模式下手握拦截完全失效，打印单行警告提醒管理员。 */
    private static void warnIfOnlineMode(MinecraftServer server) {
        if (server.usesAuthentication()) {
            LOGGER.warn("MixAuth is disabled because online-mode=true in server.properties; set online-mode=false to enable authentication interception.");
        }
    }
}
