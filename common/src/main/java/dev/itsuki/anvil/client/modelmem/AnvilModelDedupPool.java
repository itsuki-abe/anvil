package dev.itsuki.anvil.client.modelmem;

import dev.itsuki.anvil.offheap.dedup.AnvilOffheapDedupPool;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.joml.Vector3f;
import org.joml.Vector3fc;

public final class AnvilModelDedupPool {
    private static final int MAX_VECTOR_POOL_SIZE = 262_144;
    private static final int MAX_QUAD_POOL_SIZE = 262_144;
    private static final int MAX_QUAD_LIST_POOL_SIZE = 131_072;
    private static final int MAX_SELECTOR_POOL_SIZE = 65_536;

    private static final ConcurrentHashMap<Vector3fKey, Vector3fc> VECTOR_POOL = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<BakedQuadKey, BakedQuad> QUAD_POOL = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<QuadListKey, List<BakedQuad>> QUAD_LIST_POOL = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Object, Object> SELECTOR_POOL = new ConcurrentHashMap<>();

    private static final AtomicLong VECTORS_INTERNED = new AtomicLong();
    private static final AtomicLong VECTORS_REUSED = new AtomicLong();
    private static final AtomicLong QUADS_INTERNED = new AtomicLong();
    private static final AtomicLong QUADS_REUSED = new AtomicLong();
    private static final AtomicLong LISTS_INTERNED = new AtomicLong();
    private static final AtomicLong LISTS_REUSED = new AtomicLong();
    private static final AtomicLong SELECTORS_INTERNED = new AtomicLong();
    private static final AtomicLong SELECTORS_REUSED = new AtomicLong();
    private static final AtomicLong RELOAD_TRIMS = new AtomicLong();

    private static final AtomicReference<ModelDedupStats> LAST_RELOAD_STATS =
        new AtomicReference<>(ModelDedupStats.EMPTY);

    private AnvilModelDedupPool() {
    }

    public static Vector3fc internVector3fc(Vector3fc vector) {
        if (vector == null || vector.getClass() != Vector3f.class) {
            return vector;
        }
        int xBits = Float.floatToRawIntBits(vector.x());
        int yBits = Float.floatToRawIntBits(vector.y());
        int zBits = Float.floatToRawIntBits(vector.z());
        Vector3fKey key = new Vector3fKey(xBits, yBits, zBits);
        Vector3fc existing = VECTOR_POOL.get(key);
        if (existing != null) {
            VECTORS_REUSED.incrementAndGet();
            return existing;
        }
        if (VECTOR_POOL.size() >= MAX_VECTOR_POOL_SIZE) {
            return vector;
        }
        Vector3fc prior = VECTOR_POOL.putIfAbsent(key, vector);
        if (prior != null) {
            VECTORS_REUSED.incrementAndGet();
            return prior;
        }
        VECTORS_INTERNED.incrementAndGet();
        return vector;
    }

    public static BakedQuad internQuad(BakedQuad quad) {
        if (quad == null || quad.getClass() != BakedQuad.class) {
            return quad;
        }
        BakedQuadKey key = new BakedQuadKey(quad);
        BakedQuad existing = QUAD_POOL.get(key);
        if (existing != null) {
            QUADS_REUSED.incrementAndGet();
            return existing;
        }
        if (QUAD_POOL.size() >= MAX_QUAD_POOL_SIZE) {
            return quad;
        }
        BakedQuad prior = QUAD_POOL.putIfAbsent(key, quad);
        if (prior != null) {
            QUADS_REUSED.incrementAndGet();
            return prior;
        }
        QUADS_INTERNED.incrementAndGet();
        return quad;
    }

