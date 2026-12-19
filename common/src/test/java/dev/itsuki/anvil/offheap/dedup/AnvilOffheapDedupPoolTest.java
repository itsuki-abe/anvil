package dev.itsuki.anvil.offheap.dedup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnvilOffheapDedupPoolTest {
    @BeforeEach
    void setUp() {
        AnvilOffheapDedupPool.clear();
    }

    @Test
    void internsIdenticalPropertyValueTuplesAndSeparatesDistinct() {
        assertNull(AnvilOffheapDedupPool.internPropertyValues(null));

        Comparable<?>[] emptyA = new Comparable<?>[0];
        Comparable<?>[] emptyB = new Comparable<?>[0];
        assertSame(
            AnvilOffheapDedupPool.internPropertyValues(emptyA),
            AnvilOffheapDedupPool.internPropertyValues(emptyB)
        );

        Comparable<?>[] first = new Comparable<?>[] {Boolean.TRUE, Integer.valueOf(3), "north"};
        Comparable<?>[] second = new Comparable<?>[] {Boolean.TRUE, Integer.valueOf(3), "north"};
        Comparable<?>[] distinct = new Comparable<?>[] {Boolean.FALSE, Integer.valueOf(3), "north"};

        Comparable<?>[] c1 = AnvilOffheapDedupPool.internPropertyValues(first);
        Comparable<?>[] c2 = AnvilOffheapDedupPool.internPropertyValues(second);
        Comparable<?>[] c3 = AnvilOffheapDedupPool.internPropertyValues(distinct);

        assertSame(c1, c2);
        assertNotSame(c1, c3);

        AnvilOffheapDedupPool.OffheapDedupStats stats = AnvilOffheapDedupPool.snapshot();
        assertEquals(2L, stats.arraysInterned());
        assertEquals(3L, stats.arraysReused());
        assertEquals(2, stats.propertyArrayPoolSize());
    }

    @Test
    void internsFaceSturdyPatternsWithoutCollisions() {
        assertNull(AnvilOffheapDedupPool.internFaceSturdy(null));

        boolean[] patternA = new boolean[] {
            true, false, true, false, true, false,
            true, true, false, false, true, false,
            false, true, true, false, false, true
        };
        boolean[] patternB = patternA.clone();
        boolean[] patternFlip = patternA.clone();
        patternFlip[17] = false;
        boolean[] shorter = new boolean[] {true, false, true};

        boolean[] rA = AnvilOffheapDedupPool.internFaceSturdy(patternA);
        boolean[] rB = AnvilOffheapDedupPool.internFaceSturdy(patternB);
        boolean[] rFlip = AnvilOffheapDedupPool.internFaceSturdy(patternFlip);
        boolean[] rShort = AnvilOffheapDedupPool.internFaceSturdy(shorter);

        assertSame(rA, rB);
        assertNotSame(rA, rFlip);
        assertNotSame(rA, rShort);

        boolean[] longA = new boolean[64];
        longA[0] = true;
        longA[63] = true;
        boolean[] longB = longA.clone();
        assertSame(
            AnvilOffheapDedupPool.internFaceSturdy(longA),
            AnvilOffheapDedupPool.internFaceSturdy(longB)
        );
    }

    @Test
    void internsStructurallyEqualVoxelShapesAndSeparatesDistinct() {
        assertNull(AnvilOffheapDedupPool.internVoxelShape(null));

        VoxelShape s1 = Shapes.box(0.0, 0.0, 0.0, 0.5, 0.5, 0.5);
        VoxelShape s2 = Shapes.box(0.0, 0.0, 0.0, 0.5, 0.5, 0.5);
        VoxelShape s3 = Shapes.box(0.0, 0.0, 0.0, 0.5, 1.0, 0.5);

        VoxelShape c1 = AnvilOffheapDedupPool.internVoxelShape(s1);
        VoxelShape c2 = AnvilOffheapDedupPool.internVoxelShape(s2);
        VoxelShape c3 = AnvilOffheapDedupPool.internVoxelShape(s3);

        assertSame(c1, c2);
        assertNotSame(c1, c3);

        AnvilOffheapDedupPool.OffheapDedupStats stats = AnvilOffheapDedupPool.snapshot();
        assertEquals(2L, stats.shapesInterned());
        assertEquals(1L, stats.shapesReused());
    }
}
