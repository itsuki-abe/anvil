package dev.itsuki.anvil.harness.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.itsuki.anvil.module.AnvilModuleId;
import java.nio.file.Path;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

public interface ClientSliceSuite {
    String sliceName();

    AnvilModuleId moduleId();

    void verifyAndBenchmark(Context context) throws Exception;

    @FunctionalInterface
    interface ThrowingConsumer<T> {
        void accept(T value) throws Exception;
    }

    @FunctionalInterface
    interface ThrowingFunction<T, R> {
        R apply(T value) throws Exception;
    }

    interface Context {
        String requestedBackend();

        String activeBackendName();

        String deviceName();

        String driverInfo();

        DeterministicClientScene.SceneInfo scene();

        NativeImage vanillaReferenceScreenshot();

        void waitTick();

        void waitTicks(int ticks);

        void waitForClient(Predicate<Minecraft> predicate);

        void runOnClient(ThrowingConsumer<Minecraft> action) throws Exception;

        <T> T computeOnClient(ThrowingFunction<Minecraft, T> fn) throws Exception;

        void runOnServer(ThrowingConsumer<MinecraftServer> action) throws Exception;

        <T> T computeOnServer(ThrowingFunction<MinecraftServer, T> fn) throws Exception;

        void syncPackets();

        void invalidateAndAwaitChunks(int settleTicks) throws Exception;

        NativeImage captureScreenshot(String tag) throws Exception;

        void assertScreenshotEquals(NativeImage expected) throws Exception;

        Path reportPath(String sliceSlug);
    }
}
