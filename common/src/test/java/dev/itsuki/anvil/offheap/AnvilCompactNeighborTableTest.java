package dev.itsuki.anvil.offheap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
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
}
