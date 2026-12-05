package io.github.truscdo.mixauth.command;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.LogUtil;
import io.github.truscdo.mixauth.compat.ProfileCompat;
import io.github.truscdo.mixauth.compat.WhitelistCompat;
import io.github.truscdo.mixauth.compat.WhitelistEntry;
import io.github.truscdo.mixauth.localization.AuthLocalizedText;
import io.github.truscdo.mixauth.offline.PlayerIdentityService;
import io.github.truscdo.mixauth.offline.UsernameFilter;
import io.github.truscdo.mixauth.validation.MojangClient.ProfileLookupResult;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import io.github.truscdo.mixauth.AuthLogger;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * `/auth whitelist` 命令业务逻辑层。
 *
 * <p>
 * 完全独立于项目数据库（不调用 {@code AuthStore}、{@code KnownPlayerService}、
 * {@code PlayerTargetResolver}），仅通过 {@link WhitelistBackend} 操作原版白名单与按需查询 Mojang API；
 * 移除成功后会按原版语义调用 {@code kickUnlistedPlayers}（是否真正踢人由服务端
 * {@code enforce-whitelist} 与白名单开关决定）。
 */
public final class AuthWhitelistService {
    private static final AuthLogger LOGGER = LogUtil.getLogger(AuthWhitelistService.class);

    private static final Comparator<WhitelistEntry> ENTRY_ORDER = Comparator
            .comparing((WhitelistEntry entry) -> entry.name() == null
                    ? ""
                    : entry.name().toLowerCase(Locale.ROOT))
            .thenComparing(WhitelistEntry::uuid);

    private AuthWhitelistService() {
    }

    /** 白名单存储后端抽象，隔离 Minecraft 运行时便于纯单元测试。 */
    interface WhitelistBackend {
        List<WhitelistEntry> entries();

        boolean addEntry(UUID uuid, String name);

        Optional<WhitelistEntry> removeByUuid(UUID uuid);

        /** 按原版 {@code /whitelist remove} 的语义踢出当前不在白名单中的在线玩家（是否生效由服务端配置决定）。 */
        void kickUnlistedPlayers();

        static WhitelistBackend forServer(CommandSourceStack source) {
            Objects.requireNonNull(source, "source");
            MinecraftServer server = Objects.requireNonNull(source.getServer(), "server");
            return new WhitelistBackend() {
                @Override
                public List<WhitelistEntry> entries() {
                    return WhitelistCompat.entries(server);
                }

                @Override
                public boolean addEntry(UUID uuid, String name) {
                    return WhitelistCompat.addEntry(server, uuid, name);
                }

                @Override
                public Optional<WhitelistEntry> removeByUuid(UUID uuid) {
                    return WhitelistCompat.removeByUuid(server, uuid);
                }

                @Override
                public void kickUnlistedPlayers() {
                    WhitelistCompat.kickUnlistedPlayers(server, source);
                }
            };
        }
    }

    /** 命令反馈接收端抽象，用于解耦服务端 {@code CommandSourceStack} 与单元测试。 */
    interface FeedbackSink {
        void sendSuccess(boolean broadcastToOps, String key, Object... args);

        void sendFailure(String key, Object... args);

        String renderLocalizedText(AuthLocalizedText text);

        String localizedMode(WhitelistMode mode);

        default String describeThrowable(String operation, Throwable error) {
            Throwable unwrapped = unwrapCompletion(error);
            String message = unwrapped.getMessage();
            return message != null && !message.isBlank()
                    ? operation + ": " + message
                    : operation + ": " + unwrapped.getClass().getSimpleName();
        }
    }

    /**
     * 按标准离线 UUID 规则判定白名单条目身份模式（无数据库依赖）。
     */
    public static WhitelistMode classify(WhitelistEntry entry) {
        if (entry == null || entry.uuid() == null) {
            return WhitelistMode.ONLINE;
        }
        String name = entry.name();
        if (name == null || name.isBlank()) {
            return WhitelistMode.ONLINE;
        }
        UUID offlineUuid = PlayerIdentityService.resolvePlayerUuid(name);
        return entry.uuid().equals(offlineUuid) ? WhitelistMode.OFFLINE : WhitelistMode.ONLINE;
    }

