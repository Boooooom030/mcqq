package io.github.theword.mcqq.core;

import io.github.theword.mcqq.core.command.CommandTree;
import io.github.theword.mcqq.core.command.RootCommand;
import io.github.theword.mcqq.core.command.sub.BindCommand;
import io.github.theword.mcqq.core.command.sub.MembersCommand;
import io.github.theword.mcqq.core.command.sub.HelpCommand;
import io.github.theword.mcqq.core.command.sub.ReloadCommand;
import io.github.theword.mcqq.core.command.sub.RunCommand;
import io.github.theword.mcqq.core.command.sub.StatusCommand;
import io.github.theword.mcqq.core.command.sub.TestCommand;
import io.github.theword.mcqq.core.command.sub.TemplatesCommand;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The bridge's lifecycle: config in, bots up, and the one place {@code /qq reload} can swap them.
 *
 * <p>The platform's entry point creates one of these at startup and calls {@link #start()} when the server is
 * up, {@link #stop()} when it goes down. Everything else — reading the config, keeping the bots, routing both
 * directions, and the command tree — happens here, so an adapter never repeats that logic.
 *
 * <p>Listeners and commands are registered by the platform <em>once</em> and read the current runtime through
 * this object, which is what lets a reload replace the bots without stacking a second copy of every listener.
 */
public final class Bridge {

    private final MinecraftPlatform platform;
    private final CommandTree commands;
    /**
     * Groups that talked to a bot without being bound. It lives here rather than in the runtime because a
     * {@code /qq reload} replaces the runtime, and the moment an operator reloads is exactly the moment they are
     * about to run {@code /qq bind}.
     */
    private final UnboundGroups unboundGroups = new UnboundGroups();
    /**
     * RCON 命令的专用线程，跟着 Bridge 走而不是跟着 runtime：{@code /qq reload} 换掉 runtime 是常事，
     * 已排队的命令不该因为有人敲了一次 reload 就凭空消失。
     */
    private final ConsoleRunner console = new ConsoleRunner();
    private final MentionDirectory mentions = new MentionDirectory();
    private volatile BridgeRuntime runtime;
    private volatile boolean started;

    public Bridge(MinecraftPlatform platform) {
        this.platform = platform;
        this.commands = buildCommands();
    }

    /** The {@code /qq} tree. The platform registers whatever is in here and never walks it itself. */
    public CommandTree commands() {
        return commands;
    }

    private CommandTree buildCommands() {
        RootCommand root = new RootCommand();
        // The tree first, so the one node that has to see all of it can be added to it.
        CommandTree tree = new CommandTree(root);
        root.addChild(new StatusCommand(this));
        root.addChild(new ReloadCommand(this));
        root.addChild(new BindCommand(this));
        root.addChild(new RunCommand(this));
        root.addChild(new MembersCommand(this));
        root.addChild(new TemplatesCommand(this));
        root.addChild(new TestCommand(this));
        root.addChild(new HelpCommand(tree));
        return tree;
    }

    /** Reads the config and brings the bots up. Never throws into server startup. */
    public synchronized void start() {
        started = true;
        swap(replacement());
    }

    /** Takes the bots down; the server is going away. */
    public synchronized void stop() {
        started = false;
        swap(null);
    }

    /** Re-reads the config and replaces the running bots. Returns a one-line summary for the caller. */
    public synchronized String reload() {
        if (!started) {
            return "桥接未运行（服务器还没起来，或已经关了）";
        }
        BridgeRuntime replacement = replacement();
        swap(replacement);
        return replacement == null ? "配置读取失败，详见服务端日志" : "已重载配置";
    }

    /** What {@code /qq status} prints: one line per bot, then anything that went wrong. */
    public List<String> statusLines() {
        BridgeRuntime active = runtime;
        List<String> lines = new ArrayList<>();
        if (active == null) {
            lines.add("桥接未运行（服务器还没起来，或上一次 reload 失败）");
        } else {
            lines.addAll(active.statusLines());
        }
        // The answer to "where does the group-openid come from" — and it is here because /qq status is
        // the first thing an operator runs.
        List<UnboundGroups.Seen> unbound = unboundGroups.all();
        if (!unbound.isEmpty()) {
            lines.add("收到过消息但没绑定的群（敲 /qq bind 绑最近那个，或 /qq bind <openid 前几位>）：");
            for (UnboundGroups.Seen seen : unbound) {
                lines.add("  " + seen.label());
            }
        }
        return lines;
    }

    /**
     * 把 {@link UnboundGroups} 里已有的目标写进配置并重载，返回要打印的话。
     *
     * <p>只接受见过面的目标是安全属性：{@code /qq bind} 不可能把服务器聊天接到陌生人的群/子频道上。
     */
    public synchronized List<String> bind(UnboundGroups.Seen target) {
        Path path = BridgeConfig.configPath(platform.configDir());
        String label;
        try {
            label = target.kind() == BridgeConfig.Kind.CHANNEL
                    ? BridgeConfig.bindChannel(path, target.botId(), target.guildId(), target.conversationId())
                    : BridgeConfig.bindGroup(path, target.botId(), target.conversationId());
        } catch (IOException e) {
            return List.of("绑定失败：" + e.getMessage());
        }
        unboundGroups.forget(target.conversationId());
        Log.info("把 " + target.conversationId() + " 绑到 bot " + target.botId() + "，已写进 config.yml");
        List<String> lines = new ArrayList<>();
        lines.add("已绑定 " + label + "（写进 config.yml，旧文件备份在 config.yml.bak；"
                + "要改显示名就编辑那个 label）");
        lines.add(reload());
        lines.addAll(statusLines());
        return lines;
    }

    /**
     * 把一条命令交给 {@link ConsoleRunner} 的线程去跑，回显用回调送回来（回调跑在那条线程上）。
     *
     * <p>调用方**等不得**：游戏内的 {@code /qq run} 跑在服务端主线程上，而 RCON 收下的命令恰恰要等
     * 主线程去执行 —— 同步等就是自己等自己，必挂满超时。队列满了则当场回调一句"忙"，不会无声吞掉。
     *
     * <p>走 RCON 而不是在进程里派发：原版命令只认真正的 Craft 发送者，而它的输出直接进日志，
     * 外面套一层收不到（见 {@link Rcon}）。
     */
    public void submitCommand(String command, java.util.function.Consumer<List<String>> echo) {
        if (!console.submit(() -> echo.accept(ServerConsole.run(platform, command)))) {
            echo.accept(List.of("命令队列已满（前面还排着 " + ConsoleRunner.QUEUE_LIMIT
                    + " 条），等一等再试"));
        }
    }

    /** What {@code /qq bind} resolves its argument against. */
    public UnboundGroups unboundGroups() {
        return unboundGroups;
    }

    /** Queues one Minecraft event for every group that asked for it; does nothing before the first start. */
    public void forward(BridgeConfig.McEvent event, Map<String, String> values) {
        BridgeRuntime active = runtime;
        if (active == null) {
            return;
        }
        try {
            active.forward(event, values);
        } catch (RuntimeException e) {
            // This runs on the server's own event bus, where an exception is not a private matter: it reaches
            // whatever else is listening, and can land in the middle of a tick. Losing one forwarded line is
            // the cheaper outcome by a wide margin.
            Log.error("转发 " + event + " 到 QQ 失败", e);
        }
    }

    /** Queues a test message to every configured group; see {@link BridgeRuntime#test()}. */
    public List<String> test() {
        BridgeRuntime active = runtime;
        if (active == null) {
            return List.of("桥接未运行（服务器还没起来，或已经关了）");
        }
        return active.test();
    }

    /** The config in force, for the commands that report on it. Empty before the first start. */
    public java.util.Optional<BridgeConfig> config() {
        BridgeRuntime active = runtime;
        return active == null ? java.util.Optional.empty() : java.util.Optional.of(active.config());
    }

    /** Keep learned aliases available across a bot reload. */
    MentionDirectory mentionDirectory() {
        return this.mentions;
    }

    public List<String> memberLines() {
        BridgeRuntime active = this.runtime;
        if (active == null) {
            return List.of("桥接未运行，看不到已记住的 QQ 成员");
        }
        List<String> lines = new ArrayList<>();
        lines.add("在 MC 聊天里 @名字 / @QQ号 / @openid 可以 @ 到这些 QQ 成员（游戏内点击 OpenID 可直接复制）：");
        boolean any = false;
        List<String> ambiguousLines = new ArrayList<>();

        for (BridgeConfig.Bot bot : active.config().bots()) {
            for (BridgeConfig.Target target : bot.targets()) {
                String scope = MentionDirectory.scope(bot.appId(), target);
                List<MentionDirectory.MemberInfo> members = this.mentions.listMembers(scope);
                if (!members.isEmpty()) {
                    any = true;
                    lines.add("  [" + target.label() + "]");
                    for (MentionDirectory.MemberInfo member : members) {
                        lines.add(formatMemberLine(member));
                    }
                }
                Map<String, List<String>> amb = this.mentions.ambiguousDetails(scope);
                for (Map.Entry<String, List<String>> entry : amb.entrySet()) {
                    ambiguousLines.add("  [" + target.label() + "] " + entry.getKey() + "（共 " + entry.getValue().size() + " 个同名成员）：");
                    for (String openid : entry.getValue()) {
                        ambiguousLines.add("    openid: " + openid);
                    }
                }
            }
        }

        if (!any && ambiguousLines.isEmpty()) {
            lines.add("还没有记住任何人。让 TA 在已绑定的 QQ 群里发一条消息，或在目标下的 mentions: 里写“名字: member_openid”或“名字: { openid, qq }”");
        }
        if (!ambiguousLines.isEmpty()) {
            lines.add("这些名字有多个同名成员，暂不能按名字 @（可直接 @openid，或在 mentions: 里显式指定）：");
            lines.addAll(ambiguousLines);
        }
        return lines;
    }

    private static String formatMemberLine(MentionDirectory.MemberInfo member) {
        StringBuilder sb = new StringBuilder("    ");
        sb.append(member.displayName());
        if (!member.aliases().isEmpty()) {
            sb.append(" (").append(String.join("/", member.aliases())).append(")");
        }
        if (!member.openid().isEmpty()) {
            sb.append(" | openid: ").append(member.openid());
        }
        if (!member.qq().isEmpty()) {
            sb.append(" | qq: ").append(member.qq());
        }
        sb.append(member.configured() ? " [配置]" : " [自动记住]");
        return sb.toString();
    }

    public void forwardImage(String playerName, String caption, String fileName, byte[] imageBytes, String publicUrl) {
        BridgeRuntime active = this.runtime;
        if (active == null) {
            return;
        }
        try {
            active.forwardImage(playerName, caption, fileName, imageBytes, publicUrl);
        } catch (RuntimeException e) {
            Log.error("转发图片到 QQ 失败", e);
        }
    }

    public void forwardShowcase(String playerName, String summary) {
        this.forwardShowcase(playerName, summary, "");
    }

    public void forwardShowcase(String playerName, String summary, String enchantSuffix) {
        BridgeRuntime active = this.runtime;
        if (active == null) {
            return;
        }
        try {
            active.forwardShowcase(playerName, summary, enchantSuffix);
        } catch (RuntimeException e) {
            Log.error("转发 Showcaser 展示到 QQ 失败", e);
        }
    }

    public boolean supplyShowcaseImage(String playerName, String displayName, String localizedSummary, byte[] imageBytes) {
        BridgeRuntime active = this.runtime;
        if (active == null) {
            return false;
        }
        try {
            return active.supplyShowcaseImage(playerName, displayName, localizedSummary, imageBytes);
        } catch (RuntimeException e) {
            Log.error("合并 Showcaser 物品图标到 QQ 失败", e);
            return false;
        }
    }

    public boolean isRunning() {
        return this.started && this.runtime != null;
    }

    /** The config the platform says to read, or null when it could not be read at all. */
    private BridgeRuntime replacement() {
        try {
            return BridgeRuntime.start(BridgeConfig.load(
                    BridgeConfig.configPath(platform.configDir())), platform, unboundGroups, console, mentions);
        } catch (Exception e) {
            Log.error("QQ 桥接读取配置失败；服务器照常运行", e);
            return null;
        }
    }

    private void swap(BridgeRuntime replacement) {
        BridgeRuntime old = runtime;
        runtime = replacement;
        if (old != null) {
            old.close();
        }
    }
}
