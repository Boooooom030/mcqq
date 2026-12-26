package io.github.theword.mcqq.forge;

import io.github.theword.mcqq.core.command.CommandSource;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

final class ForgeCommandSource implements CommandSource {
    static final int OP_LEVEL = 2;
    private static final Pattern OPENID_PATTERN = Pattern.compile("(openid:\\s*)([A-Za-z0-9_-]{4,})");

    private final CommandSourceStack source;

    ForgeCommandSource(CommandSourceStack source) {
        this.source = source;
    }

    @Override
    public boolean hasPermission(String node) {
        return this.source.hasPermission(OP_LEVEL);
    }

    @Override
    public void reply(String line) {
        this.source.sendSuccess(() -> formatReply(line), false);
    }

    static Component formatReply(String line) {
        if (line == null || line.isEmpty() || !line.contains("openid:")) {
            return Component.literal(line == null ? "" : line);
        }
        Matcher matcher = OPENID_PATTERN.matcher(line);
        if (!matcher.find()) {
            return Component.literal(line);
        }
        MutableComponent root = Component.empty();
        int cursor = 0;
        do {
            int valueStart = matcher.start(2);
            int valueEnd = matcher.end(2);
            String openid = matcher.group(2);
            if (valueStart > cursor) {
                root.append(Component.literal(line.substring(cursor, valueStart)));
            }
            root.append(Component.literal(openid).withStyle(style -> style
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, openid))
                .withHoverEvent(new HoverEvent(
                    HoverEvent.Action.SHOW_TEXT,
                    Component.literal("点击复制 OpenID: " + openid)
                ))
            ));
            cursor = valueEnd;
        } while (matcher.find());
        if (cursor < line.length()) {
            root.append(Component.literal(line.substring(cursor)));
        }
        return root;
    }
}
