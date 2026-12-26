package io.github.theword.mcqq.core;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Templates {
    public static final String QQ_CHAT = "qq-chat";
    public static final String QQ_ATTACHMENT = "qq-attachment";
    public static final String QQ_IMAGE = "qq-image";
    public static final String QQ_MEMBER_ADD = "qq-member-add";
    public static final String QQ_MEMBER_REMOVE = "qq-member-remove";
    public static final String MC_CHAT = "mc-chat";
    public static final String MC_JOIN = "mc-join";
    public static final String MC_QUIT = "mc-quit";
    public static final String MC_DEATH = "mc-death";
    public static final String MC_IMAGE = "mc-image";
    public static final String MC_SHOWCASE = "mc-showcase";
    public static final String MENTION_USER = "mention-user";
    public static final String MENTION_CHANNEL = "mention-channel";
    public static final String MENTION_EMOJI = "mention-emoji";
    public static final String MENTION_EVERYONE = "mention-everyone";

    public static final Set<String> KNOWN = Set.of(
        "group", "user", "text", "count", "member", "player", "killer",
        "platform", "time", "name", "id", "url", "file", "width", "height"
    );

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Map<String, String> DEFAULTS = buildDefaults();

    private Templates() {
    }

    private static Map<String, String> buildDefaults() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(QQ_CHAT, "§b[QQ {group}]§r {user}§7:§r {text}");
        map.put(QQ_ATTACHMENT, "§b[QQ {group}]§r {user} 发了 {count} 个附件（文字里不含它们）");
        map.put(QQ_IMAGE, "§b[QQ {group}]§r {user} 发了图片§7:§r [[CICode,url={url},name=图片]]");
        map.put(QQ_MEMBER_ADD, "§8[QQ {group}] {member} 进了群§r");
        map.put(QQ_MEMBER_REMOVE, "§8[QQ {group}] {member} 退了群§r");
        map.put(MC_CHAT, "[MC] {player}: {text}");
        map.put(MC_JOIN, "[MC] {player} 加入了世界");
        map.put(MC_QUIT, "[MC] {player} 离开了世界");
        map.put(MC_DEATH, "[MC] {player} 死亡（{killer}）");
        map.put(MC_IMAGE, "[MC] {player} 分享了图片：{text}");
        map.put(MC_SHOWCASE, "[MC] {player} 展示了 {text}");
        map.put(MENTION_USER, "§a@{name}§r");
        map.put(MENTION_CHANNEL, "§b#{id}§r");
        map.put(MENTION_EMOJI, "[表情]");
        map.put(MENTION_EVERYONE, "§e@所有人§r");
        return Collections.unmodifiableMap(map);
    }

    public static Map<String, String> defaults() {
        return DEFAULTS;
    }

    public static List<String> keys() {
        return List.copyOf(DEFAULTS.keySet());
    }

    public static String mcKey(BridgeConfig.McEvent event) {
        return "mc-" + event.name().toLowerCase(Locale.ROOT);
    }

    public static Map<String, String> withContext(Map<String, String> values, String platformLabel) {
        Map<String, String> all = new LinkedHashMap<>();
        all.put("platform", platformLabel);
        all.put("time", LocalTime.now().format(TIME_FORMAT));
        all.putAll(values);
        return all;
    }

    public static String render(String template, Map<String, String> values) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String value = values.get(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? matcher.group(0) : value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    public static Set<String> placeholders(String template) {
        Set<String> names = new LinkedHashSet<>();
        if (template == null) {
            return names;
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    public static Set<String> unknown(String template) {
        Set<String> unknown = placeholders(template);
        unknown.removeAll(KNOWN);
        return unknown;
    }

    public static Map<String, String> values(String... keyValuePairs) {
        if (keyValuePairs.length % 2 != 0) {
            throw new IllegalArgumentException("values() takes key/value pairs");
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < keyValuePairs.length; i += 2) {
            values.put(keyValuePairs[i], keyValuePairs[i + 1]);
        }
        return values;
    }
}
