package io.github.truscdo.mixauth;

import net.neoforged.neoforge.common.ModConfigSpec;
import org.apache.commons.lang3.tuple.Pair;

import java.time.Duration;

public final class AuthServerConfig {
    private static final long MILLIS_PER_SECOND = 1_000L;
    private static final long MILLIS_PER_MINUTE = 60L * MILLIS_PER_SECOND;
    private static final long MILLIS_PER_HOUR = 60L * MILLIS_PER_MINUTE;

    static final ServerValues VALUES;
    static final ModConfigSpec SPEC;

    static {
        Pair<ServerValues, ModConfigSpec> pair = new ModConfigSpec.Builder().configure(ServerValues::new);
        VALUES = pair.getLeft();
        SPEC = pair.getRight();
    }

    private AuthServerConfig() {
    }

    public static String databasePath() {
        return VALUES.databasePath.get();
    }

    public static int maxLoginAttempts() {
        return VALUES.maxLoginAttempts.get();
    }

    public static long tempBlockMillis() {
        return VALUES.tempBlockMinutes.get() * MILLIS_PER_MINUTE;
    }

    public static long trustedLoginWindowMillis() {
        return VALUES.trustedLoginWindowHours.get() * MILLIS_PER_HOUR;
    }

    public static long loginTimeoutMillis() {
        return VALUES.loginTimeoutMinutes.get() * MILLIS_PER_MINUTE;
    }

    public static long promptIntervalMillis() {
        return VALUES.promptIntervalSeconds.get() * MILLIS_PER_SECOND;
    }

    public static int bcryptCost() {
        return VALUES.bcryptCost.get();
    }

    public static int minPasswordLength() {
        return VALUES.minPasswordLength.get();
    }

    public static int maxPasswordLength() {
        return VALUES.maxPasswordLength.get();
    }

    public static String passwordBlacklistPath() {
        return VALUES.passwordBlacklistPath.get();
    }

    public static UnicodePolicy unicodeUsernamePolicy() {
        return VALUES.unicodeUsernamePolicy.get();
    }

    public static UnicodePolicy unicodePasswordPolicy() {
        return VALUES.unicodePasswordPolicy.get();
    }

    public static String defaultLanguage() {
        return AuthLanguages.normalizeSupportedLanguage(VALUES.defaultLanguage.get());
    }

    public static boolean autoDetectPlayerLanguage() {
        return VALUES.autoDetectPlayerLanguage.get();
    }

    public static Duration mojangConnectTimeout() {
        return Duration.ofSeconds(VALUES.mojangConnectTimeoutSeconds.get());
    }

    public static Duration mojangRequestTimeout() {
        return Duration.ofSeconds(VALUES.mojangRequestTimeoutSeconds.get());
    }

    public static Duration pendingHandshakeTtl() {
        return Duration.ofSeconds(VALUES.pendingHandshakeTtlSeconds.get());
    }

    public static boolean fallbackOnRateLimit() {
        return VALUES.fallbackOnRateLimit.get();
    }

    public static AuthLogLevel logLevel() {
        return VALUES.logLevel.get();
    }

    public static boolean debugToInfo() {
        return VALUES.debugToInfo.get();
    }

    public static boolean auditLogin() {
        return VALUES.auditLogin.get();
    }

    public static int rateLimitCooldownSeconds() {
        return VALUES.rateLimitCooldownSeconds.get();
    }

    private static boolean isNonBlankString(Object value) {
        return value instanceof String stringValue && !stringValue.isBlank();
    }

    private static boolean isSupportedLanguage(Object value) {
        return value instanceof String stringValue && AuthLanguages.isSupportedLanguage(stringValue);
    }

