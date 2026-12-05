package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ImmutableStringReader;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.neoforged.neoforge.event.CommandEvent;

import java.util.List;

/**
 * 认证相关命令的注册门面与尾随半角空格规范化处理。
 */
public final class AuthCommandRegistry {
    private AuthCommandRegistry() {
    }

    public static void registerAll(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(RegisterCommand.builder());
        dispatcher.register(LoginCommand.builder());
        dispatcher.register(AuthCommands.builder());
    }

    /**
     * 统一规范化 MixAuth 命令末尾的连续 ASCII 半角空格（U+0020）：
     *
     * <p>
     * <ul>
     *   <li>单尾随空格时，Brigadier 因 {@code reader.canRead(2) == false} 不下钻子节点，导致
     *       {@code Commands.finishParsing} 报错；</li>
     *   <li>多尾随空格时，{@code word()} / {@code string()} / {@code greedyString()} 会跳过首个分隔空格并将后续空格
     *       消费为空串或空白，导致错过父节点 {@code .executes(...)} 或令末级参数接到空串。</li>
     * </ul>
     *
     * <p>
     * 仅在无解析异常（保留如未闭合引号等原生错误）、完整输入末尾为 ASCII 半角空格、未消费尾部也全为半角空格且节点属于
     * MixAuth 命令实例时，剥离整行末尾全部半角空格并重解析。引号内空格及参数中间的多空格（与原版 Brigadier
     * 一致；密码中间的多空格由 {@code PasswordCommandParser} 自处理）均不改写。
     */
    public static void onCommand(CommandEvent event) {
        if (event.isCanceled()) {
            return;
        }
        ParseResults<CommandSourceStack> parseResults = event.getParseResults();
        CommandSourceStack source = parseResults.getContext().getSource();
        if (source == null || source.getServer() == null) {
            return;
        }
        CommandDispatcher<CommandSourceStack> dispatcher = source.getServer().getCommands().getDispatcher();
        ParseResults<CommandSourceStack> normalized = normalizeTrailingSpaces(dispatcher, parseResults);
        if (normalized != parseResults) {
            event.setParseResults(normalized);
        }
    }

    /**
     * 对 MixAuth 命令剥离末尾连续 ASCII 半角空格并重解析；无需处理时原样返回 {@code parseResults}（便于纯单元测试）。
     */
    static <S> ParseResults<S> normalizeTrailingSpaces(
            CommandDispatcher<S> dispatcher,
            ParseResults<S> parseResults) {
        if (dispatcher == null || parseResults == null || !parseResults.getExceptions().isEmpty()) {
            return parseResults;
        }
        ImmutableStringReader reader = parseResults.getReader();
        String fullInput = reader.getString();
        if (!endsWithAsciiSpace(fullInput)) {
            return parseResults;
        }
        if (reader.canRead() && !isAsciiSpacesOnly(reader.getRemaining())) {
            return parseResults;
        }
        if (!isAuthTrailingSpaceTarget(dispatcher.getRoot(), parseResults.getContext().getNodes())) {
            return parseResults;
        }
        String stripped = stripTrailingAsciiSpaces(fullInput);
        if (stripped.isEmpty() || stripped.equals(fullInput)) {
            return parseResults;
        }
        return dispatcher.parse(stripped, parseResults.getContext().getSource());
    }

    private static boolean endsWithAsciiSpace(String text) {
        return text != null && !text.isEmpty() && text.charAt(text.length() - 1) == ' ';
    }

    private static String stripTrailingAsciiSpaces(String text) {
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == ' ') {
            end--;
        }
        return text.substring(0, end);
    }

    private static boolean isAsciiSpacesOnly(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != ' ') {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断已匹配节点路径是否为需要规范化尾随空格的 MixAuth 命令（按实例比对，避免误触其他 mod 同名命令）。
     */
    static <S> boolean isAuthTrailingSpaceTarget(CommandNode<S> root, List<ParsedCommandNode<S>> nodes) {
        if (root == null || nodes == null || nodes.isEmpty()) {
            return false;
        }
        if (matchesChildChain(root, nodes, "login", "password")
                || matchesChildChain(root, nodes, "register", "passwords")) {
            return true;
        }
        if (nodes.size() < 2) {
            return false;
        }
        return matchesChildChain(root, nodes, "auth", "changepassword", "passwords")
                || matchesChildChain(root, nodes, "auth", "setpassword", "target", "passwords")
                || matchesChildChain(root, nodes, "auth", "remove", "target")
                || matchesChildChain(root, nodes, "auth", "whitelist", "add", "mode", "player")
                || matchesChildChain(root, nodes, "auth", "whitelist", "remove", "mode", "target")
                || matchesChildChain(root, nodes, "auth", "whitelist", "list");
    }

    private static <S> boolean matchesChildChain(
            CommandNode<S> root,
            List<ParsedCommandNode<S>> nodes,
            String... childNames) {
        CommandNode<S> current = root;
        for (int i = 0; i < childNames.length; i++) {
            if (i >= nodes.size()) {
                return true;
            }
            CommandNode<S> expected = current.getChild(childNames[i]);
            if (expected == null || nodes.get(i).getNode() != expected) {
                return false;
            }
            current = expected;
        }
        return nodes.size() == childNames.length;
    }
}
