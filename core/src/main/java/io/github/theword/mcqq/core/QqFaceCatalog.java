package io.github.theword.mcqq.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Bundled QQNT system & super face catalog (546 faces from koishijs/QFace index).
 * Maps numeric QQ {@code faceId} to Chinese description, Tencent Qzone code, and verified public image URL.
 */
final class QqFaceCatalog {
    private static final String RESOURCE_PATH = "/assets/mcqq/qq_faces.tsv";
    private static final String QFACE_CDN_PREFIX = "https://cdn.jsdelivr.net/gh/koishijs/QFace@master/public/";
    private static final String QZONE_CDN_PREFIX = "https://qzonestyle.gtimg.cn/qzone/em/e";
    private static final String QZONE_CDN_SUFFIX = "@2x.gif";

    private static final Map<String, FaceEntry> BY_ID = load();

    private QqFaceCatalog() {
    }

    record FaceEntry(String faceId, String qzoneCode, String pngPath, String describe) {
        String imageUrl() {
            // Prefer verified animated Tencent Qzone @2x.gif when available; fallback to crisp static PNG
            if (qzoneCode != null && !qzoneCode.isBlank()) {
                return QZONE_CDN_PREFIX + qzoneCode + QZONE_CDN_SUFFIX;
            }
            if (pngPath != null && !pngPath.isBlank()) {
                return QFACE_CDN_PREFIX + pngPath;
            }
            return null;
        }
    }

    static Optional<FaceEntry> find(String faceId) {
        if (faceId == null || faceId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(faceId.trim()));
    }

    static int size() {
        return BY_ID.size();
    }

    private static Map<String, FaceEntry> load() {
        InputStream in = QqFaceCatalog.class.getResourceAsStream(RESOURCE_PATH);
        if (in == null) {
            Log.warn("未找到内置 QQ 表情索引资源 " + RESOURCE_PATH + "，系统表情将仅以文字显示");
            return Map.of();
        }
        Map<String, FaceEntry> map = new LinkedHashMap<>(600);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split("\t", -1);
                if (parts.length < 4) {
                    continue;
                }
                String id = parts[0].trim();
                if (id.isEmpty()) {
                    continue;
                }
                String qzoneCode = parts[1].trim();
                String pngPath = parts[2].trim();
                String describe = parts[3].trim();
                map.put(id, new FaceEntry(id, qzoneCode, pngPath, describe));
            }
        } catch (IOException e) {
            Log.warn("读取 QQ 表情索引资源失败：" + e.getMessage());
        }
        return Collections.unmodifiableMap(map);
    }
}
