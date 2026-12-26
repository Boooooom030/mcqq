package io.github.theword.mcqq.core;

import static org.junit.jupiter.api.Assertions.*;

import io.github.theword.mcqq.core.command.CommandTree;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MentionAndMembersTest {

    @Test
    void rewritesNameAliasQqOpenidAndPreservesPlainText() {
        MentionDirectory dir = new MentionDirectory();
        String scope = "app\nGROUP\ng1";

        dir.configure(scope, new BridgeConfig.MentionEntry(
            "小明",
            "E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6",
            "123456789",
            List.of("明明", "xiaoming")
        ));
        dir.configure(scope, new BridgeConfig.MentionEntry("小王", "", "555666777", List.of()));
        dir.learn(scope, "F0E1D2C3B4A5968778695A4B3C2D1E0F", "小王");
        dir.learn(scope, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "小红");

        // @name
        McMentions.Result r1 = McMentions.rewrite("[MC] Steve: @小明 看看这个", dir, scope);
        assertTrue(r1.mentioned());
        assertFalse(r1.usedRawNumericId());
        assertEquals("[MC] Steve: <qqbot-at-user id=\"E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6\" /> 看看这个", r1.text());
        assertEquals("[MC] Steve: @小明 看看这个", r1.plainText());

        // @alias
        McMentions.Result r2 = McMentions.rewrite("[MC] Steve: @明明 来打龙", dir, scope);
        assertTrue(r2.mentioned());
        assertEquals("[MC] Steve: <qqbot-at-user id=\"E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6\" /> 来打龙", r2.text());

        // @qq mapped directly in config
        McMentions.Result r3 = McMentions.rewrite("[MC] Steve: @123456789 收到", dir, scope);
        assertTrue(r3.mentioned());
        assertFalse(r3.usedRawNumericId());
        assertEquals("[MC] Steve: <qqbot-at-user id=\"E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6\" /> 收到", r3.text());
        assertEquals("[MC] Steve: @123456789 收到", r3.plainText());

        // @qq cross-linked with learned openid by nickname
        McMentions.Result r4 = McMentions.rewrite("[MC] Steve: @555666777 组队吗", dir, scope);
        assertTrue(r4.mentioned());
        assertFalse(r4.usedRawNumericId());
        assertEquals("[MC] Steve: <qqbot-at-user id=\"F0E1D2C3B4A5968778695A4B3C2D1E0F\" /> 组队吗", r4.text());

        // @learned openid directly
        McMentions.Result r5 = McMentions.rewrite("[MC] Steve: @AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA 你好", dir, scope);
        assertTrue(r5.mentioned());
        assertFalse(r5.usedRawNumericId());
        assertEquals("[MC] Steve: <qqbot-at-user id=\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\" /> 你好", r5.text());

        // Raw 32-hex openid not in directory
        MentionDirectory empty = new MentionDirectory();
        McMentions.Result r6 = McMentions.rewrite("[MC] Steve: @0123456789abcdef0123456789ABCDEF hi", empty, scope);
        assertTrue(r6.mentioned());
        assertFalse(r6.usedRawNumericId());
        assertEquals("[MC] Steve: <qqbot-at-user id=\"0123456789abcdef0123456789ABCDEF\" /> hi", r6.text());
        assertEquals("[MC] Steve: @0123456789abcdef0123456789ABCDEF hi", r6.plainText());

        // Raw QQ number not in directory
        McMentions.Result r7 = McMentions.rewrite("[MC] Steve: @987654321 快上线", empty, scope);
        assertTrue(r7.mentioned());
        assertTrue(r7.usedRawNumericId());
        assertEquals("[MC] Steve: <qqbot-at-user id=\"987654321\" /> 快上线", r7.text());
        assertEquals("[MC] Steve: @987654321 快上线", r7.plainText());

        // Email address should NOT trigger mention
        McMentions.Result r8 = McMentions.rewrite("[MC] Steve: contact test@123456.com", empty, scope);
        assertFalse(r8.mentioned());
        assertEquals("[MC] Steve: contact test@123456.com", r8.text());
    }

    @Test
    void memberLinesIncludeOpenIdQqAndAmbiguousCandidates(@TempDir Path tempDir) throws Exception {
        Path mcqqDir = tempDir.resolve("mcqq");
        Files.createDirectories(mcqqDir);
        String yaml = """
            bots:
              - id: main
                app-id: "102000001"
                secret: ""
                groups:
                  - group-openid: "GROUP_1"
                    label: "MC 主群"
                    mentions:
                      小明:
                        openid: "E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6"
                        qq: "123456789"
                        aliases: ["明明"]
            """;
        Files.writeString(mcqqDir.resolve("config.yml"), yaml, StandardCharsets.UTF_8);

        MinecraftPlatform platform = new MinecraftPlatform() {
            @Override
            public String label() {
                return "test-1.20.1";
            }

            @Override
            public Path configDir() {
                return tempDir;
            }

            @Override
            public void broadcast(String line) {
            }

            @Override
            public void onMainThread(Runnable task) {
                task.run();
            }

            @Override
            public void registerCommands(CommandTree tree) {
            }
        };

        Bridge bridge = new Bridge(platform);
        try {
            bridge.start();
            assertTrue(bridge.isRunning());
            String scope = "102000001\nGROUP\nGROUP_1";
            bridge.mentionDirectory().learn(scope, "F9E8D7C6B5A4938271605F4E3D2C1B0A", "小红");
            bridge.mentionDirectory().learn(scope, "11111111111111111111111111111111", "张三");
            bridge.mentionDirectory().learn(scope, "22222222222222222222222222222222", "张三");

            List<String> lines = bridge.memberLines();
            String joined = String.join("\n", lines);

            assertTrue(joined.contains("[MC 主群]"), joined);
            assertTrue(joined.contains("小明 (明明) | openid: E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6 | qq: 123456789 [配置]"), joined);
            assertTrue(joined.contains("小红 | openid: F9E8D7C6B5A4938271605F4E3D2C1B0A [自动记住]"), joined);
            assertTrue(joined.contains("张三"), joined);
            assertTrue(joined.contains("openid: 11111111111111111111111111111111"), joined);
            assertTrue(joined.contains("openid: 22222222222222222222222222222222"), joined);
        } finally {
            bridge.stop();
        }
    }
}
