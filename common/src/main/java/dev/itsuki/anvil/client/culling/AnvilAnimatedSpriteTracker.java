package dev.itsuki.anvil.client.culling;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;

public final class AnvilAnimatedSpriteTracker {
    private static final int UV_GRID_DIM = 64;
    private static final int UV_GRID_CELLS = UV_GRID_DIM * UV_GRID_DIM;

    private static final LongAdder ACC_TICKED = new LongAdder();
    private static final LongAdder ACC_UPLOADED = new LongAdder();
    private static final LongAdder ACC_CULLED = new LongAdder();
    private static final LongAdder ACC_FLUSHED = new LongAdder();

    private static final class BoundBlocksRuntime {
        final TextureAtlas atlas;
        final AtlasUvTable uvTable;
        final List<SpriteContents.AnimationState> states;
        final int maxMipLevel;
        final GpuTextureView[] mipViews;
        final CycleState cycle;
        final boolean[] scratchNeedsDraw;
        final boolean[] scratchDrawMask;
        final long[] scratchVisibleWords;

        BoundBlocksRuntime(
            TextureAtlas atlas,
            AtlasUvTable uvTable,
            List<SpriteContents.AnimationState> states,
            int maxMipLevel,
            GpuTextureView[] mipViews
        ) {
            int n = uvTable.spriteCount();
            this.atlas = atlas;
            this.uvTable = uvTable;
            this.states = states;
            this.maxMipLevel = maxMipLevel;
            this.mipViews = mipViews;
            this.cycle = new CycleState(n);
            this.scratchNeedsDraw = new boolean[n];
            this.scratchDrawMask = new boolean[n];
            this.scratchVisibleWords = new long[uvTable.wordCount()];
        }
    }

    private static volatile AtlasUvTable activeBlocksUvTable;
    private static volatile BoundBlocksRuntime activeRuntime;
    private static volatile boolean suppressRenderThreadTouch;

    private AnvilAnimatedSpriteTracker() {}

    public static final class AtlasUvTable {
        private final int count;
        private final int words;
        private final float[] u0;
        private final float[] u1;
        private final float[] v0;
        private final float[] v1;
        private final int[] cellOffsets;
        private final int[] cellIds;

        private AtlasUvTable(
            int count,
            float[] u0,
            float[] u1,
            float[] v0,
            float[] v1,
            int[] cellOffsets,
            int[] cellIds
        ) {
            this.count = count;
            this.words = (count + 63) >>> 6;
            this.u0 = u0;
            this.u1 = u1;
            this.v0 = v0;
            this.v1 = v1;
            this.cellOffsets = cellOffsets;
            this.cellIds = cellIds;
        }

        public static AtlasUvTable build(float[] u0, float[] u1, float[] v0, float[] v1) {
            int n = u0.length;
            if (u1.length != n || v0.length != n || v1.length != n) {
                throw new IllegalArgumentException("Mismatched UV bounds array lengths");
            }
            float[] cu0 = Arrays.copyOf(u0, n);
            float[] cu1 = Arrays.copyOf(u1, n);
            float[] cv0 = Arrays.copyOf(v0, n);
            float[] cv1 = Arrays.copyOf(v1, n);

            int[] counts = new int[UV_GRID_CELLS];
            for (int id = 0; id < n; id++) {
                int x0 = clampCell(cu0[id]);
                int x1 = clampCell(cu1[id]);
                int y0 = clampCell(cv0[id]);
                int y1 = clampCell(cv1[id]);
                for (int cy = y0; cy <= y1; cy++) {
                    int row = cy * UV_GRID_DIM;
                    for (int cx = x0; cx <= x1; cx++) {
                        counts[row + cx]++;
                    }
                }
            }

            int[] offsets = new int[UV_GRID_CELLS + 1];
            int running = 0;
            for (int c = 0; c < UV_GRID_CELLS; c++) {
                offsets[c] = running;
                running += counts[c];
            }
            offsets[UV_GRID_CELLS] = running;

            int[] cursors = Arrays.copyOf(offsets, UV_GRID_CELLS);
            int[] flatIds = new int[running];
            for (int id = 0; id < n; id++) {
                int x0 = clampCell(cu0[id]);
                int x1 = clampCell(cu1[id]);
                int y0 = clampCell(cv0[id]);
                int y1 = clampCell(cv1[id]);
                for (int cy = y0; cy <= y1; cy++) {
                    int row = cy * UV_GRID_DIM;
                    for (int cx = x0; cx <= x1; cx++) {
                        int cell = row + cx;
                        flatIds[cursors[cell]++] = id;
                    }
                }
            }

            return new AtlasUvTable(n, cu0, cu1, cv0, cv1, offsets, flatIds);
        }

