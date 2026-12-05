package io.github.truscdo.mixauth.command;

import io.github.truscdo.mixauth.AuthLogger;
import io.github.truscdo.mixauth.AuthServerConfig;
import io.github.truscdo.mixauth.LogUtil;
import io.github.truscdo.mixauth.PasswordHasher;
import io.github.truscdo.mixauth.PasswordPolicyValidator;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.RejectedExecutionException;

/**
 * 各命令执行器共享的辅助方法。
 */
public final class CommandSupport {
    private static final AuthLogger LOGGER = LogUtil.getLogger(CommandSupport.class);

    private CommandSupport() {
    }

    /**
     * 获取命令执行者对应的玩家，非玩家执行时发送错误消息并返回 null。
     */
    public static ServerPlayer getCommandPlayer(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(AuthTranslations.componentForSource(source, "auth.error.player_only_command"));
            return null;
        }
        return player;
    }

    public static void disconnectPlayer(ServerPlayer player, Component reason) {
        player.connection.disconnect(reason);
    }

    /**
     * 在服务器主线程上执行操作（已在主线程则直接执行）。
     * 用于异步回调安全地触碰 Minecraft API / 发送消息。
     */
    public static void executeOnServerThread(CommandSourceStack source, Runnable action) {
        MinecraftServer server = source.getServer();
        try {
            if (server.isSameThread()) {
                action.run();
            } else {
                server.execute(action);
            }
        } catch (RejectedExecutionException rejectedExecutionException) {
            LOGGER.debug("Server executor rejected deferred auth action (server shutting down?)",
                    rejectedExecutionException);
        }
    }

    /**
     * 记录命令执行失败日志，并返回面向玩家的通用错误文案。
     */
    public static String describeCommandFailure(CommandSourceStack source, String operation,
            Throwable failure) {
        LOGGER.error("Auth command failed while {}", operation, failure);
        return AuthTranslations.textForSource(source, "auth.command.failure.internal");
    }

    /**
     * 解析玩家连接的远端 IP。
     */
    public static String resolveRemoteIp(ServerPlayer player) {
        SocketAddress remoteAddress = player.connection.getRemoteAddress();
        if (remoteAddress instanceof InetSocketAddress inetSocketAddress) {
            if (inetSocketAddress.getAddress() != null) {
                return inetSocketAddress.getAddress().getHostAddress();
            }
            return inetSocketAddress.getHostString();
        }

        return remoteAddress == null ? null : String.valueOf(remoteAddress);
    }

    /**
     * 向命令执行者发送用法错误提示并返回 0。
     */
    public static int sendUsage(CommandSourceStack source, String usageKey) {
        source.sendFailure(AuthTranslations.componentForSource(source, usageKey));
        return 0;
    }

    /**
     * 解析单密码命令参数（如 {@code /login}），失败时发送对应提示并返回 null。
     */
    public static String parseSinglePassword(CommandSourceStack source, String rawInput) {
        boolean allowUnicode = PasswordCommandParser.allowsUnicodeForLogin(AuthServerConfig.unicodePasswordPolicy());
        PasswordCommandParser.SingleResult result = PasswordCommandParser.parseSingle(rawInput, allowUnicode);
        if (result instanceof PasswordCommandParser.SingleResult.Success success) {
            return success.password();
        }
        PasswordCommandParser.FailureReason reason = ((PasswordCommandParser.SingleResult.Failure) result).reason();
        String messageKey = switch (reason) {
            case EMPTY -> "auth.error.password_blank";
            case ILLEGAL_CHARACTER -> "auth.error.password_illegal_characters";
            case NON_ASCII_NOT_ALLOWED -> "auth.error.password_ascii_only";
            case INVALID_SEGMENT_COUNT -> "auth.error.usage.login";
        };
        source.sendFailure(AuthTranslations.componentForSource(source, messageKey));
        return null;
    }

    /**
     * 解析并校验双密码命令参数（一致性和密码策略），失败时发送对应提示并返回 null。
     */
    public static String parseAndValidatePasswordPair(CommandSourceStack source, String rawInput, String usageKey) {
        boolean allowUnicode = PasswordCommandParser
                .allowsUnicodeForNewPassword(AuthServerConfig.unicodePasswordPolicy());
        PasswordCommandParser.PairResult result = PasswordCommandParser.parsePair(rawInput, allowUnicode);
        if (result instanceof PasswordCommandParser.PairResult.Failure failure) {
            String messageKey = switch (failure.reason()) {
                case ILLEGAL_CHARACTER -> "auth.error.password_illegal_characters";
                case NON_ASCII_NOT_ALLOWED -> "auth.error.password_ascii_only";
                case EMPTY, INVALID_SEGMENT_COUNT -> usageKey;
            };
            source.sendFailure(AuthTranslations.componentForSource(source, messageKey));
            return null;
        }
        PasswordCommandParser.PairResult.Success success = (PasswordCommandParser.PairResult.Success) result;
        if (!validatePasswordPair(source, success.password(), success.confirmPassword())) {
            return null;
        }
        return success.password();
    }

    /**
     * 校验两次输入的密码一致且满足密码策略，失败时向执行者输出错误消息。
     */
    public static boolean validatePasswordPair(CommandSourceStack source, String password, String confirmPassword) {
        if (!password.equals(confirmPassword)) {
            source.sendFailure(AuthTranslations.componentForSource(source, "auth.error.password_mismatch"));
            return false;
        }

        PasswordPolicyValidator.ValidationResult policyResult = PasswordPolicyValidator.validate(password);
        if (!policyResult.valid()) {
            for (PasswordPolicyValidator.Error error : policyResult.errors()) {
                source.sendFailure(switch (error) {
                    case TOO_SHORT -> AuthTranslations.componentForSource(
                            source, "auth.error.password_policy.too_short", AuthServerConfig.minPasswordLength());
                    case TOO_LONG -> AuthTranslations.componentForSource(
                            source, "auth.error.password_policy.too_long", AuthServerConfig.maxPasswordLength());
                    case TOO_MANY_BYTES -> AuthTranslations.componentForSource(
                            source, "auth.error.password_policy.too_many_bytes", PasswordHasher.MAX_INPUT_BYTES);
                    case BLACKLISTED -> AuthTranslations.componentForSource(
                            source, "auth.error.password_policy.blacklisted");
                });
            }
            return false;
        }

        return true;
    }
}
