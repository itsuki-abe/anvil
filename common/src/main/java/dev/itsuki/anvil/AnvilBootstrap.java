package dev.itsuki.anvil;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.module.AnvilModuleDescriptor;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.nativebridge.AnvilNative;
import dev.itsuki.anvil.nativebridge.NativeLoadResult;
import dev.itsuki.anvil.nativebridge.NativeLoader;
import dev.itsuki.anvil.platform.PlatformBridge;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AnvilBootstrap {
    private static final Logger LOGGER = LoggerFactory.getLogger("Anvil");

    private static boolean initialized;
    private static boolean configInitialized;
    private static PlatformBridge platform;
    private static volatile SymbolLookup symbolLookup;
    private static volatile AnvilNative nativeBindings;
    private static volatile MemorySegment enginePtr = MemorySegment.NULL;

    private AnvilBootstrap() {}

    public static synchronized void initializeEarly() {
        if (platform == null) {
            platform = PlatformBridge.current();
        }
        if (!configInitialized) {
            AnvilConfigHolder.initialize(platform.gameDir());
            configInitialized = true;
        }
        ModuleRegistry.global().evaluateEarly(platform::isModLoaded, System::getProperty);
    }

    public static boolean isGloballyDisabled() {
        return ModuleRegistry.global().isGloballyDisabled();
    }

    public static synchronized boolean isClientEnvironment() {
        if (platform == null) {
            platform = PlatformBridge.current();
        }
        return platform.isClientEnvironment();
    }

    public static synchronized void initializeRuntime() {
        if (initialized) {
            return;
        }
        initializeEarly();

        NativeLoadResult loadResult = NativeLoader.load(platform.cacheDir(), AnvilBootstrap.class.getClassLoader());
        boolean active = false;
        String detail = loadResult.reason();

        if (loadResult.available()) {
            try {
                AnvilNative bound = AnvilNative.bind(loadResult.lookup());
                MemorySegment createdEngine = bound.createEngine(0L);
                nativeBindings = bound;
                enginePtr = createdEngine;
                symbolLookup = loadResult.lookup();
                active = true;
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    synchronized (AnvilBootstrap.class) {
                        if (!MemorySegment.NULL.equals(enginePtr) && nativeBindings != null) {
                            nativeBindings.destroyEngine(enginePtr);
                            enginePtr = MemorySegment.NULL;
                            symbolLookup = null;
                        }
                    }
                }, "anvil-engine-shutdown"));
            } catch (Throwable t) {
                detail = "FFM bind failed: " + t.getMessage();
                symbolLookup = null;
                nativeBindings = null;
                enginePtr = MemorySegment.NULL;
            }
        }

        boolean clientEnv = platform.isClientEnvironment();
        ModuleRegistry.global().activateRuntime(active, detail, clientEnv);
        initialized = true;

        LOGGER.info(
            "Anvil initialized on {} (target={}, client={}, native={})",
            platform.loaderName(),
            loadResult.targetId(),
            clientEnv,
            active
        );
        for (AnvilModuleDescriptor desc : ModuleRegistry.global().snapshot()) {
            LOGGER.info("  module {} -> {} ({})", desc.id().key(), desc.state(), desc.detail());
        }
    }

    public static SymbolLookup symbolLookup() {
        return symbolLookup;
    }

    public static long engineHandle() {
        MemorySegment ptr = enginePtr;
        return ptr == null ? 0L : ptr.address();
    }

    public static synchronized AnvilNative nativeBindings() {
        return nativeBindings;
    }

    public static synchronized MemorySegment enginePtr() {
        return enginePtr;
    }
}
