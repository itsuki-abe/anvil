package dev.itsuki.anvil.client.culling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import net.minecraft.client.renderer.chunk.SectionMesh;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertAll;

import com.mojang.blaze3d.platform.Transparency;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.itsuki.anvil.nativebridge.AnvilLayouts;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.spatial.v2.SpatialV2Layouts;
import dev.itsuki.anvil.spatial.v2.SpatialV2Native;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;
import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.mixin.client.culling.FrustumAccessor;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import java.io.InputStream;
import java.lang.classfile.AccessFlags;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.client.renderer.Octree;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SectionGraphAndSpriteCullTest {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final int MIN_ADV_CULL_SEC_DIST = SectionPos.blockToSectionCoord(60);
    private static final double CEILED_SECTION_DIAGONAL = Math.ceil(Math.sqrt(3.0D) * 16.0D);

    private static final class SimRenderSection implements RotatingSectionStorage.Value {
        final int index;
        long sectionNode;
        AABB bb;
        final VisibilitySet visibilitySet = new VisibilitySet();
        boolean uncompiled;
        boolean opaque;

        SimRenderSection(int index, long sectionNode) {
            this.index = index;
            setSectionNode(sectionNode);
            this.visibilitySet.setAll(true);
        }

        @Override
        public void setSectionNode(long sectionNode) {
            this.sectionNode = sectionNode;
            int x = SectionPos.sectionToBlockCoord(SectionPos.x(sectionNode));
            int y = SectionPos.sectionToBlockCoord(SectionPos.y(sectionNode));
            int z = SectionPos.sectionToBlockCoord(SectionPos.z(sectionNode));
            this.bb = new AABB(x, y, z, x + 16, y + 16, z + 16);
        }

        @Override
        public long getSectionNode() {
            return this.sectionNode;
        }

        boolean facesCanSeeEachother(Direction d1, Direction d2) {
            if (this.uncompiled || this.opaque) {
                return false;
            }
            return this.visibilitySet.visibilityBetween(d1, d2);
        }

        long packVisibilityMask() {
            if (this.uncompiled || this.opaque) {
                return 0L;
            }
            long mask = 0L;
            for (int d1 = 0; d1 < 6; d1++) {
                for (int d2 = 0; d2 < 6; d2++) {
                    if (this.visibilitySet.visibilityBetween(DIRECTIONS[d1], DIRECTIONS[d2])) {
                        mask |= (1L << (d1 + d2 * 6));
                    }
                }
            }
            return mask;
        }
    }

    private enum RefAxisSorting {
        XYZ(4, 2, 1),
        XZY(4, 1, 2),
        YXZ(2, 4, 1),
        YZX(1, 4, 2),
        ZXY(2, 1, 4),
        ZYX(1, 2, 4);

        final int xShift;
        final int yShift;
        final int zShift;

        RefAxisSorting(int xShift, int yShift, int zShift) {
            this.xShift = xShift;
            this.yShift = yShift;
            this.zShift = zShift;
        }

        static RefAxisSorting getAxisSorting(int absXDiff, int absYDiff, int absZDiff) {
            if (absXDiff > absYDiff && absXDiff > absZDiff) {
                return absYDiff > absZDiff ? XYZ : XZY;
            } else if (absYDiff > absXDiff && absYDiff > absZDiff) {
                return absXDiff > absZDiff ? YXZ : YZX;
            } else {
                return absXDiff > absYDiff ? ZXY : ZYX;
            }
        }
    }

    private static final class RefOctree {
        private final Branch root;
        private final BlockPos cameraSectionCenter;

        RefOctree(SectionPos cameraSection, int renderDistance, int sectionsPerChunk, int minBlockY) {
            int diameter = renderDistance * 2 + 1;
            int boxSecs = Mth.smallestEncompassingPowerOfTwo(diameter);
            int distBlocks = renderDistance * 16;
            BlockPos origin = cameraSection.origin();
            this.cameraSectionCenter = cameraSection.center();
            int minX = origin.getX() - distBlocks;
            int maxX = minX + boxSecs * 16 - 1;
            int minY = boxSecs >= sectionsPerChunk ? minBlockY : origin.getY() - distBlocks;
            int maxY = minY + boxSecs * 16 - 1;
            int minZ = origin.getZ() - distBlocks;
            int maxZ = minZ + boxSecs * 16 - 1;
            this.root = new Branch(new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ));
        }

        boolean add(SimRenderSection section) {
            return this.root.add(section);
        }

        void visit(Frustum offsetFrustum, int closeDistance, IntArrayList visibleOut, IntArrayList nearbyOut) {
            this.root.visit(false, offsetFrustum, closeDistance, true, visibleOut, nearbyOut);
        }

        boolean isClose(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, int closeDistance) {
            int cx = this.cameraSectionCenter.getX();
            int cy = this.cameraSectionCenter.getY();
            int cz = this.cameraSectionCenter.getZ();
            return cx > minX - closeDistance
                && cx < maxX + closeDistance
                && cy > minY - closeDistance
                && cy < maxY + closeDistance
                && cz > minZ - closeDistance
                && cz < maxZ + closeDistance;
        }

        private final class Branch {
            final Object[] nodes = new Object[8];
            final BoundingBox bb;
            final int bbCenterX;
            final int bbCenterY;
            final int bbCenterZ;
            final RefAxisSorting sorting;
            final boolean camXNeg;
            final boolean camYNeg;
            final boolean camZNeg;

            Branch(BoundingBox bb) {
                this.bb = bb;
                this.bbCenterX = bb.minX() + bb.getXSpan() / 2;
                this.bbCenterY = bb.minY() + bb.getYSpan() / 2;
                this.bbCenterZ = bb.minZ() + bb.getZSpan() / 2;
                int dx = cameraSectionCenter.getX() - this.bbCenterX;
                int dy = cameraSectionCenter.getY() - this.bbCenterY;
                int dz = cameraSectionCenter.getZ() - this.bbCenterZ;
                this.sorting = RefAxisSorting.getAxisSorting(Math.abs(dx), Math.abs(dy), Math.abs(dz));
                this.camXNeg = dx < 0;
                this.camYNeg = dy < 0;
                this.camZNeg = dz < 0;
            }

            boolean add(SimRenderSection section) {
                long sn = section.getSectionNode();
                boolean sxNeg = SectionPos.sectionToBlockCoord(SectionPos.x(sn)) - this.bbCenterX < 0;
                boolean syNeg = SectionPos.sectionToBlockCoord(SectionPos.y(sn)) - this.bbCenterY < 0;
                boolean szNeg = SectionPos.sectionToBlockCoord(SectionPos.z(sn)) - this.bbCenterZ < 0;
                int idx = 0;
                if (sxNeg != this.camXNeg) {
                    idx += this.sorting.xShift;
                }
                if (syNeg != this.camYNeg) {
                    idx += this.sorting.yShift;
                }
                if (szNeg != this.camZNeg) {
                    idx += this.sorting.zShift;
                }
                if (this.bb.getXSpan() == 32) {
                    boolean existed = this.nodes[idx] != null;
                    this.nodes[idx] = section;
                    return !existed;
                }
                if (this.nodes[idx] != null) {
                    return ((Branch) this.nodes[idx]).add(section);
                }
                int cMinX = sxNeg ? this.bb.minX() : this.bbCenterX;
                int cMaxX = sxNeg ? this.bbCenterX - 1 : this.bb.maxX();
                int cMinY = syNeg ? this.bb.minY() : this.bbCenterY;
                int cMaxY = syNeg ? this.bbCenterY - 1 : this.bb.maxY();
                int cMinZ = szNeg ? this.bb.minZ() : this.bbCenterZ;
                int cMaxZ = szNeg ? this.bbCenterZ - 1 : this.bb.maxZ();
                Branch child = new Branch(new BoundingBox(cMinX, cMinY, cMinZ, cMaxX, cMaxY, cMaxZ));
                this.nodes[idx] = child;
                return child.add(section);
            }

            void visit(
                boolean skipFrustum,
                Frustum frustum,
                int closeDist,
                boolean isClose,
                IntArrayList visibleOut,
                IntArrayList nearbyOut
            ) {
                boolean vis = skipFrustum;
                if (!skipFrustum) {
                    int r = frustum.cubeInFrustum(this.bb);
                    skipFrustum = r == -2;
                    vis = r == -2 || r == -1;
                }
                if (!vis) {
                    return;
                }
                isClose = isClose && isClose(
                    this.bb.minX(),
                    this.bb.minY(),
                    this.bb.minZ(),
                    this.bb.maxX(),
                    this.bb.maxY(),
                    this.bb.maxZ(),
                    closeDist
                );
                for (Object child : this.nodes) {
                    if (child instanceof Branch b) {
                        b.visit(skipFrustum, frustum, closeDist, isClose, visibleOut, nearbyOut);
                    } else if (child instanceof SimRenderSection leaf) {
                        if (skipFrustum || frustum.isVisible(leaf.bb)) {
                            boolean leafClose = isClose && isClose(
                                leaf.bb.minX,
                                leaf.bb.minY,
                                leaf.bb.minZ,
                                leaf.bb.maxX,
                                leaf.bb.maxY,
                                leaf.bb.maxZ,
                                closeDist
                            );
                            visibleOut.add(leaf.index);
                            if (leafClose) {
                                nearbyOut.add(leaf.index);
                            }
                        }
                    }
                }
            }
        }
    }

    private static final class RefBfsNode {
        final SimRenderSection section;
        byte sourceDirections;
        byte directions;

        RefBfsNode(SimRenderSection section, Direction src) {
            this.section = section;
            if (src != null) {
                this.sourceDirections = (byte) (1 << src.ordinal());
            }
        }

        void setDirections(byte oldDirs, Direction dir) {
            this.directions = (byte) (this.directions | oldDirs | (1 << dir.ordinal()));
        }

        boolean hasDirection(Direction dir) {
            return (this.directions & (1 << dir.ordinal())) != 0;
        }

        void addSourceDirection(Direction dir) {
            this.sourceDirections = (byte) (this.sourceDirections | (1 << dir.ordinal()));
        }

        boolean hasSourceDirection(int ord) {
            return (this.sourceDirections & (1 << ord)) != 0;
        }

        boolean hasSourceDirections() {
            return this.sourceDirections != 0;
        }
    }

    private record RefTraversalResult(
        IntArrayList visibleIndices,
        IntArrayList nearbyIndices,
        IntOpenHashSet waitingIndices,
        IntOpenHashSet emptyUncompiledIndices
    ) {}

    private static RefTraversalResult runVanillaReference(
        RotatingSectionStorage<SimRenderSection> storage,
        int minBlockY,
        int maxBlockY,
        Vec3 camPos,
        BlockPos camBlockPos,
        boolean smartCull,
        LongOpenHashSet loadedChunks,
        LongOpenHashSet emptySections,
        Frustum rawFrustum
    ) {
        int viewDistance = storage.radius();
        RefBfsNode[] nodeMap = new RefBfsNode[storage.size()];
        RefOctree octree = new RefOctree(storage.centerSectionPos(), viewDistance, storage.height(), minBlockY);
        IntOpenHashSet waiting = new IntOpenHashSet();
        IntOpenHashSet emptyUncompiled = new IntOpenHashSet();
        boolean[] promotedEmpty = new boolean[storage.size()];

        Queue<RefBfsNode> queue = new ArrayDeque<>();
        long initCamSecNode = SectionPos.asLong(camBlockPos);
        int initCamSecY = SectionPos.y(initCamSecNode);
        SimRenderSection camSection = storage.getValue(initCamSecNode);
        if (camSection == null) {
            boolean below = initCamSecY < storage.minY();
            int secY = below ? storage.minY() : storage.maxY();
            List<RefBfsNode> toAdd = new ArrayList<>();
            int camSecX = SectionPos.x(initCamSecNode);
            int camSecZ = SectionPos.z(initCamSecNode);
            for (int dx = -viewDistance; dx <= viewDistance; dx++) {
                for (int dz = -viewDistance; dz <= viewDistance; dz++) {
                    SimRenderSection at = storage.getValue(SectionPos.asLong(dx + camSecX, secY, dz + camSecZ));
                    if (at != null && ChunkTrackingView.isInViewDistance(
                        camSecX,
                        camSecZ,
                        viewDistance,
                        SectionPos.x(at.getSectionNode()),
                        SectionPos.z(at.getSectionNode())
                    )) {
                        Direction srcDir = below ? Direction.UP : Direction.DOWN;
                        RefBfsNode n = new RefBfsNode(at, srcDir);
                        n.setDirections(n.directions, srcDir);
                        if (dx > 0) {
                            n.setDirections(n.directions, Direction.EAST);
                        } else if (dx < 0) {
                            n.setDirections(n.directions, Direction.WEST);
                        }
                        if (dz > 0) {
                            n.setDirections(n.directions, Direction.SOUTH);
                        } else if (dz < 0) {
                            n.setDirections(n.directions, Direction.NORTH);
                        }
                        toAdd.add(n);
                    }
                }
            }
            toAdd.sort(Comparator.comparingDouble(c -> camBlockPos.distSqr(SectionPos.of(c.section.getSectionNode()).center())));
            queue.addAll(toAdd);
        } else {
            queue.add(new RefBfsNode(camSection, null));
        }

        for (RefBfsNode n : queue) {
            nodeMap[n.section.index] = n;
        }

        SectionPos camSecPos = SectionPos.of(camPos);
        long camSecNode = camSecPos.asLong();
        BlockPos camSecCenter = camSecPos.center();

        while (!queue.isEmpty()) {
            RefBfsNode node = queue.poll();
            SimRenderSection cur = node.section;
            long secNode = cur.getSectionNode();
            long chunkNode = ChunkPos.fromSectionNode(secNode);
            if (!loadedChunks.contains(chunkNode)) {
                waiting.add(cur.index);
                continue;
            }
            if (!emptySections.contains(secNode)) {
                octree.add(cur);
            } else if (cur.uncompiled && !promotedEmpty[cur.index]) {
                emptyUncompiled.add(cur.index);
                promotedEmpty[cur.index] = true;
            }

            boolean distant = Math.abs(SectionPos.x(secNode) - camSecPos.x()) > MIN_ADV_CULL_SEC_DIST
                || Math.abs(SectionPos.y(secNode) - camSecPos.y()) > MIN_ADV_CULL_SEC_DIST
                || Math.abs(SectionPos.z(secNode) - camSecPos.z()) > MIN_ADV_CULL_SEC_DIST;

            for (Direction dir : DIRECTIONS) {
                long relNode = SectionPos.offset(secNode, dir);
                if (!ChunkTrackingView.isInViewDistance(
                    SectionPos.x(camSecNode),
                    SectionPos.z(camSecNode),
                    viewDistance,
                    SectionPos.x(relNode),
                    SectionPos.z(relNode)
                )) {
                    continue;
                }
                if (Mth.abs(SectionPos.y(camSecNode) - SectionPos.y(relNode)) > viewDistance) {
                    continue;
                }
                SimRenderSection neighbor = storage.getValue(relNode);
                if (neighbor == null || (smartCull && node.hasDirection(dir.getOpposite()))) {
                    continue;
                }

                if (smartCull && node.hasSourceDirections()) {
                    boolean vis = false;
                    for (int i = 0; i < DIRECTIONS.length; i++) {
                        boolean canSee = promotedEmpty[cur.index] || cur.facesCanSeeEachother(DIRECTIONS[i].getOpposite(), dir);
                        if (node.hasSourceDirection(i) && canSee) {
                            vis = true;
                            break;
                        }
                    }
                    if (!vis) {
                        continue;
                    }
                }

                if (smartCull && distant) {
                    int ox = SectionPos.sectionToBlockCoord(SectionPos.x(secNode));
                    int oy = SectionPos.sectionToBlockCoord(SectionPos.y(secNode));
                    int oz = SectionPos.sectionToBlockCoord(SectionPos.z(secNode));
                    boolean maxX = dir.getAxis() == Direction.Axis.X ? camSecCenter.getX() > ox : camSecCenter.getX() < ox;
                    boolean maxY = dir.getAxis() == Direction.Axis.Y ? camSecCenter.getY() > oy : camSecCenter.getY() < oy;
                    boolean maxZ = dir.getAxis() == Direction.Axis.Z ? camSecCenter.getZ() > oz : camSecCenter.getZ() < oz;
                    Vector3d checkPos = new Vector3d(ox + (maxX ? 16 : 0), oy + (maxY ? 16 : 0), oz + (maxZ ? 16 : 0));
                    Vector3d step = new Vector3d(camPos.x, camPos.y, camPos.z).sub(checkPos).normalize().mul(CEILED_SECTION_DIAGONAL);
                    boolean vis = true;
                    while (checkPos.distanceSquared(camPos.x, camPos.y, camPos.z) > 3600.0D) {
                        checkPos.add(step);
                        if (checkPos.y > maxBlockY || checkPos.y < minBlockY) {
                            break;
                        }
                        SimRenderSection cs = storage.getValueAt(BlockPos.containing(checkPos.x, checkPos.y, checkPos.z));
                        if (cs == null || nodeMap[cs.index] == null) {
                            vis = false;
                            break;
                        }
                    }
                    if (!vis) {
                        continue;
                    }
                }

                RefBfsNode existing = nodeMap[neighbor.index];
                if (existing != null) {
                    existing.addSourceDirection(dir);
                } else {
                    RefBfsNode next = new RefBfsNode(neighbor, dir);
                    next.setDirections(node.directions, dir);
                    queue.add(next);
                    nodeMap[neighbor.index] = next;
                }
            }
        }

        Frustum offsetFrustum = new Frustum(rawFrustum).offsetToFullyIncludeCameraCube(8);
        IntArrayList visList = new IntArrayList();
        IntArrayList nearList = new IntArrayList();
        octree.visit(offsetFrustum, 32, visList, nearList);
        return new RefTraversalResult(visList, nearList, waiting, emptyUncompiled);
    }

    private static IntArrayList sliceToList(int[] arr, int count) {
        IntArrayList list = new IntArrayList(count);
        for (int i = 0; i < count; i++) {
            list.add(arr[i]);
        }
        return list;
    }

    private static IntOpenHashSet sliceToSet(int[] arr, int count) {
        IntOpenHashSet set = new IntOpenHashSet(count);
        for (int i = 0; i < count; i++) {
            set.add(arr[i]);
        }
        return set;
    }

    @Test
    void zeroDiffSectionGraphAndOctreeParityAcrossCavesWallsHighAltitudeNegativeYAndRotatedFrustums(@TempDir Path tempDir) {
        NativeLoadResult loaded = NativeLoader.load(tempDir, SectionGraphAndSpriteCullTest.class.getClassLoader());
        assertTrue(loaded.available(), loaded::reason);

        CullingNative bindings = CullingNative.bind(loaded.lookup());
        SpatialV2Native simdCtl = SpatialV2Native.bind(loaded.lookup());
        assertEquals(AnvilLayouts.ANVIL_ABI_VERSION, bindings.abiVersion());
        assertTrue(bindings.sectionGraphScratchBytesRaw(64) >= 16384);

        Random rng = new Random(0x2604_A071_0CC1_9922L);
        double[][] cameraScenarios = new double[][] {
            { 8.5D, 66.0D, 8.5D, 5.0D },
            { -23.25D, -42.3D, 41.75D, 6.0D },
            { 14.2D, 356.7D, -19.8D, 5.0D },
            { -5.6D, -92.4D, 11.1D, 5.0D },
            { 104.5D, 72.25D, -88.5D, 8.0D }
        };

        try (AnvilSectionGraphBuffer buf = new AnvilSectionGraphBuffer()) {
            for (int sIdx = 0; sIdx < cameraScenarios.length; sIdx++) {
                double camX = cameraScenarios[sIdx][0];
                double camY = cameraScenarios[sIdx][1];
                double camZ = cameraScenarios[sIdx][2];
                int viewDistance = (int) cameraScenarios[sIdx][3];
                int minSecY = -4;
                int maxSecY = 19;
                int minBlockY = -64;
                int maxBlockY = 320;

                Vec3 camPos = new Vec3(camX, camY, camZ);
                BlockPos camBlockPos = BlockPos.containing(camPos);
                SectionPos centerPos = SectionPos.of(camPos);

                SimRenderSection[] indexed = new SimRenderSection[(viewDistance * 2 + 1) * (viewDistance * 2 + 1) * (maxSecY - minSecY + 1)];
                RotatingSectionStorage<SimRenderSection> storage = new RotatingSectionStorage<>(
                    viewDistance,
                    minSecY,
                    maxSecY,
                    (idx, secNode) -> {
                        SimRenderSection s = new SimRenderSection(idx, secNode);
                        indexed[idx] = s;
                        return s;
                    }
                );
                storage.repositionCenter(centerPos);

                LongOpenHashSet loadedChunks = new LongOpenHashSet();
                LongOpenHashSet emptySections = new LongOpenHashSet();

                for (int cx = centerPos.x() - viewDistance; cx <= centerPos.x() + viewDistance; cx++) {
                    for (int cz = centerPos.z() - viewDistance; cz <= centerPos.z() + viewDistance; cz++) {
                        boolean borderUnloaded = (Math.abs(cx - centerPos.x()) == viewDistance && ((cx + cz) & 1) == 0);
                        if (!borderUnloaded) {
                            loadedChunks.add(ChunkPos.fromSectionNode(SectionPos.asLong(cx, 0, cz)));
                        }
                    }
                }

                for (SimRenderSection sec : indexed) {
                    long sn = sec.getSectionNode();
                    int sx = SectionPos.x(sn);
                    int sy = SectionPos.y(sn);
                    int sz = SectionPos.z(sn);

                    if (sz == centerPos.z() + 2 && Math.abs(sx - centerPos.x()) <= 2 && sy >= minSecY + 2 && sy <= maxSecY - 2) {
                        sec.opaque = true;
                    } else if (((sx * 31 + sy * 17 + sz * 13) & 7) == 0) {
                        sec.visibilitySet.setAll(false);
                        sec.visibilitySet.set(Direction.NORTH, Direction.SOUTH, true);
                        sec.visibilitySet.set(Direction.UP, Direction.NORTH, true);
                    } else if (((sx * 7 + sy * 11 + sz * 19) & 7) == 1) {
                        emptySections.add(sn);
                        if (((sx + sy + sz) & 1) == 0) {
                            sec.uncompiled = true;
                        }
                    } else if (((sx * 5 + sy * 3 + sz * 23) & 15) == 2 && ! snEquals(sn, SectionPos.asLong(camBlockPos))) {
                        sec.uncompiled = true;
                    }
                }

                int totalSections = indexed.length;
                buf.ensureCapacity(totalSections);
                long[] stateArr = buf.heapSectionStates();
                for (int i = 0; i < totalSections; i++) {
                    SimRenderSection sec = indexed[i];
                    long sn = sec.getSectionNode();
                    long flags = CullingLayouts.ANVIL_SEC_FLAG_VALID;
                    long visMask;
                    if (loadedChunks.contains(ChunkPos.fromSectionNode(sn))) {
                        flags |= CullingLayouts.ANVIL_SEC_FLAG_CHUNK_LOADED;
                    }
                    boolean isEmptySec = emptySections.contains(sn);
                    if (isEmptySec) {
                        flags |= CullingLayouts.ANVIL_SEC_FLAG_EMPTY;
                        if (sec.uncompiled) {
                            flags |= CullingLayouts.ANVIL_SEC_FLAG_UNCOMPILED;
                            visMask = CullingLayouts.ANVIL_SEC_VIS_MASK_ALL;
                        } else {
                            visMask = sec.packVisibilityMask();
                        }
                    } else if (sec.uncompiled) {
                        flags |= CullingLayouts.ANVIL_SEC_FLAG_UNCOMPILED;
                        visMask = 0L;
                    } else {
                        visMask = sec.packVisibilityMask();
                    }
                    stateArr[i] = (visMask & CullingLayouts.ANVIL_SEC_VIS_MASK_ALL) | flags;
                }
                buf.flushSectionStates(totalSections);

                for (int fIdx = 0; fIdx < 3; fIdx++) {
                    float yaw = (float) ((rng.nextDouble() - 0.5D) * Math.PI * 2.0D);
                    float pitch = (float) ((rng.nextDouble() - 0.5D) * Math.PI * 0.85D);
                    float fov = (float) Math.toRadians(50.0D + rng.nextDouble() * 50.0D);
                    Matrix4f modelView = new Matrix4f().rotationXYZ(pitch, yaw, 0.0F);
                    Matrix4f proj = new Matrix4f().perspective(fov, 16.0F / 9.0F, 0.05F, 512.0F);
                    Frustum frustum = new Frustum(modelView, proj);
                    frustum.prepare(camX, camY, camZ);
                    Matrix4f combined = new Matrix4f(proj).mul(modelView);
                    Vector4f viewVec = combined.transformTranspose(new Vector4f(0.0F, 0.0F, 1.0F, 0.0F));

                    for (boolean smartCull : new boolean[] { true, false }) {
                        RefTraversalResult expected = runVanillaReference(
                            storage,
                            minBlockY,
                            maxBlockY,
                            camPos,
                            camBlockPos,
                            smartCull,
                            loadedChunks,
                            emptySections,
                            frustum
                        );

                        try {
                            for (int simdMode : new int[] {
                                SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO,
                                SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_FORCE_BASELINE
                            }) {
                                assertEquals(AnvilLayouts.ANVIL_OK, simdCtl.setSimdOverrideRaw(simdMode));
                                buf.writeConfig(
                                    camX,
                                    camY,
                                    camZ,
                                    frustum.getCamX(),
                                    frustum.getCamY(),
                                    frustum.getCamZ(),
                                    camBlockPos.getX(),
                                    camBlockPos.getY(),
                                    camBlockPos.getZ(),
                                    centerPos.x(),
                                    centerPos.z(),
                                    minSecY,
                                    maxSecY,
                                    viewDistance,
                                    minBlockY,
                                    maxBlockY,
                                    smartCull,
                                    CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE,
                                    viewVec,
                                    combined
                                );

                                int rc = bindings.traverseSectionGraphRaw(
                                    buf.configSegment(),
                                    buf.sectionStatesSegment(),
                                    totalSections,
                                    buf.scratchSegment(),
                                    buf.scratchByteCapacity(),
                                    buf.outVisibleSegment(),
                                    buf.outNearbySegment(),
                                    buf.outWaitingSegment(),
                                    buf.outEmptyUncompiledSegment(),
                                    buf.sectionCapacity(),
                                    buf.countsSegment(),
                                    buf.statsSegment()
                                );
                                assertEquals(AnvilLayouts.ANVIL_OK, rc);
                                buf.pullOutputs();

                                assertEquals(
                                    expected.visibleIndices(),
                                    sliceToList(buf.heapVisible(), buf.visibleCount()),
                                    "Visible section order mismatch scenario=" + sIdx + " frustum=" + fIdx + " smart=" + smartCull + " simd=" + simdMode
                                );
                                assertEquals(
                                    expected.nearbyIndices(),
                                    sliceToList(buf.heapNearby(), buf.nearbyCount()),
                                    "Nearby section order mismatch scenario=" + sIdx + " frustum=" + fIdx + " smart=" + smartCull + " simd=" + simdMode
                                );
                                assertEquals(
                                    expected.waitingIndices(),
                                    sliceToSet(buf.heapWaiting(), buf.waitingChunkCount())
                                );
                                assertEquals(
                                    expected.emptyUncompiledIndices(),
                                    sliceToSet(buf.heapEmptyUncompiled(), buf.emptyUncompiledCount())
                                );

                                SectionGraphStatsSnapshot stats = CullingNative.readSectionGraphStats(buf.statsSegment());
                                assertEquals(1L, stats.traversalsExecuted());
                                assertEquals(expected.visibleIndices().size(), stats.visibleSectionsEmitted());
                                assertEquals(expected.nearbyIndices().size(), stats.nearbySectionsEmitted());
                                assertTrue(stats.bfsNodesPopped() > 0L);
                            }
                        } finally {
                            simdCtl.setSimdOverrideRaw(SpatialV2Layouts.ANVIL_SIMD_OVERRIDE_AUTO);
                        }
                    }

                    RefTraversalResult expectedNoSmart = runVanillaReference(
                        storage,
                        minBlockY,
                        maxBlockY,
                        camPos,
                        camBlockPos,
                        false,
                        loadedChunks,
                        emptySections,
                        frustum
                    );
                    buf.writeConfig(
                        camX,
                        camY,
                        camZ,
                        frustum.getCamX(),
                        frustum.getCamY(),
                        frustum.getCamZ(),
                        camBlockPos.getX(),
                        camBlockPos.getY(),
                        camBlockPos.getZ(),
                        centerPos.x(),
                        centerPos.z(),
                        minSecY,
                        maxSecY,
                        viewDistance,
                        minBlockY,
                        maxBlockY,
                        true,
                        CullingLayouts.ANVIL_OCCLUSION_FAULT_DISABLE_SMART_CULL,
                        viewVec,
                        combined
                    );
                    assertEquals(AnvilLayouts.ANVIL_OK, bindings.traverseSectionGraphRaw(
                        buf.configSegment(),
                        buf.sectionStatesSegment(),
                        totalSections,
                        buf.scratchSegment(),
                        buf.scratchByteCapacity(),
                        buf.outVisibleSegment(),
                        buf.outNearbySegment(),
                        buf.outWaitingSegment(),
                        buf.outEmptyUncompiledSegment(),
                        buf.sectionCapacity(),
                        buf.countsSegment(),
                        buf.statsSegment()
                    ));
                    buf.pullOutputs();
                    assertEquals(expectedNoSmart.visibleIndices(), sliceToList(buf.heapVisible(), buf.visibleCount()));

                    buf.writeConfig(
                        camX,
                        camY,
                        camZ,
                        frustum.getCamX(),
                        frustum.getCamY(),
                        frustum.getCamZ(),
                        camBlockPos.getX(),
                        camBlockPos.getY(),
                        camBlockPos.getZ(),
                        centerPos.x(),
                        centerPos.z(),
                        minSecY,
                        maxSecY,
                        viewDistance,
                        minBlockY,
                        maxBlockY,
                        true,
                        CullingLayouts.ANVIL_OCCLUSION_FAULT_CULL_ALL_SECTIONS,
                        viewVec,
                        combined
                    );
                    assertEquals(AnvilLayouts.ANVIL_OK, bindings.traverseSectionGraphRaw(
                        buf.configSegment(),
                        buf.sectionStatesSegment(),
                        totalSections,
                        buf.scratchSegment(),
                        buf.scratchByteCapacity(),
                        buf.outVisibleSegment(),
                        buf.outNearbySegment(),
                        buf.outWaitingSegment(),
                        buf.outEmptyUncompiledSegment(),
                        buf.sectionCapacity(),
                        buf.countsSegment(),
                        buf.statsSegment()
                    ));
                    buf.pullOutputs();
                    assertEquals(0, buf.visibleCount());
                    assertEquals(0, buf.nearbyCount());
                }
            }
        }
    }

    private static boolean snEquals(long a, long b) {
        return a == b;
    }

    private static BakedQuad makeQuad(float u0, float v0, float u1, float v1, boolean withMaterial) {
        Vector3f p0 = new Vector3f(0.0F, 0.0F, 0.0F);
        Vector3f p1 = new Vector3f(1.0F, 0.0F, 0.0F);
        Vector3f p2 = new Vector3f(1.0F, 1.0F, 0.0F);
        Vector3f p3 = new Vector3f(0.0F, 1.0F, 0.0F);
        BakedQuad.MaterialInfo mat = withMaterial
            ? new BakedQuad.MaterialInfo(
                null,
                ChunkSectionLayer.CUTOUT,
                RenderTypes.lines(),
                RenderTypes.lines(),
                RenderTypes.lines(),
                -1,
                null,
                0
            )
            : null;
        return new BakedQuad(
            p0,
            p1,
            p2,
            p3,
            UVPair.pack(u0, v0),
            UVPair.pack(u1, v0),
            UVPair.pack(u1, v1),
            UVPair.pack(u0, v1),
            Direction.UP,
            mat
        );
    }

    @Test
    void animatedSpriteBakedQuadTrailerScanSkipOffscreenRevealFlushAndRenderThreadTouchOptOut() {
        float[] u0 = new float[] { 0.125F, 0.375F, 0.625F };
        float[] u1 = new float[] { 0.1875F, 0.4375F, 0.6875F };
        float[] v0 = new float[] { 0.25F, 0.50F, 0.75F };
        float[] v1 = new float[] { 0.3125F, 0.5625F, 0.8125F };

        AnvilAnimatedSpriteTracker.AtlasUvTable table = AnvilAnimatedSpriteTracker.AtlasUvTable.build(u0, u1, v0, v1);
        assertEquals(3, table.spriteCount());
        assertEquals(1, table.wordCount());
        assertEquals(0, table.findSpriteAt(0.15F, 0.28F));
        assertEquals(1, table.findSpriteAt(0.40F, 0.53F));
        assertEquals(2, table.findSpriteAt(0.65F, 0.78F));
        assertEquals(-1, table.findSpriteAt(0.05F, 0.05F));

        try (ByteBufferBuilder solidRaw = new ByteBufferBuilder(4096);
             ByteBufferBuilder cutoutRaw = new ByteBufferBuilder(4096);
             ByteBufferBuilder transRaw = new ByteBufferBuilder(4096)) {
            SectionBufferBuilder solidBuilder = new SectionBufferBuilder(solidRaw, PrimitiveTopology.QUADS, ChunkSectionLayer.SOLID);
            QuadInstance qi = new QuadInstance();
            qi.setColor(-1);
            qi.setLightCoords(0x00F000F0);
            solidBuilder.addQuad(1.0F, 2.0F, 3.0F, makeQuad(0.01F, 0.01F, 0.05F, 0.05F, true), qi);
            MeshData solidOnlyStatic = solidBuilder.build();
            assertNotNull(solidOnlyStatic);
            try {
                assertNull(table.scanMeshBakedQuadTrailers(Map.of(ChunkSectionLayer.SOLID, solidOnlyStatic)));
            } finally {
                solidOnlyStatic.close();
            }

            SectionBufferBuilder cutoutBuilder = new SectionBufferBuilder(cutoutRaw, PrimitiveTopology.QUADS, ChunkSectionLayer.CUTOUT);
            cutoutBuilder.addQuad(2.0F, 3.0F, 4.0F, makeQuad(0.38F, 0.51F, 0.43F, 0.55F, true), qi);
            cutoutBuilder.addQuad(3.0F, 3.0F, 4.0F, makeQuad(0.38F, 0.51F, 0.43F, 0.55F, true), qi);
            MeshData cutoutFire = cutoutBuilder.build();
            assertNotNull(cutoutFire);

            SectionBufferBuilder transBuilder = new SectionBufferBuilder(transRaw, PrimitiveTopology.QUADS, ChunkSectionLayer.TRANSLUCENT);
            transBuilder.addFluidQuad(4.0F, 1.0F, 2.0F, makeQuad(0.13F, 0.26F, 0.18F, 0.30F, false), -1, 255, 0x00F000F0);
            MeshData transWater = transBuilder.build();
            assertNotNull(transWater);

            try {
                Map<ChunkSectionLayer, MeshData> layers = new EnumMap<>(ChunkSectionLayer.class);
                layers.put(ChunkSectionLayer.CUTOUT, cutoutFire);
                layers.put(ChunkSectionLayer.TRANSLUCENT, transWater);
                long[] words = table.scanMeshBakedQuadTrailers(layers);
                assertNotNull(words);
                assertEquals((1L << 0) | (1L << 1), words[0]);
            } finally {
                cutoutFire.close();
                transWater.close();
            }
        }

        AnvilAnimatedSpriteTracker.CycleState cycle = new AnvilAnimatedSpriteTracker.CycleState(3);
        int[] vanillaFrame = new int[] { 0, 0, 0 };
        int[] vanillaSub = new int[] { 0, 0, 0 };
        int[] uploadedFrame = new int[] { 0, 0, 0 };
        int[] uploadedSub = new int[] { 0, 0, 0 };
        int[] frameTime = new int[] { 2, 3, 4 };
        int[] frameCount = new int[] { 4, 3, 5 };
        boolean[] interpolate = new boolean[] { false, false, true };

        boolean[] needsDraw = new boolean[3];
        boolean[] drawOut = new boolean[3];
        long[] onlySprite0Visible = new long[] { 1L << 0 };
        int skippedDraws = 0;

        for (int tick = 0; tick < 20; tick++) {
            for (int id = 0; id < 3; id++) {
                vanillaSub[id]++;
                boolean dirty = false;
                if (vanillaSub[id] >= frameTime[id]) {
                    vanillaFrame[id] = (vanillaFrame[id] + 1) % frameCount[id];
                    vanillaSub[id] = 0;
                    dirty = true;
                }
                needsDraw[id] = interpolate[id] || dirty;
            }
            boolean anyDraw = cycle.stepTick(needsDraw, onlySprite0Visible, drawOut);
            if (needsDraw[0]) {
                assertTrue(anyDraw);
                assertTrue(drawOut[0]);
            }
            assertFalse(drawOut[1]);
            assertFalse(drawOut[2]);
            for (int id = 0; id < 3; id++) {
                if (drawOut[id]) {
                    uploadedFrame[id] = vanillaFrame[id];
                    uploadedSub[id] = vanillaSub[id];
                } else if (needsDraw[id]) {
                    skippedDraws++;
                }
            }
        }

        assertTrue(skippedDraws >= 20);
        assertEquals(vanillaFrame[0], uploadedFrame[0]);
        assertEquals(vanillaSub[0], uploadedSub[0]);
        assertTrue(cycle.hasAnyStale());

        long[] allVisible = new long[] { (1L << 0) | (1L << 1) | (1L << 2) };
        boolean[] flushOut = new boolean[3];
        assertTrue(cycle.collectNewlyVisibleStale(allVisible, flushOut));
        assertFalse(flushOut[0]);
        assertTrue(flushOut[1]);
        assertTrue(flushOut[2]);
        for (int id = 0; id < 3; id++) {
            if (flushOut[id]) {
                uploadedFrame[id] = vanillaFrame[id];
                uploadedSub[id] = vanillaSub[id];
            }
        }
        assertEquals(vanillaFrame[1], uploadedFrame[1]);
        assertEquals(vanillaFrame[2], uploadedFrame[2]);
        assertEquals(vanillaSub[2], uploadedSub[2]);
        assertFalse(cycle.hasAnyStale());

        cycle.markRenderThreadTouch(1);
        assertTrue(cycle.isRenderThreadTouched(1));
        assertTrue(cycle.stepTick(new boolean[] { false, true, false }, new long[] { 0L }, drawOut));
        assertTrue(drawOut[1]);
        assertTrue(cycle.stepTick(new boolean[] { false, true, false }, new long[] { 0L }, drawOut));
        assertTrue(drawOut[1]);
        assertFalse(cycle.stepTick(new boolean[] { false, true, false }, new long[] { 0L }, drawOut));
        assertFalse(drawOut[1]);
    }

    @Test
    void sectionGraphBridgeSyncsVanillaAfterResetAndYieldsUpdateDuringMultiFrameFallback() {
        try (AnvilSectionGraphBridge bridge = new AnvilSectionGraphBridge()) {
            bridge.resetForViewAreaState(true, true);
            assertFalse(bridge.isManagingNativeGraph());
            assertTrue(
                bridge.consumeVanillaGraphSync(),
                "Expected post-waitAndReset fallback before any native traversal to sync Vanilla graph once"
            );
            assertFalse(bridge.consumeVanillaGraphSync());

            CameraRenderState originCam = new CameraRenderState();
            originCam.pos = new Vec3(8.0D, 70.0D, 8.0D);
            originCam.blockPos = new BlockPos(8, 70, 8);
            originCam.smartCull = true;

            assertTrue(
                bridge.beginUpdateForGrid(600, 2, 24, -4, 19, SectionPos.of(0, 4, 0), originCam, true),
                "Expected valid origin camera and matching center section to stay on native update path"
            );
            assertTrue(bridge.isVanillaGraphSyncNeeded());

            CameraRenderState farCam = new CameraRenderState();
            farCam.pos = new Vec3(60_000_008.0D, 70.0D, 8.0D);
            farCam.blockPos = new BlockPos(60_000_008, 70, 8);
            farCam.smartCull = true;

            assertFalse(
                bridge.beginUpdateForGrid(600, 2, 24, -4, 19, SectionPos.of(3_750_000, 4, 0), farCam, true),
                "Expected far camera >= 6.0e7 to decline native update cancellation so Vanilla update runs"
            );
            assertTrue(bridge.isVanillaGraphSyncNeeded());
            assertTrue(bridge.consumeVanillaGraphSync());
            assertFalse(bridge.isVanillaGraphSyncNeeded());

            assertFalse(
                bridge.beginUpdateForGrid(600, 2, 24, -4, 19, SectionPos.of(3_750_000, 4, 0), farCam, true),
                "Expected subsequent fallback frames to keep letting Vanilla update drain propagation queues"
            );
            assertFalse(bridge.isVanillaGraphSyncNeeded());
            assertFalse(bridge.consumeVanillaGraphSync());
        }
    }

    @Test
    void spriteTrackerAndClientHelpersYieldOnSodiumDynamicFpsAndFastQuitConflicts() {
        for (String chunkConflictMod : Set.of("sodium", "embeddium")) {
            ModuleRegistry conflictReg = new ModuleRegistry();
            conflictReg.evaluateEarly(chunkConflictMod::equals, key -> null);
            conflictReg.activateRuntime(true, "loaded", true);
            assertFalse(
                AnvilAnimatedSpriteTracker.isBlocksSpriteCullingActive(conflictReg),
                "Expected AOVT block sprite culling to yield when CHUNK_RENDER yields to " + chunkConflictMod
            );
        }

        ModuleRegistry fallbackChunkReg = new ModuleRegistry();
        fallbackChunkReg.evaluateEarly(id -> false, key -> null);
        fallbackChunkReg.activateRuntime(true, "loaded", true);
        fallbackChunkReg.setModuleDispatchFallbackOverride(AnvilModuleId.CHUNK_RENDER, true);
        assertTrue(AnvilAnimatedSpriteTracker.isBlocksSpriteCullingActive(fallbackChunkReg));

        ModuleRegistry disabledChunkReg = new ModuleRegistry();
        disabledChunkReg.evaluateEarly(id -> false, key -> "anvil.module.chunk_render".equals(key) ? "false" : null);
        disabledChunkReg.activateRuntime(true, "loaded", true);
        assertTrue(AnvilAnimatedSpriteTracker.isBlocksSpriteCullingActive(disabledChunkReg));

        assertTrue(AnvilDynamicFpsController.shouldYieldToLoadedMod("dynamic_fps"::equals));
        assertFalse(AnvilDynamicFpsController.shouldYieldToLoadedMod(id -> false));
        assertTrue(AnvilFastQuitManager.shouldYieldToLoadedMod("fastquit"::equals));
        assertFalse(AnvilFastQuitManager.shouldYieldToLoadedMod(id -> false));
    }

    private static final class TestAccessorFrustum extends Frustum implements FrustumAccessor {
        private final Matrix4f capturedMatrix;
        private final Vector4f capturedViewVec;

        TestAccessorFrustum(Matrix4f modelView, Matrix4f projection) {
            super(modelView, projection);
            this.capturedMatrix = projection.mul(modelView, new Matrix4f());
            this.capturedViewVec = this.capturedMatrix.transformTranspose(new Vector4f(0.0F, 0.0F, 1.0F, 0.0F));
        }

        @Override
        public Matrix4f anvil$getMatrix() {
            return this.capturedMatrix;
        }

        @Override
        public Vector4f anvil$getViewVector() {
            return this.capturedViewVec;
        }
    }

    public static final class MixinShadowBridge {
        private static final IdentityHashMap<Object, HarnessBinding> BINDINGS = new IdentityHashMap<>();
        private static final IdentityHashMap<Object, Boolean> CANCELLED = new IdentityHashMap<>();
        private static final IdentityHashMap<Object, Object> RETURN_VALUES = new IdentityHashMap<>();

        private MixinShadowBridge() {}

        static synchronized void register(Object mixinInstance, HarnessBinding binding) {
            BINDINGS.put(mixinInstance, binding);
        }

        static synchronized void unregister(Object mixinInstance) {
            BINDINGS.remove(mixinInstance);
        }

        public static synchronized void markCancelled(Object callback) {
            CANCELLED.put(callback, Boolean.TRUE);
        }

        public static synchronized void recordReturnValue(Object callback, Object value) {
            CANCELLED.put(callback, Boolean.TRUE);
            RETURN_VALUES.put(callback, value);
        }

        static synchronized boolean consumeCancelled(Object callback) {
            return Boolean.TRUE.equals(CANCELLED.remove(callback));
        }

        static synchronized Object consumeReturnValue(Object callback) {
            return RETURN_VALUES.remove(callback);
        }

        private static synchronized HarnessBinding lookup(Object mixinInstance) {
            HarnessBinding binding = BINDINGS.get(mixinInstance);
            if (binding == null) {
                throw new IllegalStateException("Unregistered SectionOcclusionGraphMixin test instance");
            }
            return binding;
        }

        public static void scheduleFullUpdate(Object self, CameraRenderState camera) {
            lookup(self).onScheduleFullUpdate(camera);
        }

        public static void invalidateIfNeeded(Object self, CameraRenderState camera, int fov) {
            lookup(self).onInvalidateIfNeeded(camera, fov);
        }

        public static void updateEmptySections(Object self, LongOpenHashSet added, LongOpenHashSet removed) {
            lookup(self).onUpdateEmptySections(added, removed);
        }

        public static void updateLoadedChunks(Object self, LongOpenHashSet added, LongOpenHashSet removed) {
            lookup(self).onUpdateLoadedChunks(added, removed);
        }

        public static void addSectionsInFrustum(
            Object self,
            Frustum frustum,
            List<SectionRenderDispatcher.RenderSection> visible,
            List<SectionRenderDispatcher.RenderSection> nearby
        ) {
            lookup(self).onAddSectionsInFrustum(frustum, visible, nearby);
        }
    }

    private static final class HarnessBinding implements AutoCloseable {
        private static final String MIXIN_BINARY_NAME = "dev.itsuki.anvil.mixin.client.culling.SectionOcclusionGraphMixin";
        private static final String CI_NAME = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo";
        private static final String CIR_NAME = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable";

        private final Object mixinInstance;
        private final Class<?> ciClass;
        private final Class<?> cirClass;
        private final SectionOcclusionGraph vanillaGraph;
        private final AtomicInteger syncRebuilds = new AtomicInteger();

        private final Field mixinNeedsFullUpdate;
        private final Field mixinFullUpdateTask;
        private final Field mixinViewArea;
        private final Field mixinNeedsFrustumUpdate;
        private final Field mixinEmptySections;
        private final Field mixinLoadedChunks;
        private final Field mixinBridgeField;

        private final Field vanillaNeedsFullUpdate;
        private final Field vanillaEmptySections;
        private final Field vanillaLoadedChunks;
        private final Method vanillaFullUpdateLambda;

        private final Method onWaitAndReset;
        private final Method onInvalidate;
        private final Method onExpectedChunks;
        private final Method onConsumeFrustumUpdate;
        private final Method onSchedulePropagationFrom;
        private final Method onUpdate;
        private final Method onAddSections;
        private final Method onEnsureDebugNode;
        private final Method onEnsureDebugOctree;
        private final Method onCaptureFrustum;
        private final Method onKillFrustum;

        HarnessBinding(SectionOcclusionGraph vanillaGraph) throws Exception {
            this.vanillaGraph = vanillaGraph;
            MixinClasses loaded = loadConcreteMixinClasses();
            Class<?> mixinClass = loaded.mixinClass();
            this.ciClass = loaded.ciClass();
            this.cirClass = loaded.cirClass();
            this.mixinInstance = mixinClass.getDeclaredConstructor().newInstance();

            this.mixinNeedsFullUpdate = field(mixinClass, "needsFullUpdate");
            this.mixinFullUpdateTask = field(mixinClass, "fullUpdateTask");
            this.mixinViewArea = field(mixinClass, "viewArea");
            this.mixinNeedsFrustumUpdate = field(mixinClass, "needsFrustumUpdate");
            this.mixinEmptySections = field(mixinClass, "emptySections");
            this.mixinLoadedChunks = field(mixinClass, "loadedChunks");
            this.mixinBridgeField = field(mixinClass, "anvil$graphBridge");

            this.mixinNeedsFullUpdate.setBoolean(this.mixinInstance, true);
            this.mixinNeedsFrustumUpdate.set(this.mixinInstance, new AtomicBoolean(false));
            this.mixinEmptySections.set(this.mixinInstance, new LongOpenHashSet());
            this.mixinLoadedChunks.set(this.mixinInstance, new LongOpenHashSet());

            this.vanillaNeedsFullUpdate = field(SectionOcclusionGraph.class, "needsFullUpdate");
            this.vanillaEmptySections = field(SectionOcclusionGraph.class, "emptySections");
            this.vanillaLoadedChunks = field(SectionOcclusionGraph.class, "loadedChunks");
            this.vanillaFullUpdateLambda = SectionOcclusionGraph.class.getDeclaredMethod(
                "lambda$scheduleFullUpdate$0",
                CameraRenderState.class,
                LongOpenHashSet.class,
                LongOpenHashSet.class
            );
            this.vanillaFullUpdateLambda.setAccessible(true);

            this.onWaitAndReset = method(mixinClass, "anvil$onWaitAndReset", ViewArea.class, this.ciClass);
            this.onInvalidate = method(mixinClass, "anvil$onInvalidate", this.ciClass);
            this.onExpectedChunks = method(mixinClass, "anvil$expectedChunks", this.cirClass);
            this.onConsumeFrustumUpdate = method(mixinClass, "anvil$consumeFrustumUpdate", this.cirClass);
            this.onCaptureFrustum = optionalMethod(mixinClass, "anvil$onFrustumCaptureActivated");
            this.onKillFrustum = optionalMethod(mixinClass, "anvil$onFrustumCaptureCleared");
            this.onSchedulePropagationFrom = method(
                mixinClass,
                "anvil$schedulePropagationFrom",
                SectionRenderDispatcher.RenderSection.class,
                this.ciClass
            );
            this.onUpdate = method(
                mixinClass,
                "anvil$update",
                CameraRenderState.class,
                int.class,
                ChunkLoadingRenderState.class,
                this.ciClass
            );
            this.onAddSections = method(
                mixinClass,
                "anvil$addSectionsInFrustum",
                Frustum.class,
                List.class,
                List.class,
                this.ciClass
            );
            this.onEnsureDebugNode = method(
                mixinClass,
                "anvil$ensureDebugNodeState",
                SectionRenderDispatcher.RenderSection.class,
                this.cirClass
            );
            this.onEnsureDebugOctree = method(
                mixinClass,
                "anvil$ensureDebugOctreeState",
                this.cirClass
            );

            MixinShadowBridge.register(this.mixinInstance, this);
        }

        private record MixinClasses(Class<?> mixinClass, Class<?> ciClass, Class<?> cirClass) {}

        private static Field field(Class<?> owner, String name) throws Exception {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        }

        private static Method method(Class<?> owner, String name, Class<?>... params) throws Exception {
            Method m = owner.getDeclaredMethod(name, params);
            m.setAccessible(true);
            return m;
        }

        private static Method optionalMethod(Class<?> owner, String name, Class<?>... params) {
            try {
                Method m = owner.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                return null;
            }
        }

        private static byte[] buildCallbackInfoBytes(ClassDesc selfDesc, ClassDesc superDesc, ClassDesc bridgeDesc, boolean withReturnVal) {
            return ClassFile.of().build(selfDesc, cb -> {
                cb.withFlags(ClassFile.ACC_PUBLIC);
                cb.withSuperclass(superDesc);
                cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.invokespecial(superDesc, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                    code.return_();
                });
                cb.withMethodBody("cancel", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0);
                    code.invokestatic(
                        bridgeDesc,
                        "markCancelled",
                        MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object)
                    );
                    code.return_();
                });
                if (withReturnVal) {
                    cb.withMethodBody(
                        "setReturnValue",
                        MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object),
                        ClassFile.ACC_PUBLIC,
                        code -> {
                            code.aload(0);
                            code.aload(1);
                            code.invokestatic(
                                bridgeDesc,
                                "recordReturnValue",
                                MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object, ConstantDescs.CD_Object)
                            );
                            code.return_();
                        }
                    );
                }
            });
        }

        private static MixinClasses loadConcreteMixinClasses() throws Exception {
            ClassLoader parent = SectionGraphAndSpriteCullTest.class.getClassLoader();
            String resPath = MIXIN_BINARY_NAME.replace('.', '/') + ".class";
            byte[] rawBytes;
            try (InputStream in = parent.getResourceAsStream(resPath)) {
                assertNotNull(in, "Missing SectionOcclusionGraphMixin class bytes");
                rawBytes = in.readAllBytes();
            }

            ClassDesc bridgeDesc = ClassDesc.of(MixinShadowBridge.class.getName());
            ClassDesc ciDesc = ClassDesc.of(CI_NAME);
            ClassDesc cirDesc = ClassDesc.of(CIR_NAME);
            ClassDesc camDesc = ClassDesc.of(CameraRenderState.class.getName());
            ClassDesc setDesc = ClassDesc.of(LongOpenHashSet.class.getName());
            ClassDesc frustumDesc = ClassDesc.of(Frustum.class.getName());
            ClassDesc listDesc = ClassDesc.of(List.class.getName());

            byte[] ciBytes = buildCallbackInfoBytes(ciDesc, ConstantDescs.CD_Object, bridgeDesc, false);
            byte[] cirBytes = buildCallbackInfoBytes(cirDesc, ciDesc, bridgeDesc, true);

            ClassFile cf = ClassFile.of();
            ClassModel model = cf.parse(rawBytes);
            byte[] transformed = cf.transformClass(model, ClassTransform.ofStateful(() -> (builder, element) -> {
                if (element instanceof AccessFlags flags) {
                    builder.withFlags(flags.flagsMask() & ~Modifier.ABSTRACT);
                    return;
                }
                if (element instanceof MethodModel mm) {
                    String mName = mm.methodName().stringValue();
                    if ("scheduleFullUpdate".equals(mName)) {
                        builder.withMethodBody(
                            mName,
                            mm.methodTypeSymbol(),
                            mm.flags().flagsMask() & ~Modifier.ABSTRACT,
                            code -> {
                                code.aload(0);
                                code.aload(1);
                                code.invokestatic(
                                    bridgeDesc,
                                    "scheduleFullUpdate",
                                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object, camDesc)
                                );
                                code.return_();
                            }
                        );
                        return;
                    }
                    if ("invalidateIfNeeded".equals(mName)) {
                        builder.withMethodBody(
                            mName,
                            mm.methodTypeSymbol(),
                            mm.flags().flagsMask() & ~Modifier.ABSTRACT,
                            code -> {
                                code.aload(0);
                                code.aload(1);
                                code.iload(2);
                                code.invokestatic(
                                    bridgeDesc,
                                    "invalidateIfNeeded",
                                    MethodTypeDesc.of(
                                        ConstantDescs.CD_void,
                                        ConstantDescs.CD_Object,
                                        camDesc,
                                        ConstantDescs.CD_int
                                    )
                                );
                                code.return_();
                            }
                        );
                        return;
                    }
                    if ("updateEmptySections".equals(mName) || "updateLoadedChunks".equals(mName)) {
                        builder.withMethodBody(
                            mName,
                            mm.methodTypeSymbol(),
                            mm.flags().flagsMask() & ~Modifier.ABSTRACT,
                            code -> {
                                code.aload(0);
                                code.aload(1);
                                code.aload(2);
                                code.invokestatic(
                                    bridgeDesc,
                                    mName,
                                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object, setDesc, setDesc)
                                );
                                code.return_();
                            }
                        );
                        return;
                    }
                    if ("addSectionsInFrustum".equals(mName)) {
                        builder.withMethodBody(
                            mName,
                            mm.methodTypeSymbol(),
                            mm.flags().flagsMask() & ~Modifier.ABSTRACT,
                            code -> {
                                code.aload(0);
                                code.aload(1);
                                code.aload(2);
                                code.aload(3);
                                code.invokestatic(
                                    bridgeDesc,
                                    "addSectionsInFrustum",
                                    MethodTypeDesc.of(
                                        ConstantDescs.CD_void,
                                        ConstantDescs.CD_Object,
                                        frustumDesc,
                                        listDesc,
                                        listDesc
                                    )
                                );
                                code.return_();
                            }
                        );
                        return;
                    }
                }
                builder.with(element);
            }));

            final class InMemoryMixinLoader extends ClassLoader {
                InMemoryMixinLoader(ClassLoader parentLoader) {
                    super(parentLoader);
                }

                Class<?> define(String name, byte[] bytes) {
                    return defineClass(name, bytes, 0, bytes.length);
                }
            }
            InMemoryMixinLoader child = new InMemoryMixinLoader(parent);
            Class<?> ciCls = child.define(CI_NAME, ciBytes);
            Class<?> cirCls = child.define(CIR_NAME, cirBytes);
            Class<?> mixinCls = child.define(MIXIN_BINARY_NAME, transformed);
            return new MixinClasses(mixinCls, ciCls, cirCls);
        }

        private Object newCi() throws Exception {
            return this.ciClass.getDeclaredConstructor().newInstance();
        }

        private Object newCir() throws Exception {
            return this.cirClass.getDeclaredConstructor().newInstance();
        }

        void waitAndReset(ViewArea area) throws Exception {
            this.vanillaGraph.waitAndReset(area);
            this.mixinViewArea.set(this.mixinInstance, area);
            if (area != null) {
                this.mixinNeedsFullUpdate.setBoolean(this.mixinInstance, true);
            } else {
                ((LongOpenHashSet) this.mixinEmptySections.get(this.mixinInstance)).clear();
                ((LongOpenHashSet) this.mixinLoadedChunks.get(this.mixinInstance)).clear();
            }
            Object ci = newCi();
            this.onWaitAndReset.invoke(this.mixinInstance, area, ci);
            MixinShadowBridge.consumeCancelled(ci);
        }

        void invalidate() throws Exception {
            this.vanillaGraph.invalidate();
            this.mixinNeedsFullUpdate.setBoolean(this.mixinInstance, true);
            Object ci = newCi();
            this.onInvalidate.invoke(this.mixinInstance, ci);
            MixinShadowBridge.consumeCancelled(ci);
        }

        LongCollection expectedChunks() throws Exception {
            Object cir = newCir();
            this.onExpectedChunks.invoke(this.mixinInstance, cir);
            if (MixinShadowBridge.consumeCancelled(cir)) {
                return (LongCollection) MixinShadowBridge.consumeReturnValue(cir);
            }
            return this.vanillaGraph.expectedChunks();
        }

        void captureFrustum() throws Exception {
            if (this.onCaptureFrustum != null) {
                this.onCaptureFrustum.invoke(this.mixinInstance);
            }
        }

        void killFrustum() throws Exception {
            if (this.onKillFrustum != null) {
                this.onKillFrustum.invoke(this.mixinInstance);
            }
        }

        void update(CameraRenderState cam, int fov, ChunkLoadingRenderState loading) throws Exception {
            Object ci = newCi();
            this.onUpdate.invoke(this.mixinInstance, cam, fov, loading, ci);
            if (!MixinShadowBridge.consumeCancelled(ci)) {
                this.vanillaNeedsFullUpdate.setBoolean(
                    this.vanillaGraph,
                    this.mixinNeedsFullUpdate.getBoolean(this.mixinInstance)
                );
                this.vanillaGraph.update(cam, fov, loading);
            }
        }

        boolean consumeFrustumUpdate() throws Exception {
            Object cir = newCir();
            this.onConsumeFrustumUpdate.invoke(this.mixinInstance, cir);
            if (MixinShadowBridge.consumeCancelled(cir)) {
                return Boolean.TRUE.equals(MixinShadowBridge.consumeReturnValue(cir));
            }
            AtomicBoolean flag = (AtomicBoolean) this.mixinNeedsFrustumUpdate.get(this.mixinInstance);
            return flag.compareAndSet(true, false);
        }

        void addSectionsInFrustum(
            Frustum frustum,
            List<SectionRenderDispatcher.RenderSection> visible,
            List<SectionRenderDispatcher.RenderSection> nearby
        ) throws Exception {
            Object ci = newCi();
            this.onAddSections.invoke(this.mixinInstance, frustum, visible, nearby, ci);
            if (!MixinShadowBridge.consumeCancelled(ci)) {
                this.vanillaGraph.addSectionsInFrustum(frustum, visible, nearby);
            }
        }

        void schedulePropagationFrom(SectionRenderDispatcher.RenderSection section) throws Exception {
            Object ci = newCi();
            this.onSchedulePropagationFrom.invoke(this.mixinInstance, section, ci);
            if (!MixinShadowBridge.consumeCancelled(ci)) {
                this.vanillaGraph.schedulePropagationFrom(section);
            }
        }

        SectionOcclusionGraph.Node getNode(SectionRenderDispatcher.RenderSection section) throws Exception {
            Object cir = newCir();
            this.onEnsureDebugNode.invoke(this.mixinInstance, section, cir);
            MixinShadowBridge.consumeCancelled(cir);
            MixinShadowBridge.consumeReturnValue(cir);
            return this.vanillaGraph.getNode(section);
        }

        Octree getOctree() throws Exception {
            Object cir = newCir();
            this.onEnsureDebugOctree.invoke(this.mixinInstance, cir);
            MixinShadowBridge.consumeCancelled(cir);
            MixinShadowBridge.consumeReturnValue(cir);
            return this.vanillaGraph.getOctree();
        }

        int syncRebuilds() {
            return this.syncRebuilds.get();
        }

        void onScheduleFullUpdate(CameraRenderState camera) {
            try {
                this.syncRebuilds.incrementAndGet();
                this.mixinNeedsFullUpdate.setBoolean(this.mixinInstance, false);
                LongOpenHashSet empClone = ((LongOpenHashSet) this.mixinEmptySections.get(this.mixinInstance)).clone();
                LongOpenHashSet loadClone = ((LongOpenHashSet) this.mixinLoadedChunks.get(this.mixinInstance)).clone();
                this.vanillaFullUpdateLambda.invoke(this.vanillaGraph, camera, empClone, loadClone);
                ((AtomicBoolean) this.mixinNeedsFrustumUpdate.get(this.mixinInstance)).set(true);
                this.mixinFullUpdateTask.set(this.mixinInstance, CompletableFuture.completedFuture(null));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        void onInvalidateIfNeeded(CameraRenderState camera, int fov) {
            try {
                this.vanillaNeedsFullUpdate.setBoolean(
                    this.vanillaGraph,
                    this.mixinNeedsFullUpdate.getBoolean(this.mixinInstance)
                );
                this.vanillaGraph.invalidateIfNeeded(camera, fov);
                if (this.vanillaNeedsFullUpdate.getBoolean(this.vanillaGraph)) {
                    this.mixinNeedsFullUpdate.setBoolean(this.mixinInstance, true);
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        void onUpdateEmptySections(LongOpenHashSet added, LongOpenHashSet removed) {
            try {
                LongOpenHashSet mixinSet = (LongOpenHashSet) this.mixinEmptySections.get(this.mixinInstance);
                mixinSet.addAll(added);
                for (long sec : removed) {
                    mixinSet.remove(sec);
                }
                LongOpenHashSet vanSet = (LongOpenHashSet) this.vanillaEmptySections.get(this.vanillaGraph);
                vanSet.clear();
                vanSet.addAll(mixinSet);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        void onUpdateLoadedChunks(LongOpenHashSet added, LongOpenHashSet removed) {
            try {
                LongOpenHashSet mixinSet = (LongOpenHashSet) this.mixinLoadedChunks.get(this.mixinInstance);
                mixinSet.addAll(added);
                mixinSet.removeAll(removed);
                LongOpenHashSet vanSet = (LongOpenHashSet) this.vanillaLoadedChunks.get(this.vanillaGraph);
                vanSet.clear();
                vanSet.addAll(mixinSet);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        void onAddSectionsInFrustum(
            Frustum frustum,
            List<SectionRenderDispatcher.RenderSection> visible,
            List<SectionRenderDispatcher.RenderSection> nearby
        ) {
            this.vanillaGraph.addSectionsInFrustum(frustum, visible, nearby);
        }

        @Override
        public void close() throws Exception {
            MixinShadowBridge.unregister(this.mixinInstance);
            Object bridge = this.mixinBridgeField.get(this.mixinInstance);
            if (bridge instanceof AutoCloseable closeable) {
                closeable.close();
            }
        }
    }

    private static <T> T allocateWithoutConstructor(Class<T> target) throws Exception {
        Class<?> rfClass = Class.forName("sun.reflect.ReflectionFactory");
        Object rf = rfClass.getMethod("getReflectionFactory").invoke(null);
        Method newCtor = rfClass.getMethod("newConstructorForSerialization", Class.class, Constructor.class);
        Constructor<?> objCtor = Object.class.getDeclaredConstructor();
        Constructor<?> serCtor = (Constructor<?>) newCtor.invoke(rf, target, objCtor);
        serCtor.setAccessible(true);
        return target.cast(serCtor.newInstance());
    }

    private static ViewArea buildHeadlessViewArea(
        SectionOcclusionGraph graph,
        int viewDistance,
        int minSecY,
        int maxSecY
    ) throws Exception {
        SectionRenderDispatcher dispatcherStub = allocateWithoutConstructor(SectionRenderDispatcher.class);
        Field copyLockField = SectionRenderDispatcher.class.getDeclaredField("copyLock");
        copyLockField.setAccessible(true);
        copyLockField.set(dispatcherStub, new ReentrantLock());
        Field uberField = SectionRenderDispatcher.class.getDeclaredField("chunkUberBuffers");
        uberField.setAccessible(true);
        uberField.set(dispatcherStub, Map.of());
        ViewArea area = allocateWithoutConstructor(ViewArea.class);
        Field graphField = ViewArea.class.getDeclaredField("sectionOcclusionGraph");
        graphField.setAccessible(true);
        graphField.set(area, graph);
        Field minYField = ViewArea.class.getDeclaredField("minY");
        minYField.setAccessible(true);
        minYField.setInt(area, minSecY * 16);
        Field maxYField = ViewArea.class.getDeclaredField("maxY");
        maxYField.setAccessible(true);
        maxYField.setInt(area, (maxSecY + 1) * 16);
        RotatingSectionStorage<SectionRenderDispatcher.RenderSection> storage = new RotatingSectionStorage<>(
            viewDistance,
            minSecY,
            maxSecY,
            (idx, secNode) -> dispatcherStub.new RenderSection(idx, secNode)
        );
        Field sectionsField = ViewArea.class.getDeclaredField("sections");
        sectionsField.setAccessible(true);
        sectionsField.set(area, storage);
        return area;
    }

    @Test
    void sectionOcclusionGraphDebugGetNodeAndGetOctreeSyncOncePerDirtyStateWithoutFrustumThrash() throws Exception {
        AnvilBootstrap.initializeRuntime();
        ModuleRegistry globalReg = ModuleRegistry.global();
        boolean prevClientActive = globalReg.isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
        globalReg.activateRuntime(true, "loaded", true);
        globalReg.setForceFallbackOverride(false);
        globalReg.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);

        SectionOcclusionGraph vanillaGraph = new SectionOcclusionGraph();
        ViewArea viewArea = buildHeadlessViewArea(vanillaGraph, 8, -4, 19);

        try (HarnessBinding harness = new HarnessBinding(vanillaGraph)) {
            harness.waitAndReset(viewArea);
            viewArea.repositionCamera(SectionPos.of(0, 4, 0));
            harness.invalidate();
            for (SectionRenderDispatcher.RenderSection sec : viewArea.getSections()) {
                sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
            }

            double camX = 8.0D;
            double camY = 4 * 16.0D + 8.0D;
            double camZ = 8.0D;
            Matrix4f proj = new Matrix4f().ortho(-512.0F, 512.0F, -512.0F, 512.0F, -512.0F, 512.0F);
            TestAccessorFrustum frustum = new TestAccessorFrustum(new Matrix4f(), proj);
            frustum.prepare(camX, camY, camZ);

            CameraRenderState cam = new CameraRenderState();
            cam.pos = new Vec3(camX, camY, camZ);
            cam.blockPos = new BlockPos(8, 4 * 16 + 8, 8);
            cam.smartCull = true;
            cam.cullFrustum = frustum;

            ChunkLoadingRenderState initialLoading = new ChunkLoadingRenderState();
            for (int cx = -8; cx <= 8; cx++) {
                for (int cz = -8; cz <= 8; cz++) {
                    initialLoading.addedLoadedChunks.add(ChunkPos.pack(cx, cz));
                }
            }

            harness.update(cam, 90, initialLoading);
            assertTrue(harness.consumeFrustumUpdate());

            List<SectionRenderDispatcher.RenderSection> visible = new ArrayList<>(4096);
            List<SectionRenderDispatcher.RenderSection> nearby = new ArrayList<>(256);
            harness.addSectionsInFrustum(frustum, visible, nearby);
            assertTrue(visible.size() >= 1500, "Expected >= 1500 visible sections, got " + visible.size());
            List<SectionRenderDispatcher.RenderSection> debugVisible = List.copyOf(visible.subList(0, 1500));
            assertEquals(1500, debugVisible.size());
            assertEquals(0, harness.syncRebuilds());

            for (SectionRenderDispatcher.RenderSection sec : debugVisible) {
                assertNotNull(harness.getNode(sec));
            }
            assertEquals(1, harness.syncRebuilds());
            assertNotNull(harness.getOctree());
            assertEquals(1, harness.syncRebuilds());
            assertFalse(harness.consumeFrustumUpdate());

            harness.update(cam, 90, new ChunkLoadingRenderState());
            assertFalse(harness.consumeFrustumUpdate());
            int beforeStationaryDebug = harness.syncRebuilds();
            for (SectionRenderDispatcher.RenderSection sec : debugVisible) {
                assertNotNull(harness.getNode(sec));
            }
            assertNotNull(harness.getOctree());
            assertEquals(0, harness.syncRebuilds() - beforeStationaryDebug);
            assertFalse(harness.consumeFrustumUpdate());

            harness.schedulePropagationFrom(debugVisible.get(0));
            harness.update(cam, 90, new ChunkLoadingRenderState());
            assertTrue(harness.consumeFrustumUpdate());
            visible.clear();
            nearby.clear();
            harness.addSectionsInFrustum(frustum, visible, nearby);
            assertTrue(visible.size() >= 1500);
            debugVisible = List.copyOf(visible.subList(0, 1500));

            int beforeDirtyDebug = harness.syncRebuilds();
            for (SectionRenderDispatcher.RenderSection sec : debugVisible) {
                assertNotNull(harness.getNode(sec));
            }
            assertNotNull(harness.getOctree());
            assertEquals(1, harness.syncRebuilds() - beforeDirtyDebug);
            assertFalse(harness.consumeFrustumUpdate());

            CameraRenderState movedCam = new CameraRenderState();
            movedCam.pos = new Vec3(camX + 1.0D, camY, camZ);
            movedCam.blockPos = new BlockPos(9, 4 * 16 + 8, 8);
            movedCam.smartCull = true;
            movedCam.cullFrustum = frustum;

            harness.update(movedCam, 90, new ChunkLoadingRenderState());
            int beforeMovedDebug = harness.syncRebuilds();
            for (SectionRenderDispatcher.RenderSection sec : debugVisible) {
                assertNotNull(harness.getNode(sec));
            }
            assertNotNull(harness.getOctree());
            assertEquals(1, harness.syncRebuilds() - beforeMovedDebug);
            assertFalse(harness.consumeFrustumUpdate());

            harness.update(movedCam, 90, new ChunkLoadingRenderState());
            int beforePostMoveStationary = harness.syncRebuilds();
            for (SectionRenderDispatcher.RenderSection sec : debugVisible) {
                assertNotNull(harness.getNode(sec));
            }
            assertNotNull(harness.getOctree());
            assertEquals(0, harness.syncRebuilds() - beforePostMoveStationary);
            assertFalse(harness.consumeFrustumUpdate());
        } finally {
            globalReg.activateRuntime(true, "loaded", prevClientActive);
        }
    }

    @Test
    void sectionOcclusionGraphFrustumCaptureFreezesCapturedDebugGraphAndRecoversOnUncapture() throws Exception {
        AnvilBootstrap.initializeRuntime();
        ModuleRegistry globalReg = ModuleRegistry.global();
        boolean prevClientActive = globalReg.isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
        globalReg.activateRuntime(true, "loaded", true);
        globalReg.setForceFallbackOverride(false);
        globalReg.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);

        SectionOcclusionGraph pureGraph = new SectionOcclusionGraph();
        ViewArea pureArea = buildHeadlessViewArea(pureGraph, 4, -4, 19);
        SectionOcclusionGraph vanillaGraph = new SectionOcclusionGraph();
        ViewArea viewArea = buildHeadlessViewArea(vanillaGraph, 4, -4, 19);
        SectionMesh sealedOpaqueMesh = (d1, d2) -> false;

        try (HarnessBinding harness = new HarnessBinding(vanillaGraph)) {
            pureGraph.waitAndReset(pureArea);
            pureArea.repositionCamera(SectionPos.of(0, 4, 0));
            pureGraph.invalidate();

            harness.waitAndReset(viewArea);
            viewArea.repositionCamera(SectionPos.of(0, 4, 0));
            harness.invalidate();

            for (SectionRenderDispatcher.RenderSection sec : pureArea.getSections()) {
                long node = sec.getSectionNode();
                int dx = Math.abs(SectionPos.x(node));
                int dy = Math.abs(SectionPos.y(node) - 4);
                int dz = Math.abs(SectionPos.z(node));
                sec.sectionMesh.set((dx + dy + dz == 1) ? sealedOpaqueMesh : CompiledSectionMesh.EMPTY);
            }
            for (SectionRenderDispatcher.RenderSection sec : viewArea.getSections()) {
                long node = sec.getSectionNode();
                int dx = Math.abs(SectionPos.x(node));
                int dy = Math.abs(SectionPos.y(node) - 4);
                int dz = Math.abs(SectionPos.z(node));
                sec.sectionMesh.set((dx + dy + dz == 1) ? sealedOpaqueMesh : CompiledSectionMesh.EMPTY);
            }

            SectionRenderDispatcher.RenderSection pureOutsideSection = pureArea.getRenderSectionAt(new BlockPos(40, 72, 8));
            SectionRenderDispatcher.RenderSection originSection = viewArea.getRenderSectionAt(new BlockPos(8, 72, 8));
            SectionRenderDispatcher.RenderSection outsideSection = viewArea.getRenderSectionAt(new BlockPos(40, 72, 8));
            assertNotNull(pureOutsideSection);
            assertNotNull(originSection);
            assertNotNull(outsideSection);

            Matrix4f proj = new Matrix4f().ortho(-512.0F, 512.0F, -512.0F, 512.0F, -512.0F, 512.0F);
            TestAccessorFrustum capturedFrustum = new TestAccessorFrustum(new Matrix4f(), proj);
            capturedFrustum.prepare(8.0D, 72.0D, 8.0D);

            CameraRenderState originCam = new CameraRenderState();
            originCam.pos = new Vec3(8.0D, 72.0D, 8.0D);
            originCam.blockPos = new BlockPos(8, 72, 8);
            originCam.smartCull = true;
            originCam.isFrustumCaptured = false;
            originCam.cullFrustum = capturedFrustum;

            ChunkLoadingRenderState initialLoading = new ChunkLoadingRenderState();
            for (int cx = -4; cx <= 4; cx++) {
                for (int cz = -4; cz <= 4; cz++) {
                    initialLoading.addedLoadedChunks.add(ChunkPos.pack(cx, cz));
                }
            }

            pureGraph.update(originCam, 90, initialLoading);
            for (int spin = 0; spin < 200 && !pureGraph.consumeFrustumUpdate(); spin++) {
                Thread.sleep(5L);
            }
            Octree pureCapturedOctree = pureGraph.getOctree();
            assertNotNull(pureCapturedOctree);
            assertNull(pureGraph.getNode(pureOutsideSection));

            harness.update(originCam, 90, initialLoading);
            assertTrue(harness.consumeFrustumUpdate());

            List<SectionRenderDispatcher.RenderSection> visible = new ArrayList<>(64);
            List<SectionRenderDispatcher.RenderSection> nearby = new ArrayList<>(64);
            harness.addSectionsInFrustum(capturedFrustum, visible, nearby);
            assertFalse(visible.isEmpty());
            List<SectionRenderDispatcher.RenderSection> capturedVisible = List.copyOf(visible);

            for (SectionRenderDispatcher.RenderSection sec : capturedVisible) {
                assertNotNull(harness.getNode(sec));
            }
            Octree capturedOctree = harness.getOctree();
            SectionOcclusionGraph.Node capturedOriginNode = harness.getNode(originSection);
            assertNotNull(capturedOctree);
            assertNotNull(capturedOriginNode);
            assertNull(harness.getNode(outsideSection));
            assertEquals(1, harness.syncRebuilds());
            assertFalse(harness.consumeFrustumUpdate());

            CameraRenderState capturedMovedCam = new CameraRenderState();
            capturedMovedCam.pos = new Vec3(15.0D, 72.0D, 8.0D);
            capturedMovedCam.blockPos = new BlockPos(15, 72, 8);
            capturedMovedCam.smartCull = false;
            capturedMovedCam.isFrustumCaptured = true;
            capturedMovedCam.cullFrustum = capturedFrustum;

            pureGraph.update(capturedMovedCam, 90, new ChunkLoadingRenderState());
            assertSame(pureCapturedOctree, pureGraph.getOctree());
            assertNull(pureGraph.getNode(pureOutsideSection));

            int beforeCapturedMove = harness.syncRebuilds();
            harness.update(capturedMovedCam, 90, new ChunkLoadingRenderState());
            for (SectionRenderDispatcher.RenderSection sec : capturedVisible) {
                harness.getNode(sec);
            }
            Octree afterMoveOctree = harness.getOctree();
            SectionOcclusionGraph.Node afterMoveOriginNode = harness.getNode(originSection);
            SectionOcclusionGraph.Node afterMoveOutsideNode = harness.getNode(outsideSection);
            int moveRebuilds = harness.syncRebuilds() - beforeCapturedMove;

            pureGraph.invalidate();
            for (int frame = 0; frame < 10; frame++) {
                pureGraph.update(capturedMovedCam, 90, new ChunkLoadingRenderState());
            }
            assertSame(pureCapturedOctree, pureGraph.getOctree());
            assertNull(pureGraph.getNode(pureOutsideSection));

            harness.invalidate();
            harness.schedulePropagationFrom(originSection);
            int beforeInvalidateLoop = harness.syncRebuilds();
            for (int frame = 0; frame < 10; frame++) {
                harness.update(capturedMovedCam, 90, new ChunkLoadingRenderState());
                for (SectionRenderDispatcher.RenderSection sec : capturedVisible) {
                    harness.getNode(sec);
                }
                harness.getOctree();
            }
            int stationaryRebuilds = harness.syncRebuilds() - beforeInvalidateLoop;
            Octree afterInvalidateOctree = harness.getOctree();
            SectionOcclusionGraph.Node afterInvalidateOutsideNode = harness.getNode(outsideSection);

            assertAll(
                () -> assertEquals(0, moveRebuilds, "rebuildsOnCapturedObserverMove"),
                () -> assertSame(capturedOctree, afterMoveOctree, "capturedOctreePreservedOnMove"),
                () -> assertSame(capturedOriginNode, afterMoveOriginNode, "capturedOriginNodePreservedOnMove"),
                () -> assertNull(afterMoveOutsideNode, "outsideNodeRemainsNullOnCapturedMove"),
                () -> assertEquals(0, stationaryRebuilds, "rebuildsAcross10StationaryFramesAfterInvalidate"),
                () -> assertSame(capturedOctree, afterInvalidateOctree, "capturedOctreePreservedAfterInvalidate"),
                () -> assertNull(afterInvalidateOutsideNode, "outsideNodeRemainsNullAfterInvalidate")
            );

            TestAccessorFrustum uncapturedMovedFrustum = new TestAccessorFrustum(new Matrix4f(), proj);
            uncapturedMovedFrustum.prepare(15.0D, 72.0D, 8.0D);
            CameraRenderState uncapturedMovedCam = new CameraRenderState();
            uncapturedMovedCam.pos = new Vec3(15.0D, 72.0D, 8.0D);
            uncapturedMovedCam.blockPos = new BlockPos(15, 72, 8);
            uncapturedMovedCam.smartCull = false;
            uncapturedMovedCam.isFrustumCaptured = false;
            uncapturedMovedCam.cullFrustum = uncapturedMovedFrustum;

            int beforeUncapture = harness.syncRebuilds();
            harness.update(uncapturedMovedCam, 90, new ChunkLoadingRenderState());
            assertTrue(harness.consumeFrustumUpdate());
            visible.clear();
            nearby.clear();
            harness.addSectionsInFrustum(uncapturedMovedFrustum, visible, nearby);
            assertTrue(visible.contains(outsideSection));
            for (SectionRenderDispatcher.RenderSection sec : visible) {
                assertNotNull(harness.getNode(sec));
            }
            Octree uncapturedOctree = harness.getOctree();
            assertEquals(1, harness.syncRebuilds() - beforeUncapture);
            assertNotSame(capturedOctree, uncapturedOctree);
            assertNotNull(harness.getNode(outsideSection));
            assertFalse(harness.consumeFrustumUpdate());

            harness.update(originCam, 90, new ChunkLoadingRenderState());
            assertTrue(harness.consumeFrustumUpdate());
            visible.clear();
            nearby.clear();
            harness.addSectionsInFrustum(capturedFrustum, visible, nearby);
            List<SectionRenderDispatcher.RenderSection> lazyCapturedVisible = List.copyOf(visible);

            int beforeLazyCapture = harness.syncRebuilds();
            harness.update(capturedMovedCam, 90, new ChunkLoadingRenderState());
            harness.invalidate();
            for (int frame = 0; frame < 10; frame++) {
                if (frame > 0) {
                    harness.update(capturedMovedCam, 90, new ChunkLoadingRenderState());
                }
                for (SectionRenderDispatcher.RenderSection sec : lazyCapturedVisible) {
                    assertNotNull(harness.getNode(sec));
                }
                assertNotNull(harness.getOctree());
            }
            assertEquals(1, harness.syncRebuilds() - beforeLazyCapture);
            assertNull(harness.getNode(outsideSection));
        } finally {
            globalReg.activateRuntime(true, "loaded", prevClientActive);
        }
    }

    private static BlockPos readOctreeCenter(Octree octree) throws Exception {
        Field centerField = Octree.class.getDeclaredField("cameraSectionCenter");
        centerField.setAccessible(true);
        return (BlockPos) centerField.get(octree);
    }

    private static ChunkLoadingRenderState buildLoadedChunkSquare(int radius) {
        ChunkLoadingRenderState loading = new ChunkLoadingRenderState();
        for (int cx = -radius; cx <= radius; cx++) {
            for (int cz = -radius; cz <= radius; cz++) {
                loading.addedLoadedChunks.add(ChunkPos.pack(cx, cz));
            }
        }
        return loading;
    }

    @Test
    void sectionOcclusionGraphIntraFrameFrustumCaptureAndUncaptureBoundariesMatchVanilla() throws Exception {
        AnvilBootstrap.initializeRuntime();
        ModuleRegistry globalReg = ModuleRegistry.global();
        boolean prevClientActive = globalReg.isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
        globalReg.activateRuntime(true, "loaded", true);
        globalReg.setForceFallbackOverride(false);
        globalReg.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);

        SectionMesh sealedOpaqueMesh = (d1, d2) -> false;
        Matrix4f proj = new Matrix4f().ortho(-512.0F, 512.0F, -512.0F, 512.0F, -512.0F, 512.0F);
        TestAccessorFrustum capturedFrustum = new TestAccessorFrustum(new Matrix4f(), proj);
        capturedFrustum.prepare(8.0D, 72.0D, 8.0D);

        CameraRenderState originCam = new CameraRenderState();
        originCam.pos = new Vec3(8.0D, 72.0D, 8.0D);
        originCam.blockPos = new BlockPos(8, 72, 8);
        originCam.smartCull = true;
        originCam.isFrustumCaptured = false;
        originCam.cullFrustum = capturedFrustum;

        CameraRenderState capturedOriginCam = new CameraRenderState();
        capturedOriginCam.pos = new Vec3(8.0D, 72.0D, 8.0D);
        capturedOriginCam.blockPos = new BlockPos(8, 72, 8);
        capturedOriginCam.smartCull = true;
        capturedOriginCam.isFrustumCaptured = true;
        capturedOriginCam.cullFrustum = capturedFrustum;

        SectionOcclusionGraph.Node case1OriginNode;
        SectionOcclusionGraph.Node case1OutsideNode;
        BlockPos case2OctreeCenter;
        Octree case3PreOctree;
        Octree case3PostOctree;
        SectionOcclusionGraph.Node case3OutsideNode;
        int case3ExtraRebuilds;
        Octree case4PreOctree;
        Octree case4PostOctree;
        BlockPos case4OctreeCenter;
        int case4ExtraRebuilds;
        boolean case5ConsumedFrustumUpdate;
        boolean case5ExpectedChunk40BeforeUpdate;

        try {
            SectionOcclusionGraph g1 = new SectionOcclusionGraph();
            ViewArea a1 = buildHeadlessViewArea(g1, 4, -4, 19);
            try (HarnessBinding h1 = new HarnessBinding(g1)) {
                h1.waitAndReset(a1);
                a1.repositionCamera(SectionPos.of(0, 4, 0));
                h1.invalidate();
                for (SectionRenderDispatcher.RenderSection sec : a1.getSections()) {
                    long node = sec.getSectionNode();
                    int manhattan = Math.abs(SectionPos.x(node)) + Math.abs(SectionPos.y(node) - 4) + Math.abs(SectionPos.z(node));
                    sec.sectionMesh.set(manhattan == 1 ? sealedOpaqueMesh : CompiledSectionMesh.EMPTY);
                }
                SectionRenderDispatcher.RenderSection origin1 = a1.getRenderSectionAt(new BlockPos(8, 72, 8));
                SectionRenderDispatcher.RenderSection eastWall1 = a1.getRenderSectionAt(new BlockPos(24, 72, 8));
                SectionRenderDispatcher.RenderSection outside1 = a1.getRenderSectionAt(new BlockPos(40, 72, 8));
                assertNotNull(origin1);
                assertNotNull(eastWall1);
                assertNotNull(outside1);

                h1.update(originCam, 90, buildLoadedChunkSquare(4));
                assertTrue(h1.consumeFrustumUpdate());
                h1.addSectionsInFrustum(capturedFrustum, new ArrayList<>(), new ArrayList<>());
                assertEquals(0, h1.syncRebuilds());

                h1.captureFrustum();
                h1.update(capturedOriginCam, 90, new ChunkLoadingRenderState());

                eastWall1.sectionMesh.set(CompiledSectionMesh.EMPTY);
                h1.schedulePropagationFrom(eastWall1);
                h1.update(capturedOriginCam, 90, new ChunkLoadingRenderState());

                case1OriginNode = h1.getNode(origin1);
                case1OutsideNode = h1.getNode(outside1);
            }

            SectionOcclusionGraph g2 = new SectionOcclusionGraph();
            ViewArea a2 = buildHeadlessViewArea(g2, 4, -4, 19);
            try (HarnessBinding h2 = new HarnessBinding(g2)) {
                h2.waitAndReset(a2);
                a2.repositionCamera(SectionPos.of(0, 4, 0));
                h2.invalidate();
                for (SectionRenderDispatcher.RenderSection sec : a2.getSections()) {
                    sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
                }

                h2.update(originCam, 90, buildLoadedChunkSquare(4));
                assertTrue(h2.consumeFrustumUpdate());
                h2.addSectionsInFrustum(capturedFrustum, new ArrayList<>(), new ArrayList<>());
                assertEquals(0, h2.syncRebuilds());

                h2.captureFrustum();
                h2.update(capturedOriginCam, 90, new ChunkLoadingRenderState());

                CameraRenderState farCapturedCam = new CameraRenderState();
                farCapturedCam.pos = new Vec3(56.0D, 72.0D, 8.0D);
                farCapturedCam.blockPos = new BlockPos(56, 72, 8);
                farCapturedCam.smartCull = true;
                farCapturedCam.isFrustumCaptured = true;
                farCapturedCam.cullFrustum = capturedFrustum;

                assertTrue(a2.repositionCamera(SectionPos.of(3, 4, 0)));
                h2.invalidate();
                h2.update(farCapturedCam, 90, new ChunkLoadingRenderState());

                case2OctreeCenter = readOctreeCenter(h2.getOctree());
            }

            SectionOcclusionGraph g3 = new SectionOcclusionGraph();
            ViewArea a3 = buildHeadlessViewArea(g3, 4, -4, 19);
            try (HarnessBinding h3 = new HarnessBinding(g3)) {
                h3.waitAndReset(a3);
                a3.repositionCamera(SectionPos.of(0, 4, 0));
                h3.invalidate();
                for (SectionRenderDispatcher.RenderSection sec : a3.getSections()) {
                    long node = sec.getSectionNode();
                    int manhattan = Math.abs(SectionPos.x(node)) + Math.abs(SectionPos.y(node) - 4) + Math.abs(SectionPos.z(node));
                    sec.sectionMesh.set(manhattan == 1 ? sealedOpaqueMesh : CompiledSectionMesh.EMPTY);
                }
                SectionRenderDispatcher.RenderSection eastWall3 = a3.getRenderSectionAt(new BlockPos(24, 72, 8));
                SectionRenderDispatcher.RenderSection outside3 = a3.getRenderSectionAt(new BlockPos(40, 72, 8));
                assertNotNull(eastWall3);
                assertNotNull(outside3);

                h3.update(originCam, 90, buildLoadedChunkSquare(4));
                assertTrue(h3.consumeFrustumUpdate());
                h3.addSectionsInFrustum(capturedFrustum, new ArrayList<>(), new ArrayList<>());
                case3PreOctree = h3.getOctree();
                assertNotNull(case3PreOctree);
                assertNull(h3.getNode(outside3));
                int beforeCaptureFrame3 = h3.syncRebuilds();

                h3.captureFrustum();
                eastWall3.sectionMesh.set(CompiledSectionMesh.EMPTY);
                h3.schedulePropagationFrom(eastWall3);
                h3.update(capturedOriginCam, 90, new ChunkLoadingRenderState());

                case3PostOctree = h3.getOctree();
                case3OutsideNode = h3.getNode(outside3);
                case3ExtraRebuilds = h3.syncRebuilds() - beforeCaptureFrame3;
            }

            SectionOcclusionGraph g4 = new SectionOcclusionGraph();
            ViewArea a4 = buildHeadlessViewArea(g4, 4, -4, 19);
            try (HarnessBinding h4 = new HarnessBinding(g4)) {
                h4.waitAndReset(a4);
                a4.repositionCamera(SectionPos.of(0, 4, 0));
                h4.invalidate();
                for (SectionRenderDispatcher.RenderSection sec : a4.getSections()) {
                    sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
                }

                h4.update(originCam, 90, buildLoadedChunkSquare(4));
                assertTrue(h4.consumeFrustumUpdate());
                h4.addSectionsInFrustum(capturedFrustum, new ArrayList<>(), new ArrayList<>());
                case4PreOctree = h4.getOctree();
                assertEquals(new BlockPos(8, 72, 8), readOctreeCenter(case4PreOctree));
                int beforeCaptureFrame4 = h4.syncRebuilds();

                CameraRenderState movedSectionCapturedCam = new CameraRenderState();
                movedSectionCapturedCam.pos = new Vec3(24.0D, 72.0D, 8.0D);
                movedSectionCapturedCam.blockPos = new BlockPos(24, 72, 8);
                movedSectionCapturedCam.smartCull = true;
                movedSectionCapturedCam.isFrustumCaptured = true;
                movedSectionCapturedCam.cullFrustum = capturedFrustum;

                h4.captureFrustum();
                assertTrue(a4.repositionCamera(SectionPos.of(1, 4, 0)));
                h4.invalidate();
                h4.update(movedSectionCapturedCam, 90, new ChunkLoadingRenderState());

                case4PostOctree = h4.getOctree();
                case4OctreeCenter = readOctreeCenter(case4PostOctree);
                case4ExtraRebuilds = h4.syncRebuilds() - beforeCaptureFrame4;
            }

            SectionOcclusionGraph g5 = new SectionOcclusionGraph();
            ViewArea a5 = buildHeadlessViewArea(g5, 4, -4, 19);
            try (HarnessBinding h5 = new HarnessBinding(g5)) {
                h5.waitAndReset(a5);
                a5.repositionCamera(SectionPos.of(0, 4, 0));
                h5.invalidate();
                for (SectionRenderDispatcher.RenderSection sec : a5.getSections()) {
                    sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
                }

                h5.update(originCam, 90, buildLoadedChunkSquare(4));
                assertTrue(h5.consumeFrustumUpdate());
                h5.addSectionsInFrustum(capturedFrustum, new ArrayList<>(), new ArrayList<>());
                assertFalse(h5.expectedChunks().contains(ChunkPos.pack(4, 0)));

                h5.captureFrustum();
                ChunkLoadingRenderState unloadChunk40 = new ChunkLoadingRenderState();
                unloadChunk40.removedLoadedChunks.add(ChunkPos.pack(4, 0));
                h5.update(capturedOriginCam, 90, unloadChunk40);
                assertFalse(h5.expectedChunks().contains(ChunkPos.pack(4, 0)));

                h5.killFrustum();
                case5ConsumedFrustumUpdate = h5.consumeFrustumUpdate();
                List<SectionRenderDispatcher.RenderSection> uncaptureVis = new ArrayList<>();
                List<SectionRenderDispatcher.RenderSection> uncaptureNear = new ArrayList<>();
                h5.addSectionsInFrustum(capturedFrustum, uncaptureVis, uncaptureNear);
                case5ExpectedChunk40BeforeUpdate = h5.expectedChunks().contains(ChunkPos.pack(4, 0));
            }
        } finally {
            globalReg.activateRuntime(true, "loaded", prevClientActive);
        }

        assertAll(
            () -> assertNotNull(case1OriginNode, "CASE_1_originNodePresent"),
            () -> assertNull(case1OutsideNode, "CASE_1_outsideNodeRemainsNullAfterPostCaptureMeshCompile"),
            () -> assertEquals(new BlockPos(8, 72, 8), case2OctreeCenter, "CASE_2_octreeCenterFrozenAtPreCaptureSection"),
            () -> assertSame(case3PreOctree, case3PostOctree, "CASE_3_octreeFrozenAcrossCaptureFramePropagation"),
            () -> assertNull(case3OutsideNode, "CASE_3_outsideNodeNullAcrossCaptureFramePropagation"),
            () -> assertEquals(0, case3ExtraRebuilds, "CASE_3_zeroExtraRebuildsOnCaptureFramePropagation"),
            () -> assertSame(case4PreOctree, case4PostOctree, "CASE_4_octreeFrozenAcrossCaptureFrameInvalidate"),
            () -> assertEquals(new BlockPos(8, 72, 8), case4OctreeCenter, "CASE_4_octreeCenterFrozenAcrossCaptureFrameInvalidate"),
            () -> assertEquals(0, case4ExtraRebuilds, "CASE_4_zeroExtraRebuildsOnCaptureFrameInvalidate"),
            () -> assertTrue(case5ConsumedFrustumUpdate, "CASE_5_stationaryUncaptureMarksFrustumUpdate"),
            () -> assertTrue(case5ExpectedChunk40BeforeUpdate, "CASE_5_stationaryUncapturePopulatesExpectedChunksInLevelExtractor")
        );
    }

    @Test
    void sectionGraphAsyncOffloadStationaryNotifyBgBufferCleanupAndNativeAvx2FrustumPass(@TempDir Path tempDir) throws Exception {
        AnvilBootstrap.initializeRuntime();
        ModuleRegistry globalReg = ModuleRegistry.global();
        boolean prevClientActive = globalReg.isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
        globalReg.activateRuntime(true, "loaded", true);
        globalReg.setForceFallbackOverride(false);
        globalReg.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);

        try {
            NativeLoadResult loaded = NativeLoader.load(tempDir, SectionGraphAndSpriteCullTest.class.getClassLoader());
            assertTrue(loaded.available(), loaded::reason);
            CullingNative bindings = CullingNative.bind(loaded.lookup());

            try (AnvilSectionGraphBuffer buf = new AnvilSectionGraphBuffer()) {
                int viewDistance = 4;
                int minSecY = 0;
                int maxSecY = 4;
                int sizeXz = viewDistance * 2 + 1;
                int sizeY = maxSecY - minSecY + 1;
                int total = sizeXz * sizeXz * sizeY;
                buf.ensureCapacity(total);
                long[] states = buf.heapSectionStates();
                for (int i = 0; i < total; i++) {
                    states[i] = CullingLayouts.ANVIL_SEC_VIS_MASK_ALL
                        | CullingLayouts.ANVIL_SEC_FLAG_CHUNK_LOADED
                        | CullingLayouts.ANVIL_SEC_FLAG_VALID;
                }
                buf.flushSectionStates(total);
                buf.writeConfigAllInside(
                    8.5D,
                    40.5D,
                    8.5D,
                    8,
                    40,
                    8,
                    0,
                    0,
                    minSecY,
                    maxSecY,
                    viewDistance,
                    0,
                    80,
                    true,
                    CullingLayouts.ANVIL_OCCLUSION_FAULT_NONE
                );
                assertEquals(AnvilLayouts.ANVIL_OK, bindings.traverseSectionGraphRaw(
                    buf.configSegment(),
                    buf.sectionStatesSegment(),
                    total,
                    buf.scratchSegment(),
                    buf.scratchByteCapacity(),
                    buf.outVisibleSegment(),
                    buf.outNearbySegment(),
                    buf.outWaitingSegment(),
                    buf.outEmptyUncompiledSegment(),
                    buf.sectionCapacity(),
                    buf.countsSegment(),
                    buf.statsSegment()
                ));
                buf.pullOutputs();
                SectionGraphStatsSnapshot fastStats = CullingNative.readSectionGraphStats(buf.statsSegment());
                assertEquals(0L, fastStats.octreeBranchesTested());
                assertTrue(buf.visibleCount() >= 128);

                int rCount = buf.visibleCount();
                int[] rMinX = new int[rCount];
                int[] rMinY = new int[rCount];
                int[] rMinZ = new int[rCount];
                for (int i = 0; i < rCount; i++) {
                    int idx = buf.heapVisible()[i];
                    int gx = idx % sizeXz;
                    int tmp = idx / sizeXz;
                    int gy = tmp % sizeY;
                    int gz = tmp / sizeY;
                    rMinX[i] = (gx - viewDistance) << 4;
                    rMinY[i] = (minSecY + gy) << 4;
                    rMinZ[i] = (gz - viewDistance) << 4;
                }
                buf.uploadReachableAabbs(rMinX, rMinY, rMinZ, rCount);

                Matrix4f mv = new Matrix4f().rotationXYZ(0.25F, -0.6F, 0.0F);
                Matrix4f pr = new Matrix4f().perspective((float) Math.toRadians(70.0D), 16.0F / 9.0F, 0.05F, 256.0F);
                Matrix4f combined = new Matrix4f(pr).mul(mv);
                int[] planeBits = new int[24];
                FrustumPlaneExtractor.writeNormalizedPlanesToInts(combined, planeBits, 0);

                CullingNative.resetAccumulatedStats();
                assertTrue(buf.evaluateReachableFrustumNative(8.5D, 40.5D, 8.5D, planeBits, rCount));
                assertEquals(0L, CullingNative.snapshotAccumulatedStats().batchesExecuted());

                byte[] visFlags = buf.heapReachVisibleFlags();
                float[] planes = new float[24];
                for (int pIdx = 0; pIdx < 24; pIdx++) {
                    planes[pIdx] = Float.intBitsToFloat(planeBits[pIdx]);
                }
                for (int i = 0; i < rCount; i++) {
                    float x0 = (float) ((double) rMinX[i] - 8.5D);
                    float y0 = (float) ((double) rMinY[i] - 40.5D);
                    float z0 = (float) ((double) rMinZ[i] - 8.5D);
                    float x1 = (float) ((double) (rMinX[i] + 16) - 8.5D);
                    float y1 = (float) ((double) (rMinY[i] + 16) - 40.5D);
                    float z1 = (float) ((double) (rMinZ[i] + 16) - 8.5D);
                    boolean expectedVis = true;
                    for (int pIdx = 0; pIdx < 6; pIdx++) {
                        int b = pIdx << 2;
                        float nx = planes[b], ny = planes[b + 1], nz = planes[b + 2], nw = planes[b + 3];
                        float px = nx < 0.0F ? x0 : x1;
                        float py = ny < 0.0F ? y0 : y1;
                        float pz = nz < 0.0F ? z0 : z1;
                        if (!(((nx * px) + (ny * py)) + (nz * pz) >= -nw)) {
                            expectedVis = false;
                            break;
                        }
                    }
                    assertEquals(expectedVis, visFlags[i] != 0, "AVX2 section frustum mismatch at i=" + i);
                }
            }

            SectionOcclusionGraph vanillaGraph = new SectionOcclusionGraph();
            ViewArea viewArea = buildHeadlessViewArea(vanillaGraph, 4, -4, 19);
            SectionMesh sealedOpaqueMesh = (d1, d2) -> false;

            try (HarnessBinding harness = new HarnessBinding(vanillaGraph)) {
                AnvilSectionGraphBridge bridge = (AnvilSectionGraphBridge) harness.mixinBridgeField.get(harness.mixinInstance);
                bridge.setSimulateLiveGameplayForTest(true);

                harness.waitAndReset(viewArea);
                viewArea.repositionCamera(SectionPos.of(0, 4, 0));
                harness.invalidate();

                for (SectionRenderDispatcher.RenderSection sec : viewArea.getSections()) {
                    long node = sec.getSectionNode();
                    int manhattan = Math.abs(SectionPos.x(node)) + Math.abs(SectionPos.y(node) - 4) + Math.abs(SectionPos.z(node));
                    sec.sectionMesh.set(manhattan == 1 ? sealedOpaqueMesh : CompiledSectionMesh.EMPTY);
                }

                SectionRenderDispatcher.RenderSection eastWall = viewArea.getRenderSectionAt(new BlockPos(24, 72, 8));
                SectionRenderDispatcher.RenderSection outside = viewArea.getRenderSectionAt(new BlockPos(40, 72, 8));
                assertNotNull(eastWall);
                assertNotNull(outside);

                Matrix4f proj = new Matrix4f().ortho(-512.0F, 512.0F, -512.0F, 512.0F, -512.0F, 512.0F);
                TestAccessorFrustum frustum = new TestAccessorFrustum(new Matrix4f(), proj);
                frustum.prepare(8.5D, 72.5D, 8.5D);

                CameraRenderState cam = new CameraRenderState();
                cam.pos = new Vec3(8.5D, 72.5D, 8.5D);
                cam.blockPos = new BlockPos(8, 72, 8);
                cam.smartCull = true;
                cam.cullFrustum = frustum;

                harness.update(cam, 90, buildLoadedChunkSquare(4));
                assertTrue(harness.consumeFrustumUpdate());

                List<SectionRenderDispatcher.RenderSection> vis = new ArrayList<>(128);
                List<SectionRenderDispatcher.RenderSection> near = new ArrayList<>(64);
                harness.addSectionsInFrustum(frustum, vis, near);
                assertFalse(vis.contains(outside));
                assertEquals(0L, bridge.asyncRebuildsCompletedForTest());

                eastWall.sectionMesh.set(CompiledSectionMesh.EMPTY);
                harness.schedulePropagationFrom(eastWall);
                harness.update(cam, 90, new ChunkLoadingRenderState());
                assertTrue(harness.consumeFrustumUpdate());

                vis.clear();
                near.clear();
                harness.addSectionsInFrustum(frustum, vis, near);

                boolean notified = false;
                for (int spin = 0; spin < 200; spin++) {
                    if (harness.consumeFrustumUpdate()) {
                        notified = true;
                        break;
                    }
                    Thread.sleep(5L);
                }
                assertTrue(notified, "Expected async GRAPH_EXECUTOR completion to notify needsFrustumUpdate on stationary camera");
                assertTrue(bridge.asyncRebuildsCompletedForTest() >= 1L);

                vis.clear();
                near.clear();
                harness.addSectionsInFrustum(frustum, vis, near);
                assertTrue(vis.contains(outside), "Expected stationary camera next frame to consume pendingSnapshot and reveal outside section");

                bridge.close();
                assertTrue(bridge.areAllBuffersClosedForTest());
            }
        } finally {
            globalReg.activateRuntime(true, "loaded", prevClientActive);
        }
    }

    @Test
    void postUncaptureAsyncRebuildInvalidatesSnapshotAfterConstantSizeChunkSwapDuringCapture(@TempDir Path tempDir) throws Exception {
        AnvilBootstrap.initializeRuntime();
        ModuleRegistry globalReg = ModuleRegistry.global();
        boolean prevClientActive = globalReg.isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING);
        globalReg.activateRuntime(true, "loaded", true);
        globalReg.setForceFallbackOverride(false);
        globalReg.setModuleDispatchFallbackOverride(AnvilModuleId.CLIENT_CULLING, false);

        try {
            NativeLoadResult loaded = NativeLoader.load(tempDir, SectionGraphAndSpriteCullTest.class.getClassLoader());
            assertTrue(loaded.available(), loaded::reason);
            CullingNative.bind(loaded.lookup());

            Matrix4f proj = new Matrix4f().ortho(-512.0F, 512.0F, -512.0F, 512.0F, -512.0F, 512.0F);
            TestAccessorFrustum frustumA = new TestAccessorFrustum(new Matrix4f(), proj);
            frustumA.prepare(8.5D, 72.5D, 8.5D);
            TestAccessorFrustum frustumB = new TestAccessorFrustum(new Matrix4f(), proj);
            frustumB.prepare(1.5D, 72.5D, 8.5D);

            CameraRenderState camA = new CameraRenderState();
            camA.pos = new Vec3(8.5D, 72.5D, 8.5D);
            camA.blockPos = new BlockPos(8, 72, 8);
            camA.smartCull = true;
            camA.cullFrustum = frustumA;

            CameraRenderState capturedCamA = new CameraRenderState();
            capturedCamA.pos = camA.pos;
            capturedCamA.blockPos = camA.blockPos;
            capturedCamA.smartCull = true;
            capturedCamA.isFrustumCaptured = true;
            capturedCamA.cullFrustum = frustumA;

            CameraRenderState camB = new CameraRenderState();
            camB.pos = new Vec3(1.5D, 72.5D, 8.5D);
            camB.blockPos = new BlockPos(1, 72, 8);
            camB.smartCull = true;
            camB.cullFrustum = frustumB;

            boolean vanillaHasNewChunkSection;
            boolean vanillaHasUnloadedChunkSection;
            boolean vanillaHasUnemptiedSection;
            boolean vanillaHasNewlyEmptiedSection;

            SectionOcclusionGraph refGraph = new SectionOcclusionGraph();
            ViewArea refArea = buildHeadlessViewArea(refGraph, 4, -4, 19);
            try (HarnessBinding refHarness = new HarnessBinding(refGraph)) {
                refHarness.waitAndReset(refArea);
                refArea.repositionCamera(SectionPos.of(0, 4, 0));
                refHarness.invalidate();
                for (SectionRenderDispatcher.RenderSection sec : refArea.getSections()) {
                    sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
                }
                SectionRenderDispatcher.RenderSection refNewChunkSec = refArea.getRenderSectionAt(new BlockPos(40, 72, 8));
                SectionRenderDispatcher.RenderSection refOldChunkSec = refArea.getRenderSectionAt(new BlockPos(8, 72, 40));
                SectionRenderDispatcher.RenderSection refInitiallyEmpty = refArea.getRenderSectionAt(new BlockPos(24, 72, 8));
                SectionRenderDispatcher.RenderSection refNewlyEmpty = refArea.getRenderSectionAt(new BlockPos(-8, 72, 8));

                ChunkLoadingRenderState refInit = buildLoadedChunkSquare(4);
                refInit.addedLoadedChunks.remove(ChunkPos.pack(2, 0));
                refInit.addedEmptySections.add(refInitiallyEmpty.getSectionNode());
                refHarness.onUpdateLoadedChunks(refInit.addedLoadedChunks, refInit.removedLoadedChunks);
                refHarness.onUpdateEmptySections(refInit.addedEmptySections, refInit.removedEmptySections);
                refHarness.onScheduleFullUpdate(camA);

                ChunkLoadingRenderState refSwap = new ChunkLoadingRenderState();
                refSwap.addedLoadedChunks.add(ChunkPos.pack(2, 0));
                refSwap.removedLoadedChunks.add(ChunkPos.pack(0, 2));
                refSwap.addedEmptySections.add(refNewlyEmpty.getSectionNode());
                refSwap.removedEmptySections.add(refInitiallyEmpty.getSectionNode());
                refHarness.onUpdateLoadedChunks(refSwap.addedLoadedChunks, refSwap.removedLoadedChunks);
                refHarness.onUpdateEmptySections(refSwap.addedEmptySections, refSwap.removedEmptySections);
                refHarness.onScheduleFullUpdate(camB);

                List<SectionRenderDispatcher.RenderSection> refVis = new ArrayList<>(128);
                refGraph.addSectionsInFrustum(frustumB, refVis, new ArrayList<>());
                vanillaHasNewChunkSection = refVis.contains(refNewChunkSec);
                vanillaHasUnloadedChunkSection = refVis.contains(refOldChunkSec);
                vanillaHasUnemptiedSection = refVis.contains(refInitiallyEmpty);
                vanillaHasNewlyEmptiedSection = refVis.contains(refNewlyEmpty);
            }

            assertTrue(vanillaHasNewChunkSection);
            assertFalse(vanillaHasUnloadedChunkSection);
            assertTrue(vanillaHasUnemptiedSection);
            assertFalse(vanillaHasNewlyEmptiedSection);

            SectionOcclusionGraph anvilGraph = new SectionOcclusionGraph();
            ViewArea viewArea = buildHeadlessViewArea(anvilGraph, 4, -4, 19);
            try (HarnessBinding harness = new HarnessBinding(anvilGraph)) {
                AnvilSectionGraphBridge bridge = (AnvilSectionGraphBridge) harness.mixinBridgeField.get(harness.mixinInstance);
                bridge.setSimulateLiveGameplayForTest(true);

                harness.waitAndReset(viewArea);
                viewArea.repositionCamera(SectionPos.of(0, 4, 0));
                harness.invalidate();
                for (SectionRenderDispatcher.RenderSection sec : viewArea.getSections()) {
                    sec.sectionMesh.set(CompiledSectionMesh.EMPTY);
                }

                SectionRenderDispatcher.RenderSection originSec = viewArea.getRenderSectionAt(new BlockPos(8, 72, 8));
                SectionRenderDispatcher.RenderSection newChunkSec = viewArea.getRenderSectionAt(new BlockPos(40, 72, 8));
                SectionRenderDispatcher.RenderSection oldChunkSec = viewArea.getRenderSectionAt(new BlockPos(8, 72, 40));
                SectionRenderDispatcher.RenderSection initiallyEmpty = viewArea.getRenderSectionAt(new BlockPos(24, 72, 8));
                SectionRenderDispatcher.RenderSection newlyEmpty = viewArea.getRenderSectionAt(new BlockPos(-8, 72, 8));
                assertNotNull(originSec);
                assertNotNull(newChunkSec);
                assertNotNull(oldChunkSec);
                assertNotNull(initiallyEmpty);
                assertNotNull(newlyEmpty);

                ChunkLoadingRenderState initLoading = buildLoadedChunkSquare(4);
                initLoading.addedLoadedChunks.remove(ChunkPos.pack(2, 0));
                initLoading.addedEmptySections.add(initiallyEmpty.getSectionNode());
                harness.update(camA, 90, initLoading);
                assertTrue(harness.consumeFrustumUpdate());

                List<SectionRenderDispatcher.RenderSection> vis = new ArrayList<>(128);
                List<SectionRenderDispatcher.RenderSection> near = new ArrayList<>(64);
                harness.addSectionsInFrustum(frustumA, vis, near);
                assertFalse(vis.contains(newChunkSec));
                assertTrue(vis.contains(oldChunkSec));

                harness.schedulePropagationFrom(originSec);
                harness.update(camA, 90, new ChunkLoadingRenderState());
                assertTrue(harness.consumeFrustumUpdate());
                vis.clear();
                near.clear();
                harness.addSectionsInFrustum(frustumA, vis, near);

                boolean preCaptureAsyncDone = false;
                for (int spin = 0; spin < 200; spin++) {
                    if (harness.consumeFrustumUpdate()) {
                        preCaptureAsyncDone = true;
                        break;
                    }
                    Thread.sleep(5L);
                }
                assertTrue(preCaptureAsyncDone);
                vis.clear();
                near.clear();
                harness.addSectionsInFrustum(frustumA, vis, near);
                long asyncBeforeCapture = bridge.asyncRebuildsCompletedForTest();
                assertTrue(asyncBeforeCapture >= 1L);

                harness.captureFrustum();
                ChunkLoadingRenderState swapDuringCapture = new ChunkLoadingRenderState();
                swapDuringCapture.addedLoadedChunks.add(ChunkPos.pack(2, 0));
                swapDuringCapture.removedLoadedChunks.add(ChunkPos.pack(0, 2));
                swapDuringCapture.addedEmptySections.add(newlyEmpty.getSectionNode());
                swapDuringCapture.removedEmptySections.add(initiallyEmpty.getSectionNode());
                harness.update(capturedCamA, 90, swapDuringCapture);

                harness.killFrustum();
                assertTrue(harness.consumeFrustumUpdate());
                vis.clear();
                near.clear();
                harness.addSectionsInFrustum(frustumA, vis, near);
                assertTrue(vis.contains(newChunkSec));
                assertFalse(vis.contains(oldChunkSec));
                assertTrue(vis.contains(initiallyEmpty));
                assertFalse(vis.contains(newlyEmpty));

                harness.schedulePropagationFrom(originSec);
                harness.update(camB, 90, new ChunkLoadingRenderState());
                assertTrue(harness.consumeFrustumUpdate());
                vis.clear();
                near.clear();
                harness.addSectionsInFrustum(frustumB, vis, near);

                boolean postUncaptureAsyncDone = false;
                for (int spin = 0; spin < 200; spin++) {
                    if (harness.consumeFrustumUpdate()) {
                        postUncaptureAsyncDone = true;
                        break;
                    }
                    Thread.sleep(5L);
                }
                assertTrue(postUncaptureAsyncDone);
                assertTrue(bridge.asyncRebuildsCompletedForTest() > asyncBeforeCapture);

                vis.clear();
                near.clear();
                harness.addSectionsInFrustum(frustumB, vis, near);
                assertEquals(vanillaHasNewChunkSection, vis.contains(newChunkSec), "newChunkSec post-uncapture async visibility must match Vanilla");
                assertEquals(vanillaHasUnloadedChunkSection, vis.contains(oldChunkSec), "oldChunkSec post-uncapture async visibility must match Vanilla");
                assertEquals(vanillaHasUnemptiedSection, vis.contains(initiallyEmpty), "initiallyEmpty post-uncapture async visibility must match Vanilla");
                assertEquals(vanillaHasNewlyEmptiedSection, vis.contains(newlyEmpty), "newlyEmpty post-uncapture async visibility must match Vanilla");
            }
        } finally {
            globalReg.activateRuntime(true, "loaded", prevClientActive);
        }
    }
}
