package io.github.theword.mcqq.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.skiesworld.qqbot.QQBotClient;
import io.github.skiesworld.qqbot.error.ApiException;
import io.github.skiesworld.qqbot.error.AuditPendingException;
import io.github.skiesworld.qqbot.error.QQBotException;
import io.github.skiesworld.qqbot.http.Params;
import io.github.skiesworld.qqbot.media.FileType;
import io.github.skiesworld.qqbot.media.MediaFile;
import io.github.skiesworld.qqbot.media.MediaTarget;
import io.github.skiesworld.qqbot.message.MessageBuilder;
import io.github.skiesworld.qqbot.model.MediaInfo;
import io.github.skiesworld.qqbot.model.request.SendChannelMessageRequest;
import io.github.skiesworld.qqbot.model.request.SendGroupMessageRequest;
import io.github.skiesworld.qqbot.util.Digests;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import okhttp3.MediaType;

final class QqSender {
    private static final int INLINE_FILE_DATA_MAX_BYTES = 5 * 1024 * 1024;
    private static final int HEAD_HASH_SIZE = 10_002_432;
    private static final long DEFAULT_BLOCK_SIZE = 5L * 1024L * 1024L;
    private static final MediaType OCTET_STREAM = MediaType.parse("application/octet-stream");

    private QqSender() {
    }

    private static String where(BridgeConfig.Target target) {
        return target.kind() == BridgeConfig.Kind.CHANNEL ? "QQ 子频道 " : "QQ 群 ";
    }

    static SendGroupMessageRequest buildGroupMediaRequest(String caption, String fileInfo) {
        SendGroupMessageRequest request = new SendGroupMessageRequest();
        request.msgType = 7L;
        if (caption != null && !caption.isBlank()) {
            request.content = caption;
        }
        MediaInfo media = new MediaInfo();
        media.fileInfo = fileInfo;
        request.media = media;
        return request;
    }

    static Outcome send(QQBotClient bot, BridgeConfig.Target target, String text) {
        return send(bot, target, text, false, text, false);
    }

    static Outcome send(QQBotClient bot, BridgeConfig.Target target, String text, boolean markdown) {
        return send(bot, target, text, markdown, null, false);
    }

    static Outcome send(
        QQBotClient bot,
        BridgeConfig.Target target,
        String text,
        boolean markdown,
        String plainText,
        boolean usedRawNumericId
    ) {
        try {
            if (target.kind() == BridgeConfig.Kind.CHANNEL) {
                bot.api().channelMessages().sendChannelMessage(target.conversationId(), MessageBuilder.of(text).toChannel());
            } else if (markdown) {
                bot.api().group().sendGroupMessage(target.conversationId(), MessageBuilder.create().markdown(text).toGroup());
            } else {
                bot.api().group().sendGroupMessage(target.conversationId(), MessageBuilder.of(text).toGroup());
            }
            Log.debug("已发往 " + where(target) + target.label() + "：" + text);
            return new Outcome(true, "已发出");
        } catch (AuditPendingException e) {
            Log.info("发往 " + where(target) + target.label() + " 的消息进入人工审核：" + text);
            auditResult(bot, e);
            return new Outcome(true, "平台收下了，但进了人工审核");
        } catch (ApiException e) {
            if (markdown && target.kind() == BridgeConfig.Kind.GROUP) {
                String fallback = (plainText != null && !plainText.isBlank())
                    ? plainText
                    : McMentions.plainFallback(text);
                if (usedRawNumericId) {
                    Log.warn("带 @QQ号 的群消息以 markdown 发送失败 err_code=" + e.errCode() + "：" + e.getMessage()
                        + "；QQ 官方机器人可能需要该成员的 member_openid（用 /qq members 查看并配置到 config.yml 的 mentions: 中），已自动降级为保留原始 @ 的纯文本发送");
                } else {
                    Log.warn("带 @ 的群消息以 markdown 发送失败 err_code=" + e.errCode() + "：" + e.getMessage()
                        + "；改用纯文本重试（保留原文）");
                }
                return send(bot, target, fallback, false, fallback, false);
            }
            Log.warn("发往 " + where(target) + target.label() + " 失败 err_code=" + e.errCode() + "：" + e.getMessage() + "（内容：" + text + "）");
            return new Outcome(false, "平台拒绝 err_code=" + e.errCode() + "：" + e.getMessage());
        } catch (RuntimeException e) {
            Log.warn("发往 " + where(target) + target.label() + " 失败（内容：" + text + "）", e);
            return new Outcome(false, e.getClass().getSimpleName() + "：" + e.getMessage());
        }
    }

