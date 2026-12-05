package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import io.github.truscdo.mixauth.LogUtil;
import io.github.truscdo.mixauth.compat.ProfileCompat;
import io.github.truscdo.mixauth.offline.OfflineAuthService;
import io.github.truscdo.mixauth.offline.OfflineAuthSessionService;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * /register 命令：为待认证玩家设置离线密码。
 */
public final class RegisterCommand {
    private RegisterCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> builder() {
        return Commands.literal("register")
                .executes(context -> execute(context.getSource(), ""))
                .then(Commands.argument("passwords", StringArgumentType.greedyString())
                        .executes(context -> execute(
                                context.getSource(),
                                StringArgumentType.getString(context, "passwords"))));
    }

    /**
     * 校验顺序：先解析与校验密码格式（拆段、非法字符、一致性、策略），再检查账号/待认证阶段状态。
     * /register 面向未注册玩家，格式引导优先；格式合法后，已注册或处于 LOGIN 阶段的玩家才会收到状态提示。
     */
    private static int execute(CommandSourceStack source, String rawPasswords) {
        ServerPlayer player = CommandSupport.getCommandPlayer(source);
        if (player == null) {
            return 0;
        }

        String password = CommandSupport.parseAndValidatePasswordPair(source, rawPasswords,
                "auth.error.usage.register");
        if (password == null) {
            return 0;
        }

        UUID playerUuid = ProfileCompat.uuid(player.getGameProfile());
        OfflineAuthSessionService.PendingOfflineAuth pendingOfflineAuth = OfflineAuthSessionService
                .getPendingAuth(player);

        if (pendingOfflineAuth == null) {
            if (OfflineAuthService.isOfflineRegistered(playerUuid)) {
                source.sendFailure(
                        AuthTranslations.componentForSource(source, "auth.error.account_already_has_offline_password"));
                return 0;
            }
        } else if (pendingOfflineAuth.stage() != OfflineAuthSessionService.OfflineAuthStage.REGISTER) {
            source.sendFailure(
                    AuthTranslations.componentForSource(source, "auth.error.account_already_registered_login"));
            OfflineAuthSessionService.sendAuthPrompt(player, pendingOfflineAuth.stage());
            return 0;
        }

        // BCrypt 哈希移到后台有界执行器：主线程只提交任务，落库与状态变更回主线程执行。
        OfflineAuthService.hashOfflinePasswordAsync(password)
                .whenComplete((hash, throwable) -> CommandSupport.executeOnServerThread(source,
                        () -> completeRegister(source, player, playerUuid, pendingOfflineAuth, hash, throwable)));
        return Command.SINGLE_SUCCESS;
    }

    /**
     * 注册结果回主线程处理（异步哈希完成后由 server.execute 调度到主线程）。
     * 异步期间玩家可能已登出/状态已变，先校验 pending 仍是同一实例。
     */
    private static void completeRegister(CommandSourceStack source, ServerPlayer player, UUID playerUuid,
            OfflineAuthSessionService.PendingOfflineAuth pendingOfflineAuth, String hash, Throwable throwable) {
        if (pendingOfflineAuth != null && OfflineAuthSessionService.getPendingAuth(player) != pendingOfflineAuth) {
            return;
        }
        if (throwable != null) {
            source.sendFailure(AuthTranslations.componentForSource(source, "auth.error.server_busy"));
            return;
        }
        try {
            OfflineAuthService.insertOfflinePasswordHash(playerUuid, hash);
            if (pendingOfflineAuth != null) {
                OfflineAuthService.recordTrustedOfflineLogin(playerUuid, CommandSupport.resolveRemoteIp(player));
                OfflineAuthSessionService.completeAuthentication(player, "auth.message.register_success_auto_login");
                LogUtil.auditLogin(ProfileCompat.name(player.getGameProfile()), "mode=OFFLINE, method=register");
            } else {
                source.sendSuccess(
                        () -> AuthTranslations.componentForSource(source, "auth.command.password_create.success"),
                        false);
            }
        } catch (RuntimeException runtimeException) {
            source.sendFailure(AuthTranslations.componentForSource(
                    source,
                    "auth.command.password_create.failure",
                    CommandSupport.describeCommandFailure(source, "creating an offline password", runtimeException)));
        }
    }
}