    static final class ServerValues {
        final ModConfigSpec.ConfigValue<String> databasePath;
        final ModConfigSpec.IntValue maxLoginAttempts;
        final ModConfigSpec.LongValue tempBlockMinutes;
        final ModConfigSpec.LongValue trustedLoginWindowHours;
        final ModConfigSpec.LongValue loginTimeoutMinutes;
        final ModConfigSpec.LongValue promptIntervalSeconds;
        final ModConfigSpec.IntValue bcryptCost;
        final ModConfigSpec.IntValue minPasswordLength;
        final ModConfigSpec.IntValue maxPasswordLength;
        final ModConfigSpec.ConfigValue<String> passwordBlacklistPath;
        final ModConfigSpec.EnumValue<UnicodePolicy> unicodeUsernamePolicy;
        final ModConfigSpec.EnumValue<UnicodePolicy> unicodePasswordPolicy;
        final ModConfigSpec.IntValue mojangConnectTimeoutSeconds;
        final ModConfigSpec.IntValue mojangRequestTimeoutSeconds;
        final ModConfigSpec.IntValue pendingHandshakeTtlSeconds;
        final ModConfigSpec.BooleanValue fallbackOnRateLimit;
        final ModConfigSpec.IntValue rateLimitCooldownSeconds;
        final ModConfigSpec.ConfigValue<String> defaultLanguage;
        final ModConfigSpec.BooleanValue autoDetectPlayerLanguage;
        final ModConfigSpec.EnumValue<AuthLogLevel> logLevel;
        final ModConfigSpec.BooleanValue debugToInfo;
        final ModConfigSpec.BooleanValue auditLogin;

