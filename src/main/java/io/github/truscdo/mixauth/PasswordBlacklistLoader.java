package io.github.truscdo.mixauth;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class PasswordBlacklistLoader {
    private static final AuthLogger LOGGER = LogUtil.getLogger(PasswordBlacklistLoader.class);
    private static final String BUILT_IN_RESOURCE = "/auth_password_blacklist.txt";

    private static Set<String> blacklist = Set.of();

    private PasswordBlacklistLoader() {
    }

    static int init() {
        Path externalFile = resolveBlacklistPath();
        if (!Files.isRegularFile(externalFile)) {
            try {
                ensureParentDir(externalFile);
                copyBuiltInTo(externalFile);
                LOGGER.debug("Created password blacklist file: {}", externalFile);
            } catch (IOException ioException) {
                LOGGER.warn("Failed to create password blacklist at {} ({}: {}), falling back to built-in resource",
                        externalFile, ioException.getClass().getSimpleName(), ioException.getMessage());
                LOGGER.debug("Password blacklist external initialization failure detail", ioException);
                blacklist = loadBuiltInFallback();
                return blacklist.size();
            }
        }
        try {
            blacklist = loadFromFile(externalFile);
            LOGGER.debug("Loaded password blacklist from: {} ({} entries)", externalFile, blacklist.size());
        } catch (IOException ioException) {
            LOGGER.error("Failed to read password blacklist: {}", externalFile, ioException);
            blacklist = Set.of();
        }
        return blacklist.size();
    }

    public static boolean isBlacklisted(String password) {
        if (password == null) {
            return false;
        }
        return blacklist.contains(password.toLowerCase(Locale.ROOT));
    }

    public static int size() {
        return blacklist.size();
    }

    private static Path resolveBlacklistPath() {
        String configuredPath = AuthServerConfig.passwordBlacklistPath();
        if (configuredPath == null || configuredPath.isBlank()) {
            return Path.of("mixauth", "password_blacklist.txt").normalize();
        }
        return Path.of(configuredPath).normalize();
    }

    private static void ensureParentDir(Path filePath) throws IOException {
        Path parent = filePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    private static void copyBuiltInTo(Path targetPath) throws IOException {
        try (InputStream inputStream = PasswordBlacklistLoader.class.getResourceAsStream(BUILT_IN_RESOURCE)) {
            if (inputStream == null) {
                throw new IOException("Built-in password blacklist resource not found: " + BUILT_IN_RESOURCE);
            }
            Files.copy(inputStream, targetPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Set<String> loadBuiltInFallback() {
        try (InputStream inputStream = PasswordBlacklistLoader.class.getResourceAsStream(BUILT_IN_RESOURCE)) {
            if (inputStream == null) {
                LOGGER.error("Built-in password blacklist resource not found: {}", BUILT_IN_RESOURCE);
                return Set.of();
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
                Set<String> loaded = readLines(reader);
                LOGGER.debug("Loaded built-in password blacklist ({} entries)", loaded.size());
                return loaded;
            }
        } catch (IOException ioException) {
            LOGGER.error("Failed to read built-in password blacklist", ioException);
            return Set.of();
        }
    }

    private static Set<String> loadFromFile(Path filePath) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(filePath, StandardCharsets.UTF_8)) {
            return readLines(reader);
        }
    }

    private static Set<String> readLines(BufferedReader reader) throws IOException {
        Set<String> lines = new HashSet<>();
        String line;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            lines.add(trimmed.toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(lines);
    }
}