        private static int clampCell(float coord) {
            int idx = (int) Math.floor(coord * UV_GRID_DIM);
            if (idx < 0) {
                return 0;
            }
            if (idx >= UV_GRID_DIM) {
                return UV_GRID_DIM - 1;
            }
            return idx;
        }

        int spriteCount() {
            return count;
        }

        int wordCount() {
            return words;
        }

        int findSpriteAt(float u, float v) {
            if (count == 0 || !Float.isFinite(u) || !Float.isFinite(v)) {
                return -1;
            }
            int cell = (clampCell(v) * UV_GRID_DIM) + clampCell(u);
            int start = cellOffsets[cell];
            int end = cellOffsets[cell + 1];
            for (int k = start; k < end; k++) {
                int id = cellIds[k];
                if (u >= u0[id] && u <= u1[id] && v >= v0[id] && v <= v1[id]) {
                    return id;
                }
            }
            return -1;
        }

        public long[] scanMeshBakedQuadTrailers(Map<ChunkSectionLayer, MeshData> renderedLayers) {
            if (count == 0 || renderedLayers == null || renderedLayers.isEmpty()) {
                return null;
            }
            long[] mask = null;
            for (Map.Entry<ChunkSectionLayer, MeshData> entry : renderedLayers.entrySet()) {
                ChunkSectionLayer layer = entry.getKey();
                MeshData mesh = entry.getValue();
                if (layer == null || mesh == null) {
                    continue;
                }
                int faceCount = mesh.drawState().vertexCount() >>> 2;
                if (faceCount <= 0) {
                    continue;
                }
                int faceSize = layer.vertexBufferFaceSize();
                int bakedSize = layer.vertexBufferBakedFaceSize();
                if (faceSize <= 0 || bakedSize < 80 || (bakedSize & 3) != 0) {
                    continue;
                }
                int cornerStride = bakedSize >>> 2;
                ByteBuffer bb = mesh.vertexBuffer();
                MemorySegment seg = MemorySegment.ofBuffer(bb);
                long off = (long) faceCount * (long) faceSize;
                long limit = seg.byteSize();
                long c1 = cornerStride + 12L;
                long c2 = 2L * cornerStride + 12L;
                long c3 = 3L * cornerStride + 12L;

                while (off + bakedSize <= limit) {
                    long p0 = seg.get(ValueLayout.JAVA_LONG_UNALIGNED, off + 12L);
                    long p1 = seg.get(ValueLayout.JAVA_LONG_UNALIGNED, off + c1);
                    long p2 = seg.get(ValueLayout.JAVA_LONG_UNALIGNED, off + c2);
                    long p3 = seg.get(ValueLayout.JAVA_LONG_UNALIGNED, off + c3);
                    float uMid = 0.25F * (UVPair.unpackU(p0) + UVPair.unpackU(p1) + UVPair.unpackU(p2) + UVPair.unpackU(p3));
                    float vMid = 0.25F * (UVPair.unpackV(p0) + UVPair.unpackV(p1) + UVPair.unpackV(p2) + UVPair.unpackV(p3));
                    int id = findSpriteAt(uMid, vMid);
                    if (id >= 0) {
                        if (mask == null) {
                            mask = new long[words];
                        }
                        mask[id >>> 6] |= (1L << (id & 63));
                    }
                    off += bakedSize;
                }
            }
            return mask;
        }
    }

    static final class CycleState {
        private final int count;
        private final long[] staleWords;
        private final long[] touchedUntilTick;
        private long currentTick;

        CycleState(int spriteCount) {
            this.count = spriteCount;
            this.staleWords = new long[(spriteCount + 63) >>> 6];
            this.touchedUntilTick = new long[spriteCount];
            Arrays.fill(this.touchedUntilTick, -1L);
        }

        void markRenderThreadTouch(int spriteId) {
            if (spriteId >= 0 && spriteId < count) {
                touchedUntilTick[spriteId] = currentTick + 2L;
            }
        }

        boolean isRenderThreadTouched(int spriteId) {
            return spriteId >= 0 && spriteId < count && touchedUntilTick[spriteId] >= currentTick;
        }

        private boolean isSpriteActive(int id, long[] visibleSpriteWords) {
            if (touchedUntilTick[id] >= currentTick) {
                return true;
            }
            if (visibleSpriteWords == null) {
                return false;
            }
            int w = id >>> 6;
            return w < visibleSpriteWords.length && ((visibleSpriteWords[w] >>> (id & 63)) & 1L) != 0L;
        }

