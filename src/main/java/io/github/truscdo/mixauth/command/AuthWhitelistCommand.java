package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import io.github.truscdo.mixauth.command.AuthWhitelistService.FeedbackSink;
import io.github.truscdo.mixauth.command.AuthWhitelistService.WhitelistBackend;
import io.github.truscdo.mixauth.compat.WhitelistCompat;
import io.github.truscdo.mixauth.compat.WhitelistEntry;
import io.github.truscdo.mixauth.localization.AuthLocalizedText;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import io.github.truscdo.mixauth.validation.MojangClient;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

/**
 * `/auth whitelist` 管理员子命令树与 Brigadier Tab 补全定义。
 */
public final class AuthWhitelistCommand {
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_MODES = (context, builder) -> {
        String remaining = builder.getRemainingLowerCase();
        for (WhitelistMode mode : WhitelistMode.values()) {
            if (mode.name().toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(mode.name());
            }
        }
        return builder.buildFuture();
    };

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_TARGETS_BY_MODE = (context, builder) -> {
        String rawMode;
        try {
            rawMode = StringArgumentType.getString(context, "mode");
        } catch (IllegalArgumentException ignored) {
            return Suggestions.empty();
        }
        WhitelistMode mode = WhitelistMode.parse(rawMode);
        if (mode == null) {
            return Suggestions.empty();
        }

        CommandSourceStack source = context.getSource();
        List<WhitelistEntry> entries = AuthWhitelistService.entriesByMode(
                WhitelistCompat.entries(source.getServer()), mode);
        collectModeTargetSuggestions(
                entries,
                mode,
                builder.getRemaining(),
                (suggestion, tooltip) -> builder.suggest(suggestion, Component.literal(tooltip)));
        return builder.buildFuture();
    };

    static void collectModeTargetSuggestions(
            List<WhitelistEntry> entries,
            WhitelistMode mode,
            String remaining,
            BiConsumer<String, String> suggestionConsumer) {
        if (entries == null || mode == null || suggestionConsumer == null) {
            return;
        }
        // 复用 PlayerTargetResolver 的引号剥离与名称/UUID 补全规则；白名单规模较小，允许空前缀全量补全。
        String queryLower = PlayerTargetResolver.stripLeadingQuoteLower(remaining);
        for (WhitelistEntry entry : entries) {
            if (entry == null || entry.uuid() == null) {
                continue;
            }
            String suggestion = PlayerTargetResolver.formatTargetSuggestion(entry.name(), entry.uuid(), queryLower);
            if (suggestion != null) {
                String rawName = entry.name();
                String displayName = (rawName == null || rawName.isBlank()) ? "<unknown>" : rawName;
                suggestionConsumer.accept(suggestion, displayName + " [" + mode.name() + "] (" + entry.uuid() + ")");
            }
        }
    }

    private AuthWhitelistCommand() {
    }

    /** 构建 `/auth whitelist` 子命令树（所有子节点统一限制管理员权限）。 */
    public static LiteralArgumentBuilder<CommandSourceStack> builder() {
        return Commands.literal("whitelist")
                .requires(PermissionCompat::isAdmin)
                .executes(context -> CommandSupport.sendUsage(
                        context.getSource(), "auth.error.usage.whitelist"))
                .then(Commands.literal("add")
                        .executes(context -> CommandSupport.sendUsage(
                                context.getSource(), "auth.error.usage.whitelist.add"))
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .suggests(SUGGEST_MODES)
                                .executes(context -> CommandSupport.sendUsage(
                                        context.getSource(), "auth.error.usage.whitelist.add"))
                                .then(Commands.argument("player", StringArgumentType.string())
                                        .executes(context -> executeAdd(
                                                context.getSource(),
                                                StringArgumentType.getString(context, "mode"),
                                                StringArgumentType.getString(context, "player"))))))
                .then(Commands.literal("remove")
                        .executes(context -> CommandSupport.sendUsage(
                                context.getSource(), "auth.error.usage.whitelist.remove"))
                        .then(Commands.argument("mode", StringArgumentType.word())
                                .suggests(SUGGEST_MODES)
                                .executes(context -> CommandSupport.sendUsage(
                                        context.getSource(), "auth.error.usage.whitelist.remove"))
                                .then(Commands.argument("target", StringArgumentType.string())
                                        .suggests(SUGGEST_TARGETS_BY_MODE)
                                        .executes(context -> executeRemove(
                                                context.getSource(),
                                                StringArgumentType.getString(context, "mode"),
                                                StringArgumentType.getString(context, "target"))))))
                .then(Commands.literal("list")
                        .executes(context -> executeList(context.getSource())));
    }

    private static int executeAdd(CommandSourceStack source, String rawMode, String playerName) {
        WhitelistMode mode = WhitelistMode.parse(rawMode);
        return AuthWhitelistService.add(
                WhitelistBackend.forServer(source),
                mode,
                rawMode,
                playerName,
                MojangClient::asyncLookupProfileByName,
                action -> CommandSupport.executeOnServerThread(source, action),
                feedbackFor(source));
    }

    private static int executeRemove(CommandSourceStack source, String rawMode, String target) {
        WhitelistMode mode = WhitelistMode.parse(rawMode);
        return AuthWhitelistService.remove(
                WhitelistBackend.forServer(source),
                mode,
                rawMode,
                target,
                MojangClient::asyncLookupProfileByName,
                action -> CommandSupport.executeOnServerThread(source, action),
                feedbackFor(source));
    }

    private static int executeList(CommandSourceStack source) {
        return AuthWhitelistService.list(
                WhitelistBackend.forServer(source),
                feedbackFor(source));
    }

    private static FeedbackSink feedbackFor(CommandSourceStack source) {
        return new FeedbackSink() {
            @Override
            public void sendSuccess(boolean broadcastToOps, String key, Object... args) {
                source.sendSuccess(() -> AuthTranslations.componentForSource(source, key, args), broadcastToOps);
            }

            @Override
            public void sendFailure(String key, Object... args) {
                source.sendFailure(AuthTranslations.componentForSource(source, key, args));
            }

            @Override
            public String renderLocalizedText(AuthLocalizedText text) {
                if (text == null || text.isMissing()) {
                    return AuthTranslations.textForSource(
                            source, "auth.validation.reason.mojang_api_unavailable");
                }
                return AuthTranslations.textForSource(source, text.translationKey(), text.args());
            }

            @Override
            public String localizedMode(WhitelistMode mode) {
                return AuthTranslations.textForSource(source, mode.localizationKey()) + " (" + mode.name() + ")";
            }

            @Override
            public String describeThrowable(String operation, Throwable error) {
                return CommandSupport.describeCommandFailure(source, operation, error);
            }
        };
    }
}