    static Outcome sendImage(QQBotClient bot, BridgeConfig.Target target, String imageUrl) {
        return sendImage(bot, target, imageUrl, null);
    }

    static Outcome sendImage(QQBotClient bot, BridgeConfig.Target target, String imageUrl, String caption) {
        String cleanCaption = (caption == null || caption.isBlank()) ? null : caption;
        try {
            if (target.kind() == BridgeConfig.Kind.CHANNEL) {
                SendChannelMessageRequest request = new SendChannelMessageRequest();
                request.image = imageUrl;
                if (cleanCaption != null) {
                    request.content = cleanCaption;
                }
                bot.api().channelMessages().sendChannelMessage(target.conversationId(), request);
            } else {
                MediaFile uploaded = bot.media().uploadFromUrl(MediaTarget.GROUP, target.conversationId(), FileType.IMAGE, imageUrl);
                if (uploaded == null || uploaded.fileInfo == null || uploaded.fileInfo.isBlank()) {
                    throw new IllegalStateException("上传返回里没有 file_info");
                }
                bot.api().group().sendGroupMessage(target.conversationId(), buildGroupMediaRequest(cleanCaption, uploaded.fileInfo));
            }
            Log.debug("已发图片到 " + where(target) + target.label() + "：" + imageUrl
                + (cleanCaption == null ? "" : "（图文合并：" + cleanCaption + "）"));
            return new Outcome(true, "已发出");
        } catch (AuditPendingException e) {
            Log.info("发往 " + where(target) + target.label() + " 的图片进入人工审核：" + imageUrl);
            auditResult(bot, e);
            return new Outcome(true, "平台收下了，但进了人工审核");
        } catch (ApiException e) {
            Log.warn("发图片到 " + where(target) + target.label() + " 失败 err_code=" + e.errCode() + "：" + e.getMessage() + "（图片：" + imageUrl + "）");
            if (cleanCaption != null) {
                send(bot, target, cleanCaption, false, cleanCaption, false);
            }
            return new Outcome(false, "平台拒绝 err_code=" + e.errCode() + "：" + e.getMessage());
        } catch (RuntimeException e) {
            Log.warn("发图片到 " + where(target) + target.label() + " 失败（图片：" + imageUrl + "）", e);
            if (cleanCaption != null) {
                send(bot, target, cleanCaption, false, cleanCaption, false);
            }
            return new Outcome(false, e.getClass().getSimpleName() + "：" + e.getMessage());
        }
    }

    static Outcome sendImageBytes(
        QQBotClient bot,
        BridgeConfig.Target target,
        String fileName,
        byte[] imageBytes,
        String fallbackUrl
    ) {
        return sendImageBytes(bot, target, fileName, imageBytes, fallbackUrl, null);
    }

