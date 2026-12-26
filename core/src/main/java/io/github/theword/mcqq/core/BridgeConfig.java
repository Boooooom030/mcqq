package io.github.theword.mcqq.core;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

public final class BridgeConfig {
    private static final String PLACEHOLDER = "REPLACE_ME";
    private static final String COMMAND_PREFIX_DEFAULT = "/mcc";
    private static final String EXAMPLE_FILE = "config.example.yml";
    private static final String BACKUP_SUFFIX = ".bak";
    private static final List<McEvent> DEFAULT_SEND_EVENTS = List.of(
        McEvent.CHAT, McEvent.JOIN, McEvent.QUIT, McEvent.DEATH, McEvent.IMAGE, McEvent.SHOWCASE
    );

    private final Map<String, Bot> bots;
    private final Map<String, String> templates;
    private final boolean debug;
    private final boolean commandsEnabled;
    private final String commandPrefix;
    private final List<String> problems;

    private BridgeConfig(
        Map<String, Bot> bots,
        Map<String, String> templates,
        boolean debug,
        boolean commandsEnabled,
        String commandPrefix,
        List<String> problems
    ) {
        this.bots = bots;
        this.templates = Collections.unmodifiableMap(new LinkedHashMap<>(templates));
        this.debug = debug;
        this.commandsEnabled = commandsEnabled;
        this.commandPrefix = commandPrefix;
        this.problems = problems;
    }

    public boolean commandsEnabled() {
        return this.commandsEnabled;
    }

    public String commandPrefix() {
        return this.commandPrefix;
    }

    public boolean debug() {
        return this.debug;
    }

    public List<Bot> bots() {
        return List.copyOf(this.bots.values());
    }

    public Map<String, String> templates() {
        return this.templates;
    }

    public String template(String conversationId, String key) {
        Optional<Target> target = this.target(conversationId);
        if (target.isPresent()) {
            String override = target.get().templates().get(key);
            if (override != null) {
                return override;
            }
        }
        return this.globalTemplate(key);
    }

    public String globalTemplate(String key) {
        String configured = this.templates.get(key);
        return configured != null ? configured : Templates.defaults().getOrDefault(key, "");
    }