    public static List<BakedQuad> internQuadList(List<BakedQuad> quads) {
        if (quads == null) {
            return null;
        }
        int size = quads.size();
        if (size == 0) {
            LISTS_REUSED.incrementAndGet();
            return List.of();
        }
        BakedQuad[] canonical = new BakedQuad[size];
        for (int i = 0; i < size; i++) {
            BakedQuad q = quads.get(i);
            if (q == null) {
                return quads;
            }
            canonical[i] = internQuad(q);
        }
        QuadListKey key = new QuadListKey(canonical);
        List<BakedQuad> existing = QUAD_LIST_POOL.get(key);
        if (existing != null) {
            LISTS_REUSED.incrementAndGet();
            return existing;
        }
        List<BakedQuad> immutable = List.of(canonical);
        if (QUAD_LIST_POOL.size() >= MAX_QUAD_LIST_POOL_SIZE) {
            return immutable;
        }
        List<BakedQuad> prior = QUAD_LIST_POOL.putIfAbsent(key, immutable);
        if (prior != null) {
            LISTS_REUSED.incrementAndGet();
            return prior;
        }
        LISTS_INTERNED.incrementAndGet();
        return immutable;
    }

    @SuppressWarnings("unchecked")
    public static <T> Predicate<T> internPredicate(Predicate<T> predicate) {
        if (predicate == null) {
            return null;
        }
        Object existing = SELECTOR_POOL.get(predicate);
        if (existing != null) {
            if (existing != predicate) {
                SELECTORS_REUSED.incrementAndGet();
            }
            return (Predicate<T>) existing;
        }
        if (SELECTOR_POOL.size() >= MAX_SELECTOR_POOL_SIZE) {
            return predicate;
        }
        Object prior = SELECTOR_POOL.putIfAbsent(predicate, predicate);
        if (prior != null) {
            if (prior != predicate) {
                SELECTORS_REUSED.incrementAndGet();
            }
            return (Predicate<T>) prior;
        }
        SELECTORS_INTERNED.incrementAndGet();
        return predicate;
    }

    public static ModelDedupStats finishReloadAndTrim() {
        AnvilOffheapDedupPool.OffheapDedupStats offheap = AnvilOffheapDedupPool.snapshot();
        long trims = RELOAD_TRIMS.incrementAndGet();
        ModelDedupStats stats = new ModelDedupStats(
            VECTORS_INTERNED.get(),
            VECTORS_REUSED.get(),
            QUADS_INTERNED.get(),
            QUADS_REUSED.get(),
            LISTS_INTERNED.get(),
            LISTS_REUSED.get(),
            SELECTORS_INTERNED.get(),
            SELECTORS_REUSED.get(),
            offheap.shapesInterned(),
            offheap.arraysInterned(),
            offheap.faceSturdyInterned(),
            trims,
            VECTOR_POOL.size(),
            QUAD_POOL.size(),
            QUAD_LIST_POOL.size(),
            SELECTOR_POOL.size()
        );
        LAST_RELOAD_STATS.set(stats);
        VECTOR_POOL.clear();
        QUAD_POOL.clear();
        QUAD_LIST_POOL.clear();
        SELECTOR_POOL.clear();
        return stats;
    }

    public static ModelDedupStats lastReloadStats() {
        return LAST_RELOAD_STATS.get();
    }

    public static int activePoolEntries() {
        return VECTOR_POOL.size() + QUAD_POOL.size() + QUAD_LIST_POOL.size() + SELECTOR_POOL.size();
    }

    public static void resetForTesting() {
        VECTOR_POOL.clear();
        QUAD_POOL.clear();
        QUAD_LIST_POOL.clear();
        SELECTOR_POOL.clear();
        VECTORS_INTERNED.set(0L);
        VECTORS_REUSED.set(0L);
        QUADS_INTERNED.set(0L);
        QUADS_REUSED.set(0L);
        LISTS_INTERNED.set(0L);
        LISTS_REUSED.set(0L);
        SELECTORS_INTERNED.set(0L);
        SELECTORS_REUSED.set(0L);
        RELOAD_TRIMS.set(0L);
        LAST_RELOAD_STATS.set(ModelDedupStats.EMPTY);
    }

