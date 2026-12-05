package io.github.truscdo.mixauth.compat;

import java.util.UUID;

/**
 * 原版白名单条目轻量视图，隔离跨版本 {@code GameProfile} / {@code NameAndId} 差异。
 */
public record WhitelistEntry(UUID uuid, String name) {
}