        boolean stepTick(boolean[] needsToDrawNow, long[] visibleSpriteWords, boolean[] outDrawNow) {
            currentTick++;
            boolean anyDraw = false;
            for (int id = 0; id < count; id++) {
                int w = id >>> 6;
                long bit = 1L << (id & 63);
                if (needsToDrawNow[id]) {
                    staleWords[w] |= bit;
                }
                if ((staleWords[w] & bit) != 0L && isSpriteActive(id, visibleSpriteWords)) {
                    staleWords[w] &= ~bit;
                    outDrawNow[id] = true;
                    anyDraw = true;
                } else {
                    outDrawNow[id] = false;
                }
            }
            return anyDraw;
        }

        boolean collectNewlyVisibleStale(long[] visibleSpriteWords, boolean[] outFlushNow) {
            if (!hasAnyStale()) {
                Arrays.fill(outFlushNow, 0, count, false);
                return false;
            }
            boolean any = false;
            for (int id = 0; id < count; id++) {
                int w = id >>> 6;
                long bit = 1L << (id & 63);
                if ((staleWords[w] & bit) != 0L && isSpriteActive(id, visibleSpriteWords)) {
                    staleWords[w] &= ~bit;
                    outFlushNow[id] = true;
                    any = true;
                } else {
                    outFlushNow[id] = false;
                }
            }
            return any;
        }

        private boolean collectAllStale(boolean[] outFlushNow) {
            if (!hasAnyStale()) {
                Arrays.fill(outFlushNow, 0, count, false);
                return false;
            }
            boolean any = false;
            for (int id = 0; id < count; id++) {
                int w = id >>> 6;
                long bit = 1L << (id & 63);
                if ((staleWords[w] & bit) != 0L) {
                    staleWords[w] &= ~bit;
                    outFlushNow[id] = true;
                    any = true;
                } else {
                    outFlushNow[id] = false;
                }
            }
            return any;
        }

        boolean hasAnyStale() {
            for (long w : staleWords) {
                if (w != 0L) {
                    return true;
                }
            }
            return false;
        }
    }

    public static void setSuppressRenderThreadTouch(boolean suppress) {
        suppressRenderThreadTouch = suppress;
    }

    public static void bindBlocksAtlas(
        TextureAtlas atlas,
        AtlasUvTable table,
        List<SpriteContents.AnimationState> states,
        int maxMipLevel,
        GpuTextureView[] mipViews
    ) {
        if (table == null || states == null || states.isEmpty() || table.spriteCount() != states.size()) {
            activeBlocksUvTable = null;
            activeRuntime = null;
            return;
        }
        activeBlocksUvTable = table;
        activeRuntime = new BoundBlocksRuntime(atlas, table, states, maxMipLevel, mipViews);
    }

    public static void clearBlocksAtlas(TextureAtlas atlas) {
        BoundBlocksRuntime cur = activeRuntime;
        if (cur == null || cur.atlas == atlas) {
            activeBlocksUvTable = null;
            activeRuntime = null;
        }
    }

    public static AtlasUvTable currentBlocksUvTable() {
        return activeBlocksUvTable;
    }

    public static boolean isChunkRenderConflictYielded() {
        return ModuleRegistry.global().state(AnvilModuleId.CHUNK_RENDER) == ModuleState.YIELDED_CONFLICT;
    }

    public static void onRenderThreadSpriteTouched(int spriteId) {
        if (suppressRenderThreadTouch || spriteId < 0 || !isBlocksSpriteCullingActive(ModuleRegistry.global())) {
            return;
        }
        BoundBlocksRuntime rt = activeRuntime;
        if (rt == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.isSameThread()) {
            rt.cycle.markRenderThreadTouch(spriteId);
        }
    }

    private static void populateVisibleWords(List<SectionRenderDispatcher.RenderSection> visibleSections, long[] dstWords) {
        Arrays.fill(dstWords, 0L);
        if (visibleSections == null || visibleSections.isEmpty()) {
            return;
        }
        int wordLen = dstWords.length;
        for (int i = 0, len = visibleSections.size(); i < len; i++) {
            SectionMesh mesh = visibleSections.get(i).getSectionMesh();
            if (mesh instanceof AnvilCompiledSectionMeshAccess acc) {
                long[] secWords = acc.anvil$animatedSpriteWords();
                if (secWords != null) {
                    int lim = Math.min(wordLen, secWords.length);
                    for (int w = 0; w < lim; w++) {
                        dstWords[w] |= secWords[w];
                    }
                }
            }
        }
    }

