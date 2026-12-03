package io.github.truscdo.mixauth.offline;

import com.mojang.authlib.GameProfile;
import net.minecraft.util.StringUtil;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

public final class PlayerIdentityService {
    private PlayerIdentityService() {
    }

    /**
     * 校验玩家用户名是否符合 Minecraft 原版规则（含显式非空与非空字符串保护，
     * 避免原版 StringUtil.isValidPlayerName 对空值抛 NPE、对空字符串放行）。
     */
    public static boolean isValidUsername(String username) {
        return username != null && !username.isEmpty() && StringUtil.isValidPlayerName(username);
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
