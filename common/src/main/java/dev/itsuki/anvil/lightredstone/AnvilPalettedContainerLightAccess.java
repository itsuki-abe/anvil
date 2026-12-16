package dev.itsuki.anvil.lightredstone;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.Arrays;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;

public final class AnvilPalettedContainerLightAccess {
    private static final ThreadLocal<int[]> UNPACK_BUF = ThreadLocal.withInitial(() -> new int[4096]);
    private static final ThreadLocal<int[]> PAL_PROPS_BUF = ThreadLocal.withInitial(() -> new int[256]);
    private static final MethodHandle DATA_GETTER;
    private static final MethodHandle STORAGE_GETTER;
    private static final MethodHandle PALETTE_GETTER;

    static {
        MethodHandle dataG = null;
        MethodHandle storageG = null;
        MethodHandle paletteG = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            Field dataField = PalettedContainer.class.getDeclaredField("data");
            dataField.setAccessible(true);
            dataG = lookup.unreflectGetter(dataField);
            Class<?> dataClass = dataField.getType();
            Field storageField = dataClass.getDeclaredField("storage");
            storageField.setAccessible(true);
            storageG = lookup.unreflectGetter(storageField);
            Field paletteField = dataClass.getDeclaredField("palette");
            paletteField.setAccessible(true);
            paletteG = lookup.unreflectGetter(paletteField);
        } catch (Throwable ignored) {
            dataG = null;
            storageG = null;
            paletteG = null;
        }
        DATA_GETTER = dataG;
        STORAGE_GETTER = storageG;
        PALETTE_GETTER = paletteG;
    }

    private AnvilPalettedContainerLightAccess() {
    }

    @SuppressWarnings("unchecked")
    public static int fillLightProps(PalettedContainer<BlockState> container, byte[] outProps, boolean checkPartial) {
        if (DATA_GETTER == null || STORAGE_GETTER == null || PALETTE_GETTER == null || container == null) {
            return -1;
        }
        try {
            Object data = DATA_GETTER.invoke(container);
            if (data == null) {
                return -1;
            }
            BitStorage storage = (BitStorage) STORAGE_GETTER.invoke(data);
            Palette<BlockState> palette = (Palette<BlockState>) PALETTE_GETTER.invoke(data);
            if (storage == null || palette == null || storage.getSize() != 4096) {
                return -1;
            }
            if (storage.getBits() == 0) {
                BlockState st = palette.valueFor(0);
                if (st == null) {
                    return -1;
                }
                if (checkPartial && AnvilTrackedLightSection.isPartialLightOccluder(st)) {
                    return AnvilTrackedLightSection.CLASSIFY_PARTIAL_OCCLUDER;
                }
                Arrays.fill(outProps, AnvilTrackedLightSection.packLightProps(st));
                return AnvilTrackedLightSection.CLASSIFY_READY_PROPS;
            }
            int pSize = palette.getSize();
            if (pSize > 0 && pSize <= 256) {
                int[] palProps = PAL_PROPS_BUF.get();
                boolean anyPartialInPalette = false;
                for (int i = 0; i < pSize; i++) {
                    BlockState st = palette.valueFor(i);
                    if (st == null) {
                        return -1;
                    }
                    if (checkPartial && AnvilTrackedLightSection.isPartialLightOccluder(st)) {
                        palProps[i] = -1;
                        anyPartialInPalette = true;
                    } else {
                        palProps[i] = AnvilTrackedLightSection.packLightProps(st) & 0xFF;
                    }
                }
                int[] unpacked = UNPACK_BUF.get();
                storage.unpack(unpacked);
                if (anyPartialInPalette) {
                    for (int i = 0; i < 4096; i++) {
                        int pid = unpacked[i];
                        if (pid < 0 || pid >= pSize) {
                            return -1;
                        }
                        int p = palProps[pid];
                        if (p < 0) {
                            return AnvilTrackedLightSection.CLASSIFY_PARTIAL_OCCLUDER;
                        }
                        outProps[i] = (byte) p;
                    }
                } else {
                    for (int i = 0; i < 4096; i++) {
                        int pid = unpacked[i];
                        if (pid < 0 || pid >= pSize) {
                            return -1;
                        }
                        outProps[i] = (byte) palProps[pid];
                    }
                }
                return AnvilTrackedLightSection.CLASSIFY_READY_PROPS;
            }
        } catch (Throwable ignored) {
            return -1;
        }
        return -1;
    }
}