    private static int drawSelectedStatesToAtlas(BoundBlocksRuntime rt, boolean[] drawMask) {
        int count = rt.states.size();
        int uploaded = 0;
        for (int id = 0; id < count; id++) {
            if (drawMask[id]) {
                uploaded++;
                ((AnvilAnimationStateOwnerAccess) rt.states.get(id)).anvil$setDirtyForFlush(true);
            }
        }
        if (uploaded == 0) {
            return 0;
        }
        for (int level = 0; level <= rt.maxMipLevel; level++) {
            try (RenderPass renderPass = RenderSystem.getDevice()
                .createCommandEncoder()
                .createRenderPass(() -> "Animate " + rt.atlas.location(), RenderPassLayouts.COLOR_ONLY, rt.mipViews[level])) {
                RenderSystem.bindDefaultUniforms(renderPass);
                for (int id = 0; id < count; id++) {
                    if (drawMask[id]) {
                        SpriteContents.AnimationState state = rt.states.get(id);
                        state.drawToAtlas(renderPass, state.getDrawUbo(level));
                    }
                }
            }
        }
        for (int id = 0; id < count; id++) {
            if (drawMask[id]) {
                ((AnvilAnimationStateOwnerAccess) rt.states.get(id)).anvil$setDirtyForFlush(false);
            }
        }
        return uploaded;
    }

    static boolean isBlocksSpriteCullingActive(ModuleRegistry registry) {
        return dev.itsuki.anvil.config.AnvilConfigHolder.get().animateOnlyVisibleTextures()
            && registry.isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING)
            && registry.state(AnvilModuleId.CHUNK_RENDER) != ModuleState.YIELDED_CONFLICT;
    }

    public static boolean tryCycleBlocksAtlas(TextureAtlas atlas) {
        BoundBlocksRuntime rt = activeRuntime;
        if (rt == null || rt.atlas != atlas) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        boolean nativeActive = isBlocksSpriteCullingActive(ModuleRegistry.global());
        if (!nativeActive || mc == null || mc.level == null) {
            if (rt.cycle.collectAllStale(rt.scratchDrawMask)) {
                drawSelectedStatesToAtlas(rt, rt.scratchDrawMask);
            }
            return false;
        }

        int n = rt.states.size();
        for (int id = 0; id < n; id++) {
            SpriteContents.AnimationState st = rt.states.get(id);
            st.tick();
            rt.scratchNeedsDraw[id] = st.needsToDraw();
        }
        ACC_TICKED.add(n);

        populateVisibleWords(mc.levelRenderer.visibleSections(), rt.scratchVisibleWords);
        boolean anyDraw = rt.cycle.stepTick(rt.scratchNeedsDraw, rt.scratchVisibleWords, rt.scratchDrawMask);

        int culledThisTick = 0;
        for (int id = 0; id < n; id++) {
            if (rt.scratchNeedsDraw[id] && !rt.scratchDrawMask[id]) {
                culledThisTick++;
            }
        }
        if (culledThisTick > 0) {
            ACC_CULLED.add(culledThisTick);
        }

        if (anyDraw) {
            int uploaded = drawSelectedStatesToAtlas(rt, rt.scratchDrawMask);
            if (uploaded > 0) {
                ACC_UPLOADED.add(uploaded);
            }
        }
        return true;
    }

    public static void flushNewlyVisibleBlockSprites(List<SectionRenderDispatcher.RenderSection> visibleSections) {
        BoundBlocksRuntime rt = activeRuntime;
        if (rt == null || !rt.cycle.hasAnyStale()) {
            return;
        }
        if (!isBlocksSpriteCullingActive(ModuleRegistry.global())) {
            if (rt.cycle.collectAllStale(rt.scratchDrawMask)) {
                drawSelectedStatesToAtlas(rt, rt.scratchDrawMask);
            }
            return;
        }
        populateVisibleWords(visibleSections, rt.scratchVisibleWords);
        if (rt.cycle.collectNewlyVisibleStale(rt.scratchVisibleWords, rt.scratchDrawMask)) {
            int flushed = drawSelectedStatesToAtlas(rt, rt.scratchDrawMask);
            if (flushed > 0) {
                ACC_FLUSHED.add(flushed);
                ACC_UPLOADED.add(flushed);
            }
        }
    }

    public static void resetAccumulatedStats() {
        ACC_TICKED.reset();
        ACC_UPLOADED.reset();
        ACC_CULLED.reset();
        ACC_FLUSHED.reset();
    }

    public static AnimatedSpriteStatsSnapshot snapshotAccumulatedStats() {
        return new AnimatedSpriteStatsSnapshot(
            ACC_TICKED.sum(),
            ACC_UPLOADED.sum(),
            ACC_CULLED.sum(),
            ACC_FLUSHED.sum()
        );
    }
}
