package io.github.truscdo.mixauth.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.ParsedCommandNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.mojang.brigadier.builder.LiteralArgumentBuilder.literal;
import static com.mojang.brigadier.builder.RequiredArgumentBuilder.argument;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("AuthCommandRegistry — 单/多尾随空格重解析与节点实例判定")
class AuthCommandRegistryTest {

    /** 构造与 MixAuth 结构一致的纯 Brigadier 命令树（不依赖 Minecraft）。 */
    private static CommandDispatcher<Object> authLikeDispatcher() {
        CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        dispatcher.register(literal("login").executes(c -> 1)
                .then(argument("password", StringArgumentType.greedyString()).executes(c -> 1)));
        dispatcher.register(literal("register").executes(c -> 1)
                .then(argument("passwords", StringArgumentType.greedyString()).executes(c -> 1)));
        dispatcher.register(literal("auth")
                .then(literal("changepassword").executes(c -> 1)
                        .then(argument("passwords", StringArgumentType.greedyString()).executes(c -> 1)))
                .then(literal("setpassword").executes(c -> 1)
                        .then(argument("target", StringArgumentType.string()).executes(c -> 1)
                                .then(argument("passwords", StringArgumentType.greedyString())
                                        .executes(c -> 1))))
                .then(literal("remove").executes(c -> 1)
                        .then(argument("target", StringArgumentType.string()).executes(c -> 1)))
                .then(literal("whitelist").executes(c -> 1)
                        .then(literal("add").executes(c -> 1)
                                .then(argument("mode", StringArgumentType.word()).executes(c -> 1)
                                        .then(argument("player", StringArgumentType.string()).executes(c -> 1))))
                        .then(literal("remove").executes(c -> 1)
                                .then(argument("mode", StringArgumentType.word()).executes(c -> 1)
                                        .then(argument("target", StringArgumentType.string()).executes(c -> 1))))
                        .then(literal("list").executes(c -> 1))));
        dispatcher.register(literal("other").then(literal("changepassword").executes(c -> 1)));
        return dispatcher;
    }

    private static List<ParsedCommandNode<Object>> nodes(CommandDispatcher<Object> dispatcher, String input) {
        return dispatcher.parse(input, new Object()).getContext().getNodes();
    }

    @Test
    void matchesAllAuthCommandNodesWithTrailingSpaces() {
        CommandDispatcher<Object> d = authLikeDispatcher();
        for (String input : new String[] {
                "login ", "login  ", "register ", "register  ",
                "auth changepassword ", "auth changepassword  ",
                "auth setpassword ", "auth setpassword  ", "auth setpassword   ",
                "auth setpassword Steve ", "auth setpassword Steve  ",
                "auth remove ", "auth remove  ", "auth remove Steve ",
                "auth whitelist ", "auth whitelist  ",
                "auth whitelist add ", "auth whitelist add  ", "auth whitelist add   ",
                "auth whitelist add ONLINE ", "auth whitelist add ONLINE  ", "auth whitelist add ONLINE Steve ",
                "auth whitelist remove ", "auth whitelist remove  ",
                "auth whitelist remove OFFLINE ", "auth whitelist remove OFFLINE  ",
                "auth whitelist remove OFFLINE Steve ",
                "auth whitelist list ", "auth whitelist list  " }) {
            assertTrue(AuthCommandRegistry.isAuthTrailingSpaceTarget(d.getRoot(), nodes(d, input)),
                    "expected trailing-space target for '" + input + "'");
        }
    }

    @Test
    void normalizesSingleAndMultipleTrailingSpacesUniformly() {
        CommandDispatcher<Object> d = authLikeDispatcher();
        Object source = new Object();

        String[][] cases = new String[][] {
                { "login ", "login" },
                { "login   ", "login" },
                { "register  ", "register" },
                { "auth changepassword  ", "auth changepassword" },
                { "auth setpassword  ", "auth setpassword" },
                { "auth setpassword   ", "auth setpassword" },
                { "auth setpassword Steve  ", "auth setpassword Steve" },
                { "auth setpassword \"中文 玩家\"  ", "auth setpassword \"中文 玩家\"" },
                { "auth remove  ", "auth remove" },
                { "auth remove Steve  ", "auth remove Steve" },
                { "auth whitelist  ", "auth whitelist" },
                { "auth whitelist add  ", "auth whitelist add" },
                { "auth whitelist add   ", "auth whitelist add" },
                { "auth whitelist add ONLINE  ", "auth whitelist add ONLINE" },
                { "auth whitelist add ONLINE Steve  ", "auth whitelist add ONLINE Steve" },
                { "auth whitelist remove  ", "auth whitelist remove" },
                { "auth whitelist remove OFFLINE  ", "auth whitelist remove OFFLINE" },
                { "auth whitelist list ", "auth whitelist list" },
                { "auth whitelist list  ", "auth whitelist list" }
        };

        for (String[] pair : cases) {
            ParseResults<Object> initial = d.parse(pair[0], source);
            ParseResults<Object> normalized = AuthCommandRegistry.normalizeTrailingSpaces(d, initial);
            assertEquals(pair[1], normalized.getReader().getString(), "input='" + pair[0] + "'");
            assertFalse(normalized.getReader().canRead(), "remaining='" + normalized.getReader().getRemaining() + "'");
        }

        // 未闭合引号、命令中间多空格报错、其他 mod 命令与裸 auth 均不得改写
        for (String untouched : new String[] {
                "auth remove \"unclosed ",
                "auth  whitelist ",
                "other changepassword ",
                "other changepassword  ",
                "auth ",
                "auth  ",
                "auth whitelist add ONLINE Steve" }) {
            ParseResults<Object> initial = d.parse(untouched, source);
            ParseResults<Object> normalized = AuthCommandRegistry.normalizeTrailingSpaces(d, initial);
            assertSame(initial, normalized, "must not rewrite '" + untouched + "'");
        }
    }

    @Test
    void rejectsUnrelatedAndBareRootNodes() {
        CommandDispatcher<Object> d = authLikeDispatcher();
        for (String input : new String[] {
                "other changepassword ", "auth ", "auth  " }) {
            assertFalse(AuthCommandRegistry.isAuthTrailingSpaceTarget(d.getRoot(), nodes(d, input)),
                    "expected NOT a target for '" + input + "'");
        }
        assertFalse(AuthCommandRegistry.isAuthTrailingSpaceTarget(d.getRoot(), List.of()));
        assertFalse(AuthCommandRegistry.isAuthTrailingSpaceTarget(null, nodes(d, "login ")));
    }

    @Test
    void comparesNodeInstancesNotNames() {
        // 另一个分发器里同名的 login/auth 节点（模拟其他 mod 的同名命令树）不得被识别为 MixAuth 命令。
        CommandDispatcher<Object> mixAuth = authLikeDispatcher();
        CommandDispatcher<Object> foreign = authLikeDispatcher();
        for (String input : new String[] {
                "login ", "auth changepassword ", "auth setpassword Steve ",
                "auth whitelist ", "auth whitelist add ONLINE ", "auth whitelist list " }) {
            assertFalse(AuthCommandRegistry.isAuthTrailingSpaceTarget(mixAuth.getRoot(), nodes(foreign, input)),
                    "same-name foreign nodes must not match for '" + input + "'");
        }
    }
}
