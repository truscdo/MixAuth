package io.github.truscdo.mixauth.compat;

import net.neoforged.fml.config.ModConfig;

/**
 * 26.3+ 版本特定实现：FML 自 loader 12.0.8 起将 {@code ModConfig.Type.COMMON}
 * 改名为 {@code ModConfig.Type.LOCAL}。由 build.gradle 按 {@code minecraft_version}
 * 选择本源集参与编译。
 */
public final class ModConfigCompat {
    private ModConfigCompat() {
    }

    /** 返回 26.3+ 对应的本地全局配置类型 {@link ModConfig.Type#LOCAL}。 */
    public static ModConfig.Type localConfigType() {
        return ModConfig.Type.LOCAL;
    }
}