    static Outcome sendImageBytes(
        QQBotClient bot,
        BridgeConfig.Target target,
        String fileName,
        byte[] imageBytes,
        String fallbackUrl,
        String caption
    ) {
        String safeFileName = sanitizeUploadFileName(fileName, imageBytes);
        String validFallbackUrl = ChatImageCodec.httpUrl(fallbackUrl);
        String cleanCaption = (caption == null || caption.isBlank()) ? null : caption;

        if (target.kind() == BridgeConfig.Kind.CHANNEL) {
            if (validFallbackUrl != null) {
                return sendImage(bot, target, validFallbackUrl, cleanCaption);
            }
            Log.warn("QQ 子频道 " + target.label() + " 需要公网 HTTP(S) 图片链接才能发送图片，本次仅发送文字说明（文件：" + safeFileName + "）");
            if (cleanCaption != null) {
                return send(bot, target, cleanCaption, false, cleanCaption, false);
            }
            return new Outcome(false, "子频道需要公网图片 URL");
        }

        if (imageBytes == null || imageBytes.length == 0) {
            if (validFallbackUrl != null) {
                return sendImage(bot, target, validFallbackUrl, cleanCaption);
            }
            Log.warn("发图片到 QQ 群 " + target.label() + " 跳过：既无图片字节数据，也无有效的公网图片链接");
            if (cleanCaption != null) {
                return send(bot, target, cleanCaption, false, cleanCaption, false);
            }
            return new Outcome(false, "无图片数据");
        }

        // If a valid public image-host URL is already provided, prefer uploadFromUrl or direct bytes cleanly:
        // direct bytes upload is fastest and never depends on Tencent fetching an external host,
        // while validFallbackUrl serves as an automatic fallback if bytes upload ever fails.
        try {
            MediaFile uploaded = uploadGroupImageBytes(bot, target.conversationId(), safeFileName, imageBytes);
            if (uploaded == null || uploaded.fileInfo == null || uploaded.fileInfo.isBlank()) {
                throw new IllegalStateException("上传返回里没有 file_info");
            }
            bot.api().group().sendGroupMessage(target.conversationId(), buildGroupMediaRequest(cleanCaption, uploaded.fileInfo));
            Log.debug("已直传图片到 QQ 群 " + target.label() + "：" + safeFileName + " (" + imageBytes.length + " bytes)"
                + (cleanCaption == null ? "" : "（图文合并：" + cleanCaption + "）"));
            return new Outcome(true, "已发出");
        } catch (AuditPendingException e) {
            Log.info("发往 QQ 群 " + target.label() + " 的图片进入人工审核：" + safeFileName);
            auditResult(bot, e);
            return new Outcome(true, "平台收下了，但进了人工审核");
        } catch (ApiException e) {
            Log.warn("直传图片到 QQ 群 " + target.label() + " 失败 err_code=" + e.errCode() + "：" + e.getMessage() + "（文件：" + safeFileName + "）");
            if (validFallbackUrl != null) {
                Log.info("尝试改用公网链接发送图片到 QQ 群 " + target.label() + "：" + validFallbackUrl);
                return sendImage(bot, target, validFallbackUrl, cleanCaption);
            }
            if (cleanCaption != null) {
                send(bot, target, cleanCaption, false, cleanCaption, false);
            }
            return new Outcome(false, "平台拒绝 err_code=" + e.errCode() + "：" + e.getMessage());
        } catch (RuntimeException e) {
            Log.warn("直传图片到 QQ 群 " + target.label() + " 失败（文件：" + safeFileName + "）", e);
            if (validFallbackUrl != null) {
                Log.info("尝试改用公网链接发送图片到 QQ 群 " + target.label() + "：" + validFallbackUrl);
                return sendImage(bot, target, validFallbackUrl, cleanCaption);
            }
            if (cleanCaption != null) {
                send(bot, target, cleanCaption, false, cleanCaption, false);
            }
            return new Outcome(false, e.getClass().getSimpleName() + "：" + e.getMessage());
        }
    }

