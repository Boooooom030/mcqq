package io.github.theword.mcqq.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class ChatImageCodecTest {

    @Test
    void splitsValidCicodeAndRejectsPrivateUrls() {
        ChatImageCodec.Split split = ChatImageCodec.split(
            "看这张图 [[CICode,url=https://example.com/pic.png,name=图片]] 很棒"
        );
        assertTrue(split.hasImages());
        assertEquals("看这张图 很棒", split.text());
        assertEquals(List.of("https://example.com/pic.png"), split.urls());

        ChatImageCodec.Split local = ChatImageCodec.split(
            "本地 [[CICode,url=http://127.0.0.1/secret.png,name=图片]]"
        );
        assertFalse(local.hasImages());

        assertNull(ChatImageCodec.httpUrl("http://localhost:8080/a.png"));
        assertNull(ChatImageCodec.httpUrl("http://192.168.1.10/a.png"));
        assertEquals("https://cdn.example.com/a%2C1.png", ChatImageCodec.forCicode("https://cdn.example.com/a,1.png"));
    }
}
