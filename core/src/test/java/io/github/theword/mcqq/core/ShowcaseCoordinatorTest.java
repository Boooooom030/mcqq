package io.github.theword.mcqq.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

final class ShowcaseCoordinatorTest {
    private record Emitted(String player, String summary, byte[] image) {
    }

    @Test
    void mergesImageAndLocalizedNameBeforeTimeout() throws Exception {
        List<Emitted> emitted = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);
        try (ShowcaseCoordinator coordinator = new ShowcaseCoordinator(1000L, (p, s, img) -> {
            emitted.add(new Emitted(p, s, img));
            latch.countDown();
        })) {
            coordinator.submit("Tester", "[Diamond Sword (Sharpness V)]", " (Sharpness V)");
            byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 1, 2, 3};
            boolean matched = coordinator.supplyImage("Tester", "Tester", "[钻石剑 (锋利 V)]", png);

            assertTrue(matched);
            assertTrue(latch.await(1, TimeUnit.SECONDS));
            assertEquals(1, emitted.size());
            assertEquals("Tester", emitted.get(0).player());
            assertEquals("[钻石剑 (锋利 V)]", emitted.get(0).summary());
            assertArrayEquals(png, emitted.get(0).image());
        }
    }

    @Test
    void fallsBackToTextOnlyWhenNoIconArrives() throws Exception {
        List<Emitted> emitted = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);
        try (ShowcaseCoordinator coordinator = new ShowcaseCoordinator(120L, (p, s, img) -> {
            emitted.add(new Emitted(p, s, img));
            latch.countDown();
        })) {
            coordinator.submit("Steve", "配方 [Diamond]");
            assertTrue(latch.await(1, TimeUnit.SECONDS));
            assertEquals(1, emitted.size());
            assertEquals("Steve", emitted.get(0).player());
            assertEquals("配方 [Diamond]", emitted.get(0).summary());
            assertNull(emitted.get(0).image());

            // Late icon after timeout must be safely ignored
            assertFalse(coordinator.supplyImage("Steve", "Steve", "[钻石]", new byte[]{1, 2, 3}));
        }
    }

    @Test
    void preservesServerPrefixesWithoutPollutingModdedParenthesizedNames() {
        assertEquals("配方 [钻石剑]", ShowcaseCoordinator.mergeShowcaseSummary("配方 [Diamond Sword]", "\u200c\u200a [钻石剑]"));
        assertEquals("流体 [水]", ShowcaseCoordinator.mergeShowcaseSummary("流体 [Water]", "[水]"));
        assertEquals("AE2库存 [x128 钻石]", ShowcaseCoordinator.mergeShowcaseSummary("AE2库存 [Diamond x128]", "[x128 钻石]"));
        assertEquals("任务 [新手入门]", ShowcaseCoordinator.mergeShowcaseSummary("任务 [#0000000000001234]", "[新手入门]"));
        // Modded item name with "(Ultimate)" must NOT be mistaken for an enchantment
        assertEquals("配方 [终极能量立方]", ShowcaseCoordinator.mergeShowcaseSummary("配方 [Energy Cube (Ultimate)]", "[终极能量立方]", ""));
        // Explicit server enchantment suffix IS preserved when client did not include localized enchants
        assertEquals("[钻石剑 (Sharpness V)]", ShowcaseCoordinator.mergeShowcaseSummary("[Diamond Sword (Sharpness V)]", "§b[钻石剑]", " (Sharpness V)"));
        // When client already sent localized Chinese enchants, do NOT double-append English enchants
        assertEquals("[钻石剑 (锋利 V)]", ShowcaseCoordinator.mergeShowcaseSummary("[Diamond Sword (Sharpness V)]", "[钻石剑 (锋利 V)]", " (Sharpness V)"));
        assertEquals("[Diamond Sword]", ShowcaseCoordinator.mergeShowcaseSummary("[Diamond Sword]", ""));
    }
}
