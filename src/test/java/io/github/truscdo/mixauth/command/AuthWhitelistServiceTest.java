package io.github.truscdo.mixauth.command;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.command.AuthWhitelistService.FeedbackSink;
import io.github.truscdo.mixauth.command.AuthWhitelistService.WhitelistBackend;
import io.github.truscdo.mixauth.compat.WhitelistEntry;
import io.github.truscdo.mixauth.localization.AuthLocalizedText;
import io.github.truscdo.mixauth.offline.PlayerIdentityService;
import io.github.truscdo.mixauth.validation.MojangClient.ProfileLookupResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("AuthWhitelistService — 离线/正版白名单判定与增删查逻辑")
class AuthWhitelistServiceTest {
    private static final UUID ONLINE_STEVE_UUID = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final Consumer<Runnable> INLINE_EXECUTOR = Runnable::run;
    private static final Function<String, CompletableFuture<ProfileLookupResult>> NO_NETWORK = name -> {
        throw new AssertionError("Mojang API should not be called for: " + name);
    };

    private static final class FakeWhitelistBackend implements WhitelistBackend {
        private final Map<UUID, WhitelistEntry> entries = new LinkedHashMap<>();
        private int kickCount;

        @Override
        public List<WhitelistEntry> entries() {
            return List.copyOf(entries.values());
        }

        @Override
        public boolean addEntry(UUID uuid, String name) {
            if (entries.containsKey(uuid)) {
                return false;
            }
            entries.put(uuid, new WhitelistEntry(uuid, name));
            return true;
        }

        @Override
        public Optional<WhitelistEntry> removeByUuid(UUID uuid) {
            return Optional.ofNullable(entries.remove(uuid));
        }

        @Override
        public void kickUnlistedPlayers() {
            kickCount++;
        }

        void seed(UUID uuid, String name) {
            entries.put(uuid, new WhitelistEntry(uuid, name));
        }
    }

    private record Message(boolean success, boolean broadcast, String key, Object[] args) {
    }

    private static final class RecordingFeedback implements FeedbackSink {
        private final List<Message> messages = new ArrayList<>();

        @Override
        public void sendSuccess(boolean broadcastToOps, String key, Object... args) {
            messages.add(new Message(true, broadcastToOps, key, args));
        }

        @Override
        public void sendFailure(String key, Object... args) {
            messages.add(new Message(false, false, key, args));
        }

        @Override
        public String renderLocalizedText(AuthLocalizedText text) {
            return text == null ? "" : text.translationKey();
        }

        @Override
        public String localizedMode(WhitelistMode mode) {
            return mode.name();
        }

        Message last() {
            return messages.get(messages.size() - 1);
        }
    }

    @Test
    void classifiesByStandardOfflineUuidWithoutDatabase() {
        UUID offlineSteve = PlayerIdentityService.resolvePlayerUuid("Steve");
        UUID offlineLower = PlayerIdentityService.resolvePlayerUuid("steve");
        UUID offlineUnicode = PlayerIdentityService.resolvePlayerUuid("测试玩家");

        assertEquals(WhitelistMode.OFFLINE,
                AuthWhitelistService.classify(new WhitelistEntry(offlineSteve, "Steve")));
        assertEquals(WhitelistMode.OFFLINE,
                AuthWhitelistService.classify(new WhitelistEntry(offlineLower, "steve")));
        assertEquals(WhitelistMode.OFFLINE,
                AuthWhitelistService.classify(new WhitelistEntry(offlineUnicode, "测试玩家")));

        // 大小写不一致会导致 OfflinePlayer:<name> 不命中，不视为标准离线
        assertEquals(WhitelistMode.ONLINE,
                AuthWhitelistService.classify(new WhitelistEntry(offlineSteve, "steve")));
        assertEquals(WhitelistMode.ONLINE,
                AuthWhitelistService.classify(new WhitelistEntry(ONLINE_STEVE_UUID, "Steve")));
        assertEquals(WhitelistMode.ONLINE,
                AuthWhitelistService.classify(new WhitelistEntry(UUID.randomUUID(), "")));
    }

