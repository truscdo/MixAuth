package io.github.truscdo.mixauth.mixin;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.AuthServerConfig;
import io.github.truscdo.mixauth.KnownPlayerService;
import io.github.truscdo.mixauth.LogUtil;
import io.github.truscdo.mixauth.compat.ProfileCompat;
import io.github.truscdo.mixauth.db.OfflineClientAliasDao;
import io.github.truscdo.mixauth.localization.AuthLocalizedText;
import io.github.truscdo.mixauth.localization.AuthTranslations;
import io.github.truscdo.mixauth.login.LoginContexts;
import io.github.truscdo.mixauth.login.LoginHandoffService;
import io.github.truscdo.mixauth.login.LoginRequestIdentity;
import io.github.truscdo.mixauth.offline.OfflineAuthService;
import io.github.truscdo.mixauth.offline.PlayerIdentityService;
import io.github.truscdo.mixauth.online.OnlineAuthService;
import io.github.truscdo.mixauth.validation.MojangClient;
import io.github.truscdo.mixauth.validation.MojangClient.HasJoinedResult;
import io.github.truscdo.mixauth.validation.MojangClient.PreLoginCheckResult;
import io.github.truscdo.mixauth.validation.OfflineModeDetector;
import io.github.truscdo.mixauth.validation.OnlineHandshakeValidationService;
import io.github.truscdo.mixauth.validation.OnlineHandshakeValidationService.ValidationResult;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.login.ClientboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundKeyPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.util.CryptException;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

@Mixin(ServerLoginPacketListenerImpl.class)
abstract class ServerLoginPacketListenerImplMixin {
    @Unique
    private static final Logger AUTH_LOGGER = LogUtil.getLogger();
    @Unique
    private volatile boolean auth$disconnected;
    @Unique
    private final AtomicBoolean auth$helloReceived = new AtomicBoolean(false);
    @Unique
    private final AtomicBoolean auth$keyReceived = new AtomicBoolean(false);

    @Shadow
    @Final
    Connection connection;

    @Shadow
    @Final
    private MinecraftServer server;

    @Shadow
    private String requestedUsername;

    @Shadow
    @Final
    private String serverId;

    @Shadow
    public abstract void disconnect(Component reason);

    @Invoker("startClientVerification")
    abstract void auth$startClientVerification(GameProfile profile);

