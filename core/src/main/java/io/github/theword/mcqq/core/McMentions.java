package io.github.theword.mcqq.core;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

final class McMentions {
    private static final Pattern TAG = Pattern.compile("<qqbot-at-user\\s+id=\"[^\"]*\"\\s*/>");

    private McMentions() {
    }

    static Result rewrite(String line, MentionDirectory directory, String scope) {
        if (line == null || line.isEmpty() || line.indexOf('@') < 0) {
            String safe = line == null ? "" : line;
            return new Result(safe, safe, false, false);
        }
        List<String> names = directory == null ? List.of() : directory.names(scope);
        StringBuilder out = new StringBuilder(line.length() + 32);
        boolean mentioned = false;
        boolean usedRawNumericId = false;
        int index = 0;

        while (index < line.length()) {
            char c = line.charAt(index);
            if (c == '@' && (index == 0 || isPrefixBoundary(line.charAt(index - 1)))) {
                int start = index + 1;

                // 1. Directory match (names, aliases, configured QQ numbers, configured/learned openids) longest-first
                String matchedName = longestAt(line, start, names);
                if (matchedName != null && directory != null) {
                    Optional<MentionDirectory.Resolved> resolved = directory.resolve(scope, matchedName);
                    if (resolved.isPresent()) {
                        out.append("<qqbot-at-user id=\"").append(attribute(resolved.get().id())).append("\" />");
                        index = start + matchedName.length();
                        mentioned = true;
                        if (resolved.get().rawQqOnly()) {
                            usedRawNumericId = true;
                        }
                        continue;
                    }
                }

                // 2. Raw 32-char hex OpenID
                String rawOpenid = matchHex32(line, start);
                if (rawOpenid != null) {
                    out.append("<qqbot-at-user id=\"").append(attribute(rawOpenid)).append("\" />");
                    index = start + rawOpenid.length();
                    mentioned = true;
                    continue;
                }

                // 3. Raw 5~12 digit QQ number
                String rawQq = matchQqNumber(line, start);
                if (rawQq != null) {
                    Optional<MentionDirectory.Resolved> mapped = directory == null
                        ? Optional.empty()
                        : directory.resolve(scope, rawQq);
                    if (mapped.isPresent()) {
                        out.append("<qqbot-at-user id=\"").append(attribute(mapped.get().id())).append("\" />");
                        if (mapped.get().rawQqOnly()) {
                            usedRawNumericId = true;
                        }
                    } else {
                        Log.debug("未在 mentions 中找到 QQ 号 " + rawQq + " 对应的 member_openid，尝试使用原始 QQ 号发送 @");
                        out.append("<qqbot-at-user id=\"").append(attribute(rawQq)).append("\" />");
                        usedRawNumericId = true;
                    }
                    index = start + rawQq.length();
                    mentioned = true;
                    continue;
                }
            }

            out.append(c == '<' ? '＜' : (c == '>' ? '＞' : c));
            index++;
        }

        return mentioned
            ? new Result(out.toString(), line, true, usedRawNumericId)
            : new Result(line, line, false, false);
    }

    private static String longestAt(String line, int start, List<String> names) {
        for (String name : names) {
            int end = start + name.length();
            if (end <= line.length()
                && line.regionMatches(true, start, name, 0, name.length())
                && (end == line.length() || isBoundary(line.charAt(end)))) {
                return name;
            }
        }
        return null;
    }

    private static String matchHex32(String line, int start) {
        int end = start + 32;
        if (end > line.length()) {
            return null;
        }
        for (int i = start; i < end; i++) {
            if (!isHex(line.charAt(i))) {
                return null;
            }
        }
        if (end == line.length() || isBoundary(line.charAt(end))) {
            return line.substring(start, end);
        }
        return null;
    }

    private static String matchQqNumber(String line, int start) {
        if (start >= line.length()) {
            return null;
        }
        char first = line.charAt(start);
        if (first < '1' || first > '9') {
            return null;
        }
        int end = start + 1;
        while (end < line.length() && isAsciiDigit(line.charAt(end))) {
            end++;
        }
        int len = end - start;
        if (len < 5 || len > 12) {
            return null;
        }
        if (end == line.length() || isBoundary(line.charAt(end))) {
            return line.substring(start, end);
        }
        return null;
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isPrefixBoundary(char c) {
        return Character.isWhitespace(c) || "([:：,，、（【\"'“‘「『".indexOf(c) >= 0;
    }

    private static boolean isBoundary(char c) {
        return Character.isWhitespace(c) || ",.!?;:，。！？；：、)）]】>》\"'”’」』-~…".indexOf(c) >= 0;
    }

    private static String attribute(String id) {
        return id.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;");
    }

    static String plainFallback(String text) {
        return text == null ? "" : TAG.matcher(text).replaceAll("@用户");
    }

    record Result(String text, String plainText, boolean mentioned, boolean usedRawNumericId) {
    }
}
