package io.github.theword.mcqq.forge;

import io.github.theword.mcqq.core.Bridge;
import io.github.theword.mcqq.core.Log;

/**
 * 供其他 Forge 模组（如 server-image-share、Showcaser 兼容层）调用的公开桥接入口。
 * 线程安全；可在任意线程调用。
 */
public final class McQqApi {
    private static volatile Bridge activeBridge;

    private McQqApi() {
    }

    static void attach(Bridge bridge) {
        activeBridge = bridge;
    }

    static void detach(Bridge bridge) {
        if (activeBridge == bridge) {
            activeBridge = null;
        }
    }

    /**
     * 转发游戏内分享的图片到所有已配置的 QQ 目标（群/子频道）。
     * 线程安全；可在任意线程调用。
     *
     * @param playerName 分享图片的玩家名称（非空）
     * @param caption    图片说明/名称（可为 null 或空串）
     * @param fileName   原始文件名，如 "screenshot.png"（可为 null，默认 "screenshot.png"）
     * @param imageBytes 图片二进制内容（PNG/JPEG/GIF/WEBP），用于官方机器人群直传；URL 分享时可为 null
     * @param publicUrl  可选公网 HTTP(S) 图片链接；本地截图时为 null
     * @return 若 mcqq 桥接已注册并运行（即便当前尚未填好真实 bot 凭据，也会记录提示日志）返回 true
     */
    public static boolean forwardImage(
        String playerName,
        String caption,
        String fileName,
        byte[] imageBytes,
        String publicUrl
    ) {
        Bridge bridge = activeBridge;
        if (bridge == null || !bridge.isRunning()) {
            Log.debug("McQqApi.forwardImage 被调用但 mcqq 桥接尚未运行，已忽略");
            return false;
        }
        try {
            bridge.forwardImage(playerName, caption, fileName, imageBytes, publicUrl);
            return true;
        } catch (Throwable t) {
            Log.warn("McQqApi.forwardImage 调用异常", t);
            return false;
        }
    }

    /**
     * 转发 Showcaser 展示摘要到所有已配置的 QQ 目标。
     */
    public static boolean forwardShowcase(String playerName, String summary) {
        return forwardShowcase(playerName, summary, "");
    }

    /**
     * 转发 Showcaser 展示摘要（含显式附魔后缀，避免误判模组物品自带括号）到所有已配置的 QQ 目标。
     */
    public static boolean forwardShowcase(String playerName, String summary, String enchantSuffix) {
        Bridge bridge = activeBridge;
        if (bridge == null || !bridge.isRunning()) {
            Log.debug("McQqApi.forwardShowcase 被调用但 mcqq 桥接尚未运行，已忽略");
            return false;
        }
        try {
            bridge.forwardShowcase(playerName, summary, enchantSuffix);
            return true;
        } catch (Throwable t) {
            Log.warn("McQqApi.forwardShowcase 调用异常", t);
            return false;
        }
    }

    /**
     * 为刚刚发生的 Showcaser 展示补充客户端渲染的物品/流体图标 PNG，以便在同一条 QQ 消息中图文合并发出。
     */
    public static boolean supplyShowcaseImage(
        String playerName,
        String displayName,
        String localizedSummary,
        byte[] imageBytes
    ) {
        Bridge bridge = activeBridge;
        if (bridge == null || !bridge.isRunning()) {
            Log.debug("McQqApi.supplyShowcaseImage 被调用但 mcqq 桥接尚未运行，已忽略");
            return false;
        }
        try {
            return bridge.supplyShowcaseImage(playerName, displayName, localizedSummary, imageBytes);
        } catch (Throwable t) {
            Log.warn("McQqApi.supplyShowcaseImage 调用异常", t);
            return false;
        }
    }

    /**
     * 当前 mcqq 桥接是否已启动。
     */
    public static boolean isBridgeRunning() {
        Bridge bridge = activeBridge;
        return bridge != null && bridge.isRunning();
    }
}
