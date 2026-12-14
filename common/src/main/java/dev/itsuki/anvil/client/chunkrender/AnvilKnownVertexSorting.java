package dev.itsuki.anvil.client.chunkrender;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.VertexSorting;
import java.util.Objects;
import org.joml.Vector3fc;

public interface AnvilKnownVertexSorting extends VertexSorting {
    int anvil$sortMode();

    float anvil$originX();

    float anvil$originY();

    float anvil$originZ();

    static VertexSorting wrapDistanceSquared(VertexSorting delegate, Vector3fc origin) {
        Objects.requireNonNull(delegate, "delegate");
        Objects.requireNonNull(origin, "origin");
        if (delegate instanceof AnvilKnownVertexSorting) {
            return delegate;
        }
        return new DistanceSquaredSorting(delegate, origin);
    }

    final class DistanceSquaredSorting implements AnvilKnownVertexSorting {
        private final VertexSorting delegate;
        private final Vector3fc origin;

        private DistanceSquaredSorting(VertexSorting delegate, Vector3fc origin) {
            this.delegate = delegate;
            this.origin = origin;
        }

        @Override
        public int anvil$sortMode() {
            return ChunkRenderLayouts.ANVIL_SORT_DISTANCE_SQ;
        }

        @Override
        public float anvil$originX() {
            return origin.x();
        }

        @Override
        public float anvil$originY() {
            return origin.y();
        }

        @Override
        public float anvil$originZ() {
            return origin.z();
        }

        @Override
        public int[] sort(CompactVectorArray centroids) {
            return delegate.sort(centroids);
        }
    }
}
