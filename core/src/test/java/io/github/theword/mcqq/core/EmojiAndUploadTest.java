package io.github.theword.mcqq.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EmojiAndUploadTest {
    @Test
    void decodesQqFaceTypesCorrectly() {
        // Catalog loaded with 546 QQNT faces
        assertTrue(QqFaceCatalog.size() >= 500, "Expected bundled 546 QQ faces");

        // faceType=4 (market sticker, faceId="") -> clean decoded text "[抖]"
        String marketFace = "faceType=4,faceId=\"\",ext=\"eyJ0ZXh0IjoiW+aKll0ifQ==\"";
        assertEquals("[抖]", Mentions.formatFaceTag(marketFace, "[表情]"));
        assertEquals("表情:抖", Mentions.formatFaceTag(marketFace, "表情:{name}"));

        // faceType=1 (system yellow face 14 = 微笑) -> animated Qzone @2x.gif CICode tag
        String sysFace = "faceType=1,faceId=\"14\",ext=\"\"";
        assertEquals(
            "[[CICode,url=https://qzonestyle.gtimg.cn/qzone/em/e100@2x.gif,name=微笑,emoji=1]]",
            Mentions.formatFaceTag(sysFace, "[表情]")
        );

        // faceType=3 (super emote 461 = 宕机, no qzone gif, falls back to QFace PNG; trailing \u200b)
        String superFace = "faceType=3,faceId=\"461\",ext=\"eyJ0ZXh0Ijoi5a6V5py6In0=\"\u200B";
        assertEquals(
            "[[CICode,url=https://cdn.jsdelivr.net/gh/koishijs/QFace@master/public/assets/qq_emoji/461/png/461.png,name=宕机,emoji=1]]",
            Mentions.formatFaceTag(superFace, "[表情]")
        );

        // faceType=3 (super emote 497 = 休假了) -> animated Qzone @2x.gif CICode tag
        String superFace497 = "faceType=3,faceId=\"497\",ext=\"eyJ0ZXh0Ijoi5LyR5YGH5LqGIn0=\"";
        assertEquals(
            "[[CICode,url=https://qzonestyle.gtimg.cn/qzone/em/e10497@2x.gif,name=休假了,emoji=1]]",
            Mentions.formatFaceTag(superFace497, "[表情]")
        );

        // faceType=3 brand-new ID not yet in catalog (536 = 秋秋跨年) -> clean text fallback without 404 URL
        String newFace = "faceType=3,faceId=\"536\",ext=\"eyJ0ZXh0Ijoi56eL56eL6Leo5bm0In0=\"";
        assertEquals("[秋秋跨年]", Mentions.formatFaceTag(newFace, "[表情]"));

        // faceType=6 (custom sticker/GIF attachment placeholder, faceId="0") -> stripped, NEVER "[惊讶]"!
        String stickerPlaceholder = "faceType=6,faceId=\"0\",ext=\"eyJ0ZXh0IjoiIn0=\"";
        assertEquals("", Mentions.formatFaceTag(stickerPlaceholder, "[表情]"));

        // Empty mention-emoji template silences faces
        assertEquals("", Mentions.formatFaceTag(sysFace, ""));
    }

    @Test
    void sanitizesUploadFileNameWithMagicBytes() {
        byte[] pngHeader = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        assertEquals("2026-12-26_00_01_06.png", QqSender.sanitizeUploadFileName("2026-12-26_00.01.06.png", pngHeader));

        byte[] jpgHeader = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
        assertEquals("photo.jpg", QqSender.sanitizeUploadFileName("C:\\tmp\\photo.png", jpgHeader));
    }

    @Test
    void normalizesSchemeRelativeQqCdnUrls() {
        String normalized = ChatImageCodec.httpUrl("//multimedia.nt.qq.com.cn/download?appid=1407&spec=0");
        assertEquals("https://multimedia.nt.qq.com.cn/download?appid=1407&spec=0", normalized);
    }

    @Test
    void buildsCombinedTextAndImageGroupRequest() {
        var req = QqSender.buildGroupMediaRequest("[MC] Tester 分享了图片：屏幕截图", "test_file_info_123");
        assertEquals(7L, req.msgType);
        assertEquals("[MC] Tester 分享了图片：屏幕截图", req.content);
        assertEquals("test_file_info_123", req.media.fileInfo);
    }
}
