package io.github.theword.mcqq.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MemberConfigTest {

    @Test
    void parsesAllMentionFormats(@TempDir Path tempDir) throws Exception {
        String yaml = """
            bots:
              - id: main
                app-id: "102000001"
                secret: "test-secret"
                groups:
                  - group-openid: "GROUP_OPENID_1"
                    label: "MC 主群"
                    mentions:
                      小明: "E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6"
                      "123456789": "A1B2C3D4E5F6A7B8C9D0E1F2A3B4C5D6"
                      小王: "555666777"
                      小李: 888999000
                      小红:
                        openid: "F9E8D7C6B5A4938271605F4E3D2C1B0A"
                        qq: "246813579"
                        aliases: ["红姐", "xiaohong"]
                      老张:
                        member-openid: "11223344556677889900AABBCCDDEEFF"
                        uin: "135792468"
                        alias: "张哥"
                      无效项:
                        aliases: ["nobody"]
            """;
        Path cfg = tempDir.resolve("config.yml");
        Files.writeString(cfg, yaml, StandardCharsets.UTF_8);

        BridgeConfig config = BridgeConfig.parse(cfg);
        assertEquals(1, config.bots().size());
        BridgeConfig.Group group = config.group("GROUP_OPENID_1").orElseThrow();
        List<BridgeConfig.MentionEntry> entries = group.mentionEntries();
        assertEquals(6, entries.size());

        // 1. Simple openid
        assertEquals("小明", entries.get(0).name());
        assertEquals("E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6", entries.get(0).openid());
        assertEquals("", entries.get(0).qq());

        // 2. QQ -> openid
        assertEquals("123456789", entries.get(1).name());
        assertEquals("A1B2C3D4E5F6A7B8C9D0E1F2A3B4C5D6", entries.get(1).openid());
        assertEquals("123456789", entries.get(1).qq());

        // 3. Name -> quoted QQ
        assertEquals("小王", entries.get(2).name());
        assertEquals("", entries.get(2).openid());
        assertEquals("555666777", entries.get(2).qq());

        // 4. Name -> numeric QQ
        assertEquals("小李", entries.get(3).name());
        assertEquals("", entries.get(3).openid());
        assertEquals("888999000", entries.get(3).qq());

        // 5. Rich object with openid, qq, aliases
        assertEquals("小红", entries.get(4).name());
        assertEquals("F9E8D7C6B5A4938271605F4E3D2C1B0A", entries.get(4).openid());
        assertEquals("246813579", entries.get(4).qq());
        assertEquals(List.of("红姐", "xiaohong"), entries.get(4).aliases());

        // 6. Rich object with alternate keys
        assertEquals("老张", entries.get(5).name());
        assertEquals("11223344556677889900AABBCCDDEEFF", entries.get(5).openid());
        assertEquals("135792468", entries.get(5).qq());
        assertEquals(List.of("张哥"), entries.get(5).aliases());

        // Invalid entry reported in problems
        assertTrue(config.problems().stream().anyMatch(p -> p.contains("无效项")));
    }

    @Test
    void defaultTemplatesAndBackwardCompatSendToQq(@TempDir Path tempDir) throws Exception {
        String yaml = """
            bots:
              - id: main
                app-id: "102000001"
                secret: "test-secret"
                groups:
                  - group-openid: "G_DEFAULT"
                    label: "默认群"
                  - group-openid: "G_LEGACY"
                    label: "旧版配置群"
                    send-to-qq: [chat, join, quit, death]
                  - group-openid: "G_JOIN_ONLY"
                    label: "仅进退群"
                    send-to-qq: [join, quit]
                  - group-openid: "G_SILENCED"
                    label: "静音图片展示群"
                    send-to-qq: [chat, join, quit, death]
                    templates:
                      mc-image: ""
                      mc-showcase: ""
            """;
        Path cfg = tempDir.resolve("config.yml");
        Files.writeString(cfg, yaml, StandardCharsets.UTF_8);

        BridgeConfig config = BridgeConfig.parse(cfg);
        assertEquals("[MC] {player} 分享了图片：{text}", config.globalTemplate(Templates.MC_IMAGE));
        assertEquals("[MC] {player} 展示了 {text}", config.globalTemplate(Templates.MC_SHOWCASE));

        // Omitted send-to-qq includes all 6
        BridgeConfig.Group gDefault = config.group("G_DEFAULT").orElseThrow();
        assertTrue(gDefault.sendsToQq(BridgeConfig.McEvent.IMAGE));
        assertTrue(gDefault.sendsToQq(BridgeConfig.McEvent.SHOWCASE));
        assertTrue(gDefault.sendEvents().contains(BridgeConfig.McEvent.IMAGE));
        assertTrue(gDefault.sendEvents().contains(BridgeConfig.McEvent.SHOWCASE));

        // Legacy config [chat, join, quit, death] still forwards IMAGE & SHOWCASE
        BridgeConfig.Group gLegacy = config.group("G_LEGACY").orElseThrow();
        assertTrue(gLegacy.sendsToQq(BridgeConfig.McEvent.IMAGE));
        assertTrue(gLegacy.sendsToQq(BridgeConfig.McEvent.SHOWCASE));

        // Join/quit-only group does NOT forward IMAGE or SHOWCASE
        BridgeConfig.Group gJoinOnly = config.group("G_JOIN_ONLY").orElseThrow();
        assertFalse(gJoinOnly.sendsToQq(BridgeConfig.McEvent.IMAGE));
        assertFalse(gJoinOnly.sendsToQq(BridgeConfig.McEvent.SHOWCASE));

        // Explicitly silenced templates return empty string
        assertEquals("", config.template("G_SILENCED", Templates.MC_IMAGE));
        assertEquals("", config.template("G_SILENCED", Templates.MC_SHOWCASE));
    }
}
