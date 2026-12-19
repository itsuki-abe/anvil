package dev.itsuki.anvil.client.modelmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnvilModelDedupPoolTest {
    @BeforeEach
    void setUp() {
        AnvilModelDedupPool.resetForTesting();
    }

    @Test
    void internsVector3fWithSignedZeroSensitivityAndSkipsSubclasses() {
        Vector3f posZeroA = new Vector3f(0.0f, 1.0f, 2.0f);
        Vector3f posZeroB = new Vector3f(0.0f, 1.0f, 2.0f);
        Vector3f negZero = new Vector3f(-0.0f, 1.0f, 2.0f);

        Vector3fc iA = AnvilModelDedupPool.internVector3fc(posZeroA);
        Vector3fc iB = AnvilModelDedupPool.internVector3fc(posZeroB);
        Vector3fc iNeg = AnvilModelDedupPool.internVector3fc(negZero);

        assertSame(iA, iB);
        assertNotSame(iA, iNeg);

        Vector3f customSub = new Vector3f(0.0f, 1.0f, 2.0f) {
        };
        assertSame(customSub, AnvilModelDedupPool.internVector3fc(customSub));
    }

    @Test
    void internsIdenticalBakedQuadsAndSeparatesDistinctUvsOrSignedZero() {
        BakedQuad q1 = quad(0.0f, 10L, Direction.UP);
        BakedQuad q2 = quad(0.0f, 10L, Direction.UP);
        BakedQuad qNegZero = quad(-0.0f, 10L, Direction.UP);
        BakedQuad qDiffUv = quad(0.0f, 11L, Direction.UP);
        BakedQuad qDiffDir = quad(0.0f, 10L, Direction.DOWN);

        BakedQuad c1 = AnvilModelDedupPool.internQuad(q1);
        BakedQuad c2 = AnvilModelDedupPool.internQuad(q2);
        BakedQuad cNegZero = AnvilModelDedupPool.internQuad(qNegZero);
        BakedQuad cDiffUv = AnvilModelDedupPool.internQuad(qDiffUv);
        BakedQuad cDiffDir = AnvilModelDedupPool.internQuad(qDiffDir);

        assertSame(c1, c2);
        assertNotSame(c1, cNegZero);
        assertNotSame(c1, cDiffUv);
        assertNotSame(c1, cDiffDir);
    }

    @Test
    void internsQuadListsAndTrimsPoolsOnReloadFinish() {
        List<BakedQuad> emptyA = new ArrayList<>();
        List<BakedQuad> emptyB = new ArrayList<>();
        assertSame(AnvilModelDedupPool.internQuadList(emptyA), AnvilModelDedupPool.internQuadList(emptyB));

        BakedQuad q1 = quad(0.0f, 1L, Direction.NORTH);
        BakedQuad q2 = quad(0.0f, 1L, Direction.NORTH);
        BakedQuad q3 = quad(0.0f, 2L, Direction.SOUTH);

        List<BakedQuad> listA = AnvilModelDedupPool.internQuadList(List.of(q1, q3));
        List<BakedQuad> listB = AnvilModelDedupPool.internQuadList(List.of(q2, q3));
        assertSame(listA, listB);
        assertSame(listA.get(0), listB.get(0));

        ValuePredicate p1 = new ValuePredicate("facing=north");
        ValuePredicate p2 = new ValuePredicate("facing=north");
        assertSame(AnvilModelDedupPool.internPredicate(p1), AnvilModelDedupPool.internPredicate(p2));

        assertTrue(AnvilModelDedupPool.activePoolEntries() > 0);
        AnvilModelDedupPool.ModelDedupStats stats = AnvilModelDedupPool.finishReloadAndTrim();
        assertEquals(0, AnvilModelDedupPool.activePoolEntries());
        assertEquals(1L, stats.reloadTrims());
        assertTrue(stats.quadsInterned() >= 2L);
        assertTrue(stats.quadsReused() >= 1L);
        assertTrue(stats.listsInterned() >= 1L);
        assertTrue(stats.listsReused() >= 2L);
        assertTrue(stats.selectorsInterned() >= 1L);
        assertTrue(stats.selectorsReused() >= 1L);
        assertEquals(stats, AnvilModelDedupPool.lastReloadStats());
    }

    private static BakedQuad quad(float x0, long uv0, Direction direction) {
        return new BakedQuad(
            new Vector3f(x0, 0.0f, 0.0f),
            new Vector3f(1.0f, 0.0f, 0.0f),
            new Vector3f(1.0f, 1.0f, 0.0f),
            new Vector3f(0.0f, 1.0f, 0.0f),
            uv0,
            2L,
            3L,
            4L,
            direction,
            null
        );
    }

    private static final class ValuePredicate implements Predicate<String> {
        private final String key;

        private ValuePredicate(String key) {
            this.key = key;
        }

        @Override
        public boolean test(String s) {
            return this.key.equals(s);
        }

        @Override
        public int hashCode() {
            return Objects.hashCode(this.key);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            return obj instanceof ValuePredicate other && Objects.equals(this.key, other.key);
        }
    }
}