    @Inject(method = "handleHello", at = @At("HEAD"), cancellable = true)
    private void auth$interceptHello(ServerboundHelloPacket packet, CallbackInfo callbackInfo) {
        if (!OnlineHandshakeValidationService.shouldIntercept(this.server)) {
            return;
        }

        callbackInfo.cancel();
        if (auth$isConnectionClosed()) {
            return;
        }

        if (!this.auth$helloReceived.compareAndSet(false, true)) {
            AUTH_LOGGER.warn("Duplicate Login Start packet from {} (existing user={}), disconnecting",
                    this.connection.getRemoteAddress(), this.requestedUsername);
            this.disconnect(Component.translatable("multiplayer.disconnect.invalid_packet"));
            return;
        }

        String username = packet.name();
        UUID clientUuid = packet.profileId();
        if (clientUuid == null || !PlayerIdentityService.isAllowedUsername(username)) {
            AUTH_LOGGER.warn("Invalid Login Start identity from {}: usernameLength={}, clientUuid={}",
                    this.connection.getRemoteAddress(),
                    username == null ? -1 : username.length(),
                    clientUuid);
            this.disconnect(AuthTranslations.componentForConfiguredLanguage(
                    "auth.validation.reason.missing_username"));
            return;
        }

        LoginRequestIdentity identity;
        try {
            // 一个 Login Start 只创建一次 canonical profile 与不可变身份快照，所有下游路径复用它。
            GameProfile canonicalOfflineProfile = PlayerIdentityService.createOfflineProfile(username);
            identity = LoginRequestIdentity.create(username, clientUuid, canonicalOfflineProfile);
        } catch (RuntimeException runtimeException) {
            AUTH_LOGGER.warn("Failed to create canonical offline profile for {}", username, runtimeException);
            this.disconnect(AuthTranslations.componentForConfiguredLanguage(
                    "auth.validation.reason.mojang_data_error"));
            return;
        }

        this.requestedUsername = identity.username();

        // 1. 只查询 clientUuid 对应的完整 known_players 记录。
        var knownPlayer = KnownPlayerService.findKnownPlayer(identity.requestedProfileId());
        if (knownPlayer != null) {
            OnlineAuthService.LoginMode knownMode = OnlineAuthService.LoginMode.valueOf(knownPlayer.loginMode());
            AUTH_LOGGER.info("Known player {} routed by client UUID login mode: {}", identity.username(), knownMode);
            if (knownMode == OnlineAuthService.LoginMode.ONLINE) {
                // ONLINE 优先级最高；后续握手/hasJoined 失败时只拒绝，不降级。
                auth$beginOnlineHandshake(identity, packet);
                return;
            }
            if (identity.requestedProfileId().equals(identity.canonicalOfflineUuid())) {
                auth$enterOfflineGate(identity);
                return;
            }
        }

        // 2. 查询精确的 canonicalOfflineUuid + clientUuid alias。
        OfflineClientAliasDao.OfflineClientAliasEntry alias = KnownPlayerService.findOfflineClientAlias(
                identity.canonicalOfflineUuid(), identity.requestedProfileId());
        if (alias != null && identity.username().equalsIgnoreCase(alias.username())) {
            AUTH_LOGGER.info("Offline player {} routed by client UUID alias", identity.username());
            auth$enterOfflineGate(identity);
            return;
        }

        // 3. 离线模式 UUID 本地检测：已确认的离线 UUID 跳过 Mojang API。
        OfflineModeDetector.CheckResult detection = OfflineModeDetector.check(
                identity.username(), identity.requestedProfileId());
        if (detection.isConfirmed()) {
            AUTH_LOGGER.info("Offline UUID confirmed locally for {} ({}), skipping Mojang pre-check",
                    identity.username(), detection.type());
            auth$enterOfflineGate(identity);
            return;
        }

        // 4. 未知身份执行 Mojang 预检查；API 异常由回调路径直接拒绝。
        MojangClient.asyncPreLoginCheck(identity.username(), identity.requestedProfileId())
                .whenComplete((result, throwable) -> auth$executeOnServer(identity.username(), () -> {
                    if (auth$isConnectionClosed()) {
                        AUTH_LOGGER.debug("auth precheck result ignored — client already disconnected");
                        return;
                    }

                    if (throwable != null) {
                        AUTH_LOGGER.warn("auth precheck rejected for {}: {}",
                                identity.username(), throwable.toString());
                        auth$disconnectBeforeHandshake(
                                AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"));
                        return;
                    }

                    switch (result) {
                        case PreLoginCheckResult.Online r -> auth$beginOnlineHandshake(identity, packet);
                        case PreLoginCheckResult.RateLimitedFallback r -> {
                            AUTH_LOGGER.info(
                                    "Mojang profile lookup rate limited; routing {} to online handshake via offline-UUID classification fallback",
                                    identity.username());
                            auth$beginOnlineHandshake(identity, packet);
                        }
                        case PreLoginCheckResult.Offline r -> {
                            AUTH_LOGGER.info("auth precheck routing {} to offline login", identity.username());
                            auth$enterOfflineGate(identity);
                        }
                        case PreLoginCheckResult.Disconnect r -> {
                            AUTH_LOGGER.warn("auth precheck disconnect for {}: {}", identity.username(), r.reason());
                            auth$disconnectBeforeHandshake(r.reason());
                        }
                    }
                }));
    }

    @Inject(method = "handleKey", at = @At("HEAD"), cancellable = true)
    private void auth$interceptKey(ServerboundKeyPacket packet, CallbackInfo callbackInfo) {
        // 正版服：vanilla 全程自管，必须放行，否则会破坏 vanilla 在线验证
        if (!OnlineHandshakeValidationService.shouldIntercept(this.server)) {
            return;
        }

        // 离线服：key 包一律由本 Mod 接管，vanilla handleKey 永不执行
        callbackInfo.cancel();
        if (auth$isConnectionClosed()) {
            return;
        }

        if (!this.auth$keyReceived.compareAndSet(false, true)) {
            OnlineHandshakeValidationService.clear(this.connection);
            AUTH_LOGGER.warn("Duplicate key packet from {} ({}), disconnecting",
                    this.requestedUsername, this.connection.getRemoteAddress());
            this.disconnect(Component.translatable("multiplayer.disconnect.invalid_packet"));
            return;
        }

        try {
            ValidationResult validationResult = OnlineHandshakeValidationService.handleKey(this.connection, packet);
            if (validationResult.status() == ValidationResult.Status.MISSING_PENDING) {
                AUTH_LOGGER.warn("auth unexpected key packet from {}, no pending handshake", this.requestedUsername);
                this.disconnect(Component.translatable("multiplayer.disconnect.invalid_packet"));
                return;
            }
            if (!validationResult.ready()) {
                AUTH_LOGGER.warn("auth key validation failed for {}: {}",
                        validationResult.username(), auth$failureText(validationResult.failureReason()));
                this.disconnect(AuthTranslations.componentForConfiguredLanguage(
                        "auth.validation.failed_with_reason",
                        auth$failureText(validationResult.failureReason())));
                return;
            }

            OnlineHandshakeValidationService.requestHasJoined(validationResult)
                    .whenComplete((result, throwable) -> auth$executeOnServer(
                            validationResult.username(),
                            () -> auth$finishValidation(validationResult, result, throwable)));
        } catch (CryptException cryptException) {
            OnlineHandshakeValidationService.clear(this.connection);
            AUTH_LOGGER.error("Failed to process online authentication key response", cryptException);
            this.disconnect(AuthTranslations
                    .componentForConfiguredLanguage("auth.validation.reason.client_verification_failed"));
        } catch (RuntimeException runtimeException) {
            OnlineHandshakeValidationService.clear(this.connection);
            AUTH_LOGGER.error("Unexpected failure while processing online authentication key response",
                    runtimeException);
            this.disconnect(
                    AuthTranslations.componentForConfiguredLanguage("auth.validation.reason.server_internal_error"));
        }
    }

    @Inject(method = "disconnect", at = @At("HEAD"))
    private void auth$markDisconnectedOnDisconnect(Component reason, CallbackInfo callbackInfo) {
        if (!OnlineHandshakeValidationService.shouldIntercept(this.server)) {
            return;
        }
        auth$markDisconnectedAndCleanup();
    }

    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void auth$cleanupOnDisconnect(DisconnectionDetails details, CallbackInfo callbackInfo) {
        auth$markDisconnectedAndCleanup();
    }

    @Unique
    private void auth$markDisconnectedAndCleanup() {
        this.auth$disconnected = true;
        OnlineHandshakeValidationService.clear(this.connection);
        LoginContexts.clear(this.connection);
    }

    @Unique
    private boolean auth$isConnectionClosed() {
        return this.auth$disconnected || !this.connection.isConnected();
    }

    @Unique
    private void auth$executeOnServer(String username, Runnable task) {
        try {
            this.server.execute(task);
        } catch (RejectedExecutionException rejectedExecutionException) {
            OnlineHandshakeValidationService.clear(this.connection);
            AUTH_LOGGER.debug("Server executor rejected async login callback for {} (server shutting down?)",
                    username);
        }
    }

    @Unique
    private void auth$finishValidation(ValidationResult validationResult, HasJoinedResult result, Throwable throwable) {
        OnlineHandshakeValidationService.clear(this.connection);

        if (auth$isConnectionClosed()) {
            AUTH_LOGGER.debug("auth finishValidation skipped — client already disconnected");
            return;
        }

        if (throwable != null) {
            AUTH_LOGGER.error("Online authentication request completed exceptionally", throwable);
            auth$disconnectAfterOnlineValidationFailure(
                    validationResult.username(),
                    AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"));
            return;
        }

        if (result == null) {
            auth$disconnectAfterOnlineValidationFailure(
                    validationResult.username(),
                    AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"));
            return;
        }

        if (result.success()) {
            GameProfile profile = result.profile();
            if (profile == null) {
                auth$disconnectAfterOnlineValidationFailure(
                        result.username(),
                        AuthLocalizedText.of("auth.validation.reason.mojang_data_error"));
                return;
            }

            AUTH_LOGGER.info("auth validation continuing online login for {}", ProfileCompat.name(profile));
            if (!auth$completeLoginHandoff(
                    OnlineAuthService.LoginMode.ONLINE,
                    validationResult.profileId(),
                    profile)) {
                return;
            }
            this.auth$startClientVerification(profile);
            return;
        }

        auth$disconnectAfterOnlineValidationFailure(result.username(), result.failureReason());
    }

    @Unique
    private void auth$enterOfflineGate(LoginRequestIdentity identity) {
        if (auth$isConnectionClosed()) {
            AUTH_LOGGER.debug("auth OfflineGate skipped — client already disconnected");
            return;
        }

        GameProfile canonicalOfflineProfile = identity.canonicalOfflineProfile();
        UUID canonicalOfflineUuid = identity.canonicalOfflineUuid();
        long remainingBlockedMillis = OfflineAuthService.getOfflineLoginBlockRemainingMillis(canonicalOfflineUuid);
        if (remainingBlockedMillis > 0L) {
            AUTH_LOGGER.info("OfflineGate rejected temporarily blocked player {}", identity.username());
            this.disconnect(AuthTranslations.componentForConfiguredLanguage(
                    "auth.error.offline_temporarily_blocked",
                    OfflineAuthService.formatDuration(AuthServerConfig.defaultLanguage(), remainingBlockedMillis)));
            return;
        }

        AUTH_LOGGER.info("auth OfflineGate accepted {}", identity.username());
        if (!auth$completeLoginHandoff(
                OnlineAuthService.LoginMode.OFFLINE,
                identity.requestedProfileId(),
                canonicalOfflineProfile)) {
            return;
        }
        this.auth$startClientVerification(canonicalOfflineProfile);
    }

    @Unique
    private boolean auth$completeLoginHandoff(
            OnlineAuthService.LoginMode mode,
            UUID requestedProfileId,
            GameProfile authenticatedProfile) {
        try {
            boolean published = mode == OnlineAuthService.LoginMode.ONLINE
                    ? LoginHandoffService.completeOnlineLogin(
                            this.connection, requestedProfileId, authenticatedProfile)
                    : LoginHandoffService.completeOfflineLogin(
                            this.connection, requestedProfileId, authenticatedProfile);
            if (published) {
                return true;
            }
            AUTH_LOGGER.error(
                    "Refused duplicate login context for {} from {}",
                    ProfileCompat.name(authenticatedProfile),
                    this.connection.getRemoteAddress());
        } catch (RuntimeException runtimeException) {
            AUTH_LOGGER.error(
                    "Failed to complete login handoff for {} from {}",
                    ProfileCompat.name(authenticatedProfile),
                    this.connection.getRemoteAddress(),
                    runtimeException);
        }
        this.disconnect(AuthTranslations.componentForConfiguredLanguage(
                "auth.validation.reason.server_internal_error"));
        return false;
    }

    @Unique
    private void auth$disconnectAfterOnlineValidationFailure(String username, AuthLocalizedText failureReason) {
        String suffix = auth$failureText(failureReason);
        AUTH_LOGGER.warn(
                "auth validation failed after online handshake for {}. Disconnecting client instead of offline fallback: {}",
                username, suffix);
        auth$disconnectBeforeHandshake(suffix);
    }

    @Unique
    private void auth$beginOnlineHandshake(LoginRequestIdentity identity, ServerboundHelloPacket packet) {
        // 密钥对由后台预生成/生成，绝不阻塞主线程；报文就绪后再回主线程发送。
        OnlineHandshakeValidationService.beginValidationAsync(this.connection, packet, this.serverId)
                .whenComplete(
                        (helloPacket, throwable) -> this.auth$scheduleDeferredHello(identity, helloPacket, throwable));
    }

    @Unique
    private void auth$scheduleDeferredHello(
            LoginRequestIdentity identity,
            ClientboundHelloPacket helloPacket,
            Throwable throwable) {
        auth$executeOnServer(identity.username(), () -> {
            if (auth$isConnectionClosed()) {
                OnlineHandshakeValidationService.clear(this.connection);
                AUTH_LOGGER.debug("auth deferred online handshake skipped — client already disconnected");
                return;
            }
            if (throwable != null) {
                Throwable cause = throwable instanceof CompletionException completionException
                        && completionException.getCause() != null
                                ? completionException.getCause()
                                : throwable;
                AUTH_LOGGER.error("Failed to start online authentication handshake for {}", identity.username(), cause);
                this.disconnect(AuthTranslations.componentForConfiguredLanguage(
                        "auth.validation.reason.server_internal_error"));
                return;
            }
            this.connection.send(helloPacket);
        });
    }

    @Unique
    private void auth$disconnectBeforeHandshake(AuthLocalizedText failureReason) {
        auth$disconnectBeforeHandshake(auth$failureText(failureReason));
    }

    @Unique
    private void auth$disconnectBeforeHandshake(String failureReason) {
        this.disconnect(
                AuthTranslations.componentForConfiguredLanguage("auth.validation.failed_with_reason", failureReason));
    }

    @Unique
    private static String auth$failureText(AuthLocalizedText failureReason) {
        if (failureReason == null || failureReason.isMissing()) {
            return AuthTranslations.textForConfiguredLanguage("auth.validation.reason.server_internal_error");
        }

        return failureReason.textForConfiguredLanguage();
    }

}
