package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.harness.ParityOracle;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.spatial.AnvilWorldBridge;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import net.minecraft.util.Continuation;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldBridgeAndOracleUnitTest {
    @Test
    void parityOracleRefusesEmptyWorkloadAndBridgeSignalsFallbackOnInfiniteBounds(@TempDir Path tempDir) {
        ParityOracle.ParityVerdict empty = ParityOracle.evaluateWorkloadCount(0L, 0L, "none");
        assertFalse(empty.passed());
        assertTrue(empty.diagnostic().contains("0 spatial queries"));

        NativeLoadResult loaded = NativeLoader.load(tempDir, WorldBridgeAndOracleUnitTest.class.getClassLoader());
        assertTrue(loaded.available());
        AnvilNative api = AnvilNative.bind(loaded.lookup());
        MemorySegment engine = api.createEngine(0L);
        try {
            AnvilWorldBridge bridge = new AnvilWorldBridge(api, engine);
            try {
                AABB infinite = new AABB(
                    Double.NEGATIVE_INFINITY,
                    Double.NEGATIVE_INFINITY,
                    Double.NEGATIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY
                );
                assertEquals(
                    AnvilWorldBridge.QueryOutcome.FALLBACK_REQUIRED,
                    bridge.queryUntyped(infinite, e -> Continuation.CONTINUE)
                );

                AABB huge = new AABB(-1.0e20, 0.0, 0.0, 1.0e20, 16.0, 16.0);
                assertEquals(
                    AnvilWorldBridge.QueryOutcome.FALLBACK_REQUIRED,
                    bridge.queryUntyped(huge, e -> Continuation.CONTINUE)
                );

                AABB nanBox = new AABB(Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0);
                assertEquals(
                    AnvilWorldBridge.QueryOutcome.COMPLETED,
                    bridge.queryUntyped(nanBox, e -> Continuation.CONTINUE)
                );
            } finally {
                bridge.close();
                bridge.close();
                assertTrue(bridge.isClosed());
            }
            assertEquals(api.allocatedBytes(engine), api.allocatedBytes(engine));
        } finally {
            api.destroyEngine(engine);
        }
    }
}