    @Test
    void parsesUuidAndModeCaseInsensitively() {
        assertEquals(WhitelistMode.ONLINE, WhitelistMode.parse("online"));
        assertEquals(WhitelistMode.OFFLINE, WhitelistMode.parse("  OfFlInE "));
        assertNull(WhitelistMode.parse("premium"));
        assertNull(WhitelistMode.parse(" "));

        assertEquals(ONLINE_STEVE_UUID, AuthWhitelistService.tryParseUuid(" " + ONLINE_STEVE_UUID + " "));
        assertNull(AuthWhitelistService.tryParseUuid("not-a-uuid"));
        assertNull(AuthWhitelistService.tryParseUuid(""));
    }

    @Test
    void addOfflineSupportsUnicodeAndPreservesCaseAndRejectsDuplicates() {
        FakeWhitelistBackend backend = new FakeWhitelistBackend();
        RecordingFeedback feedback = new RecordingFeedback();

        int res = AuthWhitelistService.add(
                backend, WhitelistMode.OFFLINE, "OFFLINE", "测试Player",
                NO_NETWORK, INLINE_EXECUTOR, feedback);
        assertEquals(1, res);
        assertEquals("auth.whitelist.add.success", feedback.last().key());
        assertTrue(feedback.last().broadcast());
        assertEquals(0, backend.kickCount, "add must not kick unlisted players");

        UUID expectedUuid = PlayerIdentityService.resolvePlayerUuid("测试Player");
        assertEquals(List.of(new WhitelistEntry(expectedUuid, "测试Player")), backend.entries());

        int dupRes = AuthWhitelistService.add(
                backend, WhitelistMode.OFFLINE, "OFFLINE", "测试Player",
                NO_NETWORK, INLINE_EXECUTOR, feedback);
        assertEquals(0, dupRes);
        assertEquals("auth.whitelist.add.already_exists", feedback.last().key());
    }

    @Test
    void addValidatesPermissiveUnicodeUsernameAndMode() {
        FakeWhitelistBackend backend = new FakeWhitelistBackend();
        RecordingFeedback feedback = new RecordingFeedback();

        assertEquals(0, AuthWhitelistService.add(
                backend, null, "badmode", "Steve", NO_NETWORK, INLINE_EXECUTOR, feedback));
        assertEquals("auth.whitelist.error.invalid_mode", feedback.last().key());

        for (String bad : new String[] { "", "has space", "12345678901234567", "§cSteve", "\u200BSteve" }) {
            assertEquals(0, AuthWhitelistService.add(
                    backend, WhitelistMode.OFFLINE, "OFFLINE", bad, NO_NETWORK, INLINE_EXECUTOR, feedback));
            assertEquals("auth.whitelist.error.invalid_username", feedback.last().key());
        }
        assertTrue(backend.entries().isEmpty());
    }

    @Test
    void addOnlineUsesMojangCanonicalNameAndCoexistsWithOfflineSameName() {
        FakeWhitelistBackend backend = new FakeWhitelistBackend();
        RecordingFeedback feedback = new RecordingFeedback();

        UUID offlineUuid = PlayerIdentityService.resolvePlayerUuid("Steve");
        backend.seed(offlineUuid, "Steve");

        List<Runnable> mainThreadQueue = new ArrayList<>();
        int dispatched = AuthWhitelistService.add(
                backend,
                WhitelistMode.ONLINE,
                "ONLINE",
                "steve",
                name -> CompletableFuture.completedFuture(
                        new ProfileLookupResult.Found(new GameProfile(ONLINE_STEVE_UUID, "Steve"))),
                mainThreadQueue::add,
                feedback);
        assertEquals(1, dispatched);
        assertEquals(1, mainThreadQueue.size());
        mainThreadQueue.forEach(Runnable::run);

        assertEquals("auth.whitelist.add.success", feedback.last().key());
        assertEquals("Steve", feedback.last().args()[0]);
        assertEquals(2, backend.entries().size());
        assertEquals(List.of(
                new WhitelistEntry(offlineUuid, "Steve"),
                new WhitelistEntry(ONLINE_STEVE_UUID, "Steve")),
                backend.entries());

        // 同一正版 UUID 即使改名再加也会被判重拒绝
        AuthWhitelistService.add(
                backend,
                WhitelistMode.ONLINE,
                "ONLINE",
                "SteveNew",
                name -> CompletableFuture.completedFuture(
                        new ProfileLookupResult.Found(new GameProfile(ONLINE_STEVE_UUID, "SteveNew"))),
                INLINE_EXECUTOR,
                feedback);
        assertEquals("auth.whitelist.add.already_exists", feedback.last().key());
        assertEquals(0, backend.kickCount, "add must not kick unlisted players");
    }