    public Optional<Group> group(String groupOpenid) {
        for (Bot bot : this.bots.values()) {
            Optional<Group> found = bot.group(groupOpenid);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    public Optional<Target> target(String conversationId) {
        for (Bot bot : this.bots.values()) {
            Optional<Target> found = bot.target(conversationId);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    public List<String> problems() {
        return List.copyOf(this.problems);
    }

    public Optional<Bot> onlyBot() {
        return this.bots.size() == 1 ? Optional.of(this.bots.values().iterator().next()) : Optional.empty();
    }

    public static Path configPath(Path configDir) {
        return configDir.resolve("mcqq").resolve("config.yml");
    }

    public static BridgeConfig load(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        writeExample(path);
        if (Files.exists(path)) {
            syncTemplates(path);
        } else {
            Files.write(path, templateBytes());
            Log.warn("已写出默认配置到 " + path + "；把 app-id、secret 和群的 openid 填进去");
        }
        return parse(path);
    }

    private static byte[] templateBytes() throws IOException {
        try (InputStream template = BridgeConfig.class.getResourceAsStream(Constants.CONFIG_TEMPLATE)) {
            if (template == null) {
                throw new IOException("the packaged config template is missing from the jar");
            }
            return template.readAllBytes();
        }
    }

    private static void writeExample(Path configPath) throws IOException {
        Path example = configPath.resolveSibling(EXAMPLE_FILE);
        byte[] template = templateBytes();
        if (Files.exists(example) && Arrays.equals(Files.readAllBytes(example), template)) {
            return;
        }
        Files.write(example, template);
    }

    @SuppressWarnings("unchecked")
    private static void syncTemplates(Path path) throws IOException {
        Map<String, Object> root = readYaml(path);
        if (root == null) {
            return;
        }
        Object configured = root.get("templates");
        if (configured != null && !(configured instanceof Map)) {
            return;
        }
        Map<String, Object> templates = configured == null
            ? new LinkedHashMap<>()
            : new LinkedHashMap<>((Map<String, Object>) configured);
        List<String> added = new ArrayList<>();
        for (Map.Entry<String, String> entry : Templates.defaults().entrySet()) {
            if (!templates.containsKey(entry.getKey())) {
                templates.put(entry.getKey(), entry.getValue());
                added.add(entry.getKey());
            }
        }
        if (added.isEmpty()) {
            return;
        }
        root.put("templates", templates);
        Path backup = path.resolveSibling(path.getFileName() + BACKUP_SUFFIX);
        Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
        writeYaml(path, root);
        Log.warn("配置里缺了 " + added.size() + " 个模板键，已补进 " + path.getFileName()
            + "（原文件备份在 " + backup.getFileName() + "，带注释的说明见 config.example.yml）："
            + String.join(", ", added));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readYaml(Path path) {
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            Object loaded = new Yaml().load(reader);
            return loaded instanceof Map ? (Map<String, Object>) loaded : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void writeYaml(Path path, Map<String, Object> root) throws IOException {
        writeYaml(path, root, "# 这个文件被 mcqq 补全过：升级时把新增的键加了进来，值就是内置默认（行为与之前一致）。\n");
    }

    private static void writeYaml(Path path, Map<String, Object> root, String why) throws IOException {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        try (BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
            writer.write(why + "# 带注释的完整说明在同目录的 config.example.yml，改动前的版本备份在 " + path.getFileName() + ".bak。\n");
            new Yaml(options).dump(root, writer);
        }
    }

    public static String bindGroup(Path path, String botId, String groupOpenid) throws IOException {
        return bindInto(path, botId, "groups", "group-openid", groupOpenid, "群 ", null);
    }

    public static String bindChannel(Path path, String botId, String guildId, String channelId) throws IOException {
        return bindInto(path, botId, "channels", "channel-id", channelId, "子频道 ", guildId);
    }

    @SuppressWarnings("unchecked")
    private static String bindInto(
        Path path,
        String botId,
        String listKey,
        String keyField,
        String keyValue,
        String labelPrefix,
        String guildId
    ) throws IOException {
        Map<String, Object> root = readYaml(path);
        if (root == null) {
            throw new IOException("读不出 " + path.getFileName() + "（它不是一个 YAML 对象？）");
        }
        if (!(root.get("bots") instanceof List<?> botsList)) {
            throw new IOException(path.getFileName() + " 里没有 bots 段");
        }
        for (Object entry : botsList) {
            if (!(entry instanceof Map<?, ?> rawBot)) {
                continue;
            }
            Map<String, Object> bot = (Map<String, Object>) rawBot;
            if (!botId.equals(text(bot.get("id")))) {
                continue;
            }
            Object configured = bot.get(listKey);
            List<Object> list = configured instanceof List ? new ArrayList<>((List<Object>) configured) : new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> itemMap && keyValue.equals(text(itemMap.get(keyField)))) {
                    throw new IOException("这个目标已经绑在 bot " + botId + " 上了");
                }
            }
            String label = labelPrefix + lastSix(keyValue);
            Map<String, Object> added = new LinkedHashMap<>();
            if (guildId != null && !guildId.isBlank()) {
                added.put("guild-id", guildId);
            }
            added.put(keyField, keyValue);
            added.put("label", label);
            list.add(added);
            bot.put(listKey, list);
            Path backup = path.resolveSibling(path.getFileName() + BACKUP_SUFFIX);
            Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
            writeYaml(path, root, "# 这个文件被 mcqq 改过：/qq bind 把一个目标加了进来。\n");
            return label;
        }
        throw new IOException("配置里没有 id 是 " + botId + " 的 bot");
    }

    private static String lastSix(String id) {
        return id.length() <= 6 ? id : id.substring(id.length() - 6);
    }

    @SuppressWarnings("unchecked")
    public static BridgeConfig parse(Path path) throws IOException {
        Map<String, Object> root;
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            Object loaded = new Yaml().load(reader);
            if (!(loaded instanceof Map<?, ?>)) {
                return new BridgeConfig(
                    Map.of(),
                    Map.of(),
                    false,
                    false,
                    COMMAND_PREFIX_DEFAULT,
                    List.of(path + " 是空的，或者不是一个键值对（YAML 对象）")
                );
            }
            root = (Map<String, Object>) loaded;
        }

        List<String> problems = new ArrayList<>();
        Map<String, Bot> bots = new LinkedHashMap<>();
        Map<String, String> templates = templates(root.get("templates"), "全局", problems);
        Object configuredBots = root.get("bots");
        if (!(configuredBots instanceof List<?> botList)) {
            return new BridgeConfig(
                Map.of(),
                templates,
                truthy(root.get("debug")),
                commandsEnabled(root),
                commandPrefix(root, problems),
                List.of(path + " needs a top-level 'bots:' list")
            );
        }

        for (Object entry : botList) {
            if (!(entry instanceof Map<?, ?> botMap)) {
                problems.add("'bots:' 里有一项不是键值对，已忽略");
                continue;
            }
            String appId = text(botMap.get("app-id"));
            if (appId.isEmpty()) {
                problems.add("有个 bot 没写 app-id，已跳过");
                continue;
            }
            String id = text(botMap.get("id"));
            if (id.isEmpty()) {
                id = appId;
            }
            if (appId.contains(PLACEHOLDER)) {
                problems.add("bot " + id + " 的 app-id 还是模板里的 REPLACE_ME，已跳过");
                continue;
            }
            Map<String, Group> groups = groups(botMap.get("groups"), id, problems);
            Map<String, Channel> channels = channels(botMap.get("channels"), id, problems);
            if (groups.isEmpty() && channels.isEmpty()) {
                problems.add("bot " + id + " 还没绑任何群 —— 在群里 @ 一下机器人然后敲 /qq bind，或把群的 openid 填进 'groups:'");
            }
            if (bots.containsKey(id)) {
                problems.add("bot id 重复：" + id + " —— 后一个生效");
            }
            String secret = text(botMap.get("secret"));
            if (secret.contains(PLACEHOLDER)) {
                problems.add("bot " + id + " 的 secret 还是模板里的 REPLACE_ME");
                secret = "";
            }
            String secretEnv = text(botMap.get("secret-env"));
            if (!secret.isEmpty() && !secretEnv.isEmpty()) {
                problems.add("bot " + id + ": secret 与 secret-env 都填了，用 secret（要改用环境变量就把 secret 删掉）");
            }
            bots.put(id, new Bot(
                id,
                appId,
                secret,
                orDefault(secretEnv, "QQ_BOT_SECRET"),
                groups,
                channels,
                directAccess(botMap.get("direct"), id, problems)
            ));
        }

        if (commandsEnabled(root)
            && bots.values().stream().allMatch(bot ->
                bot.targets().stream().allMatch(t -> t.commandAccess().describe() == null)
                    && bot.directAccess().describe() == null)) {
            problems.add("command.enabled 开着，但没有任何群或频道配了 command（allow / whitelist / roles），所以谁都执行不了命令");
        }

        return new BridgeConfig(
            bots,
            templates,
            truthy(root.get("debug")),
            commandsEnabled(root),
            commandPrefix(root, problems),
            problems
        );
    }

    private static Map<String, Channel> channels(Object configured, String botId, List<String> problems) {
        Map<String, Channel> channels = new LinkedHashMap<>();
        if (configured == null) {
            return channels;
        }
        if (!(configured instanceof List<?> list)) {
            problems.add("bot " + botId + " 的 'channels:' 不是列表，已忽略");
            return channels;
        }
        for (Object entry : list) {
            if (!(entry instanceof Map<?, ?> channelMap)) {
                problems.add("bot " + botId + " 的 'channels:' 里有一项不是键值对，已忽略");
                continue;
            }
            String channelId = text(channelMap.get("channel-id"));
            if (channelId.isEmpty()) {
                problems.add("bot " + botId + " 有个子频道没写 channel-id，已跳过");
                continue;
            }
            if (channelId.contains(PLACEHOLDER)) {
                problems.add("bot " + botId + " 的 channel-id 还是模板里的 REPLACE_ME，已跳过");
                continue;
            }
            String guildId = text(channelMap.get("guild-id"));
            if (guildId.isEmpty()) {
                problems.add("bot " + botId + " 的子频道 " + channelId + " 没写 guild-id（只影响日志与状态里怎么称呼它，不影响桥接）");
            }
            Set<McEvent> send = parseSendToQq(channelMap.get("send-to-qq"), "子频道 " + channelId, problems);
            channels.put(channelId, new Channel(
                guildId,
                channelId,
                text(channelMap.get("label")),
                channelMap.get("receive-from-qq") == null || truthy(channelMap.get("receive-from-qq")),
                send,
                templates(channelMap.get("templates"), "子频道 " + channelId, problems),
                mentions(channelMap.get("mentions"), "子频道 " + channelId, problems),
                commandAccess(channelMap.get("command"), "子频道 " + channelId, problems)
            ));
        }
        return channels;
    }

    private static Map<String, Group> groups(Object configured, String botId, List<String> problems) {
        Map<String, Group> groups = new LinkedHashMap<>();
        if (!(configured instanceof List<?> list)) {
            return groups;
        }
        for (Object entry : list) {
            if (!(entry instanceof Map<?, ?> groupMap)) {
                problems.add("bot " + botId + " 的 'groups:' 里有一项不是键值对，已忽略");
                continue;
            }
            String openid = text(groupMap.get("group-openid"));
            if (openid.isEmpty()) {
                problems.add("bot " + botId + " 有个群没写 group-openid，已跳过");
                continue;
            }
            if (openid.contains(PLACEHOLDER)) {
                problems.add("bot " + botId + " 的 group-openid 还是模板里的 REPLACE_ME，已跳过");
                continue;
            }
            Set<McEvent> send = parseSendToQq(groupMap.get("send-to-qq"), "群 " + openid, problems);
            groups.put(openid, new Group(
                openid,
                text(groupMap.get("label")),
                groupMap.get("receive-from-qq") == null || truthy(groupMap.get("receive-from-qq")),
                send,
                templates(groupMap.get("templates"), "群 " + openid, problems),
                mentions(groupMap.get("mentions"), "群 " + openid, problems),
                commandAccess(groupMap.get("command"), "群 " + openid, problems)
            ));
        }
        return groups;
    }

    private static Set<McEvent> parseSendToQq(Object sendTo, String where, List<String> problems) {
        Set<McEvent> send = new LinkedHashSet<>();
        if (sendTo instanceof List<?> list) {
            for (Object name : list) {
                Optional<McEvent> event = McEvent.parse(text(name));
                if (event.isPresent()) {
                    send.add(event.get());
                } else {
                    problems.add(where + " 订阅了未知的事件 '" + text(name) + "'，已忽略");
                }
            }
        } else if (sendTo == null) {
            send.addAll(DEFAULT_SEND_EVENTS);
        }
        return send;
    }

    private static Map<String, String> templates(Object configured, String where, List<String> problems) {
        Map<String, String> templates = new LinkedHashMap<>();
        if (configured == null) {
            return templates;
        }
        if (!(configured instanceof Map<?, ?> map)) {
            problems.add(where + " 的 templates 不是键值对，已忽略");
            return templates;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = text(entry.getKey());
            if (!Templates.keys().contains(key)) {
                problems.add(where + " 的 templates 里有未知的键 '" + key + "'，已忽略（可用：" + String.join(", ", Templates.keys()) + "）");
                continue;
            }
            String value = text(entry.getValue());
            Set<String> unknown = Templates.unknown(value);
            if (!unknown.isEmpty()) {
                problems.add(where + " 的模板 " + key + " 用了不存在的占位符 " + unknown + "（可用：" + String.join(", ", Templates.KNOWN) + "）");
            }
            templates.put(key, value);
        }
        return templates;
    }

    static boolean isQqNumber(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        int len = trimmed.length();
        if (len < 5 || len > 13 || trimmed.charAt(0) == '0') {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = trimmed.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static List<MentionEntry> mentions(Object configured, String where, List<String> problems) {
        List<MentionEntry> entries = new ArrayList<>();
        if (configured == null) {
            return entries;
        }
        if (!(configured instanceof Map<?, ?> map)) {
            problems.add(where + " 的 mentions 不是键值对（写法：名字: openid 或 名字: { openid, qq, aliases }），已忽略");
            return entries;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String rawKey = stripLeadingAt(text(entry.getKey()));
            if (rawKey.isEmpty()) {
                problems.add(where + " 的 mentions 里有一项没写名字，已忽略");
                continue;
            }
            Object rawVal = entry.getValue();
            if (rawVal instanceof Map<?, ?> obj) {
                String openid = firstNonEmpty(
                    text(obj.get("openid")),
                    text(obj.get("member-openid")),
                    text(obj.get("member_openid"))
                );
                String qq = firstNonEmpty(
                    text(obj.get("qq")),
                    text(obj.get("uin")),
                    text(obj.get("qq-number")),
                    text(obj.get("qq_number"))
                );
                if (qq.isEmpty() && isQqNumber(rawKey)) {
                    qq = rawKey;
                }
                List<String> aliases = parseAliases(obj.get("aliases"), obj.get("alias"));
                if (openid.isEmpty() && qq.isEmpty()) {
                    problems.add(where + " 的 mentions." + rawKey + " 必须至少填写 openid 或 qq 之一，已忽略");
                    continue;
                }
                entries.add(new MentionEntry(rawKey, openid, qq, aliases));
            } else {
                String value = text(rawVal);
                if (value.isEmpty()) {
                    problems.add(where + " 的 mentions." + rawKey + " 没写 openid 或 qq，已忽略");
                    continue;
                }
                boolean keyIsQq = isQqNumber(rawKey);
                boolean valIsQq = isQqNumber(value);
                if (valIsQq) {
                    // 形如：小明: "123456789" 或 "123456789": "123456789"
                    entries.add(new MentionEntry(rawKey, "", value, List.of()));
                } else if (keyIsQq) {
                    // 形如："123456789": "<member_openid>"
                    entries.add(new MentionEntry(rawKey, value, rawKey, List.of()));
                } else {
                    // 传统写法：小明: "<member_openid>"
                    entries.add(new MentionEntry(rawKey, value, "", List.of()));
                }
            }
        }
        return entries;
    }

    private static List<String> parseAliases(Object aliasesObj, Object singleAliasObj) {
        Set<String> result = new LinkedHashSet<>();
        addAliasesFrom(aliasesObj, result);
        addAliasesFrom(singleAliasObj, result);
        return List.copyOf(result);
    }

    private static void addAliasesFrom(Object obj, Set<String> target) {
        if (obj == null) {
            return;
        }
        if (obj instanceof List<?> list) {
            for (Object item : list) {
                String cleaned = stripLeadingAt(text(item));
                if (!cleaned.isEmpty()) {
                    target.add(cleaned);
                }
            }
        } else {
            String cleaned = stripLeadingAt(text(obj));
            if (!cleaned.isEmpty()) {
                target.add(cleaned);
            }
        }
    }

    private static String stripLeadingAt(String name) {
        if (name.startsWith("@")) {
            return name.substring(1).trim();
        }
        return name;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isEmpty()) {
                return v;
            }
        }
        return "";
    }

    private static boolean commandsEnabled(Map<String, Object> root) {
        Object configured = root.get("command");
        return configured instanceof Map<?, ?> map && truthy(map.get("enabled"));
    }

    private static String commandPrefix(Map<String, Object> root, List<String> problems) {
        Object configured = root.get("command");
        if (!(configured instanceof Map<?, ?> map)) {
            return COMMAND_PREFIX_DEFAULT;
        }
        String prefix = text(map.get("prefix"));
        if (prefix.isEmpty()) {
            return COMMAND_PREFIX_DEFAULT;
        }
        if (prefix.contains(" ")) {
            problems.add("command.prefix 里有空格（'" + prefix + "'），命令头不能带空格，已按 /mcc 处理");
            return COMMAND_PREFIX_DEFAULT;
        }
        return prefix;
    }

    private static CommandAccess directAccess(Object configured, String botId, List<String> problems) {
        if (!(configured instanceof Map<?, ?> map)) {
            return CommandAccess.NONE;
        }
        if (map.containsKey("allow")) {
            problems.add("bot " + botId + " 的 direct.allow 没有意义 —— 私聊没有身份概念，只认 whitelist，已忽略");
        }
        return new CommandAccess(CommandAccess.Allow.NONE, strings(map.get("whitelist")), Set.of());
    }

    private static CommandAccess commandAccess(Object configured, String where, List<String> problems) {
        if (!(configured instanceof Map<?, ?> map)) {
            return CommandAccess.NONE;
        }
        Set<String> roles = strings(map.get("roles"));
        for (String builtin : List.of("2", "4")) {
            if (roles.contains(builtin)) {
                problems.add(where + " 的 command.roles 里有 '" + builtin + "' —— 群主/管理员由 allow 管，写在这里不生效，可以删掉");
            }
        }
        return new CommandAccess(CommandAccess.Allow.parse(map.get("allow"), where, problems), strings(map.get("whitelist")), roles);
    }

    private static Set<String> strings(Object configured) {
        Set<String> values = new LinkedHashSet<>();
        if (configured instanceof List<?> list) {
            for (Object value : list) {
                String one = text(value);
                if (!one.isEmpty()) {
                    values.add(one);
                }
            }
        }
        return values;
    }

    private static boolean truthy(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = text(value);
        return text.equalsIgnoreCase("true") || text.equalsIgnoreCase("yes") || text.equals("1");
    }

    private static String orDefault(String value, String fallback) {
        return value.isEmpty() ? fallback : value;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static Map<String, String> toLegacyMentionMap(List<MentionEntry> entries) {
        Map<String, String> map = new LinkedHashMap<>();
        for (MentionEntry entry : entries) {
            String id = entry.preferredId();
            if (!entry.name().isEmpty() && !id.isEmpty()) {
                map.put(entry.name(), id);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    public record MentionEntry(String name, String openid, String qq, List<String> aliases) {
        public MentionEntry {
            name = name == null ? "" : name.trim();
            openid = openid == null ? "" : openid.trim();
            qq = qq == null ? "" : qq.trim();
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
        }

        public String preferredId() {
            return !this.openid.isEmpty() ? this.openid : this.qq;
        }
    }

    public interface Target {
        String conversationId();

        Kind kind();

        String label();

        boolean receivesFromQq();

        boolean sendsToQq(McEvent event);

        Set<McEvent> sendEvents();

        Map<String, String> templates();

        Map<String, String> mentions();

        List<MentionEntry> mentionEntries();

        CommandAccess commandAccess();
    }

    public static final class Bot {
        private final String id;
        private final String appId;
        private final String secret;
        private final String secretEnvironmentVariable;
        private final Map<String, Group> groups;
        private final Map<String, Channel> channels;
        private final CommandAccess directAccess;

        Bot(
            String id,
            String appId,
            String secret,
            String secretEnvironmentVariable,
            Map<String, Group> groups,
            Map<String, Channel> channels,
            CommandAccess directAccess
        ) {
            this.id = id;
            this.appId = appId;
            this.secret = secret;
            this.secretEnvironmentVariable = secretEnvironmentVariable;
            this.groups = Collections.unmodifiableMap(new LinkedHashMap<>(groups));
            this.channels = Collections.unmodifiableMap(new LinkedHashMap<>(channels));
            this.directAccess = directAccess;
        }

        public String id() {
            return this.id;
        }

        public String appId() {
            return this.appId;
        }

        public String secret() {
            return this.secret;
        }

        public String secretEnvironmentVariable() {
            return this.secretEnvironmentVariable;
        }

        public List<Group> groups() {
            return List.copyOf(this.groups.values());
        }

        public Optional<Group> group(String groupOpenid) {
            return Optional.ofNullable(this.groups.get(groupOpenid));
        }

        public List<Channel> channels() {
            return List.copyOf(this.channels.values());
        }

        public CommandAccess directAccess() {
            return this.directAccess;
        }

        public Optional<Channel> channel(String channelId) {
            return Optional.ofNullable(this.channels.get(channelId));
        }

        public List<Target> targets() {
            List<Target> all = new ArrayList<>(this.groups.values());
            all.addAll(this.channels.values());
            return List.copyOf(all);
        }

        public Optional<Target> target(String conversationId) {
            Optional<Group> group = this.group(conversationId);
            if (group.isPresent()) {
                return Optional.of(group.get());
            }
            return this.channel(conversationId).map(c -> c);
        }

        @Override
        public String toString() {
            return "Bot{" + this.id + " app=" + this.appId + " groups=" + this.groups.keySet() + "}";
        }
    }

    public enum McEvent {
        CHAT,
        JOIN,
        QUIT,
        DEATH,
        IMAGE,
        SHOWCASE;

        public static Optional<McEvent> parse(String raw) {
            if (raw == null) {
                return Optional.empty();
            }
            String key = raw.trim().toUpperCase(Locale.ROOT);
            for (McEvent event : values()) {
                if (event.name().equals(key)) {
                    return Optional.of(event);
                }
            }
            return Optional.empty();
        }
    }

    public static final class Channel implements Target {
        private final String guildId;
        private final String channelId;
        private final String label;
        private final boolean receiveFromQq;
        private final Set<McEvent> sendToQq;
        private final Map<String, String> templates;
        private final List<MentionEntry> mentionEntries;
        private final Map<String, String> mentions;
        private final CommandAccess commandAccess;

        Channel(
            String guildId,
            String channelId,
            String label,
            boolean receiveFromQq,
            Set<McEvent> sendToQq,
            Map<String, String> templates,
            List<MentionEntry> mentionEntries,
            CommandAccess commandAccess
        ) {
            this.guildId = guildId;
            this.channelId = channelId;
            this.label = label;
            this.receiveFromQq = receiveFromQq;
            this.sendToQq = Collections.unmodifiableSet(new LinkedHashSet<>(sendToQq));
            this.templates = Collections.unmodifiableMap(new LinkedHashMap<>(templates));
            this.mentionEntries = List.copyOf(mentionEntries);
            this.mentions = toLegacyMentionMap(mentionEntries);
            this.commandAccess = commandAccess;
        }

        public String guildId() {
            return this.guildId;
        }

        public String channelId() {
            return this.channelId;
        }

        @Override
        public String conversationId() {
            return this.channelId;
        }

        @Override
        public Kind kind() {
            return Kind.CHANNEL;
        }

        @Override
        public String label() {
            return this.label.isBlank() ? this.channelId : this.label;
        }

        @Override
        public boolean receivesFromQq() {
            return this.receiveFromQq;
        }

        @Override
        public boolean sendsToQq(McEvent event) {
            if (this.sendToQq.contains(event)) {
                return true;
            }
            return (event == McEvent.IMAGE || event == McEvent.SHOWCASE) && this.sendToQq.contains(McEvent.CHAT);
        }

        @Override
        public Set<McEvent> sendEvents() {
            return this.sendToQq;
        }

        @Override
        public Map<String, String> templates() {
            return this.templates;
        }

        @Override
        public Map<String, String> mentions() {
            return this.mentions;
        }

        @Override
        public List<MentionEntry> mentionEntries() {
            return this.mentionEntries;
        }

        @Override
        public CommandAccess commandAccess() {
            return this.commandAccess;
        }

        @Override
        public String toString() {
            return "Channel{" + this.guildId + "/" + this.channelId + " label=" + this.label + "}";
        }
    }

    public static final class Group implements Target {
        private final String groupOpenid;
        private final String label;
        private final boolean receiveFromQq;
        private final Set<McEvent> sendToQq;
        private final Map<String, String> templates;
        private final List<MentionEntry> mentionEntries;
        private final Map<String, String> mentions;
        private final CommandAccess commandAccess;

        Group(
            String groupOpenid,
            String label,
            boolean receiveFromQq,
            Set<McEvent> sendToQq,
            Map<String, String> templates,
            List<MentionEntry> mentionEntries,
            CommandAccess commandAccess
        ) {
            this.groupOpenid = groupOpenid;
            this.label = label;
            this.receiveFromQq = receiveFromQq;
            this.sendToQq = Collections.unmodifiableSet(new LinkedHashSet<>(sendToQq));
            this.templates = Collections.unmodifiableMap(new LinkedHashMap<>(templates));
            this.mentionEntries = List.copyOf(mentionEntries);
            this.mentions = toLegacyMentionMap(mentionEntries);
            this.commandAccess = commandAccess;
        }

        public String groupOpenid() {
            return this.groupOpenid;
        }

        @Override
        public String conversationId() {
            return this.groupOpenid;
        }

        @Override
        public Kind kind() {
            return Kind.GROUP;
        }

        @Override
        public String label() {
            return this.label.isBlank() ? this.groupOpenid : this.label;
        }

        @Override
        public boolean receivesFromQq() {
            return this.receiveFromQq;
        }

        @Override
        public boolean sendsToQq(McEvent event) {
            if (this.sendToQq.contains(event)) {
                return true;
            }
            return (event == McEvent.IMAGE || event == McEvent.SHOWCASE) && this.sendToQq.contains(McEvent.CHAT);
        }

        @Override
        public Set<McEvent> sendEvents() {
            return this.sendToQq;
        }

        @Override
        public Map<String, String> templates() {
            return this.templates;
        }

        @Override
        public Map<String, String> mentions() {
            return this.mentions;
        }

        @Override
        public List<MentionEntry> mentionEntries() {
            return this.mentionEntries;
        }

        @Override
        public CommandAccess commandAccess() {
            return this.commandAccess;
        }

        @Override
        public String toString() {
            return "Group{" + this.groupOpenid + " '" + this.label + "' in=" + this.receiveFromQq
                + " out=" + this.sendToQq + " templates=" + this.templates.keySet() + "}";
        }
    }

    public enum Kind {
        GROUP,
        CHANNEL
    }
}
