package dev.itsuki.anvil.nativebridge;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

public final class AnvilNative {
    private final MethodHandle abiVersion;
    private final MethodHandle targetInfo;
    private final MethodHandle engineCreate;
    private final MethodHandle engineDestroy;
    private final MethodHandle engineAllocatedBytes;
    private final MethodHandle worldCreate;
    private final MethodHandle worldDestroy;
    private final MethodHandle worldBindSoa;
    private final MethodHandle sectionSetStatus;
    private final MethodHandle sectionRemoveKey;
    private final MethodHandle sectionAddEntity;
    private final MethodHandle sectionRemoveEntity;
    private final MethodHandle queryAabb;
    private final MethodHandle queryAabbBatch;

    private AnvilNative(SymbolLookup lookup) {
        AnvilLayouts.verifyLayouts();
        Linker linker = Linker.nativeLinker();
        this.abiVersion = downcall(linker, lookup, "anvil_abi_version", AnvilLayouts.FN_ABI_VERSION);
        this.targetInfo = downcall(linker, lookup, "anvil_target_info", AnvilLayouts.FN_TARGET_INFO);
        this.engineCreate = downcall(linker, lookup, "anvil_engine_create", AnvilLayouts.FN_ENGINE_CREATE);
        this.engineDestroy = downcall(linker, lookup, "anvil_engine_destroy", AnvilLayouts.FN_ENGINE_DESTROY);
        this.engineAllocatedBytes = downcall(linker, lookup, "anvil_engine_allocated_bytes", AnvilLayouts.FN_ENGINE_ALLOCATED_BYTES);
        this.worldCreate = downcall(linker, lookup, "anvil_world_create", AnvilLayouts.FN_WORLD_CREATE);
        this.worldDestroy = downcall(linker, lookup, "anvil_world_destroy", AnvilLayouts.FN_WORLD_DESTROY);
        this.worldBindSoa = downcall(linker, lookup, "anvil_world_bind_soa", AnvilLayouts.FN_WORLD_BIND_SOA);
        this.sectionSetStatus = downcall(linker, lookup, "anvil_world_section_set_status", AnvilLayouts.FN_SECTION_SET_STATUS);
        this.sectionRemoveKey = downcall(linker, lookup, "anvil_world_section_remove_key", AnvilLayouts.FN_SECTION_REMOVE_KEY);
        this.sectionAddEntity = downcall(linker, lookup, "anvil_world_section_add_entity", AnvilLayouts.FN_SECTION_ADD_ENTITY);
        this.sectionRemoveEntity = downcall(linker, lookup, "anvil_world_section_remove_entity", AnvilLayouts.FN_SECTION_REMOVE_ENTITY);
        this.queryAabb = downcall(linker, lookup, "anvil_world_query_aabb", AnvilLayouts.FN_QUERY_AABB);
        this.queryAabbBatch = downcall(linker, lookup, "anvil_world_query_aabb_batch", AnvilLayouts.FN_QUERY_AABB_BATCH);
    }

    public static AnvilNative bind(SymbolLookup lookup) {
        AnvilNative bindings = new AnvilNative(lookup);
        int version = bindings.abiVersion();
        if (version != AnvilLayouts.ANVIL_ABI_VERSION) {
            throw new IllegalStateException(
                "Anvil ABI mismatch: expected " + AnvilLayouts.ANVIL_ABI_VERSION + " but native reported " + version
            );
        }
        return bindings;
    }

    private static MethodHandle downcall(
        Linker linker,
        SymbolLookup lookup,
        String symbol,
        FunctionDescriptor descriptor
    ) {
        MemorySegment addr = lookup.find(symbol)
            .orElseThrow(() -> new IllegalStateException("Missing native symbol: " + symbol));
        return linker.downcallHandle(addr, descriptor);
    }

