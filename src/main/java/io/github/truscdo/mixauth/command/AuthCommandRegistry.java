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
     * 处理 Brigadier 在父节点遇到单个尾随 ASCII 半角空格时（{@code reader.canRead(2) == false}）
     * 不下钻子节点、导致 {@code Commands.finishParsing} 报错的问题：
     * 仅当未消费尾部全为 ASCII 半角空格且当前匹配节点为 MixAuth 认证命令时，去掉尾随空格重解析以触发父节点 {@code .executes(...)}。
     * 节点按实例（而非名称）与当前分发器中的节点比对，避免误处理其他 mod 注册的同名命令。
     */
    public static void onCommand(CommandEvent event) {
        if (event.isCanceled()) {
            return;
        }
        ParseResults<CommandSourceStack> parseResults = event.getParseResults();
        ImmutableStringReader reader = parseResults.getReader();
        if (!reader.canRead() || !isAsciiSpacesOnly(reader.getRemaining())) {
            return;
        }
        CommandSourceStack source = parseResults.getContext().getSource();
        if (source == null || source.getServer() == null) {
            return;
        }
        CommandDispatcher<CommandSourceStack> dispatcher = source.getServer().getCommands().getDispatcher();
        if (!isAuthTrailingSpaceTarget(dispatcher.getRoot(), parseResults.getContext().getNodes())) {
            return;
        }
        String consumed = reader.getString().substring(0, reader.getCursor());
        event.setParseResults(dispatcher.parse(consumed, source));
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
     * 判断已匹配节点路径是否为需要处理尾随空格的 MixAuth 命令（包级可见，便于单元测试）。
     */
    static <S> boolean isAuthTrailingSpaceTarget(CommandNode<S> root, List<ParsedCommandNode<S>> nodes) {
        if (root == null || nodes == null || nodes.isEmpty()) {
            return false;
        }
        int size = nodes.size();
        CommandNode<S> first = nodes.get(0).getNode();
        if (size == 1) {
            return first == root.getChild("login") || first == root.getChild("register");
        }
        CommandNode<S> auth = root.getChild("auth");
        if (auth == null || first != auth) {
            return false;
        }
        CommandNode<S> second = nodes.get(1).getNode();
        if (size == 2) {
            return second == auth.getChild("changepassword")
                    || second == auth.getChild("setpassword")
                    || second == auth.getChild("remove");
        }
        CommandNode<S> setPassword = auth.getChild("setpassword");
        return size == 3
                && setPassword != null
                && second == setPassword
                && nodes.get(2).getNode() == setPassword.getChild("target");
    }
}
