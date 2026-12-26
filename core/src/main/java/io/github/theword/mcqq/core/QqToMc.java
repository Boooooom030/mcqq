package io.github.theword.mcqq.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.skiesworld.qqbot.event.EventType;
import io.github.skiesworld.qqbot.event.QQEvent;
import io.github.skiesworld.qqbot.event.QQMessageEvent;
import io.github.skiesworld.qqbot.event.QQNoticeEvent;
import io.github.skiesworld.qqbot.handler.On;
import io.github.skiesworld.qqbot.message.ReplyTarget;
import io.github.skiesworld.qqbot.model.MessageAttachment;
import io.github.skiesworld.qqbot.model.User;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public final class QqToMc {
    private static final int SEEN_LIMIT = 512;
    private final MinecraftPlatform platform;
    private final BridgeConfig config;
    private final BridgeConfig.Bot bot;
    private final String botId;
    private final UnboundGroups unbound;
    private final McCommands commands;
    private final MentionDirectory members;
    private final Map<String, Boolean> seen = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return this.size() > SEEN_LIMIT;
        }
    };

    public QqToMc(MinecraftPlatform platform, BridgeConfig config, BridgeConfig.Bot bot, UnboundGroups unbound, ConsoleRunner console) {
        this(platform, config, bot, unbound, console, new MentionDirectory());
    }

    public QqToMc(MinecraftPlatform platform, BridgeConfig config, BridgeConfig.Bot bot, UnboundGroups unbound, ConsoleRunner console, MentionDirectory members) {
        this.platform = platform;
        this.config = config;
        this.bot = bot;
        this.botId = bot.id();
        this.unbound = unbound;
        this.commands = new McCommands(platform, config, bot, console);
        this.members = members;
    }

    @On({
        EventType.GROUP_MESSAGE_CREATE,
        EventType.GROUP_AT_MESSAGE_CREATE,
        EventType.MESSAGE_CREATE,
        EventType.AT_MESSAGE_CREATE,
        EventType.C2C_MESSAGE_CREATE
    })
    public void onGroupMessage(QQMessageEvent message) {
        if (!this.firstSeen("m:" + message.eventId())) {
            Log.debug("消息 " + message.eventId() + " 是平台重推的，忽略");
            return;
        }
        boolean privateChat = QqEvents.isPrivateChat(message);
        Optional<BridgeConfig.Target> bound = this.target(message);
        if (!privateChat && bound.isEmpty()) {
            this.noteUnbound(message);
            return;
        }
        if (!privateChat) {
            this.remember(message, bound.get());
        }
        if (this.commands.handle(message)) {
            return;
        }
        if (privateChat) {
            Log.debug("私聊里的普通消息，不桥接");
            return;
        }
        BridgeConfig.Target target = bound.get();
        CommandAccess.Sender sender = QqEvents.of(message);
        Log.debug("收到 " + target.label() + " 的消息：openid=" + sender.openid()
            + " member_role='" + sender.memberRole() + "' roles=" + sender.roleIds()
            + " 内容：" + sanitize(message.content()));
        for (User mentioned : message.mentions()) {
            Log.debug("  mentions 一项：id=" + mentioned.id + " user_openid=" + mentioned.userOpenid
                + " member_openid=" + mentioned.memberOpenid + " union_openid=" + mentioned.unionOpenid
                + " bot=" + mentioned.bot + " username=" + sanitize(mentioned.username));
        }
        Log.debug("  mentionedBot()=" + message.mentionedBot());
        JsonElement inner = message.rawObject().get("id");
        Log.debug("  事件 id（eventId()）=" + message.eventId() + "  d.id=" + (inner == null ? "(没有)" : inner.getAsString()));
        JsonElement rawAttachments = message.rawObject().get("attachments");
        if (rawAttachments != null && !rawAttachments.isJsonNull()) {
            Log.debug("  attachments=" + rawAttachments);
        }
        if (!target.receivesFromQq()) {
            Log.debug("群 " + target.label() + " 配成了只出不进，忽略这条消息");
            return;
        }
        List<MessageAttachment> attachments = message.segments().media();
        List<MessageAttachment> images = new ArrayList<>();
        for (MessageAttachment attachment : attachments) {
            if (isImage(attachment)) {
                images.add(attachment);
            }
        }
        String raw = sanitize(rawContent(message));
        // Note: faceType=6 attachment placeholders are stripped inside Mentions.render(...),
        // while real system/super faces (faceType=1/3) alongside an image are preserved!
        String content = Mentions.render(raw, message.mentions(), this.config, target.conversationId());
        if (content.isEmpty() && images.isEmpty()) {
            Log.debug("群 " + target.label() + " 的消息没有文字、也没有图片，忽略");
            return;
        }
        String who = (message.author() == null || message.author().username == null)
            ? shortId(message.senderId())
            : sanitize(message.author().username);
        Map<String, String> values = new LinkedHashMap<>();
        values.put("group", target.label());
        values.put("user", who);
        values.put("text", content);
        if (!content.isEmpty()) {
            this.broadcast(target, Templates.QQ_CHAT, values);
        }
        int shown = 0;
        for (MessageAttachment image : images) {
            if (this.showImage(target, who, image)) {
                shown++;
            }
        }
        int attachmentsLeft = attachments.size() - shown;
        if (attachmentsLeft > 0) {
            values.put("count", String.valueOf(attachmentsLeft));
            this.broadcast(target, Templates.QQ_ATTACHMENT, values);
        }
    }

    private boolean showImage(BridgeConfig.Target target, String who, MessageAttachment image) {
        String url = ChatImageCodec.forCicode(image.url);
        if (url == null) {
            Log.debug("群 " + target.label() + " 的图片附件地址不是可用的 http(s) URL，跳过显示：" + image.url);
            return false;
        }
        Map<String, String> values = new LinkedHashMap<>();
        values.put("group", target.label());
        values.put("user", who);
        values.put("url", url);
        values.put("file", sanitize(image.filename));
        values.put("width", image.width == null ? "" : String.valueOf(image.width));
        values.put("height", image.height == null ? "" : String.valueOf(image.height));
        return this.broadcast(target, Templates.QQ_IMAGE, values);
    }

    private static boolean isImage(MessageAttachment attachment) {
        if (attachment == null) {
            return false;
        }
        String contentType = attachment.contentType == null ? "" : attachment.contentType.trim().toLowerCase(Locale.ROOT);
        if (contentType.startsWith("image/")) {
            return true;
        }
        if (!contentType.isEmpty() && !contentType.equals("application/octet-stream")) {
            return false;
        }
        String file = attachment.filename == null ? "" : attachment.filename.trim().toLowerCase(Locale.ROOT);
        if (file.endsWith(".png") || file.endsWith(".jpg") || file.endsWith(".jpeg")
            || file.endsWith(".gif") || file.endsWith(".webp") || file.endsWith(".bmp")) {
            return true;
        }
        String url = attachment.url == null ? "" : attachment.url.trim().toLowerCase(Locale.ROOT);
        return url.contains("multimedia.nt.qq.com.cn") || url.contains("gchat.qpic.cn") || url.contains("c2cpicdw.qpic.cn");
    }

    private void remember(QQMessageEvent message, BridgeConfig.Target target) {
        String scope = MentionDirectory.scope(this.bot.appId(), target);
        User author = message.author();
        if (author != null && !Boolean.TRUE.equals(author.bot)) {
            String id = mentionId(author, target);
            if (id != null) {
                this.members.learn(scope, id, author.username, rawMemberNickname(message));
            }
        }
        List<User> mentionedUsers = message.mentions();
        for (int i = 0; i < mentionedUsers.size(); i++) {
            User mentioned = mentionedUsers.get(i);
            if (mentioned == null || Boolean.TRUE.equals(mentioned.bot)) {
                continue;
            }
            String id = mentionId(mentioned, target);
            if (id != null) {
                this.members.learn(scope, id, mentioned.username, rawMentionNickname(message, i));
            }
        }
    }

    private static String mentionId(User user, BridgeConfig.Target target) {
        if (target.kind() == BridgeConfig.Kind.GROUP) {
            return firstNonBlank(user.memberOpenid, user.userOpenid, user.id);
        }
        return firstNonBlank(user.userOpenid, user.id, user.memberOpenid);
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate.trim();
            }
        }
        return null;
    }

    private static String rawMemberNickname(QQMessageEvent message) {
        JsonObject raw = message.rawObject();
        if (raw == null) {
            return null;
        }
        JsonElement author = raw.get("author");
        if (author == null || !author.isJsonObject()) {
            return null;
        }
        JsonElement nickname = author.getAsJsonObject().get("member_nickname");
        return nickname == null || !nickname.isJsonPrimitive() ? null : nickname.getAsString();
    }

    private static String rawMentionNickname(QQMessageEvent message, int index) {
        JsonObject raw = message.rawObject();
        if (raw == null) {
            return null;
        }
        JsonElement mentions = raw.get("mentions");
        if (mentions == null || !mentions.isJsonArray() || index >= mentions.getAsJsonArray().size()) {
            return null;
        }
        JsonElement entry = mentions.getAsJsonArray().get(index);
        if (entry == null || !entry.isJsonObject()) {
            return null;
        }
        JsonElement nickname = entry.getAsJsonObject().get("member_nickname");
        return nickname == null || !nickname.isJsonPrimitive() ? null : nickname.getAsString();
    }

    @On({EventType.GROUP_MEMBER_ADD, EventType.GROUP_MEMBER_REMOVE})
    public void onGroupMemberChange(QQNoticeEvent notice) {
        Optional<BridgeConfig.Target> bound = this.target(notice);
        if (bound.isEmpty()) {
            this.noteUnbound(notice);
            return;
        }
        BridgeConfig.Target target = bound.get();
        if (!target.receivesFromQq()) {
            Log.debug("群 " + target.label() + " 配成了只出不进，忽略成员变动");
            return;
        }
        if (!this.firstSeen("n:" + notice.name() + ":" + notice.eventId())) {
            Log.debug("群 " + target.label() + " 的成员变动 " + notice.eventId() + " 是平台重推的，忽略");
            return;
        }
        Optional<String> member = notice.subject();
        if (member.isEmpty()) {
            Log.debug("群 " + target.label() + " 的成员变动没有说是谁，忽略");
            return;
        }
        String key = notice.type() == EventType.GROUP_MEMBER_ADD ? Templates.QQ_MEMBER_ADD : Templates.QQ_MEMBER_REMOVE;
        Map<String, String> values = new LinkedHashMap<>();
        values.put("group", target.label());
        values.put("member", shortId(member.get()));
        this.broadcast(target, key, values);
    }

    private Optional<BridgeConfig.Target> target(QQEvent event) {
        return this.bot.target(QqEvents.conversationId(event));
    }

    private void noteUnbound(QQEvent event) {
        String conversationId = QqEvents.conversationId(event);
        boolean channel = event.scene() == ReplyTarget.CHANNEL;
        BridgeConfig.Kind kind = channel ? BridgeConfig.Kind.CHANNEL : BridgeConfig.Kind.GROUP;
        String what = channel ? "子频道 " : "群 ";
        if (this.unbound.remember(this.botId, kind, conversationId, QqEvents.guildId(event))) {
            Log.warn("config: 收到" + what + conversationId + " 的消息，但它没绑定 —— 在控制台敲 /qq bind 就能绑上（或把 "
                + conversationId + " 填进 config.yml 的 " + (channel ? "channel-id" : "group-openid") + "）");
        } else {
            Log.debug("收到" + what + conversationId + " 的消息，它还是没绑定，忽略");
        }
    }

    private synchronized boolean firstSeen(String key) {
        return this.seen.putIfAbsent(key, Boolean.TRUE) == null;
    }

    private boolean broadcast(BridgeConfig.Target target, String templateKey, Map<String, String> values) {
        String line = Templates.render(this.config.template(target.conversationId(), templateKey), Templates.withContext(values, this.platform.label()));
        if (line.isEmpty()) {
            Log.debug("群 " + target.label() + " 的 " + templateKey + " 模板为空，不播报");
            return false;
        }
        Log.info(line);
        try {
            this.platform.broadcast(line);
        } catch (RuntimeException e) {
            Log.error("把 QQ 消息送进聊天栏失败", e);
        }
        return true;
    }

    private static String rawContent(QQMessageEvent message) {
        JsonElement content = message.rawObject().get("content");
        return content == null || !content.isJsonPrimitive() ? "" : content.getAsString();
    }

    static String sanitize(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("§.", "").replace("§", "").replaceAll("[\\p{Cntrl}]+", " ").trim();
    }

    static String shortId(String openid) {
        if (openid == null || openid.isBlank()) {
            return "未知用户";
        }
        return openid.length() <= 6 ? openid : openid.substring(openid.length() - 6);
    }
}
