package dev.itsuki.anvil.client.chunkrender;

import dev.itsuki.anvil.client.ebe.AnvilEbeBakedMeshEmitter;
import dev.itsuki.anvil.client.ebe.AnvilEbeController;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PulledFormats;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import dev.itsuki.anvil.mixin.client.chunkrender.RenderSectionRegionAccessor;
import dev.itsuki.anvil.mixin.client.chunkrender.SectionBufferBuilderAccessor;
import dev.itsuki.anvil.mixin.client.chunkrender.SectionCopyAccessor;
import dev.itsuki.anvil.mixin.client.chunkrender.SingleVariantAccessor;
import dev.itsuki.anvil.mixin.client.chunkrender.VisibilitySetAccessor;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.CrashReportUtil;
import net.minecraft.ReportedException;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.util.BitStorage;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.world.level.chunk.GlobalPalette;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.system.MemoryUtil;

public final class AnvilTerrainMesher {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();
    private static final int GRID_Y_STRIDE = ChunkRenderLayouts.ANVIL_MESH_GRID_DIM;
    private static final int GRID_Z_STRIDE = GRID_Y_STRIDE * GRID_Y_STRIDE;
    private static final int[] DIR_GRID_STEPS = {-GRID_Y_STRIDE, GRID_Y_STRIDE, -GRID_Z_STRIDE, GRID_Z_STRIDE, -1, 1};
    private static final int[] SUB_MIN = {-2, 0, 16};
    private static final int[] SUB_MAX = {-1, 15, 17};
    private static final int MAX_VERTEX_COUNT = 16777215;

