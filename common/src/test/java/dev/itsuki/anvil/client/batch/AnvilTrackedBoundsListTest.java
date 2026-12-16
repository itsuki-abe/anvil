package dev.itsuki.anvil.client.batch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.ScreenArea;
import org.junit.jupiter.api.Test;

final class AnvilTrackedBoundsListTest {
    private record TestArea(ScreenRectangle bounds) implements ScreenArea {}

    private static boolean vanillaHasIntersection(ScreenRectangle query, List<? extends ScreenArea> list) {
        if (query == null || list == null) {
            return false;
        }
        for (ScreenArea area : list) {
            if (area != null) {
                ScreenRectangle rect = area.bounds();
                if (rect != null && rect.intersects(query)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void matchesVanillaAcrossRandomHudAndModpackLayouts() {
        Random rng = new Random(0xA417L);
        for (int trial = 0; trial < 40; trial++) {
            AnvilTrackedBoundsList<TestArea> tracked = new AnvilTrackedBoundsList<>();
            List<TestArea> reference = new ArrayList<>();
            int count = 1 + rng.nextInt(120);
            for (int i = 0; i < count; i++) {
                ScreenRectangle rect;
                int kind = rng.nextInt(20);
                if (kind == 0) {
                    rect = null;
                } else if (kind == 1) {
                    rect = new ScreenRectangle(rng.nextInt(1200) - 100, rng.nextInt(800) - 100, 0, 0);
                } else if (kind == 2) {
                    rect = new ScreenRectangle(rng.nextInt(2000) - 400, rng.nextInt(1500) - 400, rng.nextInt(300) + 1, rng.nextInt(200) + 1);
                } else {
                    rect = new ScreenRectangle(rng.nextInt(1000), rng.nextInt(600), rng.nextInt(64) + 1, rng.nextInt(32) + 1);
                }
                TestArea area = new TestArea(rect);
                tracked.add(area);
                reference.add(area);

                for (int q = 0; q < 8; q++) {
                    ScreenRectangle query = new ScreenRectangle(
                        rng.nextInt(1400) - 200,
                        rng.nextInt(900) - 200,
                        rng.nextInt(80),
                        rng.nextInt(60)
                    );
                    assertEquals(
                        vanillaHasIntersection(query, reference),
                        tracked.intersects(query),
                        "Mismatch on trial=" + trial + " i=" + i + " query=" + query
                    );
                }
            }
            tracked.sort(Comparator.comparingInt(a -> a.bounds() == null ? -1 : a.bounds().left()));
            for (int q = 0; q < 16; q++) {
                ScreenRectangle query = new ScreenRectangle(rng.nextInt(1200) - 100, rng.nextInt(800) - 100, rng.nextInt(60) + 1, rng.nextInt(60) + 1);
                assertEquals(vanillaHasIntersection(query, reference), tracked.intersects(query));
            }
        }
    }

    @Test
    void handlesMutationsClearAndEdgeCases() {
        AnvilTrackedBoundsList<TestArea> tracked = new AnvilTrackedBoundsList<>();
        assertFalse(tracked.intersects(new ScreenRectangle(0, 0, 10, 10)));

        tracked.add(new TestArea(null));
        assertFalse(tracked.intersects(new ScreenRectangle(0, 0, 10, 10)));

        tracked.add(new TestArea(new ScreenRectangle(10, 10, 20, 20)));
        assertTrue(tracked.intersects(new ScreenRectangle(15, 15, 5, 5)));
        assertFalse(tracked.intersects(new ScreenRectangle(30, 10, 10, 10)));
        assertFalse(tracked.intersects(new ScreenRectangle(0, 10, 10, 10)));

        tracked.remove(1);
        assertFalse(tracked.intersects(new ScreenRectangle(15, 15, 5, 5)));

        tracked.clear();
        tracked.add(new TestArea(new ScreenRectangle(500, 500, 10, 10)));
        assertTrue(tracked.intersects(new ScreenRectangle(505, 505, 2, 2)));
        assertFalse(tracked.intersects(new ScreenRectangle(0, 0, 400, 400)));
    }
}
