package io.github.truscdo.mixauth.mixin;

import net.minecraft.server.players.StoredUserEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读取原版 {@link StoredUserEntry} 中受保护的 {@code user} 字段。
 *
 * <p>
 * 在 1.21.1–1.21.8 中 {@code StoredUserEntry.getUser()} 为包级私有，通过该 Accessor
 * 直接访问内存条目，避免额外的磁盘解析或反射。
 */
@Mixin(StoredUserEntry.class)
public interface StoredUserEntryAccessor {
    @Accessor("user")
    Object mixAuth$getUser();
}

