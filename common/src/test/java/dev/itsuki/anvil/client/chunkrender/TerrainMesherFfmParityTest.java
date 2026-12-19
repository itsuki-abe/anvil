package dev.itsuki.anvil.client.chunkrender;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PulledFormats;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.itsuki.anvil.client.platform.VanillaClientPlatformHooks;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.Shapes;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TerrainMesherFfmParityTest {
    private static final Direction[] DIRECTIONS = Direction.values();

    @BeforeAll
    static void bootMinecraftRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static int gridIndex(int lx, int ly, int lz) {
        return ((lz + 2) * 20 + (ly + 2)) * 20 + (lx + 2);
    }

    private static final class SyntheticLightListener implements LayerLightEventListener {
        private final byte[] values8000;

        SyntheticLightListener(byte[] values8000) {
            this.values8000 = values8000;
        }

        @Override
        public DataLayer getDataLayerData(SectionPos pos) {
            return pos.y() >= 1 ? new DataLayer(0) : null;
        }

        @Override
        public int getLightValue(BlockPos pos) {
            int lx = pos.getX();
            int ly = pos.getY();
            int lz = pos.getZ();
            if (lx < -2 || lx > 17 || ly < -2 || ly > 17 || lz < -2 || lz > 17) {
                return 0;
            }
            return values8000[gridIndex(lx, ly, lz)] & 0x0F;
        }

        @Override
        public void checkBlock(BlockPos pos) {}

        @Override
        public boolean hasLightWork() {
            return false;
        }

        @Override
        public int runLightUpdates() {
            return 0;
        }

        @Override
        public void updateSectionStatus(SectionPos pos, boolean sectionEmpty) {}

        @Override
        public void setLightEnabled(ChunkPos pos, boolean enable) {}

        @Override
        public void propagateLightSources(ChunkPos pos) {}
    }

    private static final class SyntheticLightEngine extends LevelLightEngine {
        private final LayerLightEventListener blockListener;
        private final LayerLightEventListener skyListener;

        SyntheticLightEngine(byte[] block8000, byte[] sky8000) {
            super(new LightChunkGetter() {
                @Override
                public LightChunk getChunkForLighting(int chunkX, int chunkZ) {
                    return null;
                }

                @Override
                public BlockGetter getLevel() {
                    return EmptyBlockGetter.INSTANCE;
                }
            }, false, false);
            this.blockListener = new SyntheticLightListener(block8000);
            this.skyListener = new SyntheticLightListener(sky8000);
        }

        @Override
        public LayerLightEventListener getLayerListener(LightLayer layer) {
            return layer == LightLayer.BLOCK ? blockListener : skyListener;
        }
    }

    private static final class SyntheticWorld implements BlockAndTintGetter {
        final BlockState[] states = new BlockState[8000];
        final byte[] blockLight = new byte[8000];
        final byte[] skyLight = new byte[8000];
        final CardinalLighting cardinalLighting;
        final SyntheticLightEngine lightEngine;

        SyntheticWorld(CardinalLighting cardinalLighting) {
            this.cardinalLighting = cardinalLighting;
            Arrays.fill(states, Blocks.AIR.defaultBlockState());
            this.lightEngine = new SyntheticLightEngine(blockLight, skyLight);
        }

        void set(int lx, int ly, int lz, BlockState state, int blk, int sky) {
            int idx = gridIndex(lx, ly, lz);
            states[idx] = state;
            blockLight[idx] = (byte) blk;
            skyLight[idx] = (byte) sky;
        }

        @Override
        public CardinalLighting cardinalLighting() {
            return cardinalLighting;
        }

        @Override
        public LevelLightEngine getLightEngine() {
            return lightEngine;
        }

        @Override
        public int getBlockTint(BlockPos pos, ColorResolver color) {
            return 0xFF79C05A;
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            int lx = pos.getX();
            int ly = pos.getY();
            int lz = pos.getZ();
            if (lx < -2 || lx > 17 || ly < -2 || ly > 17 || lz < -2 || lz > 17) {
                return Blocks.AIR.defaultBlockState();
            }
            return states[gridIndex(lx, ly, lz)];
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }

    private record StagedTestQuad(
        int lx,
        int ly,
        int lz,
        float posX,
        float posY,
        float posZ,
        Direction cullDir,
        ChunkSectionLayer targetLayer,
        BakedQuad quad,
        int slot,
        boolean useAo,
        boolean skipFastCull,
        boolean flatUseCullPos,
        int tintArgb,
        int blockSelfEmission
    ) {}

    private static BakedQuad makeAxisQuad(
        Direction dir,
        float minX,
        float minY,
        float minZ,
        float maxX,
        float maxY,
        float maxZ,
        ChunkSectionLayer layer,
        int tintIndex,
        Direction shadeOverride,
        int lightEmission,
        long uvSeed
    ) {
        Vector3f p0;
        Vector3f p1;
        Vector3f p2;
        Vector3f p3;
        switch (dir) {
            case DOWN -> {
                p0 = new Vector3f(minX, minY, maxZ);
                p1 = new Vector3f(minX, minY, minZ);
                p2 = new Vector3f(maxX, minY, minZ);
                p3 = new Vector3f(maxX, minY, maxZ);
            }
            case UP -> {
                p0 = new Vector3f(minX, maxY, minZ);
                p1 = new Vector3f(minX, maxY, maxZ);
                p2 = new Vector3f(maxX, maxY, maxZ);
                p3 = new Vector3f(maxX, maxY, minZ);
            }
            case NORTH -> {
                p0 = new Vector3f(maxX, maxY, minZ);
                p1 = new Vector3f(maxX, minY, minZ);
                p2 = new Vector3f(minX, minY, minZ);
                p3 = new Vector3f(minX, maxY, minZ);
            }
            case SOUTH -> {
                p0 = new Vector3f(minX, maxY, maxZ);
                p1 = new Vector3f(minX, minY, maxZ);
                p2 = new Vector3f(maxX, minY, maxZ);
                p3 = new Vector3f(maxX, maxY, maxZ);
            }
            case WEST -> {
                p0 = new Vector3f(minX, maxY, minZ);
                p1 = new Vector3f(minX, minY, minZ);
                p2 = new Vector3f(minX, minY, maxZ);
                p3 = new Vector3f(minX, maxY, maxZ);
            }
            case EAST -> {
                p0 = new Vector3f(maxX, maxY, maxZ);
                p1 = new Vector3f(maxX, minY, maxZ);
                p2 = new Vector3f(maxX, minY, minZ);
                p3 = new Vector3f(maxX, maxY, minZ);
            }
            default -> throw new AssertionError();
        }
        long uv0 = UVPair.pack(0.0f + (uvSeed & 3) * 0.125f, 0.0f);
        long uv1 = UVPair.pack(0.0f + (uvSeed & 3) * 0.125f, 0.5f);
        long uv2 = UVPair.pack(0.5f + (uvSeed & 3) * 0.125f, 0.5f);
        long uv3 = UVPair.pack(0.5f + (uvSeed & 3) * 0.125f, 0.0f);
        BakedQuad.MaterialInfo mat = new BakedQuad.MaterialInfo(
            null,
            layer,
            null,
            null,
            null,
            tintIndex,
            shadeOverride,
            lightEmission
        );
        return new BakedQuad(p0, p1, p2, p3, uv0, uv1, uv2, uv3, dir, mat);
    }

    private static short encodeVoxelFlags(SyntheticWorld world, int lx, int ly, int lz) {
        BlockPos pos = new BlockPos(lx, ly, lz);
        BlockState state = world.getBlockState(pos);
        int f = 0;
        if (state.isLightPermeable()) {
            f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE;
        }
        if (state.isSolidRender()) {
            f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_SOLID_RENDER;
        }
        if (state.isCollisionShapeFullBlock(world, pos)) {
            f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK;
        }
        if (state.emissiveRendering()) {
            f |= ChunkRenderLayouts.ANVIL_VOXEL_FLAG_EMISSIVE;
        }
        for (int d = 0; d < 6; d++) {
            if (state.getFaceOcclusionShape(DIRECTIONS[d]) == Shapes.block()) {
                f |= (1 << (ChunkRenderLayouts.ANVIL_VOXEL_OPAQUE_FACE_SHIFT + d));
            }
        }
        return (short) f;
    }

    private static byte[] buildNormalizedVanillaLayerBytes(
        SyntheticWorld world,
        ChunkSectionLayer layer,
        List<StagedTestQuad> stagedQuads
    ) {
        BlockModelLighter.enableCaching();
        BlockModelLighter lighter = new BlockModelLighter();
        QuadInstance qi = new QuadInstance();
        List<Integer> emittedColors = new ArrayList<>();

        try (ByteBufferBuilder bbb = new ByteBufferBuilder(65536)) {
            SectionBufferBuilder sbb = new SectionBufferBuilder(bbb, PrimitiveTopology.QUADS, layer);
            for (StagedTestQuad sq : stagedQuads) {
                if (sq.targetLayer != layer) {
                    continue;
                }
                BlockPos pos = new BlockPos(sq.lx, sq.ly, sq.lz);
                BlockState state = world.getBlockState(pos);
                if (sq.cullDir != null) {
                    BlockPos nPos = pos.relative(sq.cullDir);
                    BlockState nState = world.getBlockState(nPos);
                    if (!Block.shouldRenderFace(state, nState, sq.cullDir)) {
                        continue;
                    }
                }
                if (sq.useAo) {
                    lighter.prepareQuadAmbientOcclusion(world, state, pos, sq.quad, qi);
                } else {
                    int lc = sq.flatUseCullPos && sq.cullDir != null
                        ? lighter.getLightCoords(state, world, pos.relative(sq.cullDir))
                        : -1;
                    lighter.prepareQuadFlat(world, state, pos, lc, sq.quad, qi);
                }
                qi.setColor(sq.tintArgb);
                sbb.addQuad(sq.posX, sq.posY, sq.posZ, sq.quad, qi);
                emittedColors.add(sq.tintArgb);
            }
            try (MeshData mesh = sbb.build()) {
                BlockModelLighter.clearCache();
                if (mesh == null) {
                    return new byte[0];
                }
                ByteBuffer bb = mesh.vertexBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
                byte[] bytes = new byte[bb.remaining()];
                bb.get(bytes);

                int faceCount = emittedColors.size();
                for (int f = 0; f < faceCount; f++) {
                    int base = f * PulledFormats.TERRAIN_FACE_SIZE;
                    bytes[base + 4] = (byte) (emittedColors.get(f) >>> 24);
                    Arrays.fill(bytes, base + 24, base + 32, (byte) 0);
                }
                int trailerStart = faceCount * PulledFormats.TERRAIN_FACE_SIZE;
                for (int off = trailerStart; off < bytes.length; off += PulledFormats.TERRAIN_BAKED_QUAD_VERTEX_SIZE) {
                    Arrays.fill(bytes, off + 20, off + 24, (byte) 0xFF);
                    Arrays.fill(bytes, off + 24, off + 32, (byte) 0);
                }
                return bytes;
            }
        }
    }

    private static byte[] assembleNativeLayerBytes(
        MemorySegment faceBuf,
        int emittedFaces,
        MemorySegment uniqueSlotsSeg,
        int uniqueCount,
        List<BakedQuad> slotToQuad
    ) {
        if (emittedFaces == 0) {
            return new byte[0];
        }
        int faceBytes = emittedFaces * PulledFormats.TERRAIN_FACE_SIZE;
        int totalBytes = faceBytes + uniqueCount * PulledFormats.TERRAIN_BAKED_QUAD_SIZE;
        byte[] out = new byte[totalBytes];
        MemorySegment.copy(faceBuf, ValueLayout.JAVA_BYTE, 0L, out, 0, faceBytes);
        int trailerBytes = uniqueCount * PulledFormats.TERRAIN_BAKED_QUAD_SIZE;
        if (trailerBytes > 0) {
            try (Arena trailerArena = Arena.ofConfined()) {
                MemorySegment trailerSeg = trailerArena.allocate(trailerBytes, 64L);
                trailerSeg.fill((byte) 0x5A);
                long baseAddr = trailerSeg.address();
                for (int u = 0; u < uniqueCount; u++) {
                    int slot = uniqueSlotsSeg.getAtIndex(ValueLayout.JAVA_INT, u);
                    BakedQuad bq = slotToQuad.get(slot);
                    VanillaClientPlatformHooks.INSTANCE.writeStandardBakedQuadVertices(
                        baseAddr + (long) u * PulledFormats.TERRAIN_BAKED_QUAD_SIZE,
                        bq,
                        PulledFormats.TERRAIN_BAKED_QUAD_VERTEX_SIZE
                    );
                }
                MemorySegment.copy(trailerSeg, ValueLayout.JAVA_BYTE, 0L, out, faceBytes, trailerBytes);
            }
        }
        return out;
    }

    @Test
    void zigSimdTerrainMesherMatchesVanillaBlockModelLighterAndSectionBufferBuilderZeroByteDiff(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, TerrainMesherFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        ChunkRenderNative bindings = ChunkRenderNative.bind(loaded.lookup());
        assertEquals(AnvilLayouts.ANVIL_ABI_VERSION, bindings.abiVersion());

        for (CardinalLighting cardinal : new CardinalLighting[]{CardinalLighting.DEFAULT, CardinalLighting.NETHER}) {
            SyntheticWorld world = new SyntheticWorld(cardinal);
            Random rng = new Random(0x2604_51CE_0001L);

            for (int lz = -2; lz <= 17; lz++) {
                for (int ly = -2; ly <= 17; ly++) {
                    for (int lx = -2; lx <= 17; lx++) {
                        world.set(lx, ly, lz, Blocks.AIR.defaultBlockState(), rng.nextInt(16), rng.nextInt(16));
                    }
                }
            }

            world.set(-2, 1, 0, Blocks.STONE.defaultBlockState(), 0, 0);
            world.set(-2, 0, 1, Blocks.STONE.defaultBlockState(), 0, 0);
            world.set(17, 14, 15, Blocks.STONE.defaultBlockState(), 0, 0);
            world.set(17, 15, 14, Blocks.STONE.defaultBlockState(), 0, 0);

            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    world.set(x, 0, z, Blocks.STONE.defaultBlockState(), 0, 0);
                }
            }

            world.set(0, 0, 0, Blocks.GRASS_BLOCK.defaultBlockState(), 0, 0);
            world.set(15, 15, 15, Blocks.STONE.defaultBlockState(), 0, 0);
            world.set(4, 1, 4, Blocks.STONE.defaultBlockState(), 0, 0);
            world.set(3, 2, 4, Blocks.STONE.defaultBlockState(), 0, 0);
            world.set(4, 2, 3, Blocks.STONE.defaultBlockState(), 0, 0);
            world.set(3, 2, 3, Blocks.GLOWSTONE.defaultBlockState(), 15, 15);
            world.set(6, 1, 6, Blocks.OAK_SLAB.defaultBlockState(), 5, 12);
            world.set(7, 1, 6, Blocks.OAK_STAIRS.defaultBlockState(), 7, 10);
            world.set(9, 2, 9, Blocks.OAK_LEAVES.defaultBlockState(), 2, 14);
            world.set(11, 1, 11, Blocks.GLOWSTONE.defaultBlockState(), 15, 4);
            world.set(12, 1, 11, Blocks.MAGMA_BLOCK.defaultBlockState(), 3, 2);
            world.set(13, 1, 11, Blocks.GLASS.defaultBlockState(), 6, 15);
            world.set(14, 1, 11, Blocks.GLASS.defaultBlockState(), 6, 15);

            List<BakedQuad> slotPool = new ArrayList<>();
            BakedQuad[] stoneCubeQuads = new BakedQuad[6];
            for (int d = 0; d < 6; d++) {
                stoneCubeQuads[d] = makeAxisQuad(DIRECTIONS[d], 0f, 0f, 0f, 1f, 1f, 1f, ChunkSectionLayer.SOLID, -1, null, 0, d);
                slotPool.add(stoneCubeQuads[d]);
            }
            BakedQuad grassTopTinted = makeAxisQuad(Direction.UP, 0f, 0f, 0f, 1f, 1f, 1f, ChunkSectionLayer.SOLID, 0, null, 0, 10);
            int grassTopSlot = slotPool.size();
            slotPool.add(grassTopTinted);

            BakedQuad slabTopPartial = makeAxisQuad(Direction.UP, 0f, 0f, 0f, 1f, 0.5f, 1f, ChunkSectionLayer.SOLID, -1, null, 0, 11);
            int slabTopSlot = slotPool.size();
            slotPool.add(slabTopPartial);

            BakedQuad stairStepPartial = makeAxisQuad(Direction.NORTH, 0.0f, 0.5f, 0.5f, 1.0f, 1.0f, 0.5f, ChunkSectionLayer.SOLID, -1, null, 0, 12);
            int stairStepSlot = slotPool.size();
            slotPool.add(stairStepPartial);

            BakedQuad stairInsetEast = makeAxisQuad(Direction.EAST, 0.25f, 0.125f, 0.125f, 0.75f, 0.875f, 0.875f, ChunkSectionLayer.SOLID, -1, Direction.UP, 4, 13);
            int stairInsetSlot = slotPool.size();
            slotPool.add(stairInsetEast);

            BakedQuad leavesCutoutQuad = makeAxisQuad(Direction.SOUTH, 0f, 0f, 0f, 1f, 1f, 1f, ChunkSectionLayer.CUTOUT, 0, null, 0, 14);
            int leavesSlot = slotPool.size();
            slotPool.add(leavesCutoutQuad);

            BakedQuad glassTransQuad = makeAxisQuad(Direction.EAST, 0f, 0f, 0f, 1f, 1f, 1f, ChunkSectionLayer.TRANSLUCENT, -1, null, 0, 15);
            int glassEastSlot = slotPool.size();
            slotPool.add(glassTransQuad);

            BakedQuad glassNorthQuad = makeAxisQuad(Direction.NORTH, 0f, 0f, 0f, 1f, 1f, 1f, ChunkSectionLayer.TRANSLUCENT, -1, null, 7, 16);
            int glassNorthSlot = slotPool.size();
            slotPool.add(glassNorthQuad);

            List<StagedTestQuad> staged = new ArrayList<>();

            for (int d = 0; d < 6; d++) {
                Direction dir = DIRECTIONS[d];
                staged.add(new StagedTestQuad(
                    0, 0, 0, 0f, 0f, 0f, dir, ChunkSectionLayer.SOLID,
                    dir == Direction.UP ? grassTopTinted : stoneCubeQuads[d],
                    dir == Direction.UP ? grassTopSlot : d,
                    true, false, false,
                    dir == Direction.UP ? 0xFF79C05A : 0xFFFFFFFF,
                    0
                ));
                staged.add(new StagedTestQuad(
                    15, 15, 15, 15f, 15f, 15f, dir, ChunkSectionLayer.SOLID,
                    stoneCubeQuads[d], d, true, false, false, 0xFFFFFFFF, 0
                ));
                staged.add(new StagedTestQuad(
                    4, 1, 4, 4f, 1f, 4f, dir, ChunkSectionLayer.SOLID,
                    stoneCubeQuads[d], d, true, false, false, 0xFFFFFFFF, 0
                ));
            }

            for (int x = 1; x < 12; x++) {
                for (int d = 0; d < 6; d++) {
                    staged.add(new StagedTestQuad(
                        x, 0, 2, (float) x, 0f, 2f, DIRECTIONS[d], ChunkSectionLayer.SOLID,
                        stoneCubeQuads[d], d, true, false, false, 0xFFFFFFFF, 0
                    ));
                }
            }

            staged.add(new StagedTestQuad(
                6, 1, 6, 6.0f, 1.0f, 6.0f, null, ChunkSectionLayer.SOLID,
                slabTopPartial, slabTopSlot, true, false, false, 0xFFFFFFFF, 0
            ));
            staged.add(new StagedTestQuad(
                7, 1, 6, 7.0f - 0.13333334f, 1.0f + 0.033333335f, 6.0f - 0.23333333f, null, ChunkSectionLayer.SOLID,
                stairStepPartial, stairStepSlot, true, false, false, 0xFFFFFFFF, 0
            ));
            staged.add(new StagedTestQuad(
                7, 1, 6, 7.0f, 1.0f, 6.0f, null, ChunkSectionLayer.SOLID,
                stairInsetEast, stairInsetSlot, true, false, false, 0xE0A0B0C0, 0
            ));

            staged.add(new StagedTestQuad(
                9, 2, 9, 9.1875f, 2.0f, 8.8125f, Direction.SOUTH, ChunkSectionLayer.CUTOUT,
                leavesCutoutQuad, leavesSlot, true, false, false, 0x8048B518, 0
            ));
            staged.add(new StagedTestQuad(
                9, 2, 9, 9.0f, 2.0f, 9.0f, Direction.SOUTH, ChunkSectionLayer.SOLID,
                leavesCutoutQuad, leavesSlot, true, false, false, 0xFF48B518, 0
            ));

            for (int d = 0; d < 6; d++) {
                staged.add(new StagedTestQuad(
                    11, 1, 11, 11f, 1f, 11f, DIRECTIONS[d], ChunkSectionLayer.SOLID,
                    stoneCubeQuads[d], d, false, false, true, 0xFFFFFFFF, 15
                ));
                staged.add(new StagedTestQuad(
                    12, 1, 11, 12f, 1f, 11f, DIRECTIONS[d], ChunkSectionLayer.SOLID,
                    stoneCubeQuads[d], d, false, false, true, 0xFFFFFFFF, 3
                ));
            }
            staged.add(new StagedTestQuad(
                11, 1, 11, 11f, 1f, 11f, null, ChunkSectionLayer.SOLID,
                stairInsetEast, stairInsetSlot, false, false, false, 0xFFFFFFFF, 15
            ));

            staged.add(new StagedTestQuad(
                13, 1, 11, 13f, 1f, 11f, Direction.NORTH, ChunkSectionLayer.TRANSLUCENT,
                glassNorthQuad, glassNorthSlot, true, true, false, 0x99DDEEFF, 0
            ));
            staged.add(new StagedTestQuad(
                14, 1, 11, 14f, 1f, 11f, Direction.NORTH, ChunkSectionLayer.TRANSLUCENT,
                glassNorthQuad, glassNorthSlot, true, true, false, 0x99DDEEFF, 0
            ));
            staged.add(new StagedTestQuad(
                13, 1, 11, 13f, 1f, 11f, Direction.WEST, ChunkSectionLayer.TRANSLUCENT,
                glassTransQuad, glassEastSlot, true, false, false, 0xFFFFFFFF, 0
            ));
            staged.add(new StagedTestQuad(
                14, 1, 11, 14f, 1f, 11f, Direction.EAST, ChunkSectionLayer.TRANSLUCENT,
                glassTransQuad, glassEastSlot, true, true, false, 0xFFFFFFFF, 0
            ));

            byte[] expSolid = buildNormalizedVanillaLayerBytes(world, ChunkSectionLayer.SOLID, staged);
            byte[] expCutout = buildNormalizedVanillaLayerBytes(world, ChunkSectionLayer.CUTOUT, staged);
            byte[] expTrans = buildNormalizedVanillaLayerBytes(world, ChunkSectionLayer.TRANSLUCENT, staged);

            try (Arena arena = Arena.ofConfined()) {
                MemorySegment flagsSeg = arena.allocate(8000L * Short.BYTES, 64L);
                MemorySegment shadeSeg = arena.allocate(8000L * Integer.BYTES, 64L);
                MemorySegment lightSeg = arena.allocate(8000L * Integer.BYTES, 64L);

                for (int lz = -2; lz <= 17; lz++) {
                    for (int ly = -2; ly <= 17; ly++) {
                        for (int lx = -2; lx <= 17; lx++) {
                            int idx = gridIndex(lx, ly, lz);
                            BlockPos p = new BlockPos(lx, ly, lz);
                            BlockState st = world.getBlockState(p);
                            flagsSeg.setAtIndex(ValueLayout.JAVA_SHORT, idx, encodeVoxelFlags(world, lx, ly, lz));
                            shadeSeg.setAtIndex(ValueLayout.JAVA_INT, idx, Float.floatToRawIntBits(st.getShadeBrightness(world, p)));
                            int selfLc = LightCoordsUtil.getLightCoords(world, p) & 0x00FF_00FF;
                            int rawBlk = world.getBrightness(LightLayer.BLOCK, p) & 0x0F;
                            int rawSky = world.getBrightness(LightLayer.SKY, p) & 0x0F;
                            int rawByte = rawBlk | (rawSky << 4);
                            lightSeg.setAtIndex(ValueLayout.JAVA_INT, idx, selfLc | (rawByte << 24));
                        }
                    }
                }

                int qCount = staged.size();
                MemorySegment quadsSeg = arena.allocate((long) qCount * ChunkRenderLayouts.MESH_QUAD_INPUT_LAYOUT.byteSize(), 64L);
                for (int i = 0; i < qCount; i++) {
                    StagedTestQuad sq = staged.get(i);
                    long base = (long) i * 88L;
                    quadsSeg.set(ValueLayout.JAVA_BYTE, base + 0L, (byte) sq.lx);
                    quadsSeg.set(ValueLayout.JAVA_BYTE, base + 1L, (byte) sq.ly);
                    quadsSeg.set(ValueLayout.JAVA_BYTE, base + 2L, (byte) sq.lz);
                    quadsSeg.set(ValueLayout.JAVA_BYTE, base + 3L, (byte) sq.quad.direction().get3DDataValue());
                    quadsSeg.set(ValueLayout.JAVA_BYTE, base + 4L, (byte) (sq.cullDir != null ? sq.cullDir.get3DDataValue() : 0));
                    Direction shadeOv = sq.quad.materialInfo().shadeDirectionOverride();
                    Direction shadeDir = shadeOv != null ? shadeOv : sq.quad.direction();
                    quadsSeg.set(ValueLayout.JAVA_BYTE, base + 5L, (byte) shadeDir.get3DDataValue());
                    quadsSeg.set(ValueLayout.JAVA_BYTE, base + 6L, (byte) sq.targetLayer.ordinal());
                    quadsSeg.set(ValueLayout.JAVA_BYTE, base + 7L, (byte) sq.quad.materialInfo().lightEmission());
                    int qFlags = 0;
                    if (sq.useAo) {
                        qFlags |= ChunkRenderLayouts.ANVIL_QUAD_FLAG_USE_AO;
                    }
                    if (sq.cullDir != null) {
                        qFlags |= ChunkRenderLayouts.ANVIL_QUAD_FLAG_HAS_CULL_DIR;
                    }
                    if (sq.skipFastCull) {
                        qFlags |= ChunkRenderLayouts.ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE | ChunkRenderLayouts.ANVIL_QUAD_FLAG_SKIP_FAST_CULL;
                    }
                    quadsSeg.set(ValueLayout.JAVA_INT, base + 8L, qFlags);
                    quadsSeg.set(ValueLayout.JAVA_INT, base + 12L, sq.tintArgb);
                    quadsSeg.set(ValueLayout.JAVA_INT, base + 16L, sq.slot);
                    quadsSeg.set(ValueLayout.JAVA_INT, base + 20L, Float.floatToRawIntBits(sq.posX));
                    quadsSeg.set(ValueLayout.JAVA_INT, base + 24L, Float.floatToRawIntBits(sq.posY));
                    quadsSeg.set(ValueLayout.JAVA_INT, base + 28L, Float.floatToRawIntBits(sq.posZ));
                    for (int v = 0; v < 4; v++) {
                        Vector3fc vp = sq.quad.position(v);
                        quadsSeg.set(ValueLayout.JAVA_INT, base + 32L + (long) v * 12L, Float.floatToRawIntBits(vp.x()));
                        quadsSeg.set(ValueLayout.JAVA_INT, base + 36L + (long) v * 12L, Float.floatToRawIntBits(vp.y()));
                        quadsSeg.set(ValueLayout.JAVA_INT, base + 40L + (long) v * 12L, Float.floatToRawIntBits(vp.z()));
                    }
                    int ext = (sq.blockSelfEmission & 0xFF)
                        | (sq.flatUseCullPos ? ChunkRenderLayouts.ANVIL_QUAD_EXT_FLAT_USE_CULL_POS : 0)
                        | (shadeOv != null ? ChunkRenderLayouts.ANVIL_QUAD_EXT_HAS_SHADE_OVERRIDE : 0);
                    quadsSeg.set(ValueLayout.JAVA_INT, base + 80L, ext);
                    quadsSeg.set(ValueLayout.JAVA_INT, base + 84L, 0);
                }

                MemorySegment cfgSeg = arena.allocate(ChunkRenderLayouts.MESH_SECTION_CONFIG_LAYOUT.byteSize(), 64L);
                cfgSeg.set(ValueLayout.JAVA_INT, 0L, ChunkRenderLayouts.ANVIL_MESH_LIGHTER_VANILLA);
                for (int d = 0; d < 6; d++) {
                    cfgSeg.set(ValueLayout.JAVA_INT, 4L + (long) d * 4L, Float.floatToRawIntBits(cardinal.byFace(DIRECTIONS[d])));
                }
                cfgSeg.set(ValueLayout.JAVA_INT, 28L, ChunkRenderLayouts.ANVIL_MESH_FAULT_NONE);
                cfgSeg.set(ValueLayout.JAVA_INT, 32L, ChunkRenderLayouts.ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB);
                cfgSeg.set(ValueLayout.JAVA_INT, 36L, qCount);
                cfgSeg.set(ValueLayout.JAVA_INT, 40L, qCount);
                cfgSeg.set(ValueLayout.JAVA_INT, 44L, qCount);
                cfgSeg.set(ValueLayout.JAVA_INT, 48L, qCount);
                cfgSeg.set(ValueLayout.JAVA_INT, 52L, 0);

                MemorySegment faceSolid = arena.allocate((long) qCount * 32L, 64L);
                MemorySegment faceCutout = arena.allocate((long) qCount * 32L, 64L);
                MemorySegment faceTrans = arena.allocate((long) qCount * 32L, 64L);
                faceSolid.fill((byte) 0x5A);
                faceCutout.fill((byte) 0x5A);
                faceTrans.fill((byte) 0x5A);

                MemorySegment uniqSolid = arena.allocate((long) qCount * 4L, 64L);
                MemorySegment uniqCutout = arena.allocate((long) qCount * 4L, 64L);
                MemorySegment uniqTrans = arena.allocate((long) qCount * 4L, 64L);

                int dedupStride = slotPool.size() + 4;
                MemorySegment dedupSeg = arena.allocate(3L * dedupStride * 4L, 64L);
                dedupSeg.fill((byte) 0xFF);

                MemorySegment emitted3 = arena.allocate(12L, 64L);
                MemorySegment unique3 = arena.allocate(12L, 64L);
                MemorySegment statsSeg = arena.allocate(ChunkRenderLayouts.MESH_SECTION_STATS_LAYOUT.byteSize(), 64L);

                int rc = bindings.meshCompileSectionQuadsRaw(
                    flagsSeg,
                    shadeSeg,
                    lightSeg,
                    quadsSeg,
                    cfgSeg,
                    faceSolid,
                    faceCutout,
                    faceTrans,
                    uniqSolid,
                    uniqCutout,
                    uniqTrans,
                    dedupSeg,
                    dedupStride,
                    emitted3,
                    unique3,
                    statsSeg
                );
                assertEquals(AnvilLayouts.ANVIL_OK, rc);

                byte[] actSolid = assembleNativeLayerBytes(
                    faceSolid,
                    emitted3.getAtIndex(ValueLayout.JAVA_INT, 0),
                    uniqSolid,
                    unique3.getAtIndex(ValueLayout.JAVA_INT, 0),
                    slotPool
                );
                byte[] actCutout = assembleNativeLayerBytes(
                    faceCutout,
                    emitted3.getAtIndex(ValueLayout.JAVA_INT, 1),
                    uniqCutout,
                    unique3.getAtIndex(ValueLayout.JAVA_INT, 1),
                    slotPool
                );
                byte[] actTrans = assembleNativeLayerBytes(
                    faceTrans,
                    emitted3.getAtIndex(ValueLayout.JAVA_INT, 2),
                    uniqTrans,
                    unique3.getAtIndex(ValueLayout.JAVA_INT, 2),
                    slotPool
                );

                assertTrue(expSolid.length > 0);
                assertTrue(expCutout.length > 0);
                assertTrue(expTrans.length > 0);
                assertArrayEquals(expSolid, actSolid);
                assertArrayEquals(expCutout, actCutout);
                assertArrayEquals(expTrans, actTrans);

                assertEquals(1L, statsSeg.get(ValueLayout.JAVA_LONG, 0L));
                assertEquals((long) qCount, statsSeg.get(ValueLayout.JAVA_LONG, 8L));
                assertTrue(statsSeg.get(ValueLayout.JAVA_LONG, 16L) > 0L);
                assertTrue(statsSeg.get(ValueLayout.JAVA_LONG, 24L) > 0L);
                assertTrue(statsSeg.get(ValueLayout.JAVA_LONG, 32L) > 0L);

                cfgSeg.set(ValueLayout.JAVA_INT, 28L, ChunkRenderLayouts.ANVIL_MESH_FAULT_FLAT_FULLBRIGHT_AO);
                dedupSeg.fill((byte) 0xFF);
                MemorySegment faultFaceSolid = arena.allocate((long) qCount * 32L, 64L);
                assertEquals(
                    AnvilLayouts.ANVIL_OK,
                    bindings.meshCompileSectionQuadsRaw(
                        flagsSeg, shadeSeg, lightSeg, quadsSeg, cfgSeg,
                        faultFaceSolid, faceCutout, faceTrans,
                        uniqSolid, uniqCutout, uniqTrans,
                        dedupSeg, dedupStride, emitted3, unique3, statsSeg
                    )
                );
                byte[] faultSolid = assembleNativeLayerBytes(
                    faultFaceSolid,
                    emitted3.getAtIndex(ValueLayout.JAVA_INT, 0),
                    uniqSolid,
                    unique3.getAtIndex(ValueLayout.JAVA_INT, 0),
                    slotPool
                );
                assertNotNull(faultSolid);
                assertFalse(Arrays.equals(actSolid, faultSolid));
                assertEquals(0xFFFFFFFF, ByteBuffer.wrap(faultSolid).order(ByteOrder.LITTLE_ENDIAN).getInt(8));

                cfgSeg.set(ValueLayout.JAVA_INT, 28L, ChunkRenderLayouts.ANVIL_MESH_FAULT_CULL_ALL_FACES);
                dedupSeg.fill((byte) 0xFF);
                assertEquals(
                    AnvilLayouts.ANVIL_OK,
                    bindings.meshCompileSectionQuadsRaw(
                        flagsSeg, shadeSeg, lightSeg, quadsSeg, cfgSeg,
                        faultFaceSolid, faceCutout, faceTrans,
                        uniqSolid, uniqCutout, uniqTrans,
                        dedupSeg, dedupStride, emitted3, unique3, statsSeg
                    )
                );
                assertEquals(0, emitted3.getAtIndex(ValueLayout.JAVA_INT, 0));
                assertEquals(0, emitted3.getAtIndex(ValueLayout.JAVA_INT, 1));
                assertEquals(0, emitted3.getAtIndex(ValueLayout.JAVA_INT, 2));
                assertEquals((long) qCount, statsSeg.get(ValueLayout.JAVA_LONG, 16L));
            }
        }
    }

    @Test
    void scratchPoolAndMesherHandleNullMaterialFluidQuadsAndNeoForgeEnhancedLighter(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, TerrainMesherFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ChunkRenderNative bindings = ChunkRenderNative.bind(loaded.lookup());

        BakedQuad fluidTopQuad = new BakedQuad(
            new Vector3f(0.0f, 0.8888889f, 0.0f),
            new Vector3f(0.0f, 0.8888889f, 1.0f),
            new Vector3f(1.0f, 0.75f, 1.0f),
            new Vector3f(1.0f, 0.75f, 0.0f),
            UVPair.pack(0.0f, 0.0f),
            UVPair.pack(0.0f, 0.5f),
            UVPair.pack(0.5f, 0.5f),
            UVPair.pack(0.5f, 0.0f),
            Direction.UP,
            null
        );

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        SyntheticWorld world = new SyntheticWorld(CardinalLighting.DEFAULT);
        world.set(8, 16, 8, Blocks.AIR.defaultBlockState(), 0, 15);
        scratch.beginSection(world);
        int fluidSlot;
        try {
            fluidSlot = scratch.internBakedQuad(fluidTopQuad, dev.itsuki.anvil.client.platform.ClientPlatformHooks.current());
            assertEquals(0, fluidSlot);
            assertTrue((scratch.stagedSlotMeta[fluidSlot] & ChunkRenderScratchPool.SLOT_META_STANDARD_BIT) != 0L);
            assertEquals(-1, (int) (scratch.stagedSlotMeta[fluidSlot] >>> 32));
            Arrays.fill(scratch.neighborhoodStates, Blocks.AIR.defaultBlockState());
            Arrays.fill(scratch.neighborhoodFlags, ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE);
            scratch.ensureNeighborhood3x3x3Lit(8, 15, 8, 0, 0, 0, world, dev.itsuki.anvil.client.platform.ClientPlatformHooks.current());
            int aboveTopGridIdx = gridIndex(8, 16, 8);
            int expectedSkyPacked = world.getBrightness(LightLayer.SKY, new BlockPos(8, 16, 8));
            int actualPacked = scratch.voxelLight8000Segment.getAtIndex(ValueLayout.JAVA_INT, aboveTopGridIdx);
            assertEquals(expectedSkyPacked, LightCoordsUtil.sky(actualPacked & 0x00FF_00FF));
        } finally {
            scratch.finishSectionCleanup();
        }

        int fluidColor = 0xFF3F76E4;
        int fluidBrightness = 231;
        int fluidLight = LightCoordsUtil.pack(7, 14);
        byte[] expectedFluidBytes;
        try (ByteBufferBuilder bbb = new ByteBufferBuilder(4096)) {
            SectionBufferBuilder sbb = new SectionBufferBuilder(bbb, PrimitiveTopology.QUADS, ChunkSectionLayer.TRANSLUCENT);
            sbb.addFluidQuad(3.0f, 4.0f, 5.0f, fluidTopQuad, fluidColor, fluidBrightness, fluidLight);
            try (MeshData mesh = sbb.build()) {
                assertNotNull(mesh);
                ByteBuffer bb = mesh.vertexBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN);
                expectedFluidBytes = new byte[bb.remaining()];
                bb.get(expectedFluidBytes);
                expectedFluidBytes[4] = (byte) (fluidColor >>> 24);
                Arrays.fill(expectedFluidBytes, 24, 32, (byte) 0);
                for (int off = PulledFormats.TERRAIN_FACE_SIZE;
                    off < expectedFluidBytes.length;
                    off += PulledFormats.TERRAIN_BAKED_QUAD_VERTEX_SIZE) {
                    Arrays.fill(expectedFluidBytes, off + 20, off + 24, (byte) 0xFF);
                    Arrays.fill(expectedFluidBytes, off + 24, off + 32, (byte) 0);
                }
            }
        }

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment flagsSeg = arena.allocate(8000L * Short.BYTES, 64L);
            MemorySegment shadeSeg = arena.allocate(8000L * Integer.BYTES, 64L);
            MemorySegment lightSeg = arena.allocate(8000L * Integer.BYTES, 64L);
            for (int i = 0; i < 8000; i++) {
                flagsSeg.setAtIndex(ValueLayout.JAVA_SHORT, i, ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE);
                shadeSeg.setAtIndex(ValueLayout.JAVA_INT, i, Float.floatToRawIntBits(1.0f));
                lightSeg.setAtIndex(ValueLayout.JAVA_INT, i, LightCoordsUtil.pack(7, 14));
            }

            BakedQuad northAoQuad = makeAxisQuad(
                Direction.NORTH, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f,
                ChunkSectionLayer.SOLID, -1, null, 0, 2L
            );
            int solidBlockIdx = gridIndex(4, 5, 5);
            shadeSeg.setAtIndex(ValueLayout.JAVA_INT, solidBlockIdx, Float.floatToRawIntBits(0.2f));
            flagsSeg.setAtIndex(ValueLayout.JAVA_SHORT, solidBlockIdx, ChunkRenderLayouts.ANVIL_VOXEL_FLAG_SOLID_RENDER);

            MemorySegment quadsSeg = arena.allocate(2L * ChunkRenderLayouts.MESH_QUAD_INPUT_LAYOUT.byteSize(), 64L);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 0L, (byte) 3);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 1L, (byte) 4);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 2L, (byte) 5);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 3L, (byte) Direction.UP.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, 4L, (byte) 0);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 5L, (byte) Direction.UP.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, 6L, (byte) ChunkSectionLayer.TRANSLUCENT.ordinal());
            quadsSeg.set(ValueLayout.JAVA_BYTE, 7L, (byte) 0);
            quadsSeg.set(
                ValueLayout.JAVA_INT,
                8L,
                ChunkRenderLayouts.ANVIL_QUAD_FLAG_PRECHECKED_VISIBLE | ChunkRenderLayouts.ANVIL_QUAD_FLAG_SKIP_FAST_CULL
            );
            quadsSeg.set(ValueLayout.JAVA_INT, 12L, fluidColor);
            quadsSeg.set(ValueLayout.JAVA_INT, 16L, 0);
            quadsSeg.set(ValueLayout.JAVA_INT, 20L, Float.floatToRawIntBits(3.0f));
            quadsSeg.set(ValueLayout.JAVA_INT, 24L, Float.floatToRawIntBits(4.0f));
            quadsSeg.set(ValueLayout.JAVA_INT, 28L, Float.floatToRawIntBits(5.0f));
            for (int v = 0; v < 4; v++) {
                Vector3fc vp = fluidTopQuad.position(v);
                long vo = 32L + (long) v * 12L;
                quadsSeg.set(ValueLayout.JAVA_INT, vo, Float.floatToRawIntBits(vp.x()));
                quadsSeg.set(ValueLayout.JAVA_INT, vo + 4L, Float.floatToRawIntBits(vp.y()));
                quadsSeg.set(ValueLayout.JAVA_INT, vo + 8L, Float.floatToRawIntBits(vp.z()));
            }
            quadsSeg.set(ValueLayout.JAVA_INT, 80L, fluidLight);
            quadsSeg.set(ValueLayout.JAVA_INT, 84L, ChunkRenderLayouts.ANVIL_QUAD_EXT2_PRELIT_FLUID | fluidBrightness);

            long b2 = 88L;
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2, (byte) 5);
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 1L, (byte) 5);
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 2L, (byte) 6);
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 3L, (byte) Direction.NORTH.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 4L, (byte) Direction.NORTH.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 5L, (byte) Direction.NORTH.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 6L, (byte) ChunkSectionLayer.SOLID.ordinal());
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 7L, (byte) 0);
            quadsSeg.set(
                ValueLayout.JAVA_INT,
                b2 + 8L,
                ChunkRenderLayouts.ANVIL_QUAD_FLAG_HAS_CULL_DIR | ChunkRenderLayouts.ANVIL_QUAD_FLAG_USE_AO
            );
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 12L, 0xFFFFFFFF);
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 16L, 1);
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 20L, Float.floatToRawIntBits(5.0f));
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 24L, Float.floatToRawIntBits(5.0f));
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 28L, Float.floatToRawIntBits(6.0f));
            for (int v = 0; v < 4; v++) {
                Vector3fc vp = northAoQuad.position(v);
                long vo = b2 + 32L + (long) v * 12L;
                quadsSeg.set(ValueLayout.JAVA_INT, vo, Float.floatToRawIntBits(vp.x()));
                quadsSeg.set(ValueLayout.JAVA_INT, vo + 4L, Float.floatToRawIntBits(vp.y()));
                quadsSeg.set(ValueLayout.JAVA_INT, vo + 8L, Float.floatToRawIntBits(vp.z()));
            }

            MemorySegment cfgSeg = arena.allocate(ChunkRenderLayouts.MESH_SECTION_CONFIG_LAYOUT, 64L);
            cfgSeg.set(ValueLayout.JAVA_INT, 0L, ChunkRenderLayouts.ANVIL_MESH_LIGHTER_NEOFORGE_ENHANCED);
            for (int d = 0; d < 6; d++) {
                cfgSeg.set(ValueLayout.JAVA_INT, 4L + (long) d * 4L, Float.floatToRawIntBits(CardinalLighting.DEFAULT.byFace(DIRECTIONS[d])));
            }
            cfgSeg.set(ValueLayout.JAVA_INT, 28L, ChunkRenderLayouts.ANVIL_MESH_FAULT_NONE);
            cfgSeg.set(ValueLayout.JAVA_INT, 32L, 0);
            cfgSeg.set(ValueLayout.JAVA_INT, 36L, 2);
            cfgSeg.set(ValueLayout.JAVA_INT, 40L, 4);
            cfgSeg.set(ValueLayout.JAVA_INT, 44L, 4);
            cfgSeg.set(ValueLayout.JAVA_INT, 48L, 4);

            MemorySegment faceSolid = arena.allocate(4L * 32L, 64L);
            MemorySegment faceCutout = arena.allocate(4L * 32L, 64L);
            MemorySegment faceTrans = arena.allocate(4L * 32L, 64L);
            MemorySegment uniqSolid = arena.allocate(4L * Integer.BYTES, 64L);
            MemorySegment uniqCutout = arena.allocate(4L * Integer.BYTES, 64L);
            MemorySegment uniqTrans = arena.allocate(4L * Integer.BYTES, 64L);
            MemorySegment dedupSeg = arena.allocate(3L * 4L * Integer.BYTES, 64L);
            dedupSeg.fill((byte) 0xFF);
            MemorySegment emitted3 = arena.allocate(3L * Integer.BYTES, 64L);
            MemorySegment unique3 = arena.allocate(3L * Integer.BYTES, 64L);
            MemorySegment statsSeg = arena.allocate(ChunkRenderLayouts.MESH_SECTION_STATS_LAYOUT, 64L);

            assertEquals(
                AnvilLayouts.ANVIL_OK,
                bindings.meshCompileSectionQuadsRaw(
                    flagsSeg, shadeSeg, lightSeg, quadsSeg, cfgSeg,
                    faceSolid, faceCutout, faceTrans,
                    uniqSolid, uniqCutout, uniqTrans,
                    dedupSeg, 4, emitted3, unique3, statsSeg
                )
            );

            List<BakedQuad> pool = List.of(fluidTopQuad, northAoQuad);
            byte[] actualFluidBytes = assembleNativeLayerBytes(
                faceTrans,
                emitted3.getAtIndex(ValueLayout.JAVA_INT, 2),
                uniqTrans,
                unique3.getAtIndex(ValueLayout.JAVA_INT, 2),
                pool
            );
            assertArrayEquals(expectedFluidBytes, actualFluidBytes);

            assertEquals(1, emitted3.getAtIndex(ValueLayout.JAVA_INT, 0));
            int enhancedCorner2 = faceSolid.get(ValueLayout.JAVA_BYTE, 10L) & 0xFF;
            int expectedSingleQuant = (int) Math.floor((0.25f * (1.0f + 1.0f + 0.2f + 1.0f)) * CardinalLighting.DEFAULT.north() * 255.0f);
            assertEquals(expectedSingleQuant, enhancedCorner2);
        }
    }

    @Test
    void standardBakedQuadTrailerWritesWhiteAbgrExtendedVertexColorAndDrawStateMatchesSectionBufferBuilder() {
        BakedQuad quad = makeAxisQuad(
            Direction.UP, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f,
            ChunkSectionLayer.SOLID, -1, null, 0, 3L
        );
        QuadInstance qi = new QuadInstance();
        qi.setColor(0xFF79C05A);

        try (ByteBufferBuilder bbb = new ByteBufferBuilder(4096)) {
            SectionBufferBuilder sbb = new SectionBufferBuilder(bbb, PrimitiveTopology.QUADS, ChunkSectionLayer.SOLID);
            sbb.addQuad(1.0f, 2.0f, 3.0f, quad, qi);
            sbb.addQuad(2.0f, 2.0f, 3.0f, quad, qi);
            try (MeshData mesh = sbb.build()) {
                assertNotNull(mesh);
                MeshData.DrawState ds = mesh.drawState();
                int expectedVertices = 2 * 4;
                assertEquals(expectedVertices, ds.vertexCount());
                assertEquals(PrimitiveTopology.QUADS.indexCount(expectedVertices), ds.indexCount());
                assertEquals(PrimitiveTopology.QUADS, ds.primitiveTopology());
                assertEquals(IndexType.least(expectedVertices), ds.indexType());
                assertEquals(
                    2 * PulledFormats.TERRAIN_FACE_SIZE + PulledFormats.TERRAIN_BAKED_QUAD_SIZE,
                    mesh.vertexBuffer().remaining()
                );
            }
        }

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(PulledFormats.TERRAIN_BAKED_QUAD_SIZE, 64L);
            seg.fill((byte) 0x5A);
            VanillaClientPlatformHooks.INSTANCE.writeStandardBakedQuadVertices(
                seg.address(),
                quad,
                PulledFormats.TERRAIN_BAKED_QUAD_VERTEX_SIZE
            );
            for (int c = 0; c < 4; c++) {
                long off = (long) c * PulledFormats.TERRAIN_BAKED_QUAD_VERTEX_SIZE;
                assertEquals(Float.floatToRawIntBits(quad.position(c).x()), seg.get(ValueLayout.JAVA_INT, off));
                assertEquals(Float.floatToRawIntBits(quad.position(c).y()), seg.get(ValueLayout.JAVA_INT, off + 4L));
                assertEquals(Float.floatToRawIntBits(quad.position(c).z()), seg.get(ValueLayout.JAVA_INT, off + 8L));
                assertEquals(quad.packedUV(c), seg.get(ValueLayout.JAVA_LONG_UNALIGNED, off + 12L));
                assertEquals(-1, seg.get(ValueLayout.JAVA_INT, off + 20L));
                assertEquals(0L, seg.get(ValueLayout.JAVA_LONG, off + 24L));
            }
        }
    }

    @Test
    void fabricIndigoLighterMatchesIndigoCrossLightFaceAndHybridAoCornerBlending(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, TerrainMesherFfmParityTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);
        ChunkRenderNative bindings = ChunkRenderNative.bind(loaded.lookup());

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment flagsSeg = arena.allocate(8000L * Short.BYTES, 64L);
            MemorySegment shadeSeg = arena.allocate(8000L * Integer.BYTES, 64L);
            MemorySegment lightSeg = arena.allocate(8000L * Integer.BYTES, 64L);
            int baseLight = LightCoordsUtil.pack(4, 12);
            int rawMsb = 4 | (12 << 4);
            for (int i = 0; i < 8000; i++) {
                flagsSeg.setAtIndex(ValueLayout.JAVA_SHORT, i, ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE);
                shadeSeg.setAtIndex(ValueLayout.JAVA_INT, i, Float.floatToRawIntBits(1.0f));
                lightSeg.setAtIndex(ValueLayout.JAVA_INT, i, baseLight | (rawMsb << 24));
            }

            int wallIdx = gridIndex(6, 5, 5);
            flagsSeg.setAtIndex(
                ValueLayout.JAVA_SHORT,
                wallIdx,
                (short) (ChunkRenderLayouts.ANVIL_VOXEL_FLAG_SOLID_RENDER | ChunkRenderLayouts.ANVIL_VOXEL_FLAG_COLLISION_FULL_BLOCK)
            );
            shadeSeg.setAtIndex(ValueLayout.JAVA_INT, wallIdx, Float.floatToRawIntBits(0.2f));
            lightSeg.setAtIndex(ValueLayout.JAVA_INT, wallIdx, 0);

            MemorySegment quadsSeg = arena.allocate(2L * ChunkRenderLayouts.MESH_QUAD_INPUT_LAYOUT.byteSize(), 64L);

            quadsSeg.set(ValueLayout.JAVA_BYTE, 0L, (byte) 4);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 1L, (byte) 5);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 2L, (byte) 5);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 3L, (byte) Direction.NORTH.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, 4L, (byte) 0);
            quadsSeg.set(ValueLayout.JAVA_BYTE, 5L, (byte) Direction.NORTH.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, 6L, (byte) ChunkSectionLayer.CUTOUT.ordinal());
            quadsSeg.set(ValueLayout.JAVA_BYTE, 7L, (byte) 0);
            quadsSeg.set(ValueLayout.JAVA_INT, 8L, 0);
            quadsSeg.set(ValueLayout.JAVA_INT, 12L, 0xFF79C05A);
            quadsSeg.set(ValueLayout.JAVA_INT, 16L, 0);
            quadsSeg.set(ValueLayout.JAVA_INT, 20L, Float.floatToRawIntBits(4.0f));
            quadsSeg.set(ValueLayout.JAVA_INT, 24L, Float.floatToRawIntBits(5.0f));
            quadsSeg.set(ValueLayout.JAVA_INT, 28L, Float.floatToRawIntBits(5.0f));
            float[] crossVerts = {
                0.15f, 1.0f, 0.15f,
                0.15f, 0.0f, 0.15f,
                0.85f, 0.0f, 0.85f,
                0.85f, 1.0f, 0.85f
            };
            for (int i = 0; i < 12; i++) {
                quadsSeg.set(ValueLayout.JAVA_INT, 32L + (long) i * 4L, Float.floatToRawIntBits(crossVerts[i]));
            }
            quadsSeg.set(ValueLayout.JAVA_INT, 80L, 0);
            quadsSeg.set(ValueLayout.JAVA_INT, 84L, 0);

            long b2 = 88L;
            BakedQuad northQuad = makeAxisQuad(
                Direction.NORTH, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f,
                ChunkSectionLayer.SOLID, -1, null, 0, 1L
            );
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2, (byte) 5);
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 1L, (byte) 5);
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 2L, (byte) 6);
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 3L, (byte) Direction.NORTH.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 4L, (byte) Direction.NORTH.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 5L, (byte) Direction.NORTH.get3DDataValue());
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 6L, (byte) ChunkSectionLayer.SOLID.ordinal());
            quadsSeg.set(ValueLayout.JAVA_BYTE, b2 + 7L, (byte) 0);
            quadsSeg.set(
                ValueLayout.JAVA_INT,
                b2 + 8L,
                ChunkRenderLayouts.ANVIL_QUAD_FLAG_HAS_CULL_DIR | ChunkRenderLayouts.ANVIL_QUAD_FLAG_USE_AO
            );
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 12L, 0xFFFFFFFF);
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 16L, 1);
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 20L, Float.floatToRawIntBits(5.0f));
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 24L, Float.floatToRawIntBits(5.0f));
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 28L, Float.floatToRawIntBits(6.0f));
            for (int v = 0; v < 4; v++) {
                Vector3fc vp = northQuad.position(v);
                long vo = b2 + 32L + (long) v * 12L;
                quadsSeg.set(ValueLayout.JAVA_INT, vo, Float.floatToRawIntBits(vp.x()));
                quadsSeg.set(ValueLayout.JAVA_INT, vo + 4L, Float.floatToRawIntBits(vp.y()));
                quadsSeg.set(ValueLayout.JAVA_INT, vo + 8L, Float.floatToRawIntBits(vp.z()));
            }
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 80L, 0);
            quadsSeg.set(ValueLayout.JAVA_INT, b2 + 84L, 0);

            MemorySegment cfgSeg = arena.allocate(ChunkRenderLayouts.MESH_SECTION_CONFIG_LAYOUT, 64L);
            cfgSeg.set(ValueLayout.JAVA_INT, 0L, ChunkRenderLayouts.ANVIL_MESH_LIGHTER_FABRIC_INDIGO);
            for (int d = 0; d < 6; d++) {
                cfgSeg.set(ValueLayout.JAVA_INT, 4L + (long) d * 4L, Float.floatToRawIntBits(CardinalLighting.DEFAULT.byFace(DIRECTIONS[d])));
            }
            cfgSeg.set(ValueLayout.JAVA_INT, 28L, ChunkRenderLayouts.ANVIL_MESH_FAULT_NONE);
            cfgSeg.set(ValueLayout.JAVA_INT, 32L, ChunkRenderLayouts.ANVIL_MESH_CFG_FLAG_RAW_LIGHT_MSB);
            cfgSeg.set(ValueLayout.JAVA_INT, 36L, 2);
            cfgSeg.set(ValueLayout.JAVA_INT, 40L, 4);
            cfgSeg.set(ValueLayout.JAVA_INT, 44L, 4);
            cfgSeg.set(ValueLayout.JAVA_INT, 48L, 4);

            MemorySegment faceSolid = arena.allocate(4L * 32L, 64L);
            MemorySegment faceCutout = arena.allocate(4L * 32L, 64L);
            MemorySegment faceTrans = arena.allocate(4L * 32L, 64L);
            MemorySegment uniqSolid = arena.allocate(4L * Integer.BYTES, 64L);
            MemorySegment uniqCutout = arena.allocate(4L * Integer.BYTES, 64L);
            MemorySegment uniqTrans = arena.allocate(4L * Integer.BYTES, 64L);
            MemorySegment dedupSeg = arena.allocate(3L * 4L * Integer.BYTES, 64L);
            dedupSeg.fill((byte) 0xFF);
            MemorySegment emitted3 = arena.allocate(3L * Integer.BYTES, 64L);
            MemorySegment unique3 = arena.allocate(3L * Integer.BYTES, 64L);
            MemorySegment statsSeg = arena.allocate(ChunkRenderLayouts.MESH_SECTION_STATS_LAYOUT, 64L);

            assertEquals(
                AnvilLayouts.ANVIL_OK,
                bindings.meshCompileSectionQuadsRaw(
                    flagsSeg, shadeSeg, lightSeg, quadsSeg, cfgSeg,
                    faceSolid, faceCutout, faceTrans,
                    uniqSolid, uniqCutout, uniqTrans,
                    dedupSeg, 4, emitted3, unique3, statsSeg
                )
            );

            assertEquals(1, emitted3.getAtIndex(ValueLayout.JAVA_INT, 1));
            int expectedCrossEastWestShade = (int) Math.floor(CardinalLighting.DEFAULT.east() * 255.0f);
            assertEquals(expectedCrossEastWestShade, faceCutout.get(ValueLayout.JAVA_BYTE, 8L) & 0xFF);

            assertEquals(1, emitted3.getAtIndex(ValueLayout.JAVA_INT, 0));
            int expectedClampedRg8 = (4 << 4) | (12 << 12);
            assertEquals(expectedClampedRg8, faceSolid.get(ValueLayout.JAVA_SHORT, 12L) & 0xFFFF);
            assertEquals(expectedClampedRg8, faceSolid.get(ValueLayout.JAVA_SHORT, 14L) & 0xFFFF);
        }
    }

    @Test
    void palettedBulkUnpackSkyLightNeighborhoodCacheAndDeadFlagCleanupMatchVanilla() throws Exception {
        for (java.lang.reflect.Field f : ChunkRenderLayouts.class.getDeclaredFields()) {
            assertFalse(f.getName().equals("ANVIL_VOXEL_FLAG_LEAVES"));
            assertFalse(f.getName().equals("ANVIL_VOXEL_FLAG_GLASS_LIKE"));
        }

        ChunkRenderScratchPool.ThreadScratch scratch = ChunkRenderScratchPool.current();
        short leavesFlags = scratch.resolveVoxelFlags(
            Blocks.OAK_LEAVES.defaultBlockState(),
            null,
            0,
            64,
            0
        );
        short glassFlags = scratch.resolveVoxelFlags(
            Blocks.GLASS.defaultBlockState(),
            null,
            0,
            64,
            0
        );
        assertEquals(0, leavesFlags & ~0x3FF);
        assertEquals(0, glassFlags & ~0x3FF);

        net.minecraft.world.level.chunk.Strategy<BlockState> strategy =
            net.minecraft.world.level.chunk.Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        int regSize = Block.BLOCK_STATE_REGISTRY.size();
        assertTrue(regSize > 320);

        List<BlockState> sampleStates = new ArrayList<>(320);
        for (int i = 0; i < regSize && sampleStates.size() < 320; i++) {
            BlockState st = Block.BLOCK_STATE_REGISTRY.byId(i);
            if (st != null && !st.hasLargeCollisionShape()) {
                sampleStates.add(st);
            }
        }
        assertTrue(sampleStates.size() >= 300);

        int[] paletteSizes = new int[] { 1, 10, 42, 300 };
        Random rng = new Random(0x2640_50D1L);
        for (int pSize : paletteSizes) {
            net.minecraft.world.level.chunk.PalettedContainer<BlockState> container =
                new net.minecraft.world.level.chunk.PalettedContainer<>(sampleStates.get(0), strategy);
            if (pSize > 1) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            BlockState chosen = sampleStates.get(rng.nextInt(pSize));
                            container.setUnchecked(x, y, z, chosen);
                        }
                    }
                }
            }

            Arrays.fill(scratch.neighborhoodStates, null);
            Arrays.fill(scratch.neighborhoodFlags, (short) 0);
            assertTrue(AnvilTerrainMesher.tryBulkUnpackPalettedSubBox(
                scratch,
                container,
                null,
                0,
                64,
                0,
                0,
                15,
                0,
                15,
                0,
                15
            ));

            for (int lz = 0; lz < 16; lz++) {
                for (int ly = 0; ly < 16; ly++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int gIdx = gridIndex(lx, ly, lz);
                        BlockState expected = container.get(lx, ly, lz);
                        assertEquals(expected, scratch.neighborhoodStates[gIdx]);
                        short expectedFlags = expected == Blocks.AIR.defaultBlockState()
                            ? ChunkRenderLayouts.ANVIL_VOXEL_FLAG_LIGHT_PERMEABLE
                            : scratch.resolveVoxelFlags(expected, null, lx, 64 + ly, lz);
                        assertEquals(expectedFlags, scratch.neighborhoodFlags[gIdx]);
                    }
                }
            }
        }

        LightChunkGetter emptyChunkGetter = new LightChunkGetter() {
            @Override
            public LightChunk getChunkForLighting(int chunkX, int chunkZ) {
                return null;
            }

            @Override
            public BlockGetter getLevel() {
                return EmptyBlockGetter.INSTANCE;
            }
        };
        net.minecraft.world.level.lighting.SkyLightEngine skyEngine =
            new net.minecraft.world.level.lighting.SkyLightEngine(emptyChunkGetter);

        java.lang.reflect.Field storageField =
            net.minecraft.world.level.lighting.LightEngine.class.getDeclaredField("storage");
        storageField.setAccessible(true);
        Object skyStorage = storageField.get(skyEngine);

        java.lang.reflect.Field visField =
            net.minecraft.world.level.lighting.LayerLightSectionStorage.class.getDeclaredField("visibleSectionData");
        visField.setAccessible(true);
        Object skyVisData = visField.get(skyStorage);

        java.lang.reflect.Field rawMapField =
            net.minecraft.world.level.lighting.DataLayerStorageMap.class.getDeclaredField("map");
        rawMapField.setAccessible(true);
        @SuppressWarnings("unchecked")
        it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<DataLayer> rawMap =
            (it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<DataLayer>) rawMapField.get(skyVisData);

        java.lang.reflect.Field topField = skyVisData.getClass().getDeclaredField("topSections");
        topField.setAccessible(true);
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap topSections =
            (it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap) topField.get(skyVisData);

        java.lang.reflect.Field lowestField = skyVisData.getClass().getDeclaredField("currentLowestY");
        lowestField.setAccessible(true);
        lowestField.setInt(skyVisData, -1);
        topSections.defaultReturnValue(-1);

        DataLayer centerSkyLayer = new DataLayer();
        DataLayer upperNeighborLayer = new DataLayer();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    centerSkyLayer.set(x, y, z, (x * 3 + y * 5 + z * 7) & 15);
                    upperNeighborLayer.set(x, y, z, (x * 11 + y * 2 + z * 13) & 15);
                }
            }
        }

        topSections.put(SectionPos.getZeroNode(SectionPos.asLong(0, 0, 0)), 3);
        rawMap.put(SectionPos.asLong(0, 1, 0), centerSkyLayer);

        topSections.put(SectionPos.getZeroNode(SectionPos.asLong(-1, 0, 0)), 4);
        rawMap.put(SectionPos.asLong(-1, 2, 0), upperNeighborLayer);

        topSections.put(SectionPos.getZeroNode(SectionPos.asLong(-1, 0, 1)), 5);

        LevelLightEngine wrapperEngine = new LevelLightEngine(emptyChunkGetter, false, false) {
            @Override
            public LayerLightEventListener getLayerListener(LightLayer layer) {
                return layer == LightLayer.SKY
                    ? skyEngine
                    : LayerLightEventListener.DummyLightLayerEventListener.INSTANCE;
            }
        };
        BlockAndTintGetter fakeRegion = new BlockAndTintGetter() {
            @Override
            public CardinalLighting cardinalLighting() {
                return CardinalLighting.DEFAULT;
            }

            @Override
            public LevelLightEngine getLightEngine() {
                return wrapperEngine;
            }

            @Override
            public int getBlockTint(BlockPos pos, ColorResolver resolver) {
                return -1;
            }

            @Override
            public BlockEntity getBlockEntity(BlockPos pos) {
                return null;
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return Blocks.AIR.defaultBlockState();
            }

            @Override
            public FluidState getFluidState(BlockPos pos) {
                return Blocks.AIR.defaultBlockState().getFluidState();
            }

            @Override
            public int getHeight() {
                return 384;
            }

            @Override
            public int getMinY() {
                return -64;
            }
        };

        scratch.beginSection(fakeRegion);
        try {
            assertTrue(scratch.isFastSkyLightActiveForTest());
            BlockPos.MutableBlockPos mpos = new BlockPos.MutableBlockPos();
            int originX = 0;
            int originY = 16;
            int originZ = 0;
            for (int nlz = -2; nlz <= 17; nlz++) {
                for (int nly = -2; nly <= 17; nly++) {
                    for (int nlx = -2; nlx <= 17; nlx++) {
                        int wx = originX + nlx;
                        int wy = originY + nly;
                        int wz = originZ + nlz;
                        mpos.set(wx, wy, wz);
                        int expectedSky = skyEngine.getLightValue(mpos);
                        int actualSky = scratch.sampleRawSkyLightForTest(nlx, nly, nlz, wx, wy, wz, mpos);
                        assertEquals(
                            expectedSky,
                            actualSky,
                            "SkyLight mismatch at nl=(" + nlx + "," + nly + "," + nlz + ")"
                        );
                    }
                }
            }
        } finally {
            scratch.finishSectionCleanup();
        }
    }
}
