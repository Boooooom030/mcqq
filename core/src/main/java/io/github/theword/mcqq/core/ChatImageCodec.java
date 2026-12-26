package io.github.theword.mcqq.core;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ChatImageCodec {
    private static final Pattern CICODE = Pattern.compile("\\[\\[CICode,(.*?)\\]]");

    private ChatImageCodec() {
    }

    static Split split(String raw) {
        String original = raw == null ? "" : raw;
        if (original.indexOf("CICode") < 0 || original.indexOf("[[") < 0) {
            return new Split(original, List.of());
        }
        Matcher matcher = CICODE.matcher(original);
        StringBuilder caption = new StringBuilder(original.length());
        List<String> urls = new ArrayList<>();
        int copied = 0;
        while (matcher.find()) {
            String url = urlOf(matcher.group(1));
            if (url == null) {
                continue;
            }
            caption.append(original, copied, matcher.start());
            copied = matcher.end();
            urls.add(url);
        }
        if (urls.isEmpty()) {
            return new Split(original, List.of());
        }
        caption.append(original, copied, original.length());
        String text = caption.toString().replaceAll("[ \\t]{2,}", " ").strip();
        return new Split(text, List.copyOf(urls));
    }

    static String urlOf(String args) {
        if (args == null) {
            return null;
        }
        for (String part : args.split(",")) {
            String[] pair = part.split("=", 2);
            if (pair.length == 2 && pair[0].trim().equalsIgnoreCase("url")) {
                return httpUrl(pair[1]);
            }
        }
        return null;
    }

    static String httpUrl(String raw) {
        if (raw == null) {
            return null;
        }
        String candidate = raw.trim().replace("\\", "/").replace(" ", "%20");
        if (candidate.startsWith("//")) {
            candidate = "https:" + candidate;
        }
        if (candidate.isEmpty()) {
            return null;
        }
        try {
            URI uri = new URI(candidate);
            String scheme = uri.getScheme();
            if (scheme == null) {
                return null;
            }
            String lower = scheme.toLowerCase(Locale.ROOT);
            if (!lower.equals("http") && !lower.equals("https")) {
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            if (uri.getRawUserInfo() != null || !isPublicHost(uri.getHost())) {
                return null;
            }
            return candidate;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static boolean isPublicHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        while (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        if (h.isEmpty() || h.equals("localhost") || h.endsWith(".localhost")
            || h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".home.arpa")) {
            return false;
        }
        boolean ipv6 = h.indexOf(':') >= 0;
        boolean numeric = true;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            numeric &= (c >= '0' && c <= '9') || c == '.';
        }
        if (!ipv6 && !numeric) {
            return h.indexOf('.') > 0;
        }
        try {
            InetAddress address = InetAddress.getByName(h);
            if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
                return false;
            }
            byte[] bytes = address.getAddress();
            if (bytes.length == 4) {
                int first = bytes[0] & 0xFF;
                int second = bytes[1] & 0xFF;
                return !(first == 0 || first == 10 || first == 127 || first == 169
                    || (first == 172 && second >= 16 && second <= 31)
                    || (first == 192 && second == 168)
                    || (first == 100 && second >= 64 && second <= 127));
            }
            return (bytes[0] & 0xFE) != 252;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    static String forCicode(String raw) {
        String url = httpUrl(raw);
        if (url == null) {
            return null;
        }
        return url.replace(",", "%2C").replace("[", "%5B").replace("]", "%5D").replace("\\", "%5C");
    }

    record Split(String text, List<String> urls) {
        boolean hasImages() {
            return !this.urls.isEmpty();
        }
    }
}
