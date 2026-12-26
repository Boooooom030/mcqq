package io.github.theword.mcqq.forge;

import static org.junit.jupiter.api.Assertions.*;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import org.junit.jupiter.api.Test;

class ForgeCommandSourceTest {

    @Test
    void formatsOpenIdWithCopyClickEventAndPreservesPlainText() {
        String raw = "[mc-qq]     小明 | openid: E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6 | qq: 123456789 [配置]";
        Component comp = ForgeCommandSource.formatReply(raw);
        assertEquals(raw, comp.getString());

        Component openidPart = comp.getSiblings().stream()
            .filter(c -> "E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6".equals(c.getString()))
            .findFirst()
            .orElseThrow();
        assertNotNull(openidPart.getStyle().getClickEvent());
        assertEquals(ClickEvent.Action.COPY_TO_CLIPBOARD, openidPart.getStyle().getClickEvent().getAction());
        assertEquals("E1A2B3C4D5E6F7A8B9C0D1E2F3A4B5C6", openidPart.getStyle().getClickEvent().getValue());
        assertNotNull(openidPart.getStyle().getHoverEvent());
        assertEquals(HoverEvent.Action.SHOW_TEXT, openidPart.getStyle().getHoverEvent().getAction());
        assertEquals(ChatFormatting.AQUA.getColor(), openidPart.getStyle().getColor().getValue());
        assertTrue(openidPart.getStyle().isUnderlined());

        String plain = "[mc-qq] 普通状态行";
        assertEquals(plain, ForgeCommandSource.formatReply(plain).getString());
    }
}