    public int abiVersion() {
        try {
            return (int) abiVersion.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int targetInfo() {
        try {
            return (int) targetInfo.invokeExact();
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public MemorySegment createEngine(long memBudgetBytes) {
        return createEngineWithVersion(AnvilLayouts.ANVIL_ABI_VERSION, memBudgetBytes);
    }

    public MemorySegment createEngineWithVersion(int requestedAbiVersion, long memBudgetBytes) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cfg = arena.allocate(AnvilLayouts.ENGINE_CONFIG_LAYOUT);
            cfg.set(ValueLayout.JAVA_INT, 0L, requestedAbiVersion);
            cfg.set(ValueLayout.JAVA_INT, 4L, 0);
            cfg.set(ValueLayout.JAVA_LONG, 8L, memBudgetBytes);

            MemorySegment outPtr = arena.allocate(ValueLayout.ADDRESS);
            int rc = (int) engineCreate.invokeExact(cfg, outPtr);
            checkRc("anvil_engine_create", rc);
            return outPtr.get(ValueLayout.ADDRESS, 0L);
        } catch (AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void destroyEngine(MemorySegment enginePtr) {
        if (enginePtr == null || MemorySegment.NULL.equals(enginePtr)) {
            return;
        }
        try {
            engineDestroy.invokeExact(enginePtr);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public long allocatedBytes(MemorySegment enginePtr) {
        try {
            return (long) engineAllocatedBytes.invokeExact(enginePtr);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public MemorySegment createWorld(MemorySegment enginePtr, int initialEntityCap, int initialSectionCap) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cfg = arena.allocate(AnvilLayouts.WORLD_CONFIG_LAYOUT);
            cfg.set(ValueLayout.JAVA_INT, 0L, initialEntityCap);
            cfg.set(ValueLayout.JAVA_INT, 4L, initialSectionCap);

            MemorySegment outPtr = arena.allocate(ValueLayout.ADDRESS);
            int rc = (int) worldCreate.invokeExact(enginePtr, cfg, outPtr);
            checkRc("anvil_world_create", rc);
            return outPtr.get(ValueLayout.ADDRESS, 0L);
        } catch (AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void destroyWorld(MemorySegment worldPtr) {
        if (worldPtr == null || MemorySegment.NULL.equals(worldPtr)) {
            return;
        }
        try {
            worldDestroy.invokeExact(worldPtr);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void bindSoa(MemorySegment worldPtr, MemorySegment soaViewSegment) {
        try {
            int rc = (int) worldBindSoa.invokeExact(worldPtr, soaViewSegment);
            checkRc("anvil_world_bind_soa", rc);
        } catch (AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void sectionSetStatus(MemorySegment worldPtr, long sectionKey, boolean accessible) {
        try {
            int rc = (int) sectionSetStatus.invokeExact(worldPtr, sectionKey, accessible ? 1 : 0);
            checkRc("anvil_world_section_set_status", rc);
        } catch (AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void sectionRemoveKey(MemorySegment worldPtr, long sectionKey) {
        try {
            int rc = (int) sectionRemoveKey.invokeExact(worldPtr, sectionKey);
            checkRc("anvil_world_section_remove_key", rc);
        } catch (AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void sectionAddEntity(MemorySegment worldPtr, long sectionKey, boolean accessible, int slotId) {
        try {
            int rc = (int) sectionAddEntity.invokeExact(worldPtr, sectionKey, accessible ? 1 : 0, slotId);
            checkRc("anvil_world_section_add_entity", rc);
        } catch (AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public void sectionRemoveEntity(MemorySegment worldPtr, long sectionKey, int slotId) {
        try {
            int rc = (int) sectionRemoveEntity.invokeExact(worldPtr, sectionKey, slotId);
            checkRc("anvil_world_section_remove_entity", rc);
        } catch (AnvilNativeException e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int queryAabbRaw(
        MemorySegment worldPtr,
        MemorySegment queryBoxSegment,
        long requiredTypeMask,
        MemorySegment outSlotsSegment,
        int outCapacity,
        MemorySegment outCountSegment,
        MemorySegment outStatsSegment
    ) {
        try {
            return (int) queryAabb.invokeExact(
                worldPtr,
                queryBoxSegment,
                requiredTypeMask,
                outSlotsSegment,
                outCapacity,
                outCountSegment,
                outStatsSegment
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public int queryAabbBatchRaw(
        MemorySegment worldPtr,
        MemorySegment queryBoxesSegment,
        MemorySegment requiredMasksSegment,
        int queryCount,
        MemorySegment outSlotsSegment,
        int outSlotsCapacity,
        MemorySegment outOffsetsSegment,
        MemorySegment outStatsSegment
    ) {
        try {
            return (int) queryAabbBatch.invokeExact(
                worldPtr,
                queryBoxesSegment,
                requiredMasksSegment,
                queryCount,
                outSlotsSegment,
                outSlotsCapacity,
                outOffsetsSegment,
                outStatsSegment
            );
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    public static AnvilQueryStatsSnapshot readStats(MemorySegment statsSegment) {
        return new AnvilQueryStatsSnapshot(
            statsSegment.get(ValueLayout.JAVA_LONG, 0L),
            statsSegment.get(ValueLayout.JAVA_LONG, 8L),
            statsSegment.get(ValueLayout.JAVA_LONG, 16L),
            statsSegment.get(ValueLayout.JAVA_LONG, 24L),
            statsSegment.get(ValueLayout.JAVA_LONG, 32L),
            statsSegment.get(ValueLayout.JAVA_LONG, 40L)
        );
    }

    private static void checkRc(String op, int rc) {
        if (rc != AnvilLayouts.ANVIL_OK) {
            throw new AnvilNativeException(op, rc);
        }
    }

    public static final class AnvilNativeException extends RuntimeException {
        private final int errorCode;

        public AnvilNativeException(String operation, int errorCode) {
            super(operation + " failed with error code " + errorCode);
            this.errorCode = errorCode;
        }

        public int errorCode() {
            return errorCode;
        }
    }
}
