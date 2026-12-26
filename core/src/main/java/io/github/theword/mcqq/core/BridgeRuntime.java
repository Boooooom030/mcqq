package io.github.theword.mcqq.core;

import io.github.skiesworld.qqbot.BotConfig;
import io.github.skiesworld.qqbot.Bots;
import io.github.skiesworld.qqbot.QQBotClient;
import io.github.skiesworld.qqbot.event.EventBus;
import io.github.skiesworld.qqbot.http.HttpTransport;
import io.github.skiesworld.qqbot.websocket.Intent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class BridgeRuntime implements AutoCloseable {
    private final MinecraftPlatform platform;
    private final BridgeConfig config;
    private final UnboundGroups unbound;
    private final MentionDirectory mentions;
    private final ConsoleRunner console;
    private final ExecutorService dispatcher;
    private final ShowcaseCoordinator showcaseCoordinator;
    private final Map<String, ExecutorService> outboundQueues = new ConcurrentHashMap<>();
    private final Bots bots = new Bots();
    private final List<String> problems = new CopyOnWriteArrayList<>();
    private final List<QQBotClient> registered = new ArrayList<>();
    private volatile boolean connecting = true;

    private BridgeRuntime(
        MinecraftPlatform platform,
        BridgeConfig config,
        UnboundGroups unbound,
        ConsoleRunner console,
        MentionDirectory mentions
    ) {
        this.platform = platform;
        this.config = config;
        this.unbound = unbound;
        this.console = console;
        this.mentions = mentions;
        this.dispatcher = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "mcqq-dispatch");
            thread.setDaemon(true);
            return thread;
        });
        this.showcaseCoordinator = new ShowcaseCoordinator(
            ShowcaseCoordinator.DEFAULT_WAIT_MILLIS,
            this::deliverShowcase
        );
        this.problems.addAll(config.problems());
        this.seedMentions();
    }

    public static BridgeRuntime start(BridgeConfig config, MinecraftPlatform platform, UnboundGroups unbound, ConsoleRunner console) {
        return start(config, platform, unbound, console, new MentionDirectory());
    }

    public static BridgeRuntime start(
        BridgeConfig config,
        MinecraftPlatform platform,
        UnboundGroups unbound,
        ConsoleRunner console,
        MentionDirectory mentions
    ) {
        Log.debugEnabled(config.debug());
        BridgeRuntime runtime = new BridgeRuntime(platform, config, unbound, console, mentions);
        runtime.start();
        return runtime;
    }

    private void seedMentions() {
        this.mentions.clearConfigured();
        for (BridgeConfig.Bot bot : this.config.bots()) {
            for (BridgeConfig.Target target : bot.targets()) {
                String scope = MentionDirectory.scope(bot.appId(), target);
                for (BridgeConfig.MentionEntry entry : target.mentionEntries()) {
                    this.mentions.configure(scope, entry);
                }
            }
        }
    }

    public void forward(BridgeConfig.McEvent event, Map<String, String> values) {
        for (Outgoing outgoing : this.outgoing(event, values)) {
            QQBotClient bot = this.bots.get(outgoing.bot().appId()).orElse(null);
            if (bot == null) {
                Log.debug("不转发 " + event + " → " + outgoing.target().label() + "：bot " + outgoing.bot().id() + " 未注册（凭证缺失或启动失败）");
                continue;
            }
            Log.debug("转发 " + event + " → " + outgoing.target().label() + "：" + outgoing.line());
            this.outboundQueue(outgoing.bot(), outgoing.target()).execute(() -> {
                if (!outgoing.images().isEmpty() && !outgoing.markdown()) {
                    QqSender.sendImage(bot, outgoing.target(), outgoing.images().get(0), outgoing.line());
                    for (int i = 1; i < outgoing.images().size(); i++) {
                        QqSender.sendImage(bot, outgoing.target(), outgoing.images().get(i));
                    }
                } else {
                    QqSender.send(bot, outgoing.target(), outgoing.line(), outgoing.markdown(), outgoing.plainText(), outgoing.usedRawNumericId());
                    for (String imageUrl : outgoing.images()) {
                        QqSender.sendImage(bot, outgoing.target(), imageUrl);
                    }
                }
            });
        }
    }

    public void forwardImage(String playerName, String caption, String fileName, byte[] imageBytes, String publicUrl) {
        String safePlayer = (playerName == null || playerName.isBlank()) ? "未知玩家" : playerName.trim();
        String safeFile = (fileName == null || fileName.isBlank()) ? "screenshot.png" : fileName.trim();
        String safeCaption = (caption == null || caption.isBlank()) ? safeFile : caption.trim();
        String safeUrl = publicUrl == null ? "" : publicUrl.trim();
        byte[] bytesCopy = (imageBytes == null || imageBytes.length == 0)
            ? null
            : Arrays.copyOf(imageBytes, imageBytes.length);

        Log.info("收到图片转发请求：player=" + safePlayer + ", caption=" + safeCaption
            + ", file=" + safeFile + ", bytes=" + (bytesCopy == null ? 0 : bytesCopy.length)
            + (safeUrl.isEmpty() ? "" : ", url=" + safeUrl));

        Map<String, String> values = Templates.values(
            "player", safePlayer,
            "text", safeCaption,
            "file", safeFile,
            "url", safeUrl
        );
        List<Delivery> deliveries = this.plan(BridgeConfig.McEvent.IMAGE, values);
        if (deliveries.isEmpty()) {
            Log.debug("图片转发没有命中的 QQ 目标（可能尚未配置 bot/群，或 mc-image 模板为空）");
            return;
        }
        for (Delivery delivery : deliveries) {
            QQBotClient bot = this.bots.get(delivery.bot().appId()).orElse(null);
            if (bot == null) {
                Log.debug("不转发图片 → " + delivery.target().label() + "：bot " + delivery.bot().id() + " 未注册（凭证缺失或启动失败）");
                continue;
            }
            McMentions.Result mentioned = McMentions.rewrite(
                delivery.line(),
                this.mentions,
                MentionDirectory.scope(delivery.bot().appId(), delivery.target())
            );
            boolean markdown = mentioned.mentioned() && delivery.target().kind() == BridgeConfig.Kind.GROUP;
            Log.debug("转发图片 → " + delivery.target().label() + "：" + mentioned.plainText() + " (" + safeFile + ")");
            this.outboundQueue(delivery.bot(), delivery.target()).execute(() -> {
                if (markdown) {
                    // Group @mention requires msg_type=2 Markdown, so send text + image sequentially
                    QqSender.send(bot, delivery.target(), mentioned.text(), true, mentioned.plainText(), mentioned.usedRawNumericId());
                    QqSender.sendImageBytes(bot, delivery.target(), safeFile, bytesCopy, safeUrl);
                } else {
                    // Combine caption text and image into ONE single QQ message (msg_type=7 content + media)
                    QqSender.sendImageBytes(bot, delivery.target(), safeFile, bytesCopy, safeUrl, mentioned.plainText());
                }
            });
        }
    }

    public void forwardShowcase(String playerName, String summary) {
        this.forwardShowcase(playerName, summary, "");
    }

    public void forwardShowcase(String playerName, String summary, String enchantSuffix) {
        String safePlayer = (playerName == null || playerName.isBlank()) ? "未知玩家" : playerName.trim();
        String safeSummary = summary == null ? "" : summary.trim();
        if (safeSummary.isEmpty()) {
            return;
        }
        Log.info("收到 Showcaser 展示转发请求：player=" + safePlayer + ", summary=" + safeSummary);
        this.showcaseCoordinator.submit(safePlayer, safeSummary, enchantSuffix);
    }

    public boolean supplyShowcaseImage(String playerName, String displayName, String localizedSummary, byte[] imageBytes) {
        boolean matched = this.showcaseCoordinator.supplyImage(playerName, displayName, localizedSummary, imageBytes);
        if (matched) {
            Log.info("收到 Showcaser 物品图标并与展示消息合并：player=" + playerName
                + ", bytes=" + (imageBytes == null ? 0 : imageBytes.length)
                + (localizedSummary == null || localizedSummary.isBlank() ? "" : ", item=" + localizedSummary));
        } else {
            Log.debug("收到 Showcaser 物品图标但无对应待发展示（可能已超时发出）：player=" + playerName);
        }
        return matched;
    }

    private void deliverShowcase(String playerName, String summary, byte[] imageBytes) {
        Map<String, String> values = Templates.values("player", playerName, "text", summary);
        List<Delivery> deliveries = this.plan(BridgeConfig.McEvent.SHOWCASE, values);
        if (deliveries.isEmpty()) {
            return;
        }
        for (Delivery delivery : deliveries) {
            QQBotClient bot = this.bots.get(delivery.bot().appId()).orElse(null);
            if (bot == null) {
                Log.debug("不转发 SHOWCASE → " + delivery.target().label() + "：bot " + delivery.bot().id() + " 未注册（凭证缺失或启动失败）");
                continue;
            }
            Log.debug("转发 SHOWCASE → " + delivery.target().label() + "：" + delivery.line()
                + (imageBytes != null && imageBytes.length > 0 ? "（附物品图标 " + imageBytes.length + "B）" : ""));
            this.outboundQueue(delivery.bot(), delivery.target()).execute(() -> {
                if (imageBytes != null && imageBytes.length > 0) {
                    QqSender.sendImageBytes(bot, delivery.target(), "showcase.png", imageBytes, "", delivery.line());
                } else {
                    QqSender.send(bot, delivery.target(), delivery.line());
                }
            });
        }
    }

    private ExecutorService outboundQueue(BridgeConfig.Bot bot, BridgeConfig.Target target) {
        String key = MentionDirectory.scope(bot.appId(), target);
        return this.outboundQueues.computeIfAbsent(key, ignored -> Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mcqq-out-" + Integer.toHexString(key.hashCode()));
            thread.setDaemon(true);
            return thread;
        }));
    }

    List<Outgoing> outgoing(BridgeConfig.McEvent event, Map<String, String> values) {
        ChatImageCodec.Split split = event == BridgeConfig.McEvent.CHAT ? ChatImageCodec.split(values.get("text")) : null;
        List<String> images = split == null ? List.of() : split.urls();
        Map<String, String> textValues = values;
        if (split != null && split.hasImages()) {
            textValues = new LinkedHashMap<>(values);
            textValues.put("text", split.text().isBlank() ? "[图片]" : split.text());
        }
        List<Outgoing> outgoing = new ArrayList<>();
        for (Delivery delivery : this.plan(event, textValues)) {
            String line = delivery.line();
            String plainText = line;
            boolean markdown = false;
            boolean usedRawNumericId = false;
            if (event == BridgeConfig.McEvent.CHAT || event == BridgeConfig.McEvent.IMAGE) {
                McMentions.Result mentioned = McMentions.rewrite(
                    line,
                    this.mentions,
                    MentionDirectory.scope(delivery.bot().appId(), delivery.target())
                );
                line = mentioned.text();
                plainText = mentioned.plainText();
                markdown = mentioned.mentioned() && delivery.target().kind() == BridgeConfig.Kind.GROUP;
                usedRawNumericId = mentioned.usedRawNumericId();
            }
            outgoing.add(new Outgoing(delivery.bot(), delivery.target(), line, plainText, markdown, usedRawNumericId, images));
        }
        return outgoing;
    }

    List<Delivery> plan(BridgeConfig.McEvent event, Map<String, String> values) {
        String key = Templates.mcKey(event);
        String platformLabel = this.platform.label();
        List<Delivery> deliveries = new ArrayList<>();
        for (BridgeConfig.Bot botConfig : this.config.bots()) {
            for (BridgeConfig.Target target : botConfig.targets()) {
                if (!target.sendsToQq(event)) {
                    Log.debug("不转发 " + event + " → " + target.label() + "：它没订阅这个事件");
                    continue;
                }
                String line = plain(this.config.template(target.conversationId(), key), values, platformLabel);
                if (line.isEmpty()) {
                    Log.debug("不转发 " + event + " → " + target.label() + "：模板为空（= 静音）");
                    continue;
                }
                deliveries.add(new Delivery(botConfig, target, line));
            }
        }
        return deliveries;
    }

    private static String plain(String template, Map<String, String> values, String platformLabel) {
        return Templates.render(template, Templates.withContext(values, platformLabel)).replaceAll("§.", "").trim();
    }

    private void start() {
        for (String problem : this.config.problems()) {
            Log.warn("config: " + problem);
        }
        int alreadyLogged = this.problems.size();
        for (BridgeConfig.Bot bot : this.config.bots()) {
            this.register(bot);
        }
        for (String problem : this.problems.subList(alreadyLogged, this.problems.size())) {
            Log.warn("config: " + problem);
        }
        if (this.registered.isEmpty()) {
            this.connecting = false;
            return;
        }
        Thread thread = new Thread(this::connectAll, "mcqq-start");
        thread.setDaemon(true);
        thread.start();
    }

    private void register(BridgeConfig.Bot botConfig) {
        String secret = botConfig.secret();
        if (secret.isBlank()) {
            secret = System.getenv(botConfig.secretEnvironmentVariable());
        }
        if (secret == null || secret.isBlank()) {
            this.problems.add("bot " + botConfig.id() + ": 没有可用的 AppSecret —— 在 config.yml 里写 secret: <AppSecret>，或设环境变量 "
                + botConfig.secretEnvironmentVariable() + "；已跳过");
            return;
        }
        BotConfig qq = BotConfig.builder(botConfig.appId())
            .clientSecret(secret)
            .intents(Intent.GROUP_AND_C2C_EVENT, Intent.GROUP_MEMBER_EVENT)
            .build();
        QQBotClient bot = new QQBotClient(qq, new HttpTransport(qq), new EventBus(this.dispatcher::execute));
        bot.handlers().register(new QqToMc(this.platform, this.config, botConfig, this.unbound, this.console, this.mentions));
        this.bots.register(bot);
        this.registered.add(bot);
        Log.info("已接入 bot " + botConfig.id() + "，绑了 " + botConfig.targets().size() + " 个目标（群 + 子频道）");
    }

    private void connectAll() {
        for (QQBotClient bot : this.registered) {
            String appId = bot.config().appId();
            try {
                bot.start();
            } catch (Exception e) {
                this.problems.add("bot " + appId + " 启动失败：" + e.getMessage());
                Log.error("bot " + appId + " 启动失败；原因见 /qq status", e);
            }
        }
        this.connecting = false;
    }

    public List<String> test() {
        List<String> lines = new ArrayList<>();
        String text = "[mc-qq] 测试消息（来自 " + this.platform.label() + "）";
        if (this.config.bots().isEmpty()) {
            lines.add("配置里没有 bot，没有可测的群");
            return lines;
        }
        for (BridgeConfig.Bot botConfig : this.config.bots()) {
            QQBotClient bot = this.bots.get(botConfig.appId()).orElse(null);
            if (bot == null) {
                lines.add("bot " + botConfig.id() + "：未注册（凭证缺失或启动失败），跳过");
                continue;
            }
            for (BridgeConfig.Target target : botConfig.targets()) {
                lines.add("bot " + botConfig.id() + " → " + target.label() + "：已排队，结果见服务端日志");
                this.dispatcher.execute(() -> {
                    QqSender.Outcome outcome = QqSender.send(bot, target, text);
                    Log.info("测试消息 → " + target.label() + "：" + outcome.note());
                });
            }
        }
        return lines;
    }

    public BridgeConfig config() {
        return this.config;
    }

    MentionDirectory mentionDirectory() {
        return this.mentions;
    }

    public List<String> statusLines() {
        List<String> lines = new ArrayList<>();
        lines.add("平台 " + this.platform.label());
        if (this.config.bots().isEmpty()) {
            lines.add("配置里没有 bot：编辑 " + this.platform.configDir().resolve("mcqq").resolve("config.yml") + " 后 /qq reload");
        }
        for (BridgeConfig.Bot botConfig : this.config.bots()) {
            QQBotClient bot = this.bots.get(botConfig.appId()).orElse(null);
            String state = bot == null
                ? "未注册"
                : (bot.isOnline() ? "在线" : (this.connecting ? "连接中" : "未连接"));
            String self = bot == null || bot.selfId() == null ? "" : " id=" + bot.selfId();
            lines.add("bot " + botConfig.id() + " [" + state + self + "] 目标：" + targetSummary(botConfig));
        }
        if (this.config.commandsEnabled()) {
            lines.add("命令执行：开着，命令头 " + this.config.commandPrefix());
            for (BridgeConfig.Bot botConfig : this.config.bots()) {
                for (BridgeConfig.Target target : botConfig.targets()) {
                    String access = target.commandAccess().describe();
                    if (access != null) {
                        lines.add("  " + target.label() + "：" + access);
                    }
                }
                String direct = botConfig.directAccess().describe();
                if (direct != null) {
                    lines.add("  私聊：" + direct);
                }
            }
        } else {
            lines.add("命令执行：关着（config.yml 的 command.enabled）");
        }
        if (this.config.templates().isEmpty()) {
            lines.add("文案用的是内置默认（配置里没有 templates 段）；/qq templates 看当前生效的文案");
        }
        lines.addAll(this.problems);
        return lines;
    }

    private static String targetSummary(BridgeConfig.Bot botConfig) {
        List<String> targets = new ArrayList<>();
        for (BridgeConfig.Target target : botConfig.targets()) {
            targets.add(target.label() + "(收=" + target.receivesFromQq() + ", 发=" + target.sendEvents() + ")");
        }
        return targets.toString();
    }

    @Override
    public void close() {
        this.showcaseCoordinator.close();
        this.bots.close();
        this.dispatcher.shutdownNow();
        for (ExecutorService queue : this.outboundQueues.values()) {
            queue.shutdownNow();
        }
        this.outboundQueues.clear();
    }

    record Outgoing(
        BridgeConfig.Bot bot,
        BridgeConfig.Target target,
        String line,
        String plainText,
        boolean markdown,
        boolean usedRawNumericId,
        List<String> images
    ) {
    }

    record Delivery(BridgeConfig.Bot bot, BridgeConfig.Target target, String line) {
    }
}
