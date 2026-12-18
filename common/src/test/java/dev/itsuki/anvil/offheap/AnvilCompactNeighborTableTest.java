package dev.itsuki.anvil.offheap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class AnvilCompactNeighborTableTest {
    @Test
    void lookupMatchesCartesianProductAcrossAllTransitions() {
        int[] counts = new int[] {3, 3, 3, 3, 16};
        int propCount = counts.length;
        int[] strides = new int[propCount];
        int stride = 1;
        for (int p = propCount - 1; p >= 0; p--) {
            strides[p] = stride;
            stride *= counts[p];
        }
        int total = stride;
        assertEquals(1296, total);

        int[][] tuples = new int[total][propCount];
        Object[] states = new Object[total];
        for (int idx = 0; idx < total; idx++) {
            for (int p = 0; p < propCount; p++) {
                tuples[idx][p] = (idx / strides[p]) % counts[p];
            }
            states[idx] = Integer.valueOf(idx);
        }

        AnvilCompactNeighborTable<Integer> table = new AnvilCompactNeighborTable<>(states, strides, counts);
        assertEquals(total, table.stateCount());
        assertEquals(propCount, table.propertyCount());

        for (int idx = 0; idx < total; idx++) {
            for (int p = 0; p < propCount; p++) {
                for (int newVal = 0; newVal < counts[p]; newVal++) {
                    Integer target = table.lookup(idx, p, newVal);
                    int targetIdx = target.intValue();
                    for (int k = 0; k < propCount; k++) {
                        int expected = (k == p) ? newVal : tuples[idx][k];
                        assertEquals(expected, tuples[targetIdx][k]);
                    }
                    if (newVal == tuples[idx][p]) {
                        assertSame(states[idx], target);
                    }
                }
            }
        }
    }

    @Test
    void offheapModuleYieldsToFerriteCoreAndModernFix() {
        assertEquals(AnvilModuleId.OFFHEAP_CORE, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.offheap.StateHolderMixin"));
        assertEquals(AnvilModuleId.OFFHEAP_CORE, ModuleRegistry.resolveMixinOwner("dev.itsuki.anvil.mixin.offheap.StateDefinitionMixin"));

        ModuleRegistry ferriteReg = new ModuleRegistry();
        ferriteReg.evaluateEarly(id -> "ferritecore".equals(id), k -> null);
        assertEquals(ModuleState.YIELDED_CONFLICT, ferriteReg.state(AnvilModuleId.OFFHEAP_CORE));
        assertFalse(ferriteReg.shouldApplyMixin("dev.itsuki.anvil.mixin.offheap.StateHolderMixin", true));

        ModuleRegistry modernFixReg = new ModuleRegistry();
        modernFixReg.evaluateEarly(id -> "modernfix".equals(id), k -> null);
        assertEquals(ModuleState.YIELDED_CONFLICT, modernFixReg.state(AnvilModuleId.OFFHEAP_CORE));
        assertFalse(modernFixReg.shouldApplyMixin("dev.itsuki.anvil.mixin.offheap.StateDefinitionMixin", false));

        ModuleRegistry cleanReg = new ModuleRegistry();
        cleanReg.evaluateEarly(id -> false, k -> null);
        assertTrue(cleanReg.shouldApplyMixin("dev.itsuki.anvil.mixin.offheap.StateHolderMixin", false));
    }

    @Test
    void isModuleActiveSupportsEarlyBootstrapAndHonorsForceJavaFallback() {
        String prevProp = System.getProperty("anvil.forceJavaFallback");
        ModuleRegistry global = ModuleRegistry.global();
        try {
            System.clearProperty("anvil.forceJavaFallback");
            ModuleRegistry earlyClean = new ModuleRegistry();
            earlyClean.evaluateEarly(id -> false, k -> null);
            assertTrue(earlyClean.isModuleActiveForDispatch(AnvilModuleId.OFFHEAP_CORE));

            ModuleRegistry earlyDisabled = new ModuleRegistry();
            earlyDisabled.evaluateEarly(id -> false, Map.of("anvil.module.offheap_core", "false")::get);
            assertFalse(earlyDisabled.isModuleActiveForDispatch(AnvilModuleId.OFFHEAP_CORE));

            ModuleRegistry earlyYielded = new ModuleRegistry();
            earlyYielded.evaluateEarly("ferritecore"::equals, k -> null);
            assertFalse(earlyYielded.isModuleActiveForDispatch(AnvilModuleId.OFFHEAP_CORE));

            System.setProperty("anvil.forceJavaFallback", "true");
            assertFalse(earlyClean.isModuleActiveForDispatch(AnvilModuleId.OFFHEAP_CORE));
            assertFalse(ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE));
            assertFalse(ModuleRegistry.isModuleActive(AnvilModuleId.BATCH_IMMEDIATE));

            System.clearProperty("anvil.forceJavaFallback");
            global.activateRuntime(true, "test", true);
            global.setForceFallbackOverride(false);
            global.setModuleDispatchFallbackOverride(AnvilModuleId.OFFHEAP_CORE, false);
            assertTrue(ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE));

            global.setModuleDispatchFallbackOverride(AnvilModuleId.OFFHEAP_CORE, true);
            assertFalse(ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE));
        } finally {
            if (prevProp == null) {
                System.clearProperty("anvil.forceJavaFallback");
            } else {
                System.setProperty("anvil.forceJavaFallback", prevProp);
            }
            global.setForceFallbackOverride(false);
            global.setModuleDispatchFallbackOverride(AnvilModuleId.OFFHEAP_CORE, false);
        }
    }
}
