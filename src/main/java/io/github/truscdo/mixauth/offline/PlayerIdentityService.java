package io.github.truscdo.mixauth.offline;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.AuthServerConfig;
import io.github.truscdo.mixauth.UnicodePolicy;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Predicate;

public final class PlayerIdentityService {
    private PlayerIdentityService() {
    }

    /**
     * 校验玩家用户名是否符合 Minecraft 原版可见 ASCII 规则（委托 {@link UsernameFilter#isValidAsciiUsername}）。
     */
    public static boolean isValidUsername(String username) {
        return UsernameFilter.isValidAsciiUsername(username);
    }

    /**
     * 根据当前服务端配置的 {@code unicode_username_policy} 校验用户名是否允许登录。
     */
    public static boolean isAllowedUsername(String username) {
        return isAllowedUsername(
                username,
                AuthServerConfig.unicodeUsernamePolicy(),
                name -> OfflineAuthService.isOfflineRegistered(resolvePlayerUuid(name)));
    }

    /**
     * 带显式策略与历史用户判定的重载（无服务端配置依赖，便于单元测试）。
     */
    public static boolean isAllowedUsername(
            String username,
            UnicodePolicy policy,
            Predicate<String> isRegisteredLegacyUser) {
        return UsernameFilter.isAllowedUsername(username, policy, isRegisteredLegacyUser);
    }

    public static UUID resolvePlayerUuid(String username) {
        return resolveServerGeneratedOfflineUuid(username);
    }

    public static GameProfile createOfflineProfile(String username) {
        return new GameProfile(resolvePlayerUuid(username), username);
    }

    private static UUID resolveServerGeneratedOfflineUuid(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Missing username for server-generated offline UUID");
        }

        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
    }
}
