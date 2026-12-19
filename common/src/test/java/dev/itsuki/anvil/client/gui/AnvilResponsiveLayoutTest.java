package dev.itsuki.anvil.client.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.itsuki.anvil.client.shader.AnvilShaderPackSettingsScreen;
import dev.itsuki.anvil.client.shader.AnvilShaderPacksScreen;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnvilResponsiveLayoutTest {
    private static final int[][] RESOLUTIONS = {
        {320, 240},
        {384, 216},
        {427, 240},
        {640, 360},
        {854, 480},
        {960, 540}
    };

    private record Box(String name, int x, int y, int w, int h) {
        boolean overlaps(Box other) {
            return !(x + w <= other.x || other.x + other.w <= x || y + h <= other.y || other.y + other.h <= y);
        }

        boolean inBounds(int screenW, int screenH) {
            return x >= 0 && y >= 0 && (x + w) <= screenW && (y + h) <= screenH;
        }
    }

    private static void assertNoOverlapAndInBounds(String label, int screenW, int screenH, List<Box> boxes) {
        for (Box b : boxes) {
            assertTrue(b.inBounds(screenW, screenH), label + " OOB " + b + " in " + screenW + "x" + screenH);
        }
        for (int i = 0; i < boxes.size(); i++) {
            for (int j = i + 1; j < boxes.size(); j++) {
                Box a = boxes.get(i);
                Box b = boxes.get(j);
                assertFalse(a.overlaps(b), label + " overlap " + a + " <-> " + b + " in " + screenW + "x" + screenH);
            }
        }
    }

    @Test
    void videoSettingsScreenHasZeroOverlapAcrossResolutions() {
        for (int[] res : RESOLUTIONS) {
            int w = res[0];
            int h = res[1];
            AnvilVideoSettingsScreen.Layout l = AnvilVideoSettingsScreen.computeLayout(w, h);
            List<Box> boxes = new ArrayList<>();
            for (int i = 0; i < l.tabRects().size(); i++) {
                var r = l.tabRects().get(i);
                boxes.add(new Box("tab" + i, r.x(), r.y(), r.width(), r.height()));
            }
            boxes.add(new Box("shaderBtn", l.shaderButtonRect().x(), l.shaderButtonRect().y(), l.shaderButtonRect().width(), l.shaderButtonRect().height()));
            boxes.add(new Box("search", l.searchBoxRect().x(), l.searchBoxRect().y(), l.searchBoxRect().width(), l.searchBoxRect().height()));
            boxes.add(new Box("vanilla", l.vanillaVideoRect().x(), l.vanillaVideoRect().y(), l.vanillaVideoRect().width(), l.vanillaVideoRect().height()));
            boxes.add(new Box("reset", l.resetRect().x(), l.resetRect().y(), l.resetRect().width(), l.resetRect().height()));
            boxes.add(new Box("apply", l.applyRect().x(), l.applyRect().y(), l.applyRect().width(), l.applyRect().height()));
            boxes.add(new Box("done", l.doneRect().x(), l.doneRect().y(), l.doneRect().width(), l.doneRect().height()));
            assertNoOverlapAndInBounds("AnvilVideoSettingsScreen", w, h, boxes);
            assertTrue(l.listBottom() > l.listTop());
            assertTrue(l.listTop() >= l.searchBoxRect().y() + l.searchBoxRect().height());
            assertTrue(l.listBottom() <= l.vanillaVideoRect().y());
        }
    }

    @Test
    void shaderPacksScreenHasZeroOverlapAcrossResolutions() {
        for (int[] res : RESOLUTIONS) {
            int w = res[0];
            int h = res[1];
            AnvilShaderPacksScreen.Layout l = AnvilShaderPacksScreen.computeLayout(w, h);
            List<Box> boxes = new ArrayList<>();
            for (int i = 0; i < l.visibleRows(); i++) {
                boxes.add(new Box("row" + i, l.panelLeft(), l.listTop() + i * AnvilShaderPacksScreen.ROW_HEIGHT, l.panelWidth(), 20));
            }
            boxes.add(new Box("toggle", l.toggleRect().x(), l.toggleRect().y(), l.toggleRect().width(), l.toggleRect().height()));
            boxes.add(new Box("slider", l.shadowSliderRect().x(), l.shadowSliderRect().y(), l.shadowSliderRect().width(), l.shadowSliderRect().height()));
            boxes.add(new Box("open", l.openFolderRect().x(), l.openFolderRect().y(), l.openFolderRect().width(), l.openFolderRect().height()));
            boxes.add(new Box("settings", l.settingsRect().x(), l.settingsRect().y(), l.settingsRect().width(), l.settingsRect().height()));
            boxes.add(new Box("reload", l.reloadRect().x(), l.reloadRect().y(), l.reloadRect().width(), l.reloadRect().height()));
            boxes.add(new Box("apply", l.applyRect().x(), l.applyRect().y(), l.applyRect().width(), l.applyRect().height()));
            boxes.add(new Box("done", l.doneRect().x(), l.doneRect().y(), l.doneRect().width(), l.doneRect().height()));
            assertNoOverlapAndInBounds("AnvilShaderPacksScreen", w, h, boxes);
            assertTrue(l.statusY() >= l.actionY() + 20);
            assertTrue(l.statusY() + 10 <= l.footerY());
        }
    }

    @Test
    void shaderPackSettingsScreenHasZeroOverlapAcrossResolutions() {
        for (int[] res : RESOLUTIONS) {
            int w = res[0];
            int h = res[1];
            for (boolean topBar : new boolean[]{true, false}) {
                AnvilShaderPackSettingsScreen.Layout l = AnvilShaderPackSettingsScreen.computeLayout(w, h, topBar);
                List<Box> boxes = new ArrayList<>();
                if (topBar) {
                    boxes.add(new Box("profile", l.profileRect().x(), l.profileRect().y(), l.profileRect().width(), l.profileRect().height()));
                    boxes.add(new Box("reset", l.resetRect().x(), l.resetRect().y(), l.resetRect().width(), l.resetRect().height()));
                }
                for (int i = 0; i < l.rowsPerPage(); i++) {
                    int col = i % 2;
                    int row = i / 2;
                    boxes.add(new Box("opt" + i, l.panelLeft() + col * (l.colWidth() + 4), l.gridTop() + row * AnvilShaderPackSettingsScreen.ROW_HEIGHT, l.colWidth(), 20));
                }
                boxes.add(new Box("apply", l.applyRect().x(), l.applyRect().y(), l.applyRect().width(), l.applyRect().height()));
                boxes.add(new Box("done", l.doneRect().x(), l.doneRect().y(), l.doneRect().width(), l.doneRect().height()));
                assertNoOverlapAndInBounds("AnvilShaderPackSettingsScreen(topBar=" + topBar + ")", w, h, boxes);
                assertTrue(l.statusY() >= l.gridTop() + l.visibleRows() * AnvilShaderPackSettingsScreen.ROW_HEIGHT);
                assertTrue(l.statusY() + 10 <= l.footerY());
            }
        }
    }

    @Test
    void maxRenderDistanceScalesWithHeapMemory() {
        assertEquals(32, AnvilOptionCatalog.maxRenderDistanceForMemory(2_000_000_000L));
        assertEquals(64, AnvilOptionCatalog.maxRenderDistanceForMemory(4_000_000_000L));
    }

    @Test
    void shaderpackDirectoryDetectsDirectAndSingleWrapperFolders(@TempDir Path tempDir) throws IOException {
        Path direct = tempDir.resolve("DirectPack");
        Files.createDirectories(direct.resolve("shaders"));
        assertTrue(AnvilShaderPacksScreen.isShaderpackDirectory(direct));

        Path wrapped = tempDir.resolve("WrappedPack");
        Files.createDirectories(wrapped.resolve("inner/shaders"));
        assertTrue(AnvilShaderPacksScreen.isShaderpackDirectory(wrapped));

        Path invalid = tempDir.resolve("EmptyPack");
        Files.createDirectories(invalid.resolve("docs"));
        assertFalse(AnvilShaderPacksScreen.isShaderpackDirectory(invalid));
    }

    @Test
    void langFilesHaveOneToOneKeyParityAndCoverAllCatalogEntries() throws IOException {
        Path enPath = Path.of("src/main/resources/assets/anvil/lang/en_us.json");
        Path jaPath = Path.of("src/main/resources/assets/anvil/lang/ja_jp.json");
        JsonObject en = JsonParser.parseString(Files.readString(enPath, StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject ja = JsonParser.parseString(Files.readString(jaPath, StandardCharsets.UTF_8)).getAsJsonObject();

        Set<String> enKeys = new TreeSet<>(en.keySet());
        Set<String> jaKeys = new TreeSet<>(ja.keySet());
        assertEquals(enKeys, jaKeys, "en_us.json and ja_jp.json keys must match");

        for (AnvilOptionEntry.Tab tab : AnvilOptionEntry.Tab.values()) {
            assertTrue(enKeys.contains(AnvilOptionCatalog.tabKey(tab)), "Missing tab key for " + tab);
            assertTrue(enKeys.contains(AnvilOptionCatalog.tabKey(tab) + ".short"), "Missing short tab key for " + tab);
        }
        for (AnvilOptionEntry entry : AnvilOptionCatalog.all()) {
            assertTrue(enKeys.contains(AnvilOptionCatalog.optionKey(entry)), "Missing option key for " + entry.label());
            assertTrue(enKeys.contains(AnvilOptionCatalog.optionTooltipKey(entry)), "Missing tooltip key for " + entry.label());
        }
    }
}
