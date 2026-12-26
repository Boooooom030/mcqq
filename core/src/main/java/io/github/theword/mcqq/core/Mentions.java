package io.github.theword.mcqq.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.skiesworld.qqbot.model.User;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Mentions {
    private static final Pattern FACE = Pattern.compile("<[^>]*faceType\\s*=\\s*\\d+[^>]*>");
    private static final Pattern FACE_TYPE = Pattern.compile("faceType\\s*=\\s*\"?(\\d+)\"?");
    private static final Pattern FACE_ID = Pattern.compile("faceId\\s*=\\s*\"?([^\",\\s>\\u200B]*)\"?");
    private static final Pattern FACE_EXT = Pattern.compile("ext\\s*=\\s*\"([^\"]+)\"");

    private Mentions() {
    }

    static String render(String text, List<User> mentions, BridgeConfig config, String conversationId) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String userFormat = config.template(conversationId, Templates.MENTION_USER);
        String channelFormat = config.template(conversationId, Templates.MENTION_CHANNEL);
        String emojiFormat = config.template(conversationId, Templates.MENTION_EMOJI);
        StringBuilder out = new StringBuilder(text.length());
        int index = 0;
        while (index < text.length()) {
            int start = text.indexOf('<', index);
            int end = start < 0 ? -1 : text.indexOf('>', start + 1);
            if (start < 0 || end < 0) {
                out.append(text, index, text.length());
                break;
            }
            out.append(text, index, start);
            String replaced = replace(text.substring(start + 1, end), mentions, userFormat, channelFormat, emojiFormat);
            if (replaced == null) {
                out.append(text, start, end + 1);
            } else {
                out.append(replaced);
            }
            index = end + 1;
        }
        return everyone(out.toString(), config.template(conversationId, Templates.MENTION_EVERYONE)).trim();
    }

    private static String replace(String body, List<User> mentions, String userFormat, String channelFormat, String emojiFormat) {
        if (body.startsWith("@")) {
            String id = body.substring(1);
            return user(id.startsWith("!") ? id.substring(1) : id, mentions, userFormat);
        }
        if (body.startsWith("#")) {
            return fill(channelFormat, "", body.substring(1));
        }
        if (body.startsWith("emoji:")) {
            String id = body.substring("emoji:".length()).trim();
            return formatCatalogEmoji(id, null, emojiFormat);
        }
        if (body.contains("faceType=")) {
            return formatFaceTag(body, emojiFormat);
        }
        return null;
    }

    static String formatFaceTag(String body, String emojiFormat) {
        String cleanBody = body == null ? "" : body.replace("\u200B", "").trim();
        String faceType = "";
        Matcher typeMatcher = FACE_TYPE.matcher(cleanBody);
        if (typeMatcher.find()) {
            faceType = typeMatcher.group(1).trim();
        }
        String faceId = "";
        Matcher idMatcher = FACE_ID.matcher(cleanBody);
        if (idMatcher.find()) {
            faceId = idMatcher.group(1).trim();
        }
        String extText = decodeExtText(cleanBody);

        // faceType=6 is a custom sticker / GIF / image placeholder where faceId is a 0-based index into attachments[]
        // (NOT system face 0 "惊讶"!). Always strip it so attachments render cleanly without a bogus "[惊讶]".
        if ("6".equals(faceType)) {
            return "";
        }

        // faceType=1 (system yellow face) & faceType=3 (super emote / AniSticker) carry numeric faceId
        // that can resolve to real QQ emoji images via QqFaceCatalog.
        if (("1".equals(faceType) || "3".equals(faceType)) && !faceId.isEmpty()) {
            return formatCatalogEmoji(faceId, extText, emojiFormat);
        }

        // faceType=4 (store/market sticker, faceId="") or other faceTypes: decode ext text cleanly
        return formatTextOnlyEmoji(emojiFormat, extText, faceId.isEmpty() ? cleanBody : faceId);
    }

    private static String formatCatalogEmoji(String faceId, String extText, String emojiFormat) {
        if (emojiFormat == null || emojiFormat.isEmpty()) {
            return "";
        }
        Optional<QqFaceCatalog.FaceEntry> entry = QqFaceCatalog.find(faceId);
        String label = (extText != null && !extText.isBlank())
            ? extText
            : entry.map(QqFaceCatalog.FaceEntry::describe).orElse("");
        String bareName = stripBrackets(QqToMc.sanitize(label));

        // If the user kept the default "[表情]" template and we have a verified image URL in our catalog,
        // emit a CICode emoji tag so server-image-share renders "[表情名]" with hover image preview!
        if ("[表情]".equals(emojiFormat.trim()) && entry.isPresent()) {
            String rawUrl = entry.get().imageUrl();
            String safeUrl = ChatImageCodec.forCicode(rawUrl);
            if (safeUrl != null) {
                String cicodeName = sanitizeCicodeName(bareName.isEmpty() ? "表情" : bareName);
                return "[[CICode,url=" + safeUrl + ",name=" + cicodeName + ",emoji=1]]";
            }
        }
        return formatTextOnlyEmoji(emojiFormat, bareName, faceId);
    }

    private static String formatTextOnlyEmoji(String emojiFormat, String decodedLabel, String id) {
        if (emojiFormat == null || emojiFormat.isEmpty()) {
            return "";
        }
        String cleanLabel = decodedLabel == null ? "" : QqToMc.sanitize(decodedLabel);
        if (!cleanLabel.isEmpty()) {
            String bareName = stripBrackets(cleanLabel);
            String bracketed = "[" + bareName + "]";
            if (emojiFormat.contains("{name}")) {
                return fill(emojiFormat, bareName, id);
            }
            if ("[表情]".equals(emojiFormat.trim())) {
                return bracketed;
            }
        }
        return fill(emojiFormat, "表情", id);
    }

    private static String stripBrackets(String text) {
        if (text == null) {
            return "";
        }
        String t = text.trim();
        if (t.startsWith("[") && t.endsWith("]") && t.length() > 2) {
            return t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    private static String sanitizeCicodeName(String name) {
        return name.replace(",", " ")
            .replace("[", "")
            .replace("]", "")
            .replace("=", " ")
            .trim();
    }

    private static String decodeExtText(String body) {
        Matcher extMatcher = FACE_EXT.matcher(body);
        if (!extMatcher.find()) {
            return null;
        }
        String encoded = extMatcher.group(1).trim();
        if (encoded.isEmpty()) {
            return null;
        }
        try {
            int rem = encoded.length() % 4;
            if (rem != 0) {
                encoded = encoded + "=".repeat(4 - rem);
            }
            byte[] decoded = Base64.getDecoder().decode(encoded);
            String json = new String(decoded, StandardCharsets.UTF_8).trim();
            if (json.isEmpty()) {
                return null;
            }
            JsonElement parsed = JsonParser.parseString(json);
            if (parsed.isJsonObject()) {
                JsonObject obj = parsed.getAsJsonObject();
                JsonElement text = obj.get("text");
                if (text != null && text.isJsonPrimitive()) {
                    return text.getAsString().trim();
                }
            }
        } catch (RuntimeException ignored) {
            // Invalid base64 or non-JSON ext
        }
        return null;
    }

    static boolean onlyFaces(String text) {
        if (text == null) {
            return false;
        }
        String rest = FACE.matcher(text).replaceAll("");
        return !rest.equals(text) && rest.replaceAll("[\\s\\u00A0\\u3000\\u200B]+", "").isEmpty();
    }

    private static String user(String id, List<User> mentions, String format) {
        User mentioned = find(mentions, id);
        String name = mentioned == null ? "" : QqToMc.sanitize(mentioned.username);
        return fill(format, name.isEmpty() ? QqToMc.shortId(id) : name, id);
    }

    private static User find(List<User> mentions, String id) {
        for (User user : mentions) {
            if (id.equals(user.id) || id.equals(user.userOpenid) || id.equals(user.memberOpenid) || id.equals(user.unionOpenid)) {
                return user;
            }
        }
        return null;
    }

    private static String everyone(String text, String format) {
        if (text.indexOf("@everyone") < 0) {
            return text;
        }
        return text.replace("@everyone", Templates.render(format, Map.of()));
    }

    private static String fill(String format, String name, String id) {
        return Templates.render(format, Templates.values("name", name, "id", id));
    }
}
