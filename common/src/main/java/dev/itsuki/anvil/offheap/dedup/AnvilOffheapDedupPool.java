package dev.itsuki.anvil.offheap.dedup;

import it.unimi.dsi.fastutil.doubles.DoubleList;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class AnvilOffheapDedupPool {
    private static final int MAX_PROPERTY_ARRAY_POOL_SIZE = 65_536;
    private static final int MAX_FACE_STURDY_POOL_SIZE = 16_384;
    private static final int MAX_VOXEL_SHAPE_POOL_SIZE = 65_536;

    private static final Comparable<?>[] EMPTY_COMPARABLES = new Comparable<?>[0];
    private static final boolean[] EMPTY_BOOLEANS = new boolean[0];

    private static final ConcurrentHashMap<PropertyValuesKey, Comparable<?>[]> PROPERTY_VALUES_POOL =
        new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, boolean[]> FACE_STURDY_BIT_POOL =
        new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<BooleanArrayKey, boolean[]> FACE_STURDY_FALLBACK_POOL =
        new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<VoxelShapeKey, VoxelShape> VOXEL_SHAPE_POOL =
        new ConcurrentHashMap<>();

    private static final AtomicLong ARRAYS_INTERNED = new AtomicLong();
    private static final AtomicLong ARRAYS_REUSED = new AtomicLong();
    private static final AtomicLong FACE_STURDY_INTERNED = new AtomicLong();
    private static final AtomicLong FACE_STURDY_REUSED = new AtomicLong();
    private static final AtomicLong SHAPES_INTERNED = new AtomicLong();
    private static final AtomicLong SHAPES_REUSED = new AtomicLong();

    private AnvilOffheapDedupPool() {
    }

    public static Comparable<?>[] internPropertyValues(Comparable<?>[] values) {
        if (values == null) {
            return null;
        }
        if (values.length == 0) {
            ARRAYS_REUSED.incrementAndGet();
            return EMPTY_COMPARABLES;
        }
        PropertyValuesKey key = new PropertyValuesKey(values);
        Comparable<?>[] existing = PROPERTY_VALUES_POOL.get(key);
        if (existing != null) {
            ARRAYS_REUSED.incrementAndGet();
            return existing;
        }
        if (PROPERTY_VALUES_POOL.size() >= MAX_PROPERTY_ARRAY_POOL_SIZE) {
            return values;
        }
        Comparable<?>[] prior = PROPERTY_VALUES_POOL.putIfAbsent(key, values);
        if (prior != null) {
            ARRAYS_REUSED.incrementAndGet();
            return prior;
        }
        ARRAYS_INTERNED.incrementAndGet();
        return values;
    }

    public static boolean[] internFaceSturdy(boolean[] faceSturdy) {
        if (faceSturdy == null) {
            return null;
        }
        int len = faceSturdy.length;
        if (len == 0) {
            FACE_STURDY_REUSED.incrementAndGet();
            return EMPTY_BOOLEANS;
        }
        if (len <= 56) {
            long mask = ((long) len) << 56;
            for (int i = 0; i < len; i++) {
                if (faceSturdy[i]) {
                    mask |= (1L << i);
                }
            }
            Long key = Long.valueOf(mask);
            boolean[] existing = FACE_STURDY_BIT_POOL.get(key);
            if (existing != null) {
                FACE_STURDY_REUSED.incrementAndGet();
                return existing;
            }
            if (FACE_STURDY_BIT_POOL.size() >= MAX_FACE_STURDY_POOL_SIZE) {
                return faceSturdy;
            }
            boolean[] prior = FACE_STURDY_BIT_POOL.putIfAbsent(key, faceSturdy);
            if (prior != null) {
                FACE_STURDY_REUSED.incrementAndGet();
                return prior;
            }
            FACE_STURDY_INTERNED.incrementAndGet();
            return faceSturdy;
        }
        BooleanArrayKey key = new BooleanArrayKey(faceSturdy);
        boolean[] existing = FACE_STURDY_FALLBACK_POOL.get(key);
        if (existing != null) {
            FACE_STURDY_REUSED.incrementAndGet();
            return existing;
        }
        if (FACE_STURDY_FALLBACK_POOL.size() >= MAX_FACE_STURDY_POOL_SIZE) {
            return faceSturdy;
        }
        boolean[] prior = FACE_STURDY_FALLBACK_POOL.putIfAbsent(key, faceSturdy);
        if (prior != null) {
            FACE_STURDY_REUSED.incrementAndGet();
            return prior;
        }
        FACE_STURDY_INTERNED.incrementAndGet();
        return faceSturdy;
    }

    public static VoxelShape internVoxelShape(VoxelShape shape) {
        if (shape == null || shape.isEmpty()) {
            return shape;
        }
        VoxelShapeKey key = VoxelShapeKey.from(shape);
        VoxelShape existing = VOXEL_SHAPE_POOL.get(key);
        if (existing != null) {
            SHAPES_REUSED.incrementAndGet();
            return existing;
        }
        if (VOXEL_SHAPE_POOL.size() >= MAX_VOXEL_SHAPE_POOL_SIZE) {
            return shape;
        }
        VoxelShape prior = VOXEL_SHAPE_POOL.putIfAbsent(key, shape);
        if (prior != null) {
            SHAPES_REUSED.incrementAndGet();
            return prior;
        }
        SHAPES_INTERNED.incrementAndGet();
        return shape;
    }

    public static OffheapDedupStats snapshot() {
        return new OffheapDedupStats(
            ARRAYS_INTERNED.get(),
            ARRAYS_REUSED.get(),
            FACE_STURDY_INTERNED.get(),
            FACE_STURDY_REUSED.get(),
            SHAPES_INTERNED.get(),
            SHAPES_REUSED.get(),
            PROPERTY_VALUES_POOL.size(),
            FACE_STURDY_BIT_POOL.size() + FACE_STURDY_FALLBACK_POOL.size(),
            VOXEL_SHAPE_POOL.size()
        );
    }

    public static void clear() {
        PROPERTY_VALUES_POOL.clear();
        FACE_STURDY_BIT_POOL.clear();
        FACE_STURDY_FALLBACK_POOL.clear();
        VOXEL_SHAPE_POOL.clear();
        ARRAYS_INTERNED.set(0L);
        ARRAYS_REUSED.set(0L);
        FACE_STURDY_INTERNED.set(0L);
        FACE_STURDY_REUSED.set(0L);
        SHAPES_INTERNED.set(0L);
        SHAPES_REUSED.set(0L);
    }

    public record OffheapDedupStats(
        long arraysInterned,
        long arraysReused,
        long faceSturdyInterned,
        long faceSturdyReused,
        long shapesInterned,
        long shapesReused,
        int propertyArrayPoolSize,
        int faceSturdyPoolSize,
        int voxelShapePoolSize
    ) {
    }

    private static final class PropertyValuesKey {
        private final Comparable<?>[] values;
        private final int hash;

        private PropertyValuesKey(Comparable<?>[] values) {
            this.values = values;
            this.hash = Arrays.hashCode(values);
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof PropertyValuesKey other)) {
                return false;
            }
            return this.hash == other.hash && Arrays.equals(this.values, other.values);
        }
    }

    private static final class BooleanArrayKey {
        private final boolean[] values;
        private final int hash;

        private BooleanArrayKey(boolean[] values) {
            this.values = values;
            this.hash = Arrays.hashCode(values);
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof BooleanArrayKey other)) {
                return false;
            }
            return this.hash == other.hash && Arrays.equals(this.values, other.values);
        }
    }

    private static final class VoxelShapeKey {
        private final Class<?> shapeClass;
        private final long[] coordsX;
        private final long[] coordsY;
        private final long[] coordsZ;
        private final long[] boxes;
        private final int hash;

        private VoxelShapeKey(
            Class<?> shapeClass,
            long[] coordsX,
            long[] coordsY,
            long[] coordsZ,
            long[] boxes,
            int hash
        ) {
            this.shapeClass = shapeClass;
            this.coordsX = coordsX;
            this.coordsY = coordsY;
            this.coordsZ = coordsZ;
            this.boxes = boxes;
            this.hash = hash;
        }

        static VoxelShapeKey from(VoxelShape shape) {
            long[] cx = extractCoords(shape.getCoords(Direction.Axis.X));
            long[] cy = extractCoords(shape.getCoords(Direction.Axis.Y));
            long[] cz = extractCoords(shape.getCoords(Direction.Axis.Z));

            LongArrayBuilder builder = new LongArrayBuilder(6);
            shape.forAllBoxes((minX, minY, minZ, maxX, maxY, maxZ) -> {
                builder.append(Double.doubleToRawLongBits(minX));
                builder.append(Double.doubleToRawLongBits(minY));
                builder.append(Double.doubleToRawLongBits(minZ));
                builder.append(Double.doubleToRawLongBits(maxX));
                builder.append(Double.doubleToRawLongBits(maxY));
                builder.append(Double.doubleToRawLongBits(maxZ));
            });
            long[] boxes = builder.toArray();
            Class<?> cls = shape.getClass();
            int h = cls.hashCode();
            h = 31 * h + Arrays.hashCode(cx);
            h = 31 * h + Arrays.hashCode(cy);
            h = 31 * h + Arrays.hashCode(cz);
            h = 31 * h + Arrays.hashCode(boxes);
            return new VoxelShapeKey(cls, cx, cy, cz, boxes, h);
        }

        private static long[] extractCoords(DoubleList list) {
            int n = list.size();
            long[] out = new long[n];
            for (int i = 0; i < n; i++) {
                out[i] = Double.doubleToRawLongBits(list.getDouble(i));
            }
            return out;
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof VoxelShapeKey other)) {
                return false;
            }
            return this.hash == other.hash
                && this.shapeClass == other.shapeClass
                && Arrays.equals(this.coordsX, other.coordsX)
                && Arrays.equals(this.coordsY, other.coordsY)
                && Arrays.equals(this.coordsZ, other.coordsZ)
                && Arrays.equals(this.boxes, other.boxes);
        }
    }

    private static final class LongArrayBuilder {
        private long[] data;
        private int size;

        private LongArrayBuilder(int initialCapacity) {
            this.data = new long[initialCapacity];
        }

        void append(long value) {
            if (this.size == this.data.length) {
                this.data = Arrays.copyOf(this.data, this.data.length << 1);
            }
            this.data[this.size++] = value;
        }

        long[] toArray() {
            if (this.size == this.data.length) {
                return this.data;
            }
            return Arrays.copyOf(this.data, this.size);
        }
    }
}
