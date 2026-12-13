package dev.itsuki.anvil;

import dev.itsuki.anvil.module.AnvilModuleDescriptor;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.platform.PlatformBridge;
import java.lang.foreign.MemorySegment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AnvilBootstrap {
    private static final Logger LOGGER = LoggerFactory.getLogger("Anvil");

    private static boolean initialized;
    private static PlatformBridge platform;
    private static NativeLoadResult loadResult;
    private static AnvilNative nativeBindings;
    private static MemorySegment enginePtr = MemorySegment.NULL;

    private AnvilBootstrap() {}

    public static synchronized void initializeEarly() {
        if (platform == null) {
            platform = PlatformBridge.load();
        }
        ModuleRegistry.global().evaluateEarly(platform::isModLoaded, System::getProperty);
    }

    public static synchronized void initializeRuntime() {
        if (initialized) {
            return;
        }
        initializeEarly();

        loadResult = NativeLoader.load(platform.cacheDir(), AnvilBootstrap.class.getClassLoader());
        boolean active = false;
        String detail = loadResult.reason();

        if (loadResult.available()) {
            try {
                nativeBindings = AnvilNative.bind(loadResult.lookup());
                enginePtr = nativeBindings.createEngine(0L);
                active = true;
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    synchronized (AnvilBootstrap.class) {
                        if (!MemorySegment.NULL.equals(enginePtr) && nativeBindings != null) {
                            nativeBindings.destroyEngine(enginePtr);
                            enginePtr = MemorySegment.NULL;
                        }
                    }
                }, "anvil-engine-shutdown"));
            } catch (Throwable t) {
                detail = "FFM bind failed: " + t.getMessage();
                nativeBindings = null;
                enginePtr = MemorySegment.NULL;
            }
        }

        ModuleRegistry.global().activateRuntime(active, detail);
        initialized = true;

        LOGGER.info(
            "Anvil initialized on {} (target={}, native={})",
            platform.loaderName(),
            loadResult.targetId(),
            active
        );
        for (AnvilModuleDescriptor desc : ModuleRegistry.global().snapshot()) {
            LOGGER.info("  module {} -> {} ({})", desc.id().key(), desc.state(), desc.detail());
        }
    }

    public static synchronized AnvilNative nativeBindings() {
        return nativeBindings;
    }

    public static synchronized MemorySegment enginePtr() {
        return enginePtr;
    }

    public static synchronized NativeLoadResult loadResult() {
        return loadResult;
    }
}