    @Test
    void addOnlineHandlesApiErrorsGracefully() {
        FakeWhitelistBackend backend = new FakeWhitelistBackend();
        RecordingFeedback feedback = new RecordingFeedback();

        AuthWhitelistService.add(backend, WhitelistMode.ONLINE, "ONLINE", "Missing",
                name -> CompletableFuture.completedFuture(new ProfileLookupResult.NotFound(name)),
                INLINE_EXECUTOR, feedback);
        assertEquals("auth.whitelist.add.online_not_found", feedback.last().key());

        AuthWhitelistService.add(backend, WhitelistMode.ONLINE, "ONLINE", "Limited",
                name -> CompletableFuture.completedFuture(new ProfileLookupResult.RateLimited(name)),
                INLINE_EXECUTOR, feedback);
        assertEquals("auth.whitelist.error.mojang_rate_limited", feedback.last().key());

        AuthWhitelistService.add(backend, WhitelistMode.ONLINE, "ONLINE", "Down",
                name -> CompletableFuture.completedFuture(new ProfileLookupResult.Unavailable(
                        AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"))),
                INLINE_EXECUTOR, feedback);
        assertEquals("auth.whitelist.error.mojang_lookup_failed", feedback.last().key());

        AuthWhitelistService.add(backend, WhitelistMode.ONLINE, "ONLINE", "Busy",
                name -> CompletableFuture.failedFuture(new RejectedExecutionException("saturated")),
                INLINE_EXECUTOR, feedback);
        assertEquals("auth.error.server_busy", feedback.last().key());
        assertTrue(backend.entries().isEmpty());
    }

    @Test
    void removeOfflineHandlesExactCaseIgnoreCaseDuplicatesAndModeMismatch() {
        FakeWhitelistBackend backend = new FakeWhitelistBackend();
        RecordingFeedback feedback = new RecordingFeedback();

        UUID upperUuid = PlayerIdentityService.resolvePlayerUuid("Steve");
        UUID lowerUuid = PlayerIdentityService.resolvePlayerUuid("steve");
        backend.seed(upperUuid, "Steve");
        backend.seed(lowerUuid, "steve");
        backend.seed(ONLINE_STEVE_UUID, "Steve");

        // 精确大小写优先移除 offline "Steve"，不影响 offline "steve" 与 online "Steve"
        assertEquals(1, AuthWhitelistService.remove(
                backend, WhitelistMode.OFFLINE, "OFFLINE", "Steve", NO_NETWORK, INLINE_EXECUTOR, feedback));
        assertEquals("auth.whitelist.remove.success", feedback.last().key());
        assertEquals(2, backend.entries().size());
        assertEquals(1, backend.kickCount, "successful remove must kick unlisted players once");

        // 大小写唯一回退移除 offline "steve"
        assertEquals(1, AuthWhitelistService.remove(
                backend, WhitelistMode.OFFLINE, "OFFLINE", "STEVE", NO_NETWORK, INLINE_EXECUTOR, feedback));
        assertEquals("auth.whitelist.remove.success", feedback.last().key());
        assertEquals(List.of(new WhitelistEntry(ONLINE_STEVE_UUID, "Steve")), backend.entries());
        assertEquals(2, backend.kickCount);

        // 多条大小写冲突的离线条目：提示改用 UUID，不误删
        FakeWhitelistBackend dupBackend = new FakeWhitelistBackend();
        UUID alexUpper = PlayerIdentityService.resolvePlayerUuid("Alex");
        UUID alexLower = PlayerIdentityService.resolvePlayerUuid("alex");
        dupBackend.seed(alexUpper, "Alex");
        dupBackend.seed(alexLower, "alex");

        feedback.messages.clear();
        assertEquals(0, AuthWhitelistService.remove(
                dupBackend, WhitelistMode.OFFLINE, "OFFLINE", "ALEX", NO_NETWORK, INLINE_EXECUTOR, feedback));
        assertEquals("auth.whitelist.remove.duplicate_username", feedback.messages.get(0).key());
        assertEquals("auth.command.mode.entry_format", feedback.messages.get(1).key());
        assertEquals("auth.command.mode.entry_format", feedback.messages.get(2).key());
        assertEquals(2, dupBackend.entries().size());
        assertEquals(0, dupBackend.kickCount, "failed/duplicate removal must not kick");

        // 指定模式与 UUID 实际模式不匹配时拒绝移除
        assertEquals(0, AuthWhitelistService.remove(
                dupBackend, WhitelistMode.ONLINE, "ONLINE", alexUpper.toString(),
                NO_NETWORK, INLINE_EXECUTOR, feedback));
        assertEquals("auth.whitelist.remove.mode_mismatch", feedback.last().key());
        assertEquals(2, dupBackend.entries().size());
        assertEquals(0, dupBackend.kickCount, "mode mismatch must not kick");

        // 指定正确 UUID 成功移除
        assertEquals(1, AuthWhitelistService.remove(
                dupBackend, WhitelistMode.OFFLINE, "OFFLINE", alexUpper.toString(),
                NO_NETWORK, INLINE_EXECUTOR, feedback));
        assertEquals("auth.whitelist.remove.success", feedback.last().key());
        assertEquals(1, dupBackend.entries().size());
        assertEquals(1, dupBackend.kickCount, "successful UUID removal must kick once");
    }

    @Test
    void removeOnlineMatchesLocalFirstAndFallsBackToMojangLookupOnMiss() {
        FakeWhitelistBackend backend = new FakeWhitelistBackend();
        RecordingFeedback feedback = new RecordingFeedback();

        UUID offlineSteveUuid = PlayerIdentityService.resolvePlayerUuid("Steve");
        backend.seed(offlineSteveUuid, "Steve");
        backend.seed(ONLINE_STEVE_UUID, "OldSteve");

        // 1) 本地命中 ONLINE（忽略大小写），不发任何网络请求；同名的 OFFLINE 不被影响
        assertEquals(1, AuthWhitelistService.remove(
                backend, WhitelistMode.ONLINE, "ONLINE", "oldsteve", NO_NETWORK, INLINE_EXECUTOR, feedback));
        assertEquals("auth.whitelist.remove.success", feedback.last().key());
        assertEquals(List.of(new WhitelistEntry(offlineSteveUuid, "Steve")), backend.entries());
        assertEquals(1, backend.kickCount);

        // 2) 本地未命中时回退查询 Mojang API，根据新名解析出原 UUID 后删除白名单旧名记录
        backend.seed(ONLINE_STEVE_UUID, "OldSteve");
        AtomicInteger apiCalls = new AtomicInteger();
        int dispatched = AuthWhitelistService.remove(
                backend,
                WhitelistMode.ONLINE,
                "ONLINE",
                "NewSteve",
                name -> {
                    apiCalls.incrementAndGet();
                    return CompletableFuture.completedFuture(
                            new ProfileLookupResult.Found(new GameProfile(ONLINE_STEVE_UUID, "NewSteve")));
                },
                INLINE_EXECUTOR,
                feedback);
        assertEquals(1, dispatched);
        assertEquals(1, apiCalls.get());
        assertEquals("auth.whitelist.remove.renamed_success", feedback.last().key());
        assertEquals("OldSteve", feedback.last().args()[0]);
        assertEquals("NewSteve", feedback.last().args()[1]);
        assertEquals(List.of(new WhitelistEntry(offlineSteveUuid, "Steve")), backend.entries());
        assertEquals(2, backend.kickCount, "async fallback removal must kick after the main-thread action");
    }

    @Test
    void removeOnlineFallbackProtectsAgainstConcurrentChangesAndApiFailures() {
        FakeWhitelistBackend backend = new FakeWhitelistBackend();
        RecordingFeedback feedback = new RecordingFeedback();

        // 并发删除竞态：API 完成后发现主线程中该 UUID 已被移除
        backend.seed(ONLINE_STEVE_UUID, "OldSteve");
        List<Runnable> queued = new ArrayList<>();
        AuthWhitelistService.remove(
                backend,
                WhitelistMode.ONLINE,
                "ONLINE",
                "NewSteve",
                name -> CompletableFuture.completedFuture(
                        new ProfileLookupResult.Found(new GameProfile(ONLINE_STEVE_UUID, "NewSteve"))),
                queued::add,
                feedback);
        backend.removeByUuid(ONLINE_STEVE_UUID);
        queued.forEach(Runnable::run);
        assertEquals("auth.whitelist.remove.online_not_in_whitelist", feedback.last().key());
        assertEquals(0, backend.kickCount, "race-lost removal must not kick");

        // 非法用户名在本地未命中后直接拦截，不调 API
        assertEquals(0, AuthWhitelistService.remove(
                backend, WhitelistMode.ONLINE, "ONLINE", "bad name", NO_NETWORK, INLINE_EXECUTOR, feedback));
        assertEquals("auth.whitelist.error.invalid_username", feedback.last().key());

        // API 返回 NotFound / RateLimited / Unavailable
        AuthWhitelistService.remove(backend, WhitelistMode.ONLINE, "ONLINE", "UnknownOnline",
                name -> CompletableFuture.completedFuture(new ProfileLookupResult.NotFound(name)),
                INLINE_EXECUTOR, feedback);
        assertEquals("auth.whitelist.remove.online_not_found", feedback.last().key());

        AuthWhitelistService.remove(backend, WhitelistMode.ONLINE, "ONLINE", "RateOnline",
                name -> CompletableFuture.completedFuture(new ProfileLookupResult.RateLimited(name)),
                INLINE_EXECUTOR, feedback);
        assertEquals("auth.whitelist.remove.online_rate_limited", feedback.last().key());

        AuthWhitelistService.remove(backend, WhitelistMode.ONLINE, "ONLINE", "DownOnline",
                name -> CompletableFuture.completedFuture(new ProfileLookupResult.Unavailable(
                        AuthLocalizedText.of("auth.validation.reason.mojang_api_unavailable"))),
                INLINE_EXECUTOR, feedback);
        assertEquals("auth.whitelist.remove.online_lookup_failed", feedback.last().key());
        assertEquals(0, backend.kickCount, "API failures must not kick");
    }

    @Test
    void listReportsEmptyAndMixedModesAccurately() {
        FakeWhitelistBackend backend = new FakeWhitelistBackend();
        RecordingFeedback feedback = new RecordingFeedback();

        assertEquals(0, AuthWhitelistService.list(backend, feedback));
        assertEquals("auth.whitelist.list.empty", feedback.last().key());
        assertFalse(feedback.last().broadcast());

        UUID offlineSteve = PlayerIdentityService.resolvePlayerUuid("Steve");
        backend.seed(ONLINE_STEVE_UUID, "Steve");
        backend.seed(offlineSteve, "Steve");
        UUID offlineCn = PlayerIdentityService.resolvePlayerUuid("阿华");
        backend.seed(offlineCn, "阿华");

        feedback.messages.clear();
        assertEquals(3, AuthWhitelistService.list(backend, feedback));
        assertEquals("auth.whitelist.list.header", feedback.messages.get(0).key());
        assertEquals(3, feedback.messages.get(0).args()[0]);
        assertEquals(4, feedback.messages.size());
        assertEquals("auth.whitelist.list.entry", feedback.messages.get(1).key());
    }
}
