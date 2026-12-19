package dev.itsuki.anvil.client.culling;

import dev.itsuki.anvil.client.platform.ClientPlatformHooks;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.platform.PlatformBridge;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelResource;

public final class AnvilFastQuitManager {
    private static final AnvilFastQuitManager GLOBAL = new AnvilFastQuitManager();
    private static final boolean FASTQUIT_LOADED = shouldYieldToLoadedMod(PlatformBridge.current()::isModLoaded);

    private record SavingEntry(Path normalizedDir, BooleanSupplier isDone, Runnable waiter) {}

    private final ConcurrentHashMap<Path, SavingEntry> savingWorlds = new ConcurrentHashMap<>();

    public AnvilFastQuitManager() {}

    public static AnvilFastQuitManager global() {
        return GLOBAL;
    }

    static boolean shouldYieldToLoadedMod(Predicate<String> isModLoaded) {
        return isModLoaded.test("fastquit");
    }

    public static boolean isFastQuitLoaded() {
        return FASTQUIT_LOADED;
    }

    public static boolean isBypassed() {
        return FASTQUIT_LOADED
            || !ClientPlatformHooks.current().supportsAsyncFastQuit()
            || !dev.itsuki.anvil.config.AnvilConfigHolder.get().fastQuitEnabled()
            || isBypassed(
                ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.CLIENT_CULLING),
                Boolean.getBoolean("anvil.client.disableFastQuit"),
                System.getProperty("fabric.client.gametest") != null
            );
    }

    public static boolean isBypassed(
        boolean clientCullingActive,
        boolean disableFastQuitProperty,
        boolean clientGameTestActive
    ) {
        return clientGameTestActive || disableFastQuitProperty || !clientCullingActive;
    }

    public void registerSavingServer(IntegratedServer server) {
        if (server == null || server.isShutdown()) {
            return;
        }
        Path root = server.getWorldPath(LevelResource.ROOT);
        registerSavingTask(root, server::isShutdown, () -> server.halt(true));
    }

    public void registerSavingTask(Path worldDir, BooleanSupplier isDone, Runnable waiter) {
        Objects.requireNonNull(worldDir, "worldDir");
        Objects.requireNonNull(isDone, "isDone");
        Objects.requireNonNull(waiter, "waiter");
        pruneCompleted();
        if (isDone.getAsBoolean()) {
            return;
        }
        Path key = normalize(worldDir);
        SavingEntry prev = savingWorlds.put(key, new SavingEntry(key, isDone, waiter));
        if (prev != null && !prev.isDone().getAsBoolean()) {
            prev.waiter().run();
        }
    }

    public boolean isSaving(Path worldDir) {
        if (worldDir == null) {
            return false;
        }
        Path key = normalize(worldDir);
        SavingEntry entry = savingWorlds.get(key);
        if (entry == null) {
            return false;
        }
        if (entry.isDone().getAsBoolean()) {
            savingWorlds.remove(key, entry);
            return false;
        }
        return true;
    }

    public int activeSavingCount() {
        pruneCompleted();
        return savingWorlds.size();
    }

    public void awaitWorldDirectory(Path worldDir) {
        if (worldDir == null) {
            return;
        }
        Path key = normalize(worldDir);
        SavingEntry entry = savingWorlds.remove(key);
        if (entry != null && !entry.isDone().getAsBoolean()) {
            entry.waiter().run();
        }
    }

    public void awaitAll() {
        List<SavingEntry> pending = new ArrayList<>(savingWorlds.values());
        savingWorlds.clear();
        for (SavingEntry entry : pending) {
            if (!entry.isDone().getAsBoolean()) {
                entry.waiter().run();
            }
        }
    }

    private void pruneCompleted() {
        Iterator<Map.Entry<Path, SavingEntry>> it = savingWorlds.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Path, SavingEntry> e = it.next();
            if (e.getValue().isDone().getAsBoolean()) {
                it.remove();
            }
        }
    }

    private static Path normalize(Path p) {
        return p.toAbsolutePath().normalize();
    }
}