    public record ModelDedupStats(
        long vectorsInterned,
        long vectorsReused,
        long quadsInterned,
        long quadsReused,
        long listsInterned,
        long listsReused,
        long selectorsInterned,
        long selectorsReused,
        long shapesInterned,
        long arraysInterned,
        long faceSturdyInterned,
        long reloadTrims,
        int vectorPoolPeakAtTrim,
        int quadPoolPeakAtTrim,
        int listPoolPeakAtTrim,
        int selectorPoolPeakAtTrim
    ) {
        public static final ModelDedupStats EMPTY = new ModelDedupStats(
            0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0, 0, 0, 0
        );
    }

    private record Vector3fKey(int xBits, int yBits, int zBits) {
    }

    private static final class BakedQuadKey {
        private final BakedQuad quad;
        private final int p0x;
        private final int p0y;
        private final int p0z;
        private final int p1x;
        private final int p1y;
        private final int p1z;
        private final int p2x;
        private final int p2y;
        private final int p2z;
        private final int p3x;
        private final int p3y;
        private final int p3z;
        private final int hash;

        private BakedQuadKey(BakedQuad quad) {
            this.quad = quad;
            Vector3fc p0 = quad.position0();
            Vector3fc p1 = quad.position1();
            Vector3fc p2 = quad.position2();
            Vector3fc p3 = quad.position3();
            this.p0x = Float.floatToRawIntBits(p0.x());
            this.p0y = Float.floatToRawIntBits(p0.y());
            this.p0z = Float.floatToRawIntBits(p0.z());
            this.p1x = Float.floatToRawIntBits(p1.x());
            this.p1y = Float.floatToRawIntBits(p1.y());
            this.p1z = Float.floatToRawIntBits(p1.z());
            this.p2x = Float.floatToRawIntBits(p2.x());
            this.p2y = Float.floatToRawIntBits(p2.y());
            this.p2z = Float.floatToRawIntBits(p2.z());
            this.p3x = Float.floatToRawIntBits(p3.x());
            this.p3y = Float.floatToRawIntBits(p3.y());
            this.p3z = Float.floatToRawIntBits(p3.z());
            int h = this.p0x;
            h = 31 * h + this.p0y;
            h = 31 * h + this.p0z;
            h = 31 * h + this.p1x;
            h = 31 * h + this.p1y;
            h = 31 * h + this.p1z;
            h = 31 * h + this.p2x;
            h = 31 * h + this.p2y;
            h = 31 * h + this.p2z;
            h = 31 * h + this.p3x;
            h = 31 * h + this.p3y;
            h = 31 * h + this.p3z;
            h = 31 * h + Long.hashCode(quad.packedUV0());
            h = 31 * h + Long.hashCode(quad.packedUV1());
            h = 31 * h + Long.hashCode(quad.packedUV2());
            h = 31 * h + Long.hashCode(quad.packedUV3());
            h = 31 * h + Objects.hashCode(quad.direction());
            h = 31 * h + Objects.hashCode(quad.materialInfo());
            this.hash = h;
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
            if (!(obj instanceof BakedQuadKey other)) {
                return false;
            }
            return this.hash == other.hash
                && this.p0x == other.p0x
                && this.p0y == other.p0y
                && this.p0z == other.p0z
                && this.p1x == other.p1x
                && this.p1y == other.p1y
                && this.p1z == other.p1z
                && this.p2x == other.p2x
                && this.p2y == other.p2y
                && this.p2z == other.p2z
                && this.p3x == other.p3x
                && this.p3y == other.p3y
                && this.p3z == other.p3z
                && this.quad.equals(other.quad);
        }
    }

    private static final class QuadListKey {
        private final BakedQuad[] quads;
        private final int hash;

        private QuadListKey(BakedQuad[] quads) {
            this.quads = quads;
            int h = 1;
            for (int i = 0; i < quads.length; i++) {
                h = 31 * h + System.identityHashCode(quads[i]);
            }
            this.hash = h;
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
            if (!(obj instanceof QuadListKey other)) {
                return false;
            }
            if (this.hash != other.hash || this.quads.length != other.quads.length) {
                return false;
            }
            for (int i = 0; i < this.quads.length; i++) {
                if (this.quads[i] != other.quads[i]) {
                    return false;
                }
            }
            return true;
        }
    }
}
