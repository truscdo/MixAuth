package io.github.truscdo.mixauth.localization;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.truscdo.mixauth.AuthLanguages;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@DisplayName("AuthTranslations — 5 套语言文件键与占位符一致性")
class AuthTranslationsConsistencyTest {
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("%(\\d+\\$)?[sd]");

    @Test
    void allSupportedLanguagesMatchKeysAndPlaceholders() throws Exception {
        Map<String, Map<String, String>> byLang = new HashMap<>();
        for (String lang : AuthLanguages.SUPPORTED_LANGUAGES) {
            byLang.put(lang, loadLang(lang));
        }

        Map<String, String> baseline = byLang.get("en_us");
        assertNotNull(baseline, "en_us baseline must exist");

        for (String lang : AuthLanguages.SUPPORTED_LANGUAGES) {
            Map<String, String> current = byLang.get(lang);
            assertNotNull(current, "Missing language map for " + lang);
            assertEquals(baseline.keySet(), current.keySet(), "Key set mismatch for language " + lang);

            for (String key : baseline.keySet()) {
                String value = current.get(key);
                assertNotNull(value, "Null value for " + lang + ":" + key);
                assertFalse(value.isBlank(), "Blank value for " + lang + ":" + key);
                assertEquals(
                        countPlaceholders(baseline.get(key)),
                        countPlaceholders(value),
                        "Placeholder count mismatch for " + lang + ":" + key);
            }
        }
    }

    private static Map<String, String> loadLang(String lang) throws Exception {
        String resourcePath = "assets/mixauth/lang/" + lang + ".json";
        try (InputStream stream = AuthTranslationsConsistencyTest.class.getClassLoader()
                .getResourceAsStream(resourcePath)) {
            assertNotNull(stream, "Missing lang resource: " + resourcePath);
            try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
                Map<String, String> map = new HashMap<>();
                for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                    map.put(entry.getKey(), entry.getValue().getAsString());
                }
                return map;
            }
        }
    }

    private static int countPlaceholders(String template) {
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}