        private ServerValues(ModConfigSpec.Builder builder) {
            builder.push("database");

            databasePath = builder
                    .comment(
                            "H2 database base path. Relative paths are resolved from the server root; H2 creates <path>.mv.db.")
                    .define("path", "mixauth/mixauth", AuthServerConfig::isNonBlankString);

            builder.pop();
            builder.push("offline_login");

            maxLoginAttempts = builder
                    .comment("Maximum password attempts before the account is temporarily blocked.")
                    .defineInRange("max_login_attempts", 3, 1, 100);
            tempBlockMinutes = builder
                    .comment("Temporary block duration, in minutes, after too many failed password attempts.")
                    .defineInRange("temporary_block_minutes", 5L, 1L, 7L * 24L * 60L);
            trustedLoginWindowHours = builder
                    .comment("Passwordless offline login window, in hours, for the same offline identity UUID and IP.")
                    .defineInRange("trusted_login_window_hours", 24L, 0L, 30L * 24L);
            loginTimeoutMinutes = builder
                    .comment(
                            "How long an already-registered offline player can stay pending before being disconnected.")
                    .defineInRange("login_timeout_minutes", 5L, 1L, 24L * 60L);
            promptIntervalSeconds = builder
                    .comment(
                            "How often to repeat the login or register prompt while a player is pending authentication.")
                    .defineInRange("prompt_interval_seconds", 5L, 1L, 300L);
            bcryptCost = builder
                    .comment("BCrypt work factor used when hashing offline passwords.")
                    .defineInRange("bcrypt_cost", 12, 4, 31);
            minPasswordLength = builder
                    .comment("Minimum password length in Unicode characters. Passwords exceeding 72 UTF-8 bytes are rejected by BCrypt.")
                    .defineInRange("min_password_length", 1, 1, 72);
            maxPasswordLength = builder
                    .comment("Maximum password length in Unicode characters. Passwords exceeding 72 UTF-8 bytes are rejected by BCrypt.")
                    .defineInRange("max_password_length", 72, 1, 72);
            passwordBlacklistPath = builder
                    .comment(
                            "Path to an external password blacklist file, one password per line. Lines starting with # are skipped. If the file does not exist, the built-in blacklist is copied to this path on first load. Relative paths are resolved from the server root.")
                    .define("password_blacklist_path", "mixauth/password_blacklist.txt");
            unicodeUsernamePolicy = builder
                    .comment(
                            "Policy for non-ASCII (Unicode) offline usernames (1-16 UTF-16 code units; whitespace, control chars, '§', format/zero-width chars, surrogates, and invisible fillers are always blocked).",
                            "ALLOW: allow new and existing Unicode usernames.",
                            "LEGACY_ONLY: allow only already-registered offline accounts in offline_users whose usernames still pass the Unicode safety filter; reject new Unicode usernames.",
                            "BLOCK: allow only vanilla printable ASCII usernames (StringUtil.isValidPlayerName).",
                            "Consequences when enabling ALLOW or LEGACY_ONLY:",
                            "1. No NFC normalization: offline UUIDs are computed from raw UTF-8 bytes ('OfflinePlayer:<username>'). Switching devices or IMEs (e.g. macOS NFD vs Windows NFC) can produce different bytes and thus a different offline UUID/account.",
                            "2. Vanilla command limitations: vanilla commands (/tp, /op, /ban, /whitelist) do not directly accept non-ASCII names; use @a[name=\"...\"] or UUIDs instead (MixAuth /auth setpassword and /auth remove support quoted names).",
                            "3. Homoglyph spoofing: visually similar characters across scripts (e.g. Cyrillic 'А' vs Latin 'A') cannot be completely prevented by character filtering alone.")
                    .defineEnum("unicode_username_policy", UnicodePolicy.BLOCK);
            unicodePasswordPolicy = builder
                    .comment(
                            "Policy for non-ASCII (Unicode) offline passwords.",
                            "ALLOW: allow Unicode passwords in all commands (/register, /login, /auth changepassword, /auth setpassword).",
                            "LEGACY_ONLY: require printable ASCII (0x21-0x7E) when creating or changing passwords (/register, /auth changepassword, /auth setpassword), while still allowing existing Unicode passwords in /login.",
                            "BLOCK: require printable ASCII (0x21-0x7E) in all commands including /login; existing Unicode-password accounts will require an admin reset via /auth setpassword.",
                            "Notes: passwords ARE NFC-normalized before comparison/hashing and remain subject to BCrypt's 72 UTF-8 byte limit (multi-byte characters consume more bytes than ASCII).")
                    .defineEnum("unicode_password_policy", UnicodePolicy.ALLOW);

            builder.pop();
            builder.push("online_validation");

            mojangConnectTimeoutSeconds = builder
                    .comment("HTTP connect timeout, in seconds, for Mojang session validation requests.")
                    .defineInRange("connect_timeout_seconds", 10, 1, 120);
            mojangRequestTimeoutSeconds = builder
                    .comment("HTTP request timeout, in seconds, for Mojang session validation requests.")
                    .defineInRange("request_timeout_seconds", 10, 1, 120);
            pendingHandshakeTtlSeconds = builder
                    .comment("How long a pending online handshake may remain valid before it is discarded.")
                    .defineInRange("pending_handshake_ttl_seconds", 120, 5, 600);
            fallbackOnRateLimit = builder
                    .comment(
                            "Whether to fall back to local offline-UUID classification when Mojang profile lookup (/minecraft/profile/lookup/name) returns HTTP 429.",
                            "When enabled, confirmed offline UUIDs (standard offline / PCL / Nil) enter offline auth locally, and unknown UUIDs enter online handshake for hasJoined verification.",
                            "Only applies to pre-login profile lookup HTTP 429; hasJoined verification and non-429 errors always disconnect strictly.")
                    .define("fallback_on_rate_limit", true);
            rateLimitCooldownSeconds = builder
                    .comment(
                            "Base cooldown duration, in seconds, after profile lookup HTTP 429 when fallback_on_rate_limit is enabled and the response omits Retry-After.",
                            "Consecutive 429 responses back off exponentially up to max(base, 300) seconds. Set to 0 to disable cooldown caching.")
                    .defineInRange("rate_limit_cooldown_seconds", 30, 0, 600);

            builder.pop();
            builder.push("localization");

            defaultLanguage = builder
                    .comment(
                            "Default language used when player locale auto-detection is disabled or no supported locale is available.")
                    .define("default_language", "en_us", AuthServerConfig::isSupportedLanguage);
            autoDetectPlayerLanguage = builder
                    .comment("Whether to use the player's reported client language when it matches a supported locale.")
                    .define("auto_detect_player_language", true);

            builder.pop();
            builder.push("logging");

            logLevel = builder
                    .comment(
                            "MixAuth logging threshold. Lower-priority log calls below this threshold are suppressed.",
                            "OFF disables all MixAuth log output; DEBUG enables diagnostic logs (can also be overridden via -Dmixauth.log_level).")
                    .defineEnum("level", AuthLogLevel.INFO);
            debugToInfo = builder
                    .comment(
                            "When true and logging.level is DEBUG, MixAuth debug logs are emitted via INFO with a [DEBUG] prefix",
                            "so administrators can inspect diagnostics in console and latest.log without editing log4j2.xml.")
                    .define("debug_to_info", false);
            auditLogin = builder
                    .comment(
                            "When true, emits a single concise INFO summary line when a player completes authentication.")
                    .define("audit_login", true);

            builder.pop();
        }
    }
}