package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.github.truscdo.mixauth.KnownPlayerService;
import io.github.truscdo.mixauth.compat.ProfileCompat;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import io.github.truscdo.mixauth.offline.OfflineAuthService;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * /auth 命令：管理员子命令 setpassword / remove 与玩家自助子命令 changepassword。
 */
public final class AuthCommands {
    private AuthCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> builder() {
        return Commands.literal("auth")
                .then(Commands.literal("changepassword")
                        .executes(context -> changeOwnOfflinePassword(context.getSource(), ""))
                        .then(Commands.argument("passwords", StringArgumentType.greedyString())
                                .executes(context -> changeOwnOfflinePassword(
                                        context.getSource(),
                                        StringArgumentType.getString(context, "passwords")))))
                .then(Commands.literal("setpassword")
                        .requires(PermissionCompat::isAdmin)
                        .executes(context -> CommandSupport.sendUsage(
                                context.getSource(), "auth.error.usage.setpassword"))
                        .then(Commands.argument("target", StringArgumentType.string())
                                .suggests(PlayerTargetResolver.KNOWN_PLAYERS)
                                .executes(context -> CommandSupport.sendUsage(
                                        context.getSource(), "auth.error.usage.setpassword"))
                                .then(Commands.argument("passwords", StringArgumentType.greedyString())
                                        .executes(context -> setOfflinePassword(
                                                context.getSource(),
                                                StringArgumentType.getString(context, "target"),
                                                StringArgumentType.getString(context, "passwords"))))))
                .then(Commands.literal("remove")
                        .requires(PermissionCompat::isAdmin)
                        .executes(context -> CommandSupport.sendUsage(
                                context.getSource(), "auth.error.usage.remove"))
                        .then(Commands.argument("target", StringArgumentType.string())
                                .suggests(PlayerTargetResolver.KNOWN_PLAYERS)
                                .executes(context -> removePlayer(
                                        context.getSource(),
                                        StringArgumentType.getString(context, "target")))))
                .then(AuthWhitelistCommand.builder());
    }

    /**
     * /auth changepassword：玩家自助修改自己的离线密码。
     * 校验顺序：先检查账号状态（是否已注册离线密码），再解析与校验密码，
     * 保证未注册玩家无论参数是否合法都优先看到“请先注册”的引导。
     */
    private static int changeOwnOfflinePassword(CommandSourceStack source, String rawPasswords) {
        ServerPlayer player = CommandSupport.getCommandPlayer(source);
        if (player == null) {
            return 0;
        }

        UUID playerUuid = ProfileCompat.uuid(player.getGameProfile());
        if (!OfflineAuthService.isOfflineRegistered(playerUuid)) {
            source.sendFailure(AuthTranslations.componentForSource(source, "auth.error.no_offline_password_register"));
            return 0;
        }

        String password = CommandSupport.parseAndValidatePasswordPair(source, rawPasswords,
                "auth.error.usage.changepassword");
        if (password == null) {
            return 0;
        }

        // BCrypt 哈希移到后台有界执行器，落库与清理回主线程执行。
        OfflineAuthService.hashOfflinePasswordAsync(password)
                .whenComplete((hash, throwable) -> CommandSupport.executeOnServerThread(source,
                        () -> completeChangePassword(source, playerUuid, hash, throwable)));
        return Command.SINGLE_SUCCESS;
    }

    private static void completeChangePassword(CommandSourceStack source, UUID playerUuid, String hash,
            Throwable throwable) {
        if (throwable != null) {
            source.sendFailure(AuthTranslations.componentForSource(source, "auth.error.server_busy"));
            return;
        }
        try {
            OfflineAuthService.saveOfflinePasswordHash(playerUuid, hash);
            OfflineAuthService.clearTrustedOfflineLogins(playerUuid);
            String language = AuthTranslations.resolveLanguage(source);
            source.sendSuccess(
                    () -> AuthTranslations.componentForSource(
                            source,
                            "auth.command.password_change.success",
                            OfflineAuthService.describeTrustedLoginWindow(language)),
                    false);
        } catch (RuntimeException runtimeException) {
            source.sendFailure(AuthTranslations.componentForSource(
                    source,
                    "auth.command.password_change.failure",
                    CommandSupport.describeCommandFailure(source, "changing an offline password", runtimeException)));
        }
    }

    /**
     * /auth setpassword：管理员为指定玩家设置离线密码。
     * 严格先完成密码拆段、一致性与策略校验，再解析目标玩家，防止漏写 target 时回显密码。
     */
    private static int setOfflinePassword(CommandSourceStack source, String target, String rawPasswords) {
        String password = CommandSupport.parseAndValidatePasswordPair(source, rawPasswords,
                "auth.error.usage.setpassword");
        if (password == null) {
            return 0;
        }

        UUID playerUuid = PlayerTargetResolver.resolvePlayerUuid(source, target);
        if (playerUuid == null) {
            return 0;
        }
        final UUID resolvedUuid = playerUuid;

        // BCrypt 哈希移到后台有界执行器，落库与清理回主线程执行。
        OfflineAuthService.hashOfflinePasswordAsync(password)
                .whenComplete((hash, throwable) -> CommandSupport.executeOnServerThread(source,
                        () -> completeSetPassword(source, resolvedUuid, hash, throwable)));
        return Command.SINGLE_SUCCESS;
    }

    private static void completeSetPassword(CommandSourceStack source, UUID resolvedUuid, String hash,
            Throwable throwable) {
        if (throwable != null) {
            source.sendFailure(AuthTranslations.componentForSource(source, "auth.error.server_busy"));
            return;
        }
        try {
            OfflineAuthService.saveOfflinePasswordHash(resolvedUuid, hash);
            OfflineAuthService.clearTrustedOfflineLogins(resolvedUuid);
            String language = AuthTranslations.resolveLanguage(source);
            source.sendSuccess(
                    () -> AuthTranslations.componentForSource(
                            source,
                            "auth.command.password_set.success",
                            resolvedUuid,
                            OfflineAuthService.describeTrustedLoginWindow(language)),
                    true);
        } catch (RuntimeException runtimeException) {
            source.sendFailure(AuthTranslations.componentForSource(
                    source,
                    "auth.command.password_set.failure",
                    CommandSupport.describeCommandFailure(source, "setting an offline password", runtimeException)));
        }
    }

    /**
     * /auth remove：管理员移除玩家的全部认证数据。
     */
    private static int removePlayer(CommandSourceStack source, String target) {
        UUID playerUuid = PlayerTargetResolver.resolvePlayerUuid(source, target);
        if (playerUuid == null) {
            return 0;
        }
        final UUID resolvedUuid = playerUuid;

        try {
            KnownPlayerService.removeAllPlayerData(resolvedUuid);
            source.sendSuccess(() -> AuthTranslations.componentForSource(
                    source,
                    "auth.command.remove.success",
                    target,
                    resolvedUuid), true);
            return Command.SINGLE_SUCCESS;
        } catch (RuntimeException runtimeException) {
            source.sendFailure(AuthTranslations.componentForSource(
                    source,
                    "auth.command.remove.failure",
                    CommandSupport.describeCommandFailure(source, "removing all player data", runtimeException)));
            return 0;
        }
    }
}
