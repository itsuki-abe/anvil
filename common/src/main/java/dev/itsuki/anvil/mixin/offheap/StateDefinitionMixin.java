package dev.itsuki.anvil.mixin.offheap;

import com.google.common.collect.ImmutableList;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.offheap.AnvilCompactNeighborTable;
import dev.itsuki.anvil.offheap.AnvilCompactStateHolder;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.block.state.properties.Property;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(StateDefinition.class)
public abstract class StateDefinitionMixin {
    @Shadow
    @Final
    private static Property<?>[] EMPTY_KEYS;

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Inject(
        method = "createMultiPropertyStates(Ljava/lang/Object;Lnet/minecraft/world/level/block/state/StateDefinition$Factory;Ljava/util/Map;)Lcom/google/common/collect/ImmutableList;",
        at = @At("HEAD"),
        cancellable = true
    )
    private static <O, S extends StateHolder<O, S>> void anvil$createCompactMultiPropertyStates(
        O owner,
        StateDefinition.Factory<O, S> factory,
        Map<String, Property<?>> propertiesByName,
        CallbackInfoReturnable<ImmutableList<S>> cir
    ) {
        if (!ModuleRegistry.isModuleActive(AnvilModuleId.OFFHEAP_CORE) || Boolean.getBoolean("anvil.forceJavaFallback")) {
            return;
        }
        Property<?>[] keys = propertiesByName.values().toArray(EMPTY_KEYS);
        int propCount = keys.length;
        if (propCount < 2) {
            return;
        }

        int[] valueCounts = new int[propCount];
        Comparable<?>[][] possibleValueArrays = new Comparable<?>[propCount][];
        long totalStatesLong = 1L;
        for (int p = 0; p < propCount; p++) {
            Property prop = keys[p];
            List<?> vals = prop.getPossibleValues();
            int count = vals.size();
            if (count <= 0) {
                return;
            }
            totalStatesLong *= (long) count;
            if (totalStatesLong > 10_000_000L) {
                return;
            }
            Comparable<?>[] arr = new Comparable<?>[count];
            for (int k = 0; k < count; k++) {
                Comparable<?> v = (Comparable<?>) vals.get(k);
                if (prop.getInternalIndex(v) != k) {
                    return;
                }
                arr[k] = v;
            }
            valueCounts[p] = count;
            possibleValueArrays[p] = arr;
        }

        int totalStates = (int) totalStatesLong;
        int[] strides = new int[propCount];
        int stride = 1;
        for (int p = propCount - 1; p >= 0; p--) {
            strides[p] = stride;
            stride *= valueCounts[p];
        }

        Object[] allStates = new Object[totalStates];
        AnvilCompactNeighborTable<S> table = new AnvilCompactNeighborTable<>(allStates, strides, valueCounts);
        ImmutableList.Builder<S> builder = ImmutableList.builderWithExpectedSize(totalStates);

        for (int stateIdx = 0; stateIdx < totalStates; stateIdx++) {
            Comparable<?>[] stateVals = new Comparable<?>[propCount];
            for (int p = 0; p < propCount; p++) {
                int valIdx = (stateIdx / strides[p]) % valueCounts[p];
                stateVals[p] = possibleValueArrays[p][valIdx];
            }
            S state = factory.create(owner, keys, stateVals);
            ((AnvilCompactStateHolder<S>) state).anvil$initCompactTable(table, stateIdx);
            allStates[stateIdx] = state;
            builder.add(state);
        }

        cir.setReturnValue(builder.build());
    }
}
