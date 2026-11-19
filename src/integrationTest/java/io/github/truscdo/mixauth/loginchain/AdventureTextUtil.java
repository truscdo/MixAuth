package io.github.truscdo.mixauth.loginchain;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.TranslationArgument;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 跨 Adventure 4.x / 5.x 递归纯文本提取工具，并剥离旧版 {@code §} 格式控制码。
 */
public final class AdventureTextUtil {

    private static final Pattern LEGACY_SECTION_PATTERN = Pattern.compile("§[0-9a-fk-orA-FK-OR]");

    private AdventureTextUtil() {
    }

    public static String toPlainText(Component component) {
        if (component == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendPlainText(component, sb);
        return stripSectionCodes(sb.toString());
    }

    public static String stripSectionCodes(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return LEGACY_SECTION_PATTERN.matcher(text).replaceAll("");
    }

    private static void appendPlainText(Component component, StringBuilder sb) {
        if (component instanceof TextComponent text) {
            sb.append(text.content());
        } else if (component instanceof TranslatableComponent translatable) {
            String base = translatable.fallback();
            if (base == null || base.isEmpty()) {
                base = translatable.key();
            }
            List<TranslationArgument> args = translatable.arguments();
            if (args.isEmpty()) {
                sb.append(base);
            } else {
                sb.append(formatTranslatable(base, args));
            }
        }
        for (Component child : component.children()) {
            appendPlainText(child, sb);
        }
    }

    private static String formatTranslatable(String base, List<TranslationArgument> args) {
        if (base.contains("%")) {
            String result = base;
            for (int i = 0; i < args.size(); i++) {
                String argText = toPlainTextNoStrip(args.get(i).asComponent());
                String indexed = "%" + (i + 1) + "$s";
                if (result.contains(indexed)) {
                    result = result.replace(indexed, argText);
                } else if (result.contains("%s")) {
                    int idx = result.indexOf("%s");
                    result = result.substring(0, idx) + argText + result.substring(idx + 2);
                } else {
                    result = result + " " + argText;
                }
            }
            return result;
        }
        StringBuilder sb = new StringBuilder(base);
        for (TranslationArgument arg : args) {
            sb.append(' ').append(toPlainTextNoStrip(arg.asComponent()));
        }
        return sb.toString();
    }

    private static String toPlainTextNoStrip(Component component) {
        if (component == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendPlainText(component, sb);
        return sb.toString();
    }
}