    private static final MethodHandle MH_PAL_DATA;
    private static final MethodHandle MH_PAL_STORAGE;
    private static final MethodHandle MH_PAL_PALETTE;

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
        MH_PAL_DATA = dataG;
        MH_PAL_STORAGE = storageG;
        MH_PAL_PALETTE = paletteG;
    }

    private AnvilTerrainMesher() {}

    public static SectionCompiler.Results tryCompileSection(
        boolean ambientOcclusion,
        boolean cutoutLeaves,
        BlockStateModelSet blockModelSet,
        FluidStateModelSet fluidModelSet,
        BlockColors blockColors,
        SectionPos sectionPos,
        RenderSectionRegion region,
        VertexSorting vertexSorting,
        SectionBufferBuilderPack builders,
        List<?> additionalRenderers
    ) {
        if (AnvilBootstrap.symbolLookup() == null || sectionPos == null || region == null || builders == null) {
            return null;
        }
        if (LAYERS.length != 3
            || ChunkSectionLayer.SOLID.vertexBufferFaceSize() != PulledFormats.TERRAIN_FACE_SIZE
            || ChunkSectionLayer.CUTOUT.vertexBufferFaceSize() != PulledFormats.TERRAIN_FACE_SIZE
            || ChunkSectionLayer.TRANSLUCENT.vertexBufferFaceSize() != PulledFormats.TERRAIN_FACE_SIZE) {
            return null;
        }

        RenderSectionRegionAccessor regAcc = (RenderSectionRegionAccessor) region;
        int minSecX = regAcc.anvil$minSectionX();
        int minSecY = regAcc.anvil$minSectionY();
        int minSecZ = regAcc.anvil$minSectionZ();
        SectionCopy[] sections = regAcc.anvil$sections();
        if (sections == null || sections.length < 27) {
            return null;
        }
        int centerSecIdx = RenderSectionRegion.index(minSecX, minSecY, minSecZ, sectionPos.x(), sectionPos.y(), sectionPos.z());
        if (centerSecIdx != 13) {
            return null;
        }

        AnvilEbeBakedMeshEmitter.invalidateSection(sectionPos.asLong());

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        SectionCopy centerCopy = sections[13];
        PalettedContainer<BlockState> centerContainer = ((SectionCopyAccessor) centerCopy).anvil$section();
        boolean hasAdditional = additionalRenderers != null && !additionalRenderers.isEmpty();

        if (centerContainer == null && !hasAdditional) {
            long[] zeroWords = scratch.resetAndGetOpaqueWords();
            long visMask = AnvilChunkRenderBridge.tryResolveVisGraphMaskRuntime(zeroWords);
            if (visMask < 0L) {
                return null;
            }
            SectionCompiler.Results emptyResults = new SectionCompiler.Results();
            VisibilitySet visSet = new VisibilitySet();
            AnvilChunkRenderBridge.materializeVisibilitySet(
                visMask,
                ((VisibilitySetAccessor) visSet).anvil$data(),
                visSet
            );
            emptyResults.visibilitySet = visSet;
            return emptyResults;
        }

        ClientPlatformHooks hooks = ClientPlatformHooks.current();
        int originX = sectionPos.minBlockX();
        int originY = sectionPos.minBlockY();
        int originZ = sectionPos.minBlockZ();

        scratch.beginSection(region);
        try {
            populateNeighborhoodStatesAndFlags(scratch, sections, region, originX, originY, originZ);

            SectionCompiler.Results results = new SectionCompiler.Results();
            long[] opaqueWords = scratch.resetAndGetOpaqueWords();
            BlockState[] states = scratch.neighborhoodStates;
            short[] flagsArr = scratch.neighborhoodFlags;
            BlockState airState = Blocks.AIR.defaultBlockState();
            BlockPos.MutableBlockPos scratchPos = scratch.scratchPos;

            final int[] counts = scratch.stagingCounts;
            counts[0] = 0;
            counts[1] = 0;
            counts[2] = 0;
            counts[3] = 0;
            scratch.fluidNonStandardAbort = false;
            final int[] activeCoords = scratch.activeCoords;

            FluidRenderer fluidRenderer = null;
            FluidRenderer.Output fluidOutput = (layer, fx, fy, fz, quad, color, brightness, lightCoords) -> {
                if (scratch.fluidNonStandardAbort) {
                    return;
                }
                int slot = scratch.internBakedQuad(quad, hooks);
                long meta = scratch.stagedSlotMeta[slot];
                if ((meta & ChunkRenderScratchPool.SLOT_META_STANDARD_BIT) == 0L) {
                    scratch.fluidNonStandardAbort = true;
                    return;
                }
                int qIdx = counts[0];
                counts[0] = qIdx + 1;
                int layerOrd = layer.ordinal();
                counts[1 + layerOrd]++;

                int trailerSlot = scratch.stagedTrailerSlots[slot];
                int fluidFlags = ChunkRenderLayouts.ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE
                    | ChunkRenderLayouts.ANVIL_QUAD_FLAG_SKIP_FAST_CULL;
                int ext1 = ChunkRenderLayouts.ANVIL_QUAD_EXT2_PRELIT_FLUID | (brightness & 0xFF);
                long word0 = (activeCoords[0] & 0xFFL)
                    | ((activeCoords[1] & 0xFFL) << 8)
                    | ((activeCoords[2] & 0xFFL) << 16)
                    | ((meta & 7L) << 24)
                    | (((meta >>> 3) & 7L) << 40)
                    | ((layerOrd & 0xFFL) << 48);
                long word1 = (fluidFlags & 0xFFFF_FFFFL) | (((long) color) << 32);
                long word2 = (trailerSlot & 0xFFFF_FFFFL) | (((long) Float.floatToRawIntBits(fx)) << 32);
                long word3 = (Float.floatToRawIntBits(fy) & 0xFFFF_FFFFL)
                    | (((long) Float.floatToRawIntBits(fz)) << 32);
                long word10 = (lightCoords & 0xFFFF_FFFFL) | (((long) ext1) << 32);

                MemorySegment quadsSeg = scratch.ensureMeshQuadInputCapacity(qIdx + 1);
                long qBase = (long) qIdx * 88L;
                quadsSeg.set(ValueLayout.JAVA_LONG, qBase, word0);
                quadsSeg.set(ValueLayout.JAVA_LONG, qBase + 8L, word1);
                quadsSeg.set(ValueLayout.JAVA_LONG, qBase + 16L, word2);
                quadsSeg.set(ValueLayout.JAVA_LONG, qBase + 24L, word3);
                copyVert48Bytes(scratch.slotVertBitsSegment, (long) slot * 48L, quadsSeg, qBase + 32L);
                quadsSeg.set(ValueLayout.JAVA_LONG, qBase + 80L, word10);
            };

            int[] multiTintValues = scratch.multiTintValues;
            List<BlockEntity> ebeCandidates = null;

            if (centerContainer != null) {
                for (int lz = 0; lz < 16; lz++) {
                    int wz = originZ + lz;
                    int zBase = (lz + 2) * 400;
                    for (int ly = 0; ly < 16; ly++) {
                        int wy = originY + ly;
                        int zyBase = zBase + (ly + 2) * 20;
                        int visYz = (lz << 4) | (ly << 8);
                        for (int lx = 0; lx < 16; lx++) {
                            int centerIdx = zyBase + (lx + 2);
                            BlockState state = states[centerIdx];
                            if (state == airState || state.isAir()) {
                                continue;
                            }
                            int wx = originX + lx;
                            try {
                                short cFlags = flagsArr[centerIdx];
                                if ((cFlags & ChunkRenderLayouts.ANVIL_VOXEL_FLAG_SOLID_RENDER) != 0) {
                                    int vIdx = lx | visYz;
                                    opaqueWords[vIdx >>> 6] |= (1L << (vIdx & 63));
                                }

                                if (state.hasBlockEntity()) {
                                    BlockEntity be = centerCopy.getBlockEntity(scratchPos.set(wx, wy, wz));
                                    if (be != null) {
                                        if (AnvilEbeController.isActive()
                                            && AnvilEbeController.isStaticCandidate(be)
                                            && AnvilEbeController.isCurrentlyStatic(be)
                                            && !AnvilEbeController.isInDynamicHandoff(be.getBlockPos())) {
                                            if (ebeCandidates == null) {
                                                ebeCandidates = new ArrayList<>();
                                            }
                                            ebeCandidates.add(be);
                                        } else {
                                            results.blockEntities.add(be);
                                        }
                                    }
                                }

                                FluidState fluidState = state.getFluidState();
                                if (!fluidState.isEmpty()) {
                                    if (fluidRenderer == null) {
                                        fluidRenderer = new FluidRenderer(fluidModelSet);
                                    }
                                    activeCoords[0] = lx;
                                    activeCoords[1] = ly;
                                    activeCoords[2] = lz;
                                    hooks.renderFluidBlock(
                                        fluidModelSet,
                                        fluidRenderer,
                                        fluidState,
                                        region,
                                        scratchPos.set(wx, wy, wz),
                                        fluidOutput,
                                        state
                                    );
                                    if (scratch.fluidNonStandardAbort) {
                                        return null;
                                    }
                                }

                                if (state.getRenderShape() == RenderShape.MODEL) {
                                    stageModelBlock(
                                        scratch,
                                        hooks,
                                        ambientOcclusion,
                                        cutoutLeaves,
                                        blockModelSet,
                                        blockColors,
                                        region,
                                        states,
                                        flagsArr,
                                        airState,
                                        state,
                                        centerIdx,
                                        lx,
                                        ly,
                                        lz,
                                        wx,
                                        wy,
                                        wz,
                                        originX,
                                        originY,
                                        originZ,
                                        counts,
                                        multiTintValues
                                    );
                                }
                            } catch (Throwable t) {
                                CrashReport report = CrashReport.forThrowable(t, "Tesselating block in world");
                                CrashReportCategory category = report.addCategory("Block being tesselated");
                                CrashReportUtil.populateBlockDetails(category, region, scratchPos.set(wx, wy, wz), state);
                                throw new ReportedException(report);
                            }
                        }
                    }
                }
            }

            int totalStaged = counts[0];
            scratch.ensureLayerOutputCapacity(0, Math.max(1, counts[1]));
            scratch.ensureLayerOutputCapacity(1, Math.max(1, counts[2]));
            scratch.ensureLayerOutputCapacity(2, Math.max(1, counts[3]));

            int dedupStride = Math.max(1, scratch.uniqueStagedQuadCount);
            MemorySegment dedupSeg = scratch.prepareDedupTable3x(dedupStride);
            MemorySegment cfgSeg = scratch.meshSectionConfigSegment;
            CardinalLighting cardinal = region.cardinalLighting();

            cfgSeg.set(ValueLayout.JAVA_INT, 0L, hooks.activeTerrainLighterMode());
            for (int d = 0; d < 6; d++) {
                cfgSeg.set(ValueLayout.JAVA_INT, 4L + (long) d * 4L, Float.floatToRawIntBits(cardinal.byFace(DIRECTIONS[d])));
            }
            boolean bucketFaces = scratch.exoticFallbackCount == 0 && !hasAdditional;
            int cfgFlags = ChunkRenderLayouts.ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB;
            if (bucketFaces) {
                cfgFlags |= ChunkRenderLayouts.ANVIL_MESH_CFG_FLAG_BUCKET_FACES;
            }
            cfgSeg.set(ValueLayout.JAVA_INT, 28L, AnvilChunkRenderBridge.meshFaultModeOverride());
            cfgSeg.set(ValueLayout.JAVA_INT, 32L, cfgFlags);
            cfgSeg.set(ValueLayout.JAVA_INT, 36L, totalStaged);
            cfgSeg.set(ValueLayout.JAVA_INT, 40L, counts[1]);
            cfgSeg.set(ValueLayout.JAVA_INT, 44L, counts[2]);
            cfgSeg.set(ValueLayout.JAVA_INT, 48L, counts[3]);
            cfgSeg.set(ValueLayout.JAVA_INT, 52L, 0);

            boolean collectStats = AnvilChunkRenderBridge.isRecordStatsEnabled();
            MemorySegment statsSeg = collectStats ? scratch.meshSectionStatsSegment : MemorySegment.NULL;

            int rc = ChunkRenderNative.invokeRuntimeMeshCompileSectionQuads(
                scratch.voxelFlags8000Segment,
                scratch.voxelShade8000Segment,
                scratch.voxelLight8000Segment,
                scratch.meshQuadsInSegment,
                cfgSeg,
                scratch.outFaceBufSegments[0],
                scratch.outFaceBufSegments[1],
                scratch.outFaceBufSegments[2],
                scratch.outUniqueQuadSlotSegments[0],
                scratch.outUniqueQuadSlotSegments[1],
                scratch.outUniqueQuadSlotSegments[2],
                dedupSeg,
                dedupStride,
                scratch.emittedFaces3Segment,
                scratch.uniqueCounts3Segment,
                statsSeg
            );
            if (rc != AnvilLayouts.ANVIL_OK) {
                return null;
            }
            if (collectStats) {
                AnvilChunkRenderBridge.recordMesherStatsFromSegment(statsSeg);
            }

            boolean hasEbe = ebeCandidates != null && !ebeCandidates.isEmpty();
            if (scratch.exoticFallbackCount == 0 && !hasAdditional && !hasEbe) {
                emitDirectLayerMeshes(scratch, hooks, builders, vertexSorting, bucketFaces, results);
            } else {
                emitHybridLayerMeshesWithFallback(
                    scratch,
                    hooks,
                    ambientOcclusion,
                    cutoutLeaves,
                    blockModelSet,
                    blockColors,
                    sectionPos,
                    region,
                    states,
                    originX,
                    originY,
                    originZ,
                    builders,
                    vertexSorting,
                    bucketFaces,
                    additionalRenderers,
                    ebeCandidates,
                    results
                );
            }

            long visMask = AnvilChunkRenderBridge.tryResolveVisGraphMaskRuntime(opaqueWords);
            if (visMask >= 0L) {
                VisibilitySet visSet = new VisibilitySet();
                AnvilChunkRenderBridge.materializeVisibilitySet(
                    visMask,
                    ((VisibilitySetAccessor) visSet).anvil$data(),
                    visSet
                );
                results.visibilitySet = visSet;
            } else {
                VisGraph fallbackVg = new VisGraph();
                for (int lz = 0; lz < 16; lz++) {
                    for (int ly = 0; ly < 16; ly++) {
                        for (int lx = 0; lx < 16; lx++) {
                            int vIdx = lx | (lz << 4) | (ly << 8);
                            if ((opaqueWords[vIdx >>> 6] & (1L << (vIdx & 63))) != 0L) {
                                fallbackVg.setOpaque(scratchPos.set(lx, ly, lz));
                            }
                        }
                    }
                }
                results.visibilitySet = fallbackVg.resolve();
            }

            return results;
        } finally {
            scratch.finishSectionCleanup();
        }
    }

    @SuppressWarnings("unchecked")
    static boolean tryBulkUnpackPalettedSubBox(
        ChunkRenderScratchPool.ThreadScratch scratch,
        PalettedContainer<BlockState> container,
        BlockAndTintGetter region,
        int originX,
        int originY,
        int originZ,
        int lxMin,
        int lxMax,
        int lyMin,
        int lyMax,
        int lzMin,
        int lzMax
    ) {
        if (container == null || MH_PAL_DATA == null || MH_PAL_STORAGE == null || MH_PAL_PALETTE == null) {
            return false;
        }
        BitStorage storage;
        Palette<BlockState> palette;
        try {
            Object data = MH_PAL_DATA.invoke(container);
            if (data == null) {
                return false;
            }
            storage = (BitStorage) MH_PAL_STORAGE.invoke(data);
            palette = (Palette<BlockState>) MH_PAL_PALETTE.invoke(data);
        } catch (Throwable ignored) {
            return false;
        }
        if (storage == null || palette == null || storage.getSize() != 4096) {
            return false;
        }

        BlockState air = Blocks.AIR.defaultBlockState();
        short airFlags = ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE;
        BlockState[] dstStates = scratch.neighborhoodStates;
        short[] dstFlags = scratch.neighborhoodFlags;

        if (storage.getBits() == 0) {
            BlockState single = palette.valueFor(0);
            if (single == null) {
                return false;
            }
            if (!single.hasLargeCollisionShape()) {
                short singleFlags = single == air
                    ? airFlags
                    : scratch.resolveVoxelFlags(single, region, originX + lxMin, originY + lyMin, originZ + lzMin);
                for (int lz = lzMin; lz <= lzMax; lz++) {
                    int zOff = (lz + 2) * 400;
                    for (int ly = lyMin; ly <= lyMax; ly++) {
                        int zyOff = zOff + (ly + 2) * 20;
                        int from = zyOff + (lxMin + 2);
                        int to = zyOff + (lxMax + 2) + 1;
                        java.util.Arrays.fill(dstStates, from, to, single);
                        java.util.Arrays.fill(dstFlags, from, to, singleFlags);
                    }
                }
            } else {
                for (int lz = lzMin; lz <= lzMax; lz++) {
                    int wz = originZ + lz;
                    int zOff = (lz + 2) * 400;
                    for (int ly = lyMin; ly <= lyMax; ly++) {
                        int wy = originY + ly;
                        int zyOff = zOff + (ly + 2) * 20;
                        for (int lx = lxMin; lx <= lxMax; lx++) {
                            int gIdx = zyOff + (lx + 2);
                            dstStates[gIdx] = single;
                            dstFlags[gIdx] = scratch.resolveVoxelFlags(single, region, originX + lx, wy, wz);
                        }
                    }
                }
            }
            return true;
        }

        int vol = (lxMax - lxMin + 1) * (lyMax - lyMin + 1) * (lzMax - lzMin + 1);
        if (vol < 256) {
            return false;
        }

        int[] unpacked = scratch.paletteUnpack4096;
        storage.unpack(unpacked);

        if (!(palette instanceof GlobalPalette<?>)) {
            int pSize = palette.getSize();
            if (pSize > 0 && pSize <= 256) {
                BlockState[] palStates = scratch.paletteResolvedStates;
                short[] palFlags = scratch.paletteResolvedFlags;
                byte[] palDyn = scratch.paletteDynamicMask;
                boolean anyDynamic = false;
                for (int pid = 0; pid < pSize; pid++) {
                    BlockState pst = palette.valueFor(pid);
                    if (pst == null) {
                        return false;
                    }
                    palStates[pid] = pst;
                    if (pst == air) {
                        palFlags[pid] = airFlags;
                        palDyn[pid] = 0;
                    } else if (!pst.hasLargeCollisionShape()) {
                        palFlags[pid] = scratch.resolveVoxelFlags(pst, region, originX, originY, originZ);
                        palDyn[pid] = 0;
                    } else {
                        palDyn[pid] = 1;
                        anyDynamic = true;
                    }
                }
                if (!anyDynamic) {
                    for (int lz = lzMin; lz <= lzMax; lz++) {
                        int czShift = (lz & 15) << 4;
                        int zOff = (lz + 2) * 400;
                        for (int ly = lyMin; ly <= lyMax; ly++) {
                            int yzBase = ((ly & 15) << 8) | czShift;
                            int zyOff = zOff + (ly + 2) * 20;
                            for (int lx = lxMin; lx <= lxMax; lx++) {
                                int pid = unpacked[yzBase | (lx & 15)];
                                int gIdx = zyOff + (lx + 2);
                                dstStates[gIdx] = palStates[pid];
                                dstFlags[gIdx] = palFlags[pid];
                            }
                        }
                    }
                } else {
                    for (int lz = lzMin; lz <= lzMax; lz++) {
                        int czShift = (lz & 15) << 4;
                        int wz = originZ + lz;
                        int zOff = (lz + 2) * 400;
                        for (int ly = lyMin; ly <= lyMax; ly++) {
                            int yzBase = ((ly & 15) << 8) | czShift;
                            int wy = originY + ly;
                            int zyOff = zOff + (ly + 2) * 20;
                            for (int lx = lxMin; lx <= lxMax; lx++) {
                                int pid = unpacked[yzBase | (lx & 15)];
                                int gIdx = zyOff + (lx + 2);
                                BlockState st = palStates[pid];
                                dstStates[gIdx] = st;
                                dstFlags[gIdx] = palDyn[pid] == 0
                                    ? palFlags[pid]
                                    : scratch.resolveVoxelFlags(st, region, originX + lx, wy, wz);
                            }
                        }
                    }
                }
                java.util.Arrays.fill(palStates, 0, pSize, null);
                return true;
            }
        }

        int lastPid = -1;
        BlockState lastState = air;
        short lastFlags = airFlags;
        for (int lz = lzMin; lz <= lzMax; lz++) {
            int czShift = (lz & 15) << 4;
            int wz = originZ + lz;
            int zOff = (lz + 2) * 400;
            for (int ly = lyMin; ly <= lyMax; ly++) {
                int yzBase = ((ly & 15) << 8) | czShift;
                int wy = originY + ly;
                int zyOff = zOff + (ly + 2) * 20;
                for (int lx = lxMin; lx <= lxMax; lx++) {
                    int pid = unpacked[yzBase | (lx & 15)];
                    int gIdx = zyOff + (lx + 2);
                    if (pid == lastPid) {
                        dstStates[gIdx] = lastState;
                        dstFlags[gIdx] = lastFlags;
                        continue;
                    }
                    BlockState st = palette.valueFor(pid);
                    if (st == null) {
                        st = air;
                    }
                    dstStates[gIdx] = st;
                    short resolved = st == air
                        ? airFlags
                        : scratch.resolveVoxelFlags(st, region, originX + lx, wy, wz);
                    dstFlags[gIdx] = resolved;
                    if (!st.hasLargeCollisionShape()) {
                        lastPid = pid;
                        lastState = st;
                        lastFlags = resolved;
                    }
                }
            }
        }
        return true;
    }

    private static void populateNeighborhoodStatesAndFlags(
        ChunkRenderScratchPool.ThreadScratch scratch,
        SectionCopy[] sections,
        RenderSectionRegion region,
        int originX,
        int originY,
        int originZ
    ) {
        BlockState air = Blocks.AIR.defaultBlockState();
        short airFlags = ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE;
        BlockState[] dstStates = scratch.neighborhoodStates;
        short[] dstFlags = scratch.neighborhoodFlags;

        for (int sz = 0; sz < 3; sz++) {
            int lzMin = SUB_MIN[sz];
            int lzMax = SUB_MAX[sz];
            for (int sy = 0; sy < 3; sy++) {
                int lyMin = SUB_MIN[sy];
                int lyMax = SUB_MAX[sy];
                for (int sx = 0; sx < 3; sx++) {
                    int lxMin = SUB_MIN[sx];
                    int lxMax = SUB_MAX[sx];
                    SectionCopy secCopy = sections[sx + sy * 3 + sz * 9];
                    PalettedContainer<BlockState> container = (secCopy instanceof SectionCopyAccessor secAcc)
                        ? secAcc.anvil$section()
                        : null;

                    if (container == null) {
                        for (int lz = lzMin; lz <= lzMax; lz++) {
                            int zOff = (lz + 2) * 400;
                            for (int ly = lyMin; ly <= lyMax; ly++) {
                                int zyOff = zOff + (ly + 2) * 20;
                                int from = zyOff + (lxMin + 2);
                                int to = zyOff + (lxMax + 2) + 1;
                                java.util.Arrays.fill(dstStates, from, to, air);
                                java.util.Arrays.fill(dstFlags, from, to, airFlags);
                            }
                        }
                    } else if (!tryBulkUnpackPalettedSubBox(
                        scratch,
                        container,
                        region,
                        originX,
                        originY,
                        originZ,
                        lxMin,
                        lxMax,
                        lyMin,
                        lyMax,
                        lzMin,
                        lzMax
                    )) {
                        BlockState lastState = air;
                        short lastFlags = airFlags;
                        for (int lz = lzMin; lz <= lzMax; lz++) {
                            int cz = lz & 15;
                            int wz = originZ + lz;
                            int zOff = (lz + 2) * 400;
                            for (int ly = lyMin; ly <= lyMax; ly++) {
                                int cy = ly & 15;
                                int wy = originY + ly;
                                int zyOff = zOff + (ly + 2) * 20;
                                for (int lx = lxMin; lx <= lxMax; lx++) {
                                    int gIdx = zyOff + (lx + 2);
                                    BlockState st = container.get(lx & 15, cy, cz);
                                    dstStates[gIdx] = st;
                                    if (st == lastState) {
                                        dstFlags[gIdx] = lastFlags;
                                    } else {
                                        short resolved = st == air
                                            ? airFlags
                                            : scratch.resolveVoxelFlags(st, region, originX + lx, wy, wz);
                                        dstFlags[gIdx] = resolved;
                                        if (!st.hasLargeCollisionShape()) {
                                            lastState = st;
                                            lastFlags = resolved;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        MemorySegment.copy(
            dstFlags,
            0,
            scratch.voxelFlags8000Segment,
            ValueLayout.JAVA_SHORT,
            0L,
            ChunkRenderLayouts.ANVIL_MESH_GRID_VOLUME
        );
    }

    private static void stageModelBlock(
        ChunkRenderScratchPool.ThreadScratch scratch,
        ClientPlatformHooks hooks,
        boolean ambientOcclusion,
        boolean cutoutLeaves,
        BlockStateModelSet blockModelSet,
        BlockColors blockColors,
        RenderSectionRegion region,
        BlockState[] states,
        short[] flagsArr,
        BlockState airState,
        BlockState state,
        int centerIdx,
        int lx,
        int ly,
        int lz,
        int wx,
        int wy,
        int wz,
        int originX,
        int originY,
        int originZ,
        int[] counts,
        int[] multiTintValues
    ) {
        int occ6 = 0;
        if ((flagsArr[centerIdx - 20] & (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + 1))) != 0) {
            occ6 |= 1;
        }
        if ((flagsArr[centerIdx + 20] & (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + 0))) != 0) {
            occ6 |= 2;
        }
        if ((flagsArr[centerIdx - 400] & (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + 3))) != 0) {
            occ6 |= 4;
        }
        if ((flagsArr[centerIdx + 400] & (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + 2))) != 0) {
            occ6 |= 8;
        }
        if ((flagsArr[centerIdx - 1] & (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + 5))) != 0) {
            occ6 |= 16;
        }
        if ((flagsArr[centerIdx + 1] & (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + 4))) != 0) {
            occ6 |= 32;
        }

        BlockStateModel model = blockModelSet.get(state);
        BlockStateModelPart singlePart = null;
        List<BlockStateModelPart> parts = null;
        int partCount;

        if (model.getClass() == SingleVariant.class) {
            singlePart = ((SingleVariantAccessor) model).anvil$model();
            if (occ6 == 0x3F && singlePart.getQuads(null).isEmpty()) {
                return;
            }
            partCount = 1;
        } else {
            BlockPos.MutableBlockPos pos = scratch.scratchPos.set(wx, wy, wz);
            scratch.random.setSeed(state.getSeed(pos));
            parts = scratch.parts;
            parts.clear();
            hooks.collectBlockModelParts(model, region, pos, state, scratch.random, parts);
            partCount = parts.size();
            if (partCount == 0) {
                return;
            }
            if (occ6 == 0x3F) {
                boolean anyUnculled = false;
                for (int p = 0; p < partCount; p++) {
                    if (!parts.get(p).getQuads(null).isEmpty()) {
                        anyUnculled = true;
                        break;
                    }
                }
                if (!anyUnculled) {
                    parts.clear();
                    return;
                }
            }
        }

        BlockPos.MutableBlockPos blockPos = scratch.scratchPos.set(wx, wy, wz);
        float px = (float) lx;
        float py = (float) ly;
        float pz = (float) lz;
        boolean hasOffset = state.hasOffsetFunction();
        if (hasOffset) {
            Vec3 offset = state.getOffset(blockPos);
            px += (float) offset.x;
            py += (float) offset.y;
            pz += (float) offset.z;
        }

        int posXBits = Float.floatToRawIntBits(px);
        int posYBits = Float.floatToRawIntBits(py);
        int posZBits = Float.floatToRawIntBits(pz);

        boolean effectiveCutoutLeaves = switch (dev.itsuki.anvil.config.AnvilConfigHolder.get().leavesQuality()) {
            case FAST -> false;
            case FANCY -> true;
            case DEFAULT -> cutoutLeaves;
        };
        boolean forceOpaque = ModelBlockRenderer.forceOpaque(effectiveCutoutLeaves, state);
        int selfEmission = hooks.getBlockLightEmission(state, region, blockPos);
        BlockStateModelPart firstPart = singlePart != null ? singlePart : parts.get(0);
        boolean blockUseAo = hooks.resolveBlockUseAo(ambientOcclusion, firstPart, selfEmission);

        scratch.cachedTintIndex = -1;
        scratch.currentTintSources = null;
        int multiTintMask = 0;
        boolean tintSourcesLoaded = false;

        int savedCount0 = counts[0];
        int savedCount1 = counts[1];
        int savedCount2 = counts[2];
        int savedCount3 = counts[3];

        int faceCheckValidMask = 0;
        int faceShouldRenderMask = 0;
        int litPlanesMask = 0;

        for (int pIdx = 0; pIdx < partCount; pIdx++) {
            BlockStateModelPart part = singlePart != null ? singlePart : parts.get(pIdx);
            boolean partAo = hooks.resolvePartUseAo(blockUseAo, part, selfEmission);

            for (int d = 0; d < 6; d++) {
                int dirBit = 1 << d;
                if ((faceCheckValidMask & dirBit) != 0 && (faceShouldRenderMask & dirBit) == 0) {
                    continue;
                }
                Direction dir = DIRECTIONS[d];
                List<BakedQuad> dirQuads = part.getQuads(dir);
                int qSize = dirQuads.size();
                if (qSize == 0) {
                    continue;
                }

                boolean skipFastCull = false;
                if ((occ6 & dirBit) == 0) {
                    if ((faceCheckValidMask & dirBit) == 0) {
                        faceCheckValidMask |= dirBit;
                        BlockState nState = states[centerIdx + DIR_GRID_STEPS[d]];
                        boolean visible;
                        if (!dev.itsuki.anvil.config.AnvilConfigHolder.get().useBlockFaceCulling()) {
                            visible = true;
                        } else if (nState == airState) {
                            visible = !state.skipRendering(nState, dir);
                        } else if (dev.itsuki.anvil.config.AnvilConfigHolder.get().cullInteriorLeaves()
                            && state.getBlock() instanceof net.minecraft.world.level.block.LeavesBlock
                            && nState.getBlock() instanceof net.minecraft.world.level.block.LeavesBlock) {
                            visible = false;
                        } else {
                            blockPos.set(wx, wy, wz);
                            visible = hooks.shouldRenderBlockFace(region, blockPos, state, nState, dir);
                        }
                        if (visible) {
                            faceShouldRenderMask |= dirBit;
                        } else {
                            continue;
                        }
                    }
                    skipFastCull = true;
                }

                boolean faceUnoccluded = (occ6 & dirBit) == 0;

                for (int qi = 0; qi < qSize; qi++) {
                    BakedQuad quad = dirQuads.get(qi);
                    int slot = scratch.internBakedQuad(quad, hooks);
                    long meta = scratch.stagedSlotMeta[slot];
                    if ((meta & ChunkRenderScratchPool.SLOT_META_STANDARD_BIT) == 0L) {
                        counts[0] = savedCount0;
                        counts[1] = savedCount1;
                        counts[2] = savedCount2;
                        counts[3] = savedCount3;
                        scratch.recordExoticFallbackBlock(lx, ly, lz);
                        if (parts != null) {
                            parts.clear();
                        }
                        return;
                    }
                    if (faceUnoccluded) {
                        if ((meta & ChunkRenderScratchPool.SLOT_META_OUTER_PLANE_BIT) != 0L) {
                            int planeDir = (int) (meta & 7L);
                            int planeBit = 1 << planeDir;
                            if ((litPlanesMask & (planeBit | 0x40)) == 0) {
                                litPlanesMask |= planeBit;
                                scratch.ensureFacePlaneLit(lx, ly, lz, planeDir, originX, originY, originZ, region, hooks);
                            }
                        } else if ((litPlanesMask & 0x40) == 0) {
                            litPlanesMask = 0x7F;
                            scratch.ensureNeighborhood3x3x3Lit(lx, ly, lz, originX, originY, originZ, region, hooks);
                        }
                    }

                    boolean quadAo = partAo && hooks.isQuadAmbientOcclusionAllowed(quad);
                    int tintIdx = (int) (meta >>> 32);
                    int tintArgb;
                    if (tintIdx < 0) {
                        tintArgb = -1;
                    } else if (tintIdx == scratch.cachedTintIndex) {
                        tintArgb = scratch.cachedTintColor;
                    } else if (tintIdx < 8 && (multiTintMask & (1 << tintIdx)) != 0) {
                        tintArgb = multiTintValues[tintIdx];
                        scratch.cachedTintIndex = tintIdx;
                        scratch.cachedTintColor = tintArgb;
                    } else {
                        if (!tintSourcesLoaded) {
                            scratch.currentTintSources = blockColors.getTintSources(state);
                            tintSourcesLoaded = true;
                        }
                        blockPos.set(wx, wy, wz);
                        tintArgb = evaluateBlockTint(scratch.currentTintSources, hooks, state, region, blockPos, tintIdx);
                        scratch.cachedTintIndex = tintIdx;
                        scratch.cachedTintColor = tintArgb;
                        if (tintIdx < 8) {
                            multiTintValues[tintIdx] = tintArgb;
                            multiTintMask |= (1 << tintIdx);
                        }
                    }

                    int layerOrd = forceOpaque ? 0 : (int) ((meta >>> 6) & 3L);
                    int qFlags = ChunkRenderLayouts.ANVIL_QUAD_FLAG_HAS_CULL_DIR;
                    if (quadAo) {
                        qFlags |= ChunkRenderLayouts.ANVIL_QUAD_FLAG_USE_AO;
                    }
                    if (skipFastCull) {
                        qFlags |= ChunkRenderLayouts.ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE
                            | ChunkRenderLayouts.ANVIL_QUAD_FLAG_SKIP_FAST_CULL;
                    }
                    boolean flatUseCullPos = !partAo;
                    int ext0 = (selfEmission & 0xFF)
                        | ((!quadAo && flatUseCullPos) ? ChunkRenderLayouts.ANVIL_QUAD_EXT_FLAT_USE_CULL_POS : 0)
                        | ((meta & ChunkRenderScratchPool.SLOT_META_SHADE_OVERRIDE_BIT) != 0L
                            ? ChunkRenderLayouts.ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE
                            : 0)
                        | ((meta & ChunkRenderScratchPool.SLOT_META_NO_NOMINAL_BIT) != 0L
                            ? ChunkRenderLayouts.ANVIL_QUAD_EXT_NO_NOMINAL_DIR
                            : 0)
                        | ((hasOffset || (meta & ChunkRenderScratchPool.SLOT_META_OUTER_PLANE_BIT) == 0L)
                            ? ChunkRenderLayouts.ANVIL_QUAD_EXT_UNBUCKETED
                            : 0);

                    writeStagedModelQuad(
                        scratch,
                        counts,
                        lx,
                        ly,
                        lz,
                        d,
                        layerOrd,
                        qFlags,
                        tintArgb,
                        slot,
                        meta,
                        posXBits,
                        posYBits,
                        posZBits,
                        ext0
                    );
                }
            }

            List<BakedQuad> unculledQuads = part.getQuads(null);
            int uSize = unculledQuads.size();
            if (uSize > 0) {
                if ((litPlanesMask & 0x40) == 0) {
                    litPlanesMask = 0x7F;
                    scratch.ensureNeighborhood3x3x3Lit(lx, ly, lz, originX, originY, originZ, region, hooks);
                }
                for (int qi = 0; qi < uSize; qi++) {
                    BakedQuad quad = unculledQuads.get(qi);
                    int slot = scratch.internBakedQuad(quad, hooks);
                    long meta = scratch.stagedSlotMeta[slot];
                    if ((meta & ChunkRenderScratchPool.SLOT_META_STANDARD_BIT) == 0L) {
                        counts[0] = savedCount0;
                        counts[1] = savedCount1;
                        counts[2] = savedCount2;
                        counts[3] = savedCount3;
                        scratch.recordExoticFallbackBlock(lx, ly, lz);
                        if (parts != null) {
                            parts.clear();
                        }
                        return;
                    }

                    boolean quadAo = partAo && hooks.isQuadAmbientOcclusionAllowed(quad);
                    int tintIdx = (int) (meta >>> 32);
                    int tintArgb;
                    if (tintIdx < 0) {
                        tintArgb = -1;
                    } else if (tintIdx == scratch.cachedTintIndex) {
                        tintArgb = scratch.cachedTintColor;
                    } else if (tintIdx < 8 && (multiTintMask & (1 << tintIdx)) != 0) {
                        tintArgb = multiTintValues[tintIdx];
                        scratch.cachedTintIndex = tintIdx;
                        scratch.cachedTintColor = tintArgb;
                    } else {
                        if (!tintSourcesLoaded) {
                            scratch.currentTintSources = blockColors.getTintSources(state);
                            tintSourcesLoaded = true;
                        }
                        blockPos.set(wx, wy, wz);
                        tintArgb = evaluateBlockTint(scratch.currentTintSources, hooks, state, region, blockPos, tintIdx);
                        scratch.cachedTintIndex = tintIdx;
                        scratch.cachedTintColor = tintArgb;
                        if (tintIdx < 8) {
                            multiTintValues[tintIdx] = tintArgb;
                            multiTintMask |= (1 << tintIdx);
                        }
                    }

                    int layerOrd = forceOpaque ? 0 : (int) ((meta >>> 6) & 3L);
                    int qFlags = quadAo ? ChunkRenderLayouts.ANVIL_QUAD_FLAG_USE_AO : 0;
                    int ext0 = (selfEmission & 0xFF)
                        | ((meta & ChunkRenderScratchPool.SLOT_META_SHADE_OVERRIDE_BIT) != 0L
                            ? ChunkRenderLayouts.ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE
                            : 0)
                        | ((meta & ChunkRenderScratchPool.SLOT_META_NO_NOMINAL_BIT) != 0L
                            ? ChunkRenderLayouts.ANVIL_QUAD_EXT_NO_NOMINAL_DIR
                            : 0);

                    writeStagedModelQuad(
                        scratch,
                        counts,
                        lx,
                        ly,
                        lz,
                        0,
                        layerOrd,
                        qFlags,
                        tintArgb,
                        slot,
                        meta,
                        posXBits,
                        posYBits,
                        posZBits,
                        ext0
                    );
                }
            }
        }

        if (parts != null) {
            parts.clear();
        }
    }

    private static int evaluateBlockTint(
        List<BlockTintSource> sources,
        ClientPlatformHooks hooks,
        BlockState state,
        RenderSectionRegion region,
        BlockPos pos,
        int tintIdx
    ) {
        if (sources == null || sources.isEmpty()) {
            return hooks.resolveDynamicBlockTint(state, region, pos, tintIdx);
        }
        if (tintIdx >= sources.size()) {
            return -1;
        }
        BlockTintSource src = sources.get(tintIdx);
        return src != null ? src.colorInWorld(state, region, pos) : -1;
    }

    private static void writeStagedModelQuad(
        ChunkRenderScratchPool.ThreadScratch scratch,
        int[] counts,
        int lx,
        int ly,
        int lz,
        int cullDir,
        int layerOrd,
        int qFlags,
        int tintArgb,
        int slot,
        long meta,
        int posXBits,
        int posYBits,
        int posZBits,
        int ext0
    ) {
        int qIdx = counts[0];
        counts[0] = qIdx + 1;
        counts[1 + layerOrd]++;

        int trailerSlot = scratch.stagedTrailerSlots[slot];
        long word0 = (lx & 0xFFL)
            | ((ly & 0xFFL) << 8)
            | ((lz & 0xFFL) << 16)
            | ((meta & 7L) << 24)
            | ((cullDir & 0xFFL) << 32)
            | (((meta >>> 3) & 7L) << 40)
            | ((layerOrd & 0xFFL) << 48)
            | (((meta >>> 8) & 0xFFL) << 56);
        long word1 = (qFlags & 0xFFFF_FFFFL) | (((long) tintArgb) << 32);
        long word2 = (trailerSlot & 0xFFFF_FFFFL) | (((long) posXBits) << 32);
        long word3 = (posYBits & 0xFFFF_FFFFL) | (((long) posZBits) << 32);

        MemorySegment quadsSeg = scratch.ensureMeshQuadInputCapacity(qIdx + 1);
        long qBase = (long) qIdx * 88L;
        quadsSeg.set(ValueLayout.JAVA_LONG, qBase, word0);
        quadsSeg.set(ValueLayout.JAVA_LONG, qBase + 8L, word1);
        quadsSeg.set(ValueLayout.JAVA_LONG, qBase + 16L, word2);
        quadsSeg.set(ValueLayout.JAVA_LONG, qBase + 24L, word3);
        copyVert48Bytes(scratch.slotVertBitsSegment, (long) slot * 48L, quadsSeg, qBase + 32L);
        quadsSeg.set(ValueLayout.JAVA_LONG, qBase + 80L, ext0 & 0xFFFF_FFFFL);
    }

    private static void copyVert48Bytes(MemorySegment src, long srcOff, MemorySegment dst, long dstOff) {
        dst.set(ValueLayout.JAVA_LONG, dstOff, src.get(ValueLayout.JAVA_LONG, srcOff));
        dst.set(ValueLayout.JAVA_LONG, dstOff + 8L, src.get(ValueLayout.JAVA_LONG, srcOff + 8L));
        dst.set(ValueLayout.JAVA_LONG, dstOff + 16L, src.get(ValueLayout.JAVA_LONG, srcOff + 16L));
        dst.set(ValueLayout.JAVA_LONG, dstOff + 24L, src.get(ValueLayout.JAVA_LONG, srcOff + 24L));
        dst.set(ValueLayout.JAVA_LONG, dstOff + 32L, src.get(ValueLayout.JAVA_LONG, srcOff + 32L));
        dst.set(ValueLayout.JAVA_LONG, dstOff + 40L, src.get(ValueLayout.JAVA_LONG, srcOff + 40L));
    }

    private static void emitDirectLayerMeshes(
        ChunkRenderScratchPool.ThreadScratch scratch,
        ClientPlatformHooks hooks,
        SectionBufferBuilderPack builders,
        VertexSorting vertexSorting,
        boolean bucketFaces,
        SectionCompiler.Results results
    ) {
        int[] solidBuckets = null;
        int[] cutoutBuckets = null;
        BakedQuad[] slotQuads = scratch.stagedSlotQuads;
        for (int layerOrd = 0; layerOrd < 3; layerOrd++) {
            int emittedFaces = scratch.emittedFaces3Segment.getAtIndex(ValueLayout.JAVA_INT, layerOrd);
            if (emittedFaces == 0) {
                continue;
            }
            int vertices = emittedFaces * 4;
            if (vertices > MAX_VERTEX_COUNT) {
                throw new IllegalStateException("Trying to write too many vertices (>16777215) into BufferBuilder");
            }
            int uniqueCount = scratch.uniqueCounts3Segment.getAtIndex(ValueLayout.JAVA_INT, layerOrd);
            ChunkSectionLayer layer = LAYERS[layerOrd];
            int faceSize = layer.vertexBufferFaceSize();
            int bakedSize = layer.vertexBufferBakedFaceSize();
            int cornerStride = bakedSize / 4;

            int faceBytes = Math.multiplyExact(emittedFaces, faceSize);
            int trailerBytes = Math.multiplyExact(uniqueCount, bakedSize);
            int totalBytes = Math.addExact(faceBytes, trailerBytes);

            ByteBufferBuilder targetBuffer = builders.buffer(layer);
            long dstPtr = targetBuffer.reserve(totalBytes);
            MemoryUtil.memCopy(scratch.outFaceBufSegments[layerOrd].address(), dstPtr, faceBytes);

            long trailerPtr = dstPtr + faceBytes;
            MemorySegment uniqSlotsSeg = scratch.outUniqueQuadSlotSegments[layerOrd];
            for (int u = 0; u < uniqueCount; u++) {
                int slot = uniqSlotsSeg.getAtIndex(ValueLayout.JAVA_INT, u);
                hooks.writeStandardBakedQuadVertices(trailerPtr, slotQuads[slot], cornerStride);
                trailerPtr += bakedSize;
            }

            ByteBufferBuilder.Result vertexResult = targetBuffer.build();
            if (vertexResult != null) {
                int indices = PrimitiveTopology.QUADS.indexCount(vertices);
                IndexType indexType = IndexType.least(vertices);
                MeshData mesh = new MeshData(
                    vertexResult,
                    new MeshData.DrawState(vertices, indices, PrimitiveTopology.QUADS, indexType)
                );
                if (layer == ChunkSectionLayer.TRANSLUCENT) {
                    results.transparencyState = mesh.sortQuads(targetBuffer, vertexSorting, layer);
                } else if (bucketFaces) {
                    int[] buckets = new int[ChunkRenderLayouts.ANVIL_MESH_BUCKET_COUNT];
                    int baseIdx = 3 + layerOrd * ChunkRenderLayouts.ANVIL_MESH_BUCKET_COUNT;
                    for (int b = 0; b < ChunkRenderLayouts.ANVIL_MESH_BUCKET_COUNT; b++) {
                        buckets[b] = scratch.emittedFaces3Segment.getAtIndex(ValueLayout.JAVA_INT, baseIdx + b);
                    }
                    if (layerOrd == 0) {
                        solidBuckets = buckets;
                    } else {
                        cutoutBuckets = buckets;
                    }
                }
                results.renderedLayers.put(layer, mesh);
            }
        }
        if (bucketFaces && (solidBuckets != null || cutoutBuckets != null)
            && ((Object) results) instanceof AnvilSectionResultsBucketAccess bucketAcc) {
            bucketAcc.anvil$setBucketCounts(solidBuckets, cutoutBuckets);
        }
    }

    private static void emitHybridLayerMeshesWithFallback(
        ChunkRenderScratchPool.ThreadScratch scratch,
        ClientPlatformHooks hooks,
        boolean ambientOcclusion,
        boolean cutoutLeaves,
        BlockStateModelSet blockModelSet,
        BlockColors blockColors,
        SectionPos sectionPos,
        RenderSectionRegion region,
        BlockState[] states,
        int originX,
        int originY,
        int originZ,
        SectionBufferBuilderPack builders,
        VertexSorting vertexSorting,
        boolean bucketFaces,
        List<?> additionalRenderers,
        List<BlockEntity> ebeCandidates,
        SectionCompiler.Results results
    ) {
        Map<ChunkSectionLayer, SectionBufferBuilder> startedLayers = new EnumMap<>(ChunkSectionLayer.class);
        BakedQuad[] slotQuads = scratch.stagedSlotQuads;

        for (int layerOrd = 0; layerOrd < 3; layerOrd++) {
            int emittedFaces = scratch.emittedFaces3Segment.getAtIndex(ValueLayout.JAVA_INT, layerOrd);
            if (emittedFaces == 0) {
                continue;
            }
            int vertices = emittedFaces * 4;
            if (vertices > MAX_VERTEX_COUNT) {
                throw new IllegalStateException("Trying to write too many vertices (>16777215) into BufferBuilder");
            }
            ChunkSectionLayer layer = LAYERS[layerOrd];
            SectionBufferBuilder sbb = getOrBeginLayer(startedLayers, builders, layer);
            SectionBufferBuilderAccessor acc = (SectionBufferBuilderAccessor) sbb;

            int faceBytes = Math.multiplyExact(emittedFaces, layer.vertexBufferFaceSize());
            long dstPtr = acc.anvil$buffer().reserve(faceBytes);
            MemoryUtil.memCopy(scratch.outFaceBufSegments[layerOrd].address(), dstPtr, faceBytes);
            acc.anvil$setVertices(vertices);

            int uniqueCount = scratch.uniqueCounts3Segment.getAtIndex(ValueLayout.JAVA_INT, layerOrd);
            ArrayList<BakedQuad> bqList = acc.anvil$bakedQuads();
            Object2IntMap<BakedQuad> bqCache = acc.anvil$bakedQuadCache();
            MemorySegment uniqSlotsSeg = scratch.outUniqueQuadSlotSegments[layerOrd];
            for (int u = 0; u < uniqueCount; u++) {
                BakedQuad bq = slotQuads[uniqSlotsSeg.getAtIndex(ValueLayout.JAVA_INT, u)];
                bqList.add(bq);
                bqCache.put(bq, u);
            }
        }

        BlockModelLighter.enableCaching();
        try {
            ModelBlockRenderer blockRenderer = new ModelBlockRenderer(ambientOcclusion, true, blockColors);
            BlockQuadOutput quadOutput = (x, y, z, quad, instance) -> {
                ChunkSectionLayer l = quad.materialInfo().layer();
                getOrBeginLayer(startedLayers, builders, l).addQuad(x, y, z, quad, instance);
            };
            BlockQuadOutput opaqueQuadOutput = (x, y, z, quad, instance) -> {
                getOrBeginLayer(startedLayers, builders, ChunkSectionLayer.SOLID).addQuad(x, y, z, quad, instance);
            };

            BlockPos.MutableBlockPos pos = scratch.scratchPos;
            for (int i = 0; i < scratch.exoticFallbackCount; i++) {
                int packed = scratch.exoticFallbackCoords[i];
                int lx = packed & 15;
                int ly = (packed >>> 4) & 15;
                int lz = (packed >>> 8) & 15;
                int centerIdx = ((lz + 2) * 20 + (ly + 2)) * 20 + (lx + 2);
                BlockState st = states[centerIdx];
                pos.set(originX + lx, originY + ly, originZ + lz);
                blockRenderer.tesselateBlock(
                    ModelBlockRenderer.forceOpaque(cutoutLeaves, st) ? opaqueQuadOutput : quadOutput,
                    (float) lx,
                    (float) ly,
                    (float) lz,
                    region,
                    pos,
                    st,
                    blockModelSet.get(st),
                    st.getSeed(pos)
                );
            }

            hooks.runAdditionalSectionRenderers(
                additionalRenderers,
                layer -> getOrBeginLayer(startedLayers, builders, layer),
                region,
                blockRenderer
            );
            if (ebeCandidates != null && !ebeCandidates.isEmpty()) {
                if (AnvilEbeController.isActive()) {
                    SectionBufferBuilder solidBuilder = getOrBeginLayer(startedLayers, builders, ChunkSectionLayer.SOLID);
                    for (BlockEntity be : ebeCandidates) {
                        if (!AnvilEbeController.isCurrentlyStatic(be)
                            || AnvilEbeController.isInDynamicHandoff(be.getBlockPos())
                            || !AnvilEbeBakedMeshEmitter.emitBlockEntityIntoSection(sectionPos, region, solidBuilder, be)) {
                            results.blockEntities.add(be);
                        }
                    }
                } else {
                    results.blockEntities.addAll(ebeCandidates);
                }
            }
        } finally {
            BlockModelLighter.clearCache();
        }

        int[] solidBuckets = null;
        int[] cutoutBuckets = null;
        for (Map.Entry<ChunkSectionLayer, SectionBufferBuilder> entry : startedLayers.entrySet()) {
            ChunkSectionLayer layer = entry.getKey();
            MeshData mesh = entry.getValue().build();
            if (mesh != null) {
                if (layer == ChunkSectionLayer.TRANSLUCENT) {
                    results.transparencyState = mesh.sortQuads(builders.buffer(layer), vertexSorting, layer);
                } else if (bucketFaces) {
                    int layerOrd = layer == ChunkSectionLayer.SOLID ? 0 : 1;
                    int emittedFaces = scratch.emittedFaces3Segment.getAtIndex(ValueLayout.JAVA_INT, layerOrd);
                    int totalFaces = mesh.drawState().vertexCount() >>> 2;
                    int extraFaces = totalFaces - emittedFaces;
                    if (emittedFaces > 0 && extraFaces >= 0) {
                        int[] buckets = new int[extraFaces > 0
                            ? ChunkRenderLayouts.ANVIL_MESH_BUCKET_COUNT + 1
                            : ChunkRenderLayouts.ANVIL_MESH_BUCKET_COUNT];
                        int baseIdx = 3 + layerOrd * ChunkRenderLayouts.ANVIL_MESH_BUCKET_COUNT;
                        for (int b = 0; b < ChunkRenderLayouts.ANVIL_MESH_BUCKET_COUNT; b++) {
                            buckets[b] = scratch.emittedFaces3Segment.getAtIndex(ValueLayout.JAVA_INT, baseIdx + b);
                        }
                        if (extraFaces > 0) {
                            buckets[ChunkRenderLayouts.ANVIL_MESH_BUCKET_COUNT] = extraFaces;
                        }
                        if (layerOrd == 0) {
                            solidBuckets = buckets;
                        } else {
                            cutoutBuckets = buckets;
                        }
                    }
                }
                results.renderedLayers.put(layer, mesh);
            }
        }
        if (bucketFaces && (solidBuckets != null || cutoutBuckets != null)
            && ((Object) results) instanceof AnvilSectionResultsBucketAccess bucketAcc) {
            bucketAcc.anvil$setBucketCounts(solidBuckets, cutoutBuckets);
        }
    }

    private static SectionBufferBuilder getOrBeginLayer(
        Map<ChunkSectionLayer, SectionBufferBuilder> startedLayers,
        SectionBufferBuilderPack buffers,
        ChunkSectionLayer layer
    ) {
        SectionBufferBuilder builder = startedLayers.get(layer);
        if (builder == null) {
            builder = new SectionBufferBuilder(buffers.buffer(layer), PrimitiveTopology.QUADS, layer);
            startedLayers.put(layer, builder);
        }
        return builder;
    }
}
