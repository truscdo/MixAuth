package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import io.github.truscdo.mixauth.KnownPlayerService;
import io.github.truscdo.mixauth.db.KnownPlayerDao;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 命令参数中玩家目标的解析与 Tab 自动补全：优先按 UUID，其次按用户名查询已知玩家名单，
 * 并在补全非 ASCII 或含空格用户名时自动添加引号与转义。
 */
public final class PlayerTargetResolver {
    private static final int SUGGESTION_LIMIT = 20;

    public static final SuggestionProvider<CommandSourceStack> KNOWN_PLAYERS = (context, builder) -> {
        String queryLower = extractSuggestionPrefix(builder.getRemaining());
        if (queryLower == null) {
            return Suggestions.empty();
        }
        List<KnownPlayerDao.KnownPlayerEntry> entries = KnownPlayerService.findKnownPlayersByPrefix(queryLower,
                SUGGESTION_LIMIT);
        if (entries == null || entries.isEmpty()) {
            return Suggestions.empty();
        }
        for (var entry : entries) {
            String suggested = formatSuggestedTarget(entry, queryLower);
            if (suggested != null) {
                Component tooltipComponent = Component.literal(entry.username() + " (" + entry.playerUuid() + ")");
                builder.suggest(suggested, tooltipComponent);
            }
        }
        return builder.buildFuture();
    };

    private PlayerTargetResolver() {
    }

    /**
     * 剥离最多一个前导引号（{@code "} 或 {@code '}）并转为小写；空输入或仅引号返回 {@code ""}。
     */
    static String stripLeadingQuoteLower(String remaining) {
        if (remaining == null || remaining.isEmpty()) {
            return "";
        }
        String stripped = (remaining.charAt(0) == '"' || remaining.charAt(0) == '\'')
                ? remaining.substring(1)
                : remaining;
        return stripped.toLowerCase(Locale.ROOT);
    }

    /**
     * 剥离前导引号（{@code "} 或 {@code '}）并转为小写；为空时返回 null（大型已知名单不响应空前缀全量查询）。
     */
    static String extractSuggestionPrefix(String remaining) {
        String prefix = stripLeadingQuoteLower(remaining);
        return prefix.isEmpty() ? null : prefix;
    }

    /**
     * 统一格式化玩家目标补全建议文本：用户名命中时返回按 Brigadier 规则转义的名称，
     * 否则若 UUID 命中（或名称缺失且允许空前缀全量补全）则返回小写 UUID。
     */
    static String formatTargetSuggestion(String username, UUID uuid, String queryLower) {
        if (queryLower == null) {
            return null;
        }
        boolean hasName = username != null && !username.isBlank();
        if (hasName && (queryLower.isEmpty() || username.toLowerCase(Locale.ROOT).startsWith(queryLower))) {
            return StringArgumentType.escapeIfRequired(username);
        }
        if (uuid != null) {
            String uuidStr = uuid.toString().toLowerCase(Locale.ROOT);
            if (queryLower.isEmpty() || uuidStr.startsWith(queryLower)) {
                return uuidStr;
            }
        }
        return null;
    }

    /**
     * 根据前缀生成建议参数文本；用户名命中时使用 Brigadier 自动引号/转义规则，UUID 命中时返回小写 UUID。
     */
    static String formatSuggestedTarget(KnownPlayerDao.KnownPlayerEntry entry, String queryLower) {
        if (entry == null || queryLower == null || queryLower.isEmpty()) {
            return null;
        }
        return formatTargetSuggestion(entry.username(), entry.playerUuid(), queryLower);
    }

    /**
     * 统一解析玩家目标（优先按 UUID，否则按用户名）。
     */
    public static UUID resolvePlayerUuid(CommandSourceStack source, String target) {
        UUID playerUuid = tryParseUuid(target);
        if (playerUuid == null) {
            playerUuid = resolvePlayerUuidByUsername(source, target);
        }
        return playerUuid;
    }

    /**
     * 静默尝试将字符串解析为 UUID，不输出任何消息。
     */
    public static UUID tryParseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * 按用户名在已知玩家名单中解析玩家 UUID。未找到或存在重复用户名时向执行者输出提示。
     */
    public static UUID resolvePlayerUuidByUsername(CommandSourceStack source, String username) {
        if (username == null || username.isBlank()) {
            source.sendFailure(AuthTranslations.componentForSource(source, "auth.error.missing_username"));
            return null;
        }

        List<KnownPlayerDao.KnownPlayerEntry> entries = KnownPlayerService.findKnownPlayersByUsername(username);
        if (entries.isEmpty()) {
            source.sendFailure(
                    AuthTranslations.componentForSource(source, "auth.command.mode.player_not_found", username));
            return null;
        }

        if (entries.size() == 1) {
            return entries.get(0).playerUuid();
        }

        // 重复用户名：显示所有匹配项，要求使用 UUID
        Component[] details = entries.stream()
                .map(e -> {
                    String modeKey = "ONLINE".equals(e.loginMode()) ? "auth.login_mode.online"
                            : "auth.login_mode.offline";
                    String modeText = AuthTranslations.textForSource(source, modeKey);
                    return Component.literal(AuthTranslations.textForSource(
                            source, "auth.command.mode.entry_format",
                            e.playerUuid(), modeText));
                })
                .toArray(Component[]::new);
        source.sendFailure(
                AuthTranslations.componentForSource(source, "auth.command.mode.duplicate_username", username));
        for (Component detail : details) {
            source.sendFailure(detail);
        }
        return null;
    }
}
