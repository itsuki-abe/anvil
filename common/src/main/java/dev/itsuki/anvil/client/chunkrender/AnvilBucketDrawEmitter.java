package dev.itsuki.anvil.client.chunkrender;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.renderer.DynamicGpuData;

public final class AnvilBucketDrawEmitter {
    public static final class DirectDrawGroup {
        public GpuBufferSlice vertexBuffer;
        public GpuBufferSlice indexBuffer;
        public IndexType indexType;
        public int[] drawData = new int[512 * 5];
        public int drawCount;

        public void reset(GpuBufferSlice vb, GpuBufferSlice ib, IndexType it) {
            this.vertexBuffer = vb;
            this.indexBuffer = ib;
            this.indexType = it;
            this.drawCount = 0;
        }

        public void addDraw(int indexCount, int instanceCount, int firstIndex, int baseVertex, int baseInstance) {
            int offset = this.drawCount * 5;
            int[] arr = this.drawData;
            if (offset + 5 > arr.length) {
                arr = Arrays.copyOf(arr, arr.length << 1);
                this.drawData = arr;
            }
            arr[offset] = indexCount;
            arr[offset + 1] = instanceCount;
            arr[offset + 2] = firstIndex;
            arr[offset + 3] = baseVertex;
            arr[offset + 4] = baseInstance;
            this.drawCount++;
        }
    }

    private AnvilBucketDrawEmitter() {}

    public static int computeVisMask(int camSecX, int camSecY, int camSecZ, int secX, int secY, int secZ) {
        int visMask = 129;
        if (camSecY <= secY) {
            visMask |= 2;
        }
        if (camSecY >= secY) {
            visMask |= 4;
        }
        if (camSecZ <= secZ) {
            visMask |= 8;
        }
        if (camSecZ >= secZ) {
            visMask |= 16;
        }
        if (camSecX <= secX) {
            visMask |= 32;
        }
        if (camSecX >= secX) {
            visMask |= 64;
        }
        return visMask;
    }

    public static boolean hasAnyVisibleBucketFace(int[] bucketCounts, int visMask) {
        int visibleFaceTotal = 0;
        if ((visMask & 1) != 0) visibleFaceTotal += bucketCounts[0];
        if ((visMask & 2) != 0) visibleFaceTotal += bucketCounts[1];
        if ((visMask & 4) != 0) visibleFaceTotal += bucketCounts[2];
        if ((visMask & 8) != 0) visibleFaceTotal += bucketCounts[3];
        if ((visMask & 16) != 0) visibleFaceTotal += bucketCounts[4];
        if ((visMask & 32) != 0) visibleFaceTotal += bucketCounts[5];
        if ((visMask & 64) != 0) visibleFaceTotal += bucketCounts[6];
        if (bucketCounts.length > 7) visibleFaceTotal += bucketCounts[7];
        return visibleFaceTotal > 0;
    }

    public static int emitBucketDraws(
        DirectDrawGroup drawGroup,
        int[] bucketCounts,
        int visMask,
        int gapThreshold,
        int sectionInfoIdx,
        int maxIndices
    ) {
        int faceCursor = 0;
        int runStart = -1;
        int runFaces = 0;
        int gapFaces = 0;
        for (int b = 0, bucketLen = bucketCounts.length; b < bucketLen; b++) {
            int cnt = bucketCounts[b];
            if (cnt == 0) {
                continue;
            }
            if ((visMask & (1 << b)) != 0) {
                if (runStart < 0) {
                    runStart = faceCursor;
                    runFaces = cnt;
                    gapFaces = 0;
                } else if (gapFaces <= gapThreshold) {
                    runFaces += gapFaces + cnt;
                    gapFaces = 0;
                } else {
                    int runIndices = runFaces * 6;
                    if (runIndices > maxIndices) {
                        maxIndices = runIndices;
                    }
                    drawGroup.addDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx);
                    runStart = faceCursor;
                    runFaces = cnt;
                    gapFaces = 0;
                }
            } else if (runStart >= 0) {
                gapFaces += cnt;
            }
            faceCursor += cnt;
        }
        if (runFaces > 0) {
            int runIndices = runFaces * 6;
            if (runIndices > maxIndices) {
                maxIndices = runIndices;
            }
            drawGroup.addDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx);
        }
        return maxIndices;
    }

    public static int emitIndexedDraws(
        List<DynamicGpuData.IndexedDraw> draws,
        int[] bucketCounts,
        int visMask,
        int gapThreshold,
        int sectionInfoIdx,
        int maxIndices
    ) {
        int faceCursor = 0;
        int runStart = -1;
        int runFaces = 0;
        int gapFaces = 0;
        for (int b = 0, bucketLen = bucketCounts.length; b < bucketLen; b++) {
            int cnt = bucketCounts[b];
            if (cnt == 0) {
                continue;
            }
            if ((visMask & (1 << b)) != 0) {
                if (runStart < 0) {
                    runStart = faceCursor;
                    runFaces = cnt;
                    gapFaces = 0;
                } else if (gapFaces <= gapThreshold) {
                    runFaces += gapFaces + cnt;
                    gapFaces = 0;
                } else {
                    int runIndices = runFaces * 6;
                    if (runIndices > maxIndices) {
                        maxIndices = runIndices;
                    }
                    draws.add(new DynamicGpuData.IndexedDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx));
                    runStart = faceCursor;
                    runFaces = cnt;
                    gapFaces = 0;
                }
            } else if (runStart >= 0) {
                gapFaces += cnt;
            }
            faceCursor += cnt;
        }
        if (runFaces > 0) {
            int runIndices = runFaces * 6;
            if (runIndices > maxIndices) {
                maxIndices = runIndices;
            }
            draws.add(new DynamicGpuData.IndexedDraw(runIndices, 1, 0, runStart << 2, sectionInfoIdx));
        }
        return maxIndices;
    }
}
