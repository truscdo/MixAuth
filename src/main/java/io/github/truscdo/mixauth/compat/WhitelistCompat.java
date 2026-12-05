package io.github.truscdo.mixauth.compat;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.mixin.StoredUserEntryAccessor;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.UserWhiteList;
import net.minecraft.server.players.UserWhiteListEntry;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 1.21.1–1.21.8 原版白名单兼容层（基于 {@link GameProfile}）。
 * 1.21.11 及以上版本由 {@code src/neo-1.21.11} 同名类覆盖。
 */
public final class WhitelistCompat {
    private WhitelistCompat() {
    }

    /** 读取当前原版白名单内存中的全部有效条目。 */
    public static List<WhitelistEntry> entries(MinecraftServer server) {
        UserWhiteList whiteList = whiteList(server);
        if (whiteList == null) {
            return List.of();
        }
        List<WhitelistEntry> result = new ArrayList<>();
        for (UserWhiteListEntry rawEntry : whiteList.getEntries()) {
            GameProfile profile = extractProfile(rawEntry);
            WhitelistEntry entry = toWhitelistEntry(profile);
            if (entry != null) {
                result.add(entry);
            }
        }
        return List.copyOf(result);
    }

    /** 若 UUID 尚未在白名单中，则添加新条目并返回 {@code true}；已存在则返回 {@code false}。 */
    public static boolean addEntry(MinecraftServer server, UUID uuid, String name) {
        if (uuid == null || name == null || name.isBlank()) {
            return false;
        }
        UserWhiteList whiteList = whiteList(server);
        if (whiteList == null) {
            return false;
        }
        GameProfile profile = new GameProfile(uuid, name);
        if (whiteList.isWhiteListed(profile)) {
            return false;
        }
        whiteList.add(new UserWhiteListEntry(profile));
        return true;
    }

    /** 从原版白名单中按 UUID 移除条目，并仅编辑白名单本身，不触发在线踢人。 */
    public static Optional<WhitelistEntry> removeByUuid(MinecraftServer server, UUID uuid) {
        if (uuid == null) {
            return Optional.empty();
        }
        UserWhiteList whiteList = whiteList(server);
        if (whiteList == null) {
            return Optional.empty();
        }
        for (UserWhiteListEntry rawEntry : List.copyOf(whiteList.getEntries())) {
            GameProfile profile = extractProfile(rawEntry);
            WhitelistEntry entry = toWhitelistEntry(profile);
            if (entry != null && uuid.equals(entry.uuid())) {
                whiteList.remove(profile);
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /**
     * 按原版 {@code /whitelist remove} 的语义，在成功移除后调用原版踢人逻辑。
     *
     * <p>
     * 是否真正断开连接由服务端 {@code enforce-whitelist}（1.21.11+ 还需白名单处于开启状态）决定；
     * 与原版一致，被踢的是当前所有不在白名单中的在线玩家。
     */
    public static void kickUnlistedPlayers(MinecraftServer server, CommandSourceStack source) {
        if (server == null || source == null) {
            return;
        }
        server.kickUnlistedPlayers(source);
    }

    private static UserWhiteList whiteList(MinecraftServer server) {
        if (server == null) {
            return null;
        }
        PlayerList playerList = server.getPlayerList();
        return playerList != null ? playerList.getWhiteList() : null;
    }

    private static GameProfile extractProfile(UserWhiteListEntry rawEntry) {
        if (rawEntry == null) {
            return null;
        }
        Object rawUser = ((StoredUserEntryAccessor) rawEntry).mixAuth$getUser();
        return rawUser instanceof GameProfile profile ? profile : null;
    }

    private static WhitelistEntry toWhitelistEntry(GameProfile profile) {
        if (profile == null) {
            return null;
        }
        UUID uuid = ProfileCompat.uuid(profile);
        if (uuid == null) {
            return null;
        }
        String name = ProfileCompat.name(profile);
        return new WhitelistEntry(uuid, name != null ? name : "");
    }
}
