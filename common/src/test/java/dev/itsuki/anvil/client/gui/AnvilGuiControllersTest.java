package dev.itsuki.anvil.client.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.client.culling.AnvilDynamicFpsController;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AnvilGuiControllersTest {
    @AfterEach
    void reset() {
        AnvilConfigHolder.setCurrentForTest(AnvilConfig.defaults());
        AnvilFogOcclusionState.clear();
        AnvilTranslucentSortState.reset();
    }

    @Test
    void fogOcclusionRespectsMarginAndConfigToggle() {
        AnvilFogOcclusionState.updateFogCutoff(64.0F, true);
        assertFalse(AnvilFogOcclusionState.isActive());

        AnvilConfigHolder.setCurrentForTest(AnvilConfig.builder().useFogOcclusion(true).build());
        assertTrue(AnvilFogOcclusionState.isActive());
        assertFalse(AnvilFogOcclusionState.isOutsideFog(0, 64, 0, 70, 60, 0, 86, 76, 16));
        assertTrue(AnvilFogOcclusionState.isOutsideFog(0, 64, 0, 96, 60, 0, 112, 76, 16));
    }

    @Test
    void unfocusedAudioControllerScalesWhenUnfocusedOnly() {
        assertEquals(1.0F, AnvilUnfocusedAudioController.resolveMultiplier(true, true, 20), 0.001F);
        assertEquals(0.25F, AnvilUnfocusedAudioController.resolveMultiplier(true, false, 25), 0.001F);
        assertEquals(1.0F, AnvilUnfocusedAudioController.resolveMultiplier(false, false, 0), 0.001F);
    }

    @Test
    void dynamicFpsEvaluatesHoveredLimit() {
        assertEquals(60, AnvilDynamicFpsController.evaluateLimit(260, 260, false, false, true, true, false, false, 1, 15, 60));
        assertEquals(15, AnvilDynamicFpsController.evaluateLimit(260, 260, false, false, false, true, false, false, 1, 15, 60));
        assertEquals(1, AnvilDynamicFpsController.evaluateLimit(260, 260, true, false, true, true, false, false, 1, 15, 60));
    }

    @Test
    void translucentSortDeltaSkipsSmallCameraMoves() {
        AnvilConfigHolder.setCurrentForTest(
            AnvilConfig.builder().translucentFaceSorting(true).translucentSortCameraDelta(1.0F).build()
        );
        assertFalse(AnvilTranslucentSortState.shouldSkipSort(0.0D, 0.0D, 0.0D));
        assertTrue(AnvilTranslucentSortState.shouldSkipSort(0.5D, 0.0D, 0.0D));
        assertFalse(AnvilTranslucentSortState.shouldSkipSort(1.5D, 0.0D, 0.0D));
        AnvilConfigHolder.setCurrentForTest(AnvilConfig.builder().translucentFaceSorting(false).build());
        assertTrue(AnvilTranslucentSortState.shouldSkipSort(100.0D, 0.0D, 0.0D));
    }

    @Test
    void optionCatalogCoversAllTabsAndCrossTabSearch() {
        for (AnvilOptionEntry.Tab tab : AnvilOptionEntry.Tab.values()) {
            assertFalse(AnvilOptionCatalog.filter(tab, "").isEmpty(), "Empty tab: " + tab);
        }
        List<AnvilOptionEntry> fogMatches = AnvilOptionCatalog.filter(AnvilOptionEntry.Tab.GENERAL, "fog");
        assertTrue(fogMatches.stream().anyMatch(e -> e.label().equals("Fog Occlusion")));
    }
}
