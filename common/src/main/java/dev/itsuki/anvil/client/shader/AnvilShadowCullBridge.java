package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;

public final class AnvilShadowCullBridge {
    private static final LongAdder TOTAL_CANDIDATES_TESTED = new LongAdder();
    private static final LongAdder TOTAL_CASTERS_EMITTED = new LongAdder();
    private static volatile int faultModeOverride = ShaderLayouts.ANVIL_SHADER_FAULT_NONE;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        private Arena arena = Arena.ofAuto();
        private MemorySegment paramsSeg = arena.allocate(ShaderLayouts.SHADOW_CASCADE_PARAMS_LAYOUT);
        private MemorySegment statsSeg = arena.allocate(ShaderLayouts.SHADER_STATS_LAYOUT);
        private int capacity;
        private MemorySegment minXSeg = MemorySegment.NULL;
        private MemorySegment minYSeg = MemorySegment.NULL;
        private MemorySegment minZSeg = MemorySegment.NULL;
        private MemorySegment maxXSeg = MemorySegment.NULL;
        private MemorySegment maxYSeg = MemorySegment.NULL;
        private MemorySegment maxZSeg = MemorySegment.NULL;
        private MemorySegment flagsSeg = MemorySegment.NULL;

        void ensureCapacity(int required) {
            if (required <= capacity) {
                return;
            }
            int nextCap = Math.max(64, Integer.highestOneBit(Math.max(1, required - 1)) << 1);
            arena = Arena.ofAuto();
            paramsSeg = arena.allocate(ShaderLayouts.SHADOW_CASCADE_PARAMS_LAYOUT);
            statsSeg = arena.allocate(ShaderLayouts.SHADER_STATS_LAYOUT);
            long bytesF64 = (long) nextCap * Double.BYTES;
            minXSeg = arena.allocate(bytesF64, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            minYSeg = arena.allocate(bytesF64, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            minZSeg = arena.allocate(bytesF64, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            maxXSeg = arena.allocate(bytesF64, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            maxYSeg = arena.allocate(bytesF64, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            maxZSeg = arena.allocate(bytesF64, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            flagsSeg = arena.allocate(nextCap, AnvilLayouts.SIMD_BYTE_ALIGNMENT);
            capacity = nextCap;
        }
    }

    private AnvilShadowCullBridge() {}

    public static void setFaultMode(int faultMode) {
        faultModeOverride = faultMode;
    }

    public static int faultMode() {
        return faultModeOverride;
    }

    public static void resetStats() {
        TOTAL_CANDIDATES_TESTED.reset();
        TOTAL_CASTERS_EMITTED.reset();
    }

    public static long totalCandidatesTested() {
        return TOTAL_CANDIDATES_TESTED.sum();
    }

    public static long totalCastersEmitted() {
        return TOTAL_CASTERS_EMITTED.sum();
    }

    public static int cullShadowCascade(
        double camX,
        double camY,
        double camZ,
        double maxShadowDistSq,
        float[] planes,
        int planeCount,
        double[] minX,
        double[] minY,
        double[] minZ,
        double[] maxX,
        double[] maxY,
        double[] maxZ,
        int count,
        byte[] outCasterFlags
    ) {
        int activeFault = faultModeOverride;
        if (ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.SHADER_PIPELINE)) {
            ShaderNative api = ShaderNative.globalOrNull();
            if (api != null) {
                int rc = cullShadowCascadeNative(
                    api,
                    camX,
                    camY,
                    camZ,
                    maxShadowDistSq,
                    planes,
                    planeCount,
                    activeFault,
                    minX,
                    minY,
                    minZ,
                    maxX,
                    maxY,
                    maxZ,
                    count,
                    outCasterFlags
                );
                if (rc == AnvilLayouts.ANVIL_OK) {
                    int emitted = 0;
                    for (int i = 0; i < count; i++) {
                        if (outCasterFlags[i] != 0) {
                            emitted++;
                        }
                    }
                    return emitted;
                }
                if (rc != AnvilLayouts.ANVIL_ERR_FALLBACK_REQUIRED) {
                    throw new IllegalArgumentException("anvil_cull_shadow_cascade failed with rc=" + rc);
                }
            }
        }
        return cullShadowCascadeJava(
            camX,
            camY,
            camZ,
            maxShadowDistSq,
            planes,
            planeCount,
            activeFault,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ,
            count,
            outCasterFlags
        );
    }

    public static int cullShadowCascadeNative(
        ShaderNative api,
        double camX,
        double camY,
        double camZ,
        double maxShadowDistSq,
        float[] planes,
        int planeCount,
        int faultMode,
        double[] minX,
        double[] minY,
        double[] minZ,
        double[] maxX,
        double[] maxY,
        double[] maxZ,
        int count,
        byte[] outCasterFlags
    ) {
        if (count < 0 || planes == null || (planeCount > 0 && planes.length < planeCount * 4)) {
            return AnvilLayouts.ANVIL_ERR_INVALID_ARG;
        }
        if (count > 0 && (minX == null || minY == null || minZ == null
            || maxX == null || maxY == null || maxZ == null || outCasterFlags == null
            || minX.length < count || minY.length < count || minZ.length < count
            || maxX.length < count || maxY.length < count || maxZ.length < count
            || outCasterFlags.length < count)) {
            return AnvilLayouts.ANVIL_ERR_INVALID_ARG;
        }

        Scratch scratch = SCRATCH.get();
        scratch.ensureCapacity(Math.max(1, count));
        MemorySegment p = scratch.paramsSeg;
        p.fill((byte) 0);
        p.set(ValueLayout.JAVA_DOUBLE, 0L, camX);
        p.set(ValueLayout.JAVA_DOUBLE, 8L, camY);
        p.set(ValueLayout.JAVA_DOUBLE, 16L, camZ);
        p.set(ValueLayout.JAVA_DOUBLE, 24L, maxShadowDistSq);
        int copyFloats = Math.min(48, Math.max(0, planeCount) * 4);
        for (int i = 0; i < copyFloats; i++) {
            p.set(ValueLayout.JAVA_INT, 32L + (long) i * 4L, Float.floatToRawIntBits(planes[i]));
        }
        p.set(ValueLayout.JAVA_INT, 224L, planeCount);
        p.set(ValueLayout.JAVA_INT, 228L, faultMode);

        if (count > 0) {
            MemorySegment.copy(minX, 0, scratch.minXSeg, ValueLayout.JAVA_DOUBLE, 0L, count);
            MemorySegment.copy(minY, 0, scratch.minYSeg, ValueLayout.JAVA_DOUBLE, 0L, count);
            MemorySegment.copy(minZ, 0, scratch.minZSeg, ValueLayout.JAVA_DOUBLE, 0L, count);
            MemorySegment.copy(maxX, 0, scratch.maxXSeg, ValueLayout.JAVA_DOUBLE, 0L, count);
            MemorySegment.copy(maxY, 0, scratch.maxYSeg, ValueLayout.JAVA_DOUBLE, 0L, count);
            MemorySegment.copy(maxZ, 0, scratch.maxZSeg, ValueLayout.JAVA_DOUBLE, 0L, count);
        }

        int rc = api.cullShadowCascadeRaw(
            p,
            count > 0 ? scratch.minXSeg : MemorySegment.NULL,
            count > 0 ? scratch.minYSeg : MemorySegment.NULL,
            count > 0 ? scratch.minZSeg : MemorySegment.NULL,
            count > 0 ? scratch.maxXSeg : MemorySegment.NULL,
            count > 0 ? scratch.maxYSeg : MemorySegment.NULL,
            count > 0 ? scratch.maxZSeg : MemorySegment.NULL,
            count,
            count > 0 ? scratch.flagsSeg : MemorySegment.NULL,
            scratch.statsSeg
        );
        if (rc == AnvilLayouts.ANVIL_OK) {
            if (count > 0) {
                MemorySegment.copy(scratch.flagsSeg, ValueLayout.JAVA_BYTE, 0L, outCasterFlags, 0, count);
            }
            AnvilShaderStatsSnapshot st = ShaderNative.readStats(scratch.statsSeg);
            TOTAL_CANDIDATES_TESTED.add(st.shadowCandidatesTested());
            TOTAL_CASTERS_EMITTED.add(st.shadowCastersEmitted());
        }
        return rc;
    }

    public static int cullShadowCascadeJava(
        double camX,
        double camY,
        double camZ,
        double maxShadowDistSq,
        float[] planes,
        int planeCount,
        int faultMode,
        double[] minX,
        double[] minY,
        double[] minZ,
        double[] maxX,
        double[] maxY,
        double[] maxZ,
        int count,
        byte[] outCasterFlags
    ) {
        if (planeCount < 1 || planeCount > 12 || faultMode < 0 || faultMode > 3) {
            throw new IllegalArgumentException("Invalid shadow cascade params");
        }
        if (!Double.isFinite(camX) || !Double.isFinite(camY) || !Double.isFinite(camZ)
            || Double.isNaN(maxShadowDistSq) || maxShadowDistSq < 0.0) {
            throw new IllegalArgumentException("Non-finite shadow camera params");
        }
        for (int p = 0; p < planeCount * 4; p++) {
            if (!Float.isFinite(planes[p])) {
                throw new IllegalArgumentException("Non-finite plane component");
            }
        }
        if (count == 0) {
            return 0;
        }
        if (faultMode == ShaderLayouts.ANVIL_SHADER_FAULT_CULL_ALL_SHADOW_CASTERS) {
            Arrays.fill(outCasterFlags, 0, count, (byte) 0);
            return 0;
        }

        float maxDistSqF32 = (float) maxShadowDistSq;
        int emitted = 0;

        for (int i = 0; i < count; i++) {
            float rminX = (float) (minX[i] - camX);
            float rminY = (float) (minY[i] - camY);
            float rminZ = (float) (minZ[i] - camZ);
            float rmaxX = (float) (maxX[i] - camX);
            float rmaxY = (float) (maxY[i] - camY);
            float rmaxZ = (float) (maxZ[i] - camZ);

            if (!(rminX <= rmaxX && rminY <= rmaxY && rminZ <= rmaxZ)) {
                outCasterFlags[i] = 0;
                continue;
            }

            float dx = Math.max(Math.max(rminX, -rmaxX), 0.0f);
            float dy = Math.max(Math.max(rminY, -rmaxY), 0.0f);
            float dz = Math.max(Math.max(rminZ, -rmaxZ), 0.0f);
            float distSq = ((dx * dx) + (dy * dy)) + (dz * dz);
            if (!(distSq <= maxDistSqF32)) {
                outCasterFlags[i] = 0;
                continue;
            }

            boolean inside = true;
            for (int p = 0; p < planeCount; p++) {
                int base = p << 2;
                float nx = planes[base];
                float ny = planes[base + 1];
                float nz = planes[base + 2];
                float pw = planes[base + 3];

                float px = nx >= 0.0f ? rmaxX : rminX;
                float py = ny >= 0.0f ? rmaxY : rminY;
                float pz = nz >= 0.0f ? rmaxZ : rminZ;
                float dot = (((nx * px) + (ny * py)) + (nz * pz)) + pw;
                if (!(dot >= 0.0f)) {
                    inside = false;
                    break;
                }
            }

            if (inside) {
                outCasterFlags[i] = 1;
                emitted++;
            } else {
                outCasterFlags[i] = 0;
            }
        }
        return emitted;
    }
}