    /** 在条目集合中按 UUID 精确查找。 */
    static Optional<WhitelistEntry> findByUuid(List<WhitelistEntry> entries, UUID uuid) {
        if (entries == null || uuid == null) {
            return Optional.empty();
        }
        for (WhitelistEntry entry : entries) {
            if (entry != null && uuid.equals(entry.uuid())) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /** 筛选属于指定模式的白名单条目，并按名称与 UUID 稳定排序。 */
    static List<WhitelistEntry> entriesByMode(List<WhitelistEntry> entries, WhitelistMode mode) {
        if (entries == null || mode == null) {
            return List.of();
        }
        return entries.stream()
                .filter(entry -> entry != null && entry.uuid() != null && classify(entry) == mode)
                .sorted(ENTRY_ORDER)
                .toList();
    }

    /**
     * 解析标准 UUID 字符串；格式不合法时返回 {@code null}（不调用数据库相关的 {@code PlayerTargetResolver}）。
     */
    static UUID tryParseUuid(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() != 36) {
            return null;
        }
        try {
            return UUID.fromString(trimmed);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    static int add(
            WhitelistBackend backend,
            WhitelistMode mode,
            String rawMode,
            String playerName,
            Function<String, CompletableFuture<ProfileLookupResult>> profileLookup,
            Consumer<Runnable> serverThreadExecutor,
            FeedbackSink feedback) {
        if (mode == null) {
            feedback.sendFailure("auth.whitelist.error.invalid_mode", safeText(rawMode));
            return 0;
        }
        // ONLINE 模式同样复用宽松的 Unicode 校验：若管理员误对非 ASCII 名使用 ONLINE，交由 Mojang API 返回 400 并转为
        // NotFound 后提示改用 OFFLINE；同时 "." / ".." 等特殊 ASCII 符号的 URI 路径边界由 MojangClient 严格 404 校验兜底。
        if (playerName == null || !UsernameFilter.isValidUnicodeUsername(playerName)) {
            feedback.sendFailure("auth.whitelist.error.invalid_username", safeText(playerName));
            return 0;
        }

        if (mode == WhitelistMode.OFFLINE) {
            UUID offlineUuid = PlayerIdentityService.resolvePlayerUuid(playerName);
            return addResolvedEntry(backend, WhitelistMode.OFFLINE, offlineUuid, playerName, feedback);
        }

        CompletableFuture<ProfileLookupResult> lookupFuture;
        try {
            lookupFuture = profileLookup.apply(playerName);
        } catch (RejectedExecutionException rejected) {
            feedback.sendFailure("auth.error.server_busy");
            return 0;
        } catch (RuntimeException runtimeException) {
            LOGGER.error("Failed to dispatch Mojang profile lookup for whitelist add: {}", playerName, runtimeException);
            feedback.sendFailure("auth.whitelist.error.mojang_lookup_failed",
                    playerName, feedback.describeThrowable("looking up Mojang profile", runtimeException));
            return 0;
        }

        lookupFuture.whenComplete((result, throwable) -> serverThreadExecutor.accept(
                () -> handleOnlineAddResult(backend, feedback, playerName, result, throwable)));
        return 1;
    }

    private static void handleOnlineAddResult(
            WhitelistBackend backend,
            FeedbackSink feedback,
            String requestedName,
            ProfileLookupResult result,
            Throwable throwable) {
        if (throwable != null) {
            Throwable cause = unwrapCompletion(throwable);
            if (cause instanceof RejectedExecutionException) {
                feedback.sendFailure("auth.error.server_busy");
                return;
            }
            LOGGER.warn("Mojang profile lookup failed for whitelist add ({}): {}", requestedName, cause.toString());
            feedback.sendFailure("auth.whitelist.error.mojang_lookup_failed",
                    requestedName, feedback.describeThrowable("looking up Mojang profile", cause));
            return;
        }
        if (result == null) {
            feedback.sendFailure("auth.whitelist.error.mojang_lookup_failed",
                    requestedName, feedback.renderLocalizedText(
                            AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable")));
            return;
        }

        switch (result) {
            case ProfileLookupResult.Found(GameProfile profile) -> {
                UUID onlineUuid = ProfileCompat.uuid(profile);
                if (onlineUuid == null) {
                    feedback.sendFailure("auth.whitelist.error.mojang_lookup_failed",
                            requestedName, feedback.renderLocalizedText(
                                    AuthLocalizedText.of("auth.validation.reason.mojang_data_error")));
                    return;
                }
                String canonicalName = ProfileCompat.name(profile);
                String targetName = (canonicalName == null || canonicalName.isBlank()) ? requestedName : canonicalName;
                addResolvedEntry(backend, WhitelistMode.ONLINE, onlineUuid, targetName, feedback);
            }
            case ProfileLookupResult.NotFound(String username) -> feedback.sendFailure(
                    "auth.whitelist.add.online_not_found", username);
            case ProfileLookupResult.RateLimited(String username) -> feedback.sendFailure(
                    "auth.whitelist.error.mojang_rate_limited", username);
            case ProfileLookupResult.Unavailable(AuthLocalizedText reason) -> feedback.sendFailure(
                    "auth.whitelist.error.mojang_lookup_failed",
                    requestedName, feedback.renderLocalizedText(reason));
        }
    }

    private static int addResolvedEntry(
            WhitelistBackend backend,
            WhitelistMode mode,
            UUID uuid,
            String name,
            FeedbackSink feedback) {
        Optional<WhitelistEntry> existing = findByUuid(backend.entries(), uuid);
        if (existing.isPresent()) {
            WhitelistEntry entry = existing.get();
            feedback.sendFailure(
                    "auth.whitelist.add.already_exists",
                    displayName(entry),
                    feedback.localizedMode(classify(entry)),
                    entry.uuid().toString());
            return 0;
        }
        boolean added = backend.addEntry(uuid, name);
        if (!added) {
            Optional<WhitelistEntry> raced = findByUuid(backend.entries(), uuid);
            WhitelistEntry entry = raced.orElse(new WhitelistEntry(uuid, name));
            feedback.sendFailure(
                    "auth.whitelist.add.already_exists",
                    displayName(entry),
                    feedback.localizedMode(classify(entry)),
                    entry.uuid().toString());
            return 0;
        }
        feedback.sendSuccess(
                true,
                "auth.whitelist.add.success",
                name,
                feedback.localizedMode(mode),
                uuid.toString());
        return 1;
    }

    static int remove(
            WhitelistBackend backend,
            WhitelistMode mode,
            String rawMode,
            String target,
            Function<String, CompletableFuture<ProfileLookupResult>> profileLookup,
            Consumer<Runnable> serverThreadExecutor,
            FeedbackSink feedback) {
        if (mode == null) {
            feedback.sendFailure("auth.whitelist.error.invalid_mode", safeText(rawMode));
            return 0;
        }
        if (target == null || target.isBlank()) {
            feedback.sendFailure("auth.error.missing_username");
            return 0;
        }

        List<WhitelistEntry> entries = backend.entries();
        UUID targetUuid = tryParseUuid(target);
        if (targetUuid != null) {
            return removeByExplicitUuid(backend, entries, mode, targetUuid, feedback);
        }

        if (mode == WhitelistMode.OFFLINE) {
            return removeOfflineByName(backend, entries, target, feedback);
        }
        return removeOnlineByName(backend, entries, target, profileLookup, serverThreadExecutor, feedback);
    }

    private static int removeByExplicitUuid(
            WhitelistBackend backend,
            List<WhitelistEntry> entries,
            WhitelistMode expectedMode,
            UUID targetUuid,
            FeedbackSink feedback) {
        Optional<WhitelistEntry> existing = findByUuid(entries, targetUuid);
        if (existing.isEmpty()) {
            feedback.sendFailure(
                    "auth.whitelist.remove.uuid_not_found",
                    targetUuid.toString(),
                    feedback.localizedMode(expectedMode));
            return 0;
        }
        WhitelistEntry entry = existing.get();
        WhitelistMode actualMode = classify(entry);
        if (actualMode != expectedMode) {
            feedback.sendFailure(
                    "auth.whitelist.remove.mode_mismatch",
                    displayName(entry),
                    entry.uuid().toString(),
                    feedback.localizedMode(actualMode),
                    feedback.localizedMode(expectedMode));
            return 0;
        }
        Optional<WhitelistEntry> removed = backend.removeByUuid(targetUuid);
        if (removed.isEmpty()) {
            feedback.sendFailure(
                    "auth.whitelist.remove.uuid_not_found",
                    targetUuid.toString(),
                    feedback.localizedMode(expectedMode));
            return 0;
        }
        WhitelistEntry removedEntry = removed.get();
        feedback.sendSuccess(
                true,
                "auth.whitelist.remove.success",
                displayName(removedEntry),
                feedback.localizedMode(expectedMode),
                removedEntry.uuid().toString());
        backend.kickUnlistedPlayers();
        return 1;
    }

    private static int removeOfflineByName(
            WhitelistBackend backend,
            List<WhitelistEntry> entries,
            String targetName,
            FeedbackSink feedback) {
        UUID exactOfflineUuid = PlayerIdentityService.resolvePlayerUuid(targetName);
        Optional<WhitelistEntry> exactMatch = findByUuid(entries, exactOfflineUuid);
        if (exactMatch.isPresent() && classify(exactMatch.get()) == WhitelistMode.OFFLINE) {
            Optional<WhitelistEntry> removed = backend.removeByUuid(exactOfflineUuid);
            if (removed.isPresent()) {
                WhitelistEntry entry = removed.get();
                feedback.sendSuccess(
                        true,
                        "auth.whitelist.remove.success",
                        displayName(entry),
                        feedback.localizedMode(WhitelistMode.OFFLINE),
                        entry.uuid().toString());
                backend.kickUnlistedPlayers();
                return 1;
            }
        }

        List<WhitelistEntry> caseMatches = findByModeAndNameIgnoreCase(entries, WhitelistMode.OFFLINE, targetName);
        return completeLocalNameRemove(backend, WhitelistMode.OFFLINE, targetName, caseMatches, feedback);
    }

    private static int removeOnlineByName(
            WhitelistBackend backend,
            List<WhitelistEntry> entries,
            String targetName,
            Function<String, CompletableFuture<ProfileLookupResult>> profileLookup,
            Consumer<Runnable> serverThreadExecutor,
            FeedbackSink feedback) {
        List<WhitelistEntry> localMatches = findByModeAndNameIgnoreCase(entries, WhitelistMode.ONLINE, targetName);
        if (!localMatches.isEmpty()) {
            return completeLocalNameRemove(backend, WhitelistMode.ONLINE, targetName, localMatches, feedback);
        }

        // 本地按名称未命中时，对用户名进行宽松合法性校验后调用 Mojang API 查询当前 UUID（适配正版改名场景）
        if (!UsernameFilter.isValidUnicodeUsername(targetName)) {
            feedback.sendFailure("auth.whitelist.error.invalid_username", targetName);
            return 0;
        }

        CompletableFuture<ProfileLookupResult> lookupFuture;
        try {
            lookupFuture = profileLookup.apply(targetName);
        } catch (RejectedExecutionException rejected) {
            feedback.sendFailure("auth.error.server_busy");
            return 0;
        } catch (RuntimeException runtimeException) {
            LOGGER.error("Failed to dispatch Mojang profile lookup for whitelist remove: {}",
                    targetName, runtimeException);
            feedback.sendFailure("auth.whitelist.remove.online_lookup_failed",
                    targetName, feedback.describeThrowable("looking up Mojang profile", runtimeException));
            return 0;
        }

        lookupFuture.whenComplete((result, throwable) -> serverThreadExecutor.accept(
                () -> handleOnlineRemoveFallbackResult(backend, feedback, targetName, result, throwable)));
        return 1;
    }

    private static void handleOnlineRemoveFallbackResult(
            WhitelistBackend backend,
            FeedbackSink feedback,
            String requestedName,
            ProfileLookupResult result,
            Throwable throwable) {
        if (throwable != null) {
            Throwable cause = unwrapCompletion(throwable);
            if (cause instanceof RejectedExecutionException) {
                feedback.sendFailure("auth.error.server_busy");
                return;
            }
            LOGGER.warn("Mojang profile lookup failed for whitelist remove ({}): {}", requestedName, cause.toString());
            feedback.sendFailure("auth.whitelist.remove.online_lookup_failed",
                    requestedName, feedback.describeThrowable("looking up Mojang profile", cause));
            return;
        }
        if (result == null) {
            feedback.sendFailure("auth.whitelist.remove.online_lookup_failed",
                    requestedName, feedback.renderLocalizedText(
                            AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable")));
            return;
        }

        switch (result) {
            case ProfileLookupResult.Found(GameProfile profile) -> {
                UUID mojangUuid = ProfileCompat.uuid(profile);
                if (mojangUuid == null) {
                    feedback.sendFailure("auth.whitelist.remove.online_lookup_failed",
                            requestedName, feedback.renderLocalizedText(
                                    AuthLocalizedText.of("auth.validation.reason.mojang_data_error")));
                    return;
                }
                String resolvedName = ProfileCompat.name(profile);
                String currentName = (resolvedName == null || resolvedName.isBlank()) ? requestedName : resolvedName;

                Optional<WhitelistEntry> currentEntry = findByUuid(backend.entries(), mojangUuid);
                if (currentEntry.isEmpty()) {
                    feedback.sendFailure(
                            "auth.whitelist.remove.online_not_in_whitelist",
                            currentName,
                            mojangUuid.toString());
                    return;
                }
                WhitelistEntry entry = currentEntry.get();
                WhitelistMode actualMode = classify(entry);
                if (actualMode != WhitelistMode.ONLINE) {
                    feedback.sendFailure(
                            "auth.whitelist.remove.mode_mismatch",
                            displayName(entry),
                            entry.uuid().toString(),
                            feedback.localizedMode(actualMode),
                            feedback.localizedMode(WhitelistMode.ONLINE));
                    return;
                }
                Optional<WhitelistEntry> removed = backend.removeByUuid(mojangUuid);
                if (removed.isEmpty()) {
                    feedback.sendFailure(
                            "auth.whitelist.remove.online_not_in_whitelist",
                            currentName,
                            mojangUuid.toString());
                    return;
                }
                WhitelistEntry removedEntry = removed.get();
                String storedName = displayName(removedEntry);
                if (!storedName.equalsIgnoreCase(currentName)) {
                    feedback.sendSuccess(
                            true,
                            "auth.whitelist.remove.renamed_success",
                            storedName,
                            currentName,
                            feedback.localizedMode(WhitelistMode.ONLINE),
                            mojangUuid.toString());
                } else {
                    feedback.sendSuccess(
                            true,
                            "auth.whitelist.remove.success",
                            storedName,
                            feedback.localizedMode(WhitelistMode.ONLINE),
                            mojangUuid.toString());
                }
                backend.kickUnlistedPlayers();
            }
            case ProfileLookupResult.NotFound(String username) -> feedback.sendFailure(
                    "auth.whitelist.remove.online_not_found", username);
            case ProfileLookupResult.RateLimited(String username) -> feedback.sendFailure(
                    "auth.whitelist.remove.online_rate_limited", username);
            case ProfileLookupResult.Unavailable(AuthLocalizedText reason) -> feedback.sendFailure(
                    "auth.whitelist.remove.online_lookup_failed",
                    requestedName, feedback.renderLocalizedText(reason));
        }
    }

    private static int completeLocalNameRemove(
            WhitelistBackend backend,
            WhitelistMode mode,
            String targetName,
            List<WhitelistEntry> matches,
            FeedbackSink feedback) {
        if (matches.isEmpty()) {
            feedback.sendFailure(
                    "auth.whitelist.remove.not_found",
                    targetName,
                    feedback.localizedMode(mode));
            return 0;
        }
        if (matches.size() > 1) {
            feedback.sendFailure(
                    "auth.whitelist.remove.duplicate_username",
                    targetName,
                    feedback.localizedMode(mode));
            for (WhitelistEntry match : matches) {
                feedback.sendFailure("auth.command.mode.entry_format", displayName(match), match.uuid().toString());
            }
            return 0;
        }
        WhitelistEntry target = matches.get(0);
        Optional<WhitelistEntry> removed = backend.removeByUuid(target.uuid());
        if (removed.isEmpty()) {
            feedback.sendFailure(
                    "auth.whitelist.remove.not_found",
                    targetName,
                    feedback.localizedMode(mode));
            return 0;
        }
        WhitelistEntry removedEntry = removed.get();
        feedback.sendSuccess(
                true,
                "auth.whitelist.remove.success",
                displayName(removedEntry),
                feedback.localizedMode(mode),
                removedEntry.uuid().toString());
        backend.kickUnlistedPlayers();
        return 1;
    }

    static int list(WhitelistBackend backend, FeedbackSink feedback) {
        List<WhitelistEntry> entries = backend.entries();
        if (entries.isEmpty()) {
            feedback.sendSuccess(false, "auth.whitelist.list.empty");
            return 0;
        }
        List<WhitelistEntry> sorted = entries.stream()
                .filter(entry -> entry != null && entry.uuid() != null)
                .sorted(ENTRY_ORDER)
                .toList();
        if (sorted.isEmpty()) {
            feedback.sendSuccess(false, "auth.whitelist.list.empty");
            return 0;
        }
        feedback.sendSuccess(false, "auth.whitelist.list.header", sorted.size());
        for (WhitelistEntry entry : sorted) {
            WhitelistMode mode = classify(entry);
            feedback.sendSuccess(
                    false,
                    "auth.whitelist.list.entry",
                    displayName(entry),
                    feedback.localizedMode(mode),
                    entry.uuid().toString());
        }
        return sorted.size();
    }

    private static List<WhitelistEntry> findByModeAndNameIgnoreCase(
            List<WhitelistEntry> entries,
            WhitelistMode mode,
            String targetName) {
        return entries.stream()
                .filter(entry -> entry != null
                        && entry.uuid() != null
                        && classify(entry) == mode
                        && entry.name() != null
                        && entry.name().equalsIgnoreCase(targetName))
                .sorted(ENTRY_ORDER)
                .toList();
    }

    private static String displayName(WhitelistEntry entry) {
        if (entry == null || entry.name() == null || entry.name().isBlank()) {
            return "<unknown>";
        }
        return entry.name();
    }

    private static String safeText(String value) {
        return value == null ? "" : value;
    }

    private static Throwable unwrapCompletion(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
}