    private static MediaFile uploadGroupImageBytes(
        QQBotClient bot,
        String groupOpenid,
        String fileName,
        byte[] imageBytes
    ) {
        if (imageBytes.length <= INLINE_FILE_DATA_MAX_BYTES) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("file_type", FileType.IMAGE.value());
            body.put("file_name", fileName);
            body.put("file_data", Base64.getEncoder().encodeToString(imageBytes));
            body.put("srv_send_msg", false);
            return bot.transport().execute(
                MediaTarget.GROUP.files(),
                MediaTarget.GROUP.params(MediaTarget.GROUP.files().pathTemplate(), groupOpenid),
                body
            );
        }
        return uploadGroupImageChunkedFixed(bot, groupOpenid, fileName, imageBytes);
    }

    private static MediaFile uploadGroupImageChunkedFixed(
        QQBotClient bot,
        String groupOpenid,
        String fileName,
        byte[] data
    ) {
        Params prepareParams = MediaTarget.GROUP.params(MediaTarget.GROUP.prepare().pathTemplate(), groupOpenid);
        Map<String, Object> prepare = new LinkedHashMap<>();
        prepare.put("file_type", FileType.IMAGE.value());
        prepare.put("file_size", String.valueOf(data.length));
        prepare.put("file_name", fileName);
        prepare.put("md5", Digests.md5Hex(data));
        prepare.put("sha1", Digests.sha1Hex(data));
        prepare.put("md5_10m", Digests.md5Hex(data, 0, Math.min(data.length, HEAD_HASH_SIZE)));

        JsonObject prepared = bot.transport().execute(MediaTarget.GROUP.prepare(), prepareParams, prepare);
        if (prepared == null || !prepared.has("upload_id")) {
            throw new QQBotException("upload_prepare returned no upload_id");
        }
        String uploadId = prepared.get("upload_id").getAsString();
        long topBlockSize = readLong(prepared, "block_size", DEFAULT_BLOCK_SIZE);
        JsonArray parts = prepared.has("parts") && prepared.get("parts").isJsonArray()
            ? prepared.getAsJsonArray("parts")
            : new JsonArray();

        if (parts.size() > 0) {
            boolean oneBased = true;
            for (JsonElement element : parts) {
                if (element.isJsonObject() && readLong(element.getAsJsonObject(), "index", 1L) == 0L) {
                    oneBased = false;
                    break;
                }
            }
            Params finishParams = MediaTarget.GROUP.params(MediaTarget.GROUP.partFinish().pathTemplate(), groupOpenid);
            for (int i = 0; i < parts.size(); i++) {
                JsonObject partObj = parts.get(i).getAsJsonObject();
                long partIndex = readLong(partObj, "index", oneBased ? (i + 1L) : i);
                long blockSize = readLong(partObj, "block_size", topBlockSize);
                String presignedUrl = partObj.has("presigned_url") ? partObj.get("presigned_url").getAsString() : null;
                if (presignedUrl == null || presignedUrl.isBlank()) {
                    throw new QQBotException("upload_prepare returned a part without presigned_url");
                }
                long zeroBasedIndex = oneBased ? Math.max(0L, partIndex - 1L) : Math.max(0L, partIndex);
                long offset = Math.min(zeroBasedIndex * blockSize, data.length);
                int length = (int) Math.max(0L, Math.min(blockSize, data.length - offset));
                byte[] slice = new byte[length];
                System.arraycopy(data, (int) offset, slice, 0, length);

                bot.transport().putBytes(presignedUrl, slice, OCTET_STREAM);

                Map<String, Object> finish = new LinkedHashMap<>();
                finish.put("upload_id", uploadId);
                finish.put("part_index", (int) partIndex);
                finish.put("block_size", String.valueOf(blockSize));
                finish.put("md5", Digests.md5Hex(slice));
                bot.transport().execute(MediaTarget.GROUP.partFinish(), finishParams, finish);
            }
        }

        Map<String, Object> merge = new LinkedHashMap<>();
        merge.put("upload_id", uploadId);
        merge.put("file_type", FileType.IMAGE.value());
        merge.put("file_name", fileName);
        return bot.transport().execute(
            MediaTarget.GROUP.files(),
            MediaTarget.GROUP.params(MediaTarget.GROUP.files().pathTemplate(), groupOpenid),
            merge
        );
    }

    private static long readLong(JsonObject o, String field, long fallback) {
        if (o == null || !o.has(field) || o.get(field).isJsonNull()) {
            return fallback;
        }
        JsonElement v = o.get(field);
        try {
            return v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()
                ? Long.parseLong(v.getAsString().trim())
                : v.getAsLong();
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    static String sanitizeUploadFileName(String rawName, byte[] imageBytes) {
        String ext = detectImageExtension(imageBytes);
        String name = rawName == null ? "" : rawName.trim();
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int lastDot = name.lastIndexOf('.');
        String stem = lastDot > 0 ? name.substring(0, lastDot) : name;
        String origExt = lastDot > 0 ? name.substring(lastDot + 1).toLowerCase(Locale.ROOT) : "";
        if (ext == null) {
            ext = switch (origExt) {
                case "jpg", "jpeg" -> "jpg";
                case "gif" -> "gif";
                case "webp" -> "webp";
                case "bmp" -> "bmp";
                default -> "png";
            };
        }
        String cleanStem = stem.replaceAll("[^A-Za-z0-9_-]", "_").replaceAll("_+", "_");
        if (cleanStem.isEmpty() || cleanStem.equals("_")) {
            cleanStem = "screenshot";
        }
        if (cleanStem.length() > 48) {
            cleanStem = cleanStem.substring(0, 48);
        }
        return cleanStem + "." + ext;
    }

    private static String detectImageExtension(byte[] data) {
        if (data == null || data.length < 4) {
            return null;
        }
        if (data.length >= 8
            && (data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
            return "png";
        }
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F' && data[3] == '8') {
            return "gif";
        }
        if (data.length >= 12
            && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
            && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return "webp";
        }
        if (data[0] == 'B' && data[1] == 'M') {
            return "bmp";
        }
        return null;
    }

    private static void auditResult(QQBotClient bot, AuditPendingException e) {
        if (e.auditId() != null) {
            bot.audits().resultOf(e.auditId(), Duration.ofMinutes(5L))
                .thenAccept(outcome -> Log.info("QQ 审核结论 " + outcome.auditId() + " -> " + outcome.status()));
        }
    }

    record Outcome(boolean accepted, String note) {
    }
}
