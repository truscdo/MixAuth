package io.github.truscdo.mixauth.compat;

import net.neoforged.fml.config.ModConfig;

/**
 * 版本无关的 {@code ModConfig.Type} 适配器（主目录基础版，覆盖 1.21.x / 26.1.2 / 26.2）。
 *
 * <p>
 * FML 自 loader 12.0.8（NeoForge 26.3 稳定版）起将 {@code ModConfig.Type.COMMON}
 * 改名为 {@code ModConfig.Type.LOCAL}（仍从全局 {@code config/} 加载、不同步至客户端）。
 * 26.3 起的覆盖实现由 {@code src/neo-26.3} 承载（build.gradle 按
 * {@code minecraft_version} 选择源集，并在 26.3 分支排除本文件以避免重复类）。
 */
public final class ModConfigCompat {
    private ModConfigCompat() {
    }

    /** 返回本地全局配置（不同步至客户端）对应的 {@link ModConfig.Type}。 */
    public static ModConfig.Type localConfigType() {
        return ModConfig.Type.COMMON;
    }
}
