package dev.itsuki.anvil.mixin.lightredstone;

import dev.itsuki.anvil.AnvilBootstrap;
import dev.itsuki.anvil.lightredstone.AnvilBlockLightBridge;
import dev.itsuki.anvil.lightredstone.AnvilBlockLightEngineAccess;
import dev.itsuki.anvil.lightredstone.AnvilSkyLightBridge;
import dev.itsuki.anvil.lightredstone.LightRedstoneNative;
import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LightEngine.class)
public abstract class LightEngineMixin<M extends DataLayerStorageMap<M>, S extends LayerLightSectionStorage<M>>
    implements AnvilBlockLightEngineAccess {

    @Shadow
    @Final
    protected S storage;

    @Shadow
    @Final
    private LongOpenHashSet blockNodesToCheck;

    @Shadow
    @Final
    private LongArrayFIFOQueue decreaseQueue;

    @Shadow
    @Final
    private LongArrayFIFOQueue increaseQueue;

    @Shadow
    protected abstract LightChunk getChunk(int chunkX, int chunkZ);

    @Shadow
    private void clearChunkCache() {
        throw new AssertionError();
    }

    @Unique
    private boolean anvil$isBlockLightEngine;

    @Unique
    private boolean anvil$isSkyLightEngine;

    @Unique
    private final Object anvil$bridgeLock = new Object();

    @Unique
    private final AtomicBoolean anvil$inFlight = new AtomicBoolean(false);

    @Unique
    private volatile boolean anvil$closed;

    @Unique
    private AnvilBlockLightBridge anvil$lightBridge;

    @Unique
    private AnvilSkyLightBridge anvil$skyLightBridge;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void anvil$onInit(LightChunkGetter chunkSource, S storage, CallbackInfo ci) {
        if ((Object) this instanceof BlockLightEngine) {
            this.anvil$isBlockLightEngine = true;
        } else if ((Object) this instanceof SkyLightEngine) {
            this.anvil$isSkyLightEngine = true;
        }
    }

    @Override
    public AnvilBlockLightBridge anvilEnsureLightBridge() {
        if (!this.anvil$isBlockLightEngine) {
            return null;
        }
        synchronized (this.anvil$bridgeLock) {
            if (this.anvil$closed) {
                return null;
            }
            AnvilBootstrap.initializeRuntime();
            if (!ModuleRegistry.global().isModuleNativeActive(AnvilModuleId.LIGHTING_REDSTONE)) {
                return null;
            }
            AnvilBlockLightBridge existing = this.anvil$lightBridge;
            if (existing != null && !existing.isClosed()) {
                return existing;
            }
            SymbolLookup lookup = AnvilBootstrap.symbolLookup();
            long engineAddr = AnvilBootstrap.engineHandle();
            if (lookup == null || engineAddr == 0L) {
                return null;
            }
            LightRedstoneNative bindings = LightRedstoneNative.bind(lookup);
            AnvilBlockLightBridge created = new AnvilBlockLightBridge(
                bindings,
                MemorySegment.ofAddress(engineAddr)
            );
            this.anvil$lightBridge = created;
            return created;
        }
    }

    @Override
    public AnvilSkyLightBridge anvilEnsureSkyLightBridge() {
        if (!this.anvil$isSkyLightEngine) {
            return null;
        }
        synchronized (this.anvil$bridgeLock) {
            if (this.anvil$closed) {
                return null;
            }
            AnvilBootstrap.initializeRuntime();
            if (!ModuleRegistry.global().isModuleNativeActive(AnvilModuleId.LIGHTING_REDSTONE)) {
                return null;
            }
            AnvilSkyLightBridge existing = this.anvil$skyLightBridge;
            if (existing != null && !existing.isClosed()) {
                return existing;
            }
            SymbolLookup lookup = AnvilBootstrap.symbolLookup();
            long engineAddr = AnvilBootstrap.engineHandle();
            if (lookup == null || engineAddr == 0L) {
                return null;
            }
            LightRedstoneNative bindings = LightRedstoneNative.bind(lookup);
            AnvilSkyLightBridge created = new AnvilSkyLightBridge(
                bindings,
                MemorySegment.ofAddress(engineAddr)
            );
            this.anvil$skyLightBridge = created;
            return created;
        }
    }

    @Override
    public void anvilCloseLightBridge() {
        synchronized (this.anvil$bridgeLock) {
            this.anvil$closed = true;
            AnvilBlockLightBridge blockBridge = this.anvil$lightBridge;
            this.anvil$lightBridge = null;
            AnvilSkyLightBridge skyBridge = this.anvil$skyLightBridge;
            this.anvil$skyLightBridge = null;
            try {
                if (blockBridge != null) {
                    blockBridge.close();
                }
            } finally {
                if (skyBridge != null) {
                    skyBridge.close();
                }
            }
        }
    }

    @Inject(method = "runLightUpdates()I", at = @At("HEAD"), cancellable = true)
    private void anvil$onRunLightUpdates(CallbackInfoReturnable<Integer> cir) {
        if (this.anvil$closed
            || (!this.anvil$isBlockLightEngine && !this.anvil$isSkyLightEngine)
            || !ModuleRegistry.global().isModuleDispatchNativeActive(AnvilModuleId.LIGHTING_REDSTONE)) {
            return;
        }
        if (this.blockNodesToCheck.isEmpty() || !this.decreaseQueue.isEmpty() || !this.increaseQueue.isEmpty()) {
            return;
        }
        if (!this.anvil$inFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            synchronized (this.anvil$bridgeLock) {
                if (this.anvil$closed) {
                    return;
                }
                if (this.anvil$isBlockLightEngine) {
                    AnvilBlockLightBridge bridge = this.anvil$lightBridge;
                    if (bridge == null || bridge.isClosed()) {
                        bridge = anvilEnsureLightBridge();
                        if (bridge == null) {
                            return;
                        }
                    }
                    int workDone = bridge.tryRunLightUpdates((BlockLightEngine) (Object) this);
                    if (workDone >= 0) {
                        cir.setReturnValue(workDone);
                    }
                } else if (this.anvil$isSkyLightEngine) {
                    AnvilSkyLightBridge skyBridge = this.anvil$skyLightBridge;
                    if (skyBridge == null || skyBridge.isClosed()) {
                        skyBridge = anvilEnsureSkyLightBridge();
                        if (skyBridge == null) {
                            return;
                        }
                    }
                    int workDone = skyBridge.tryRunLightUpdates((SkyLightEngine) (Object) this);
                    if (workDone >= 0) {
                        cir.setReturnValue(workDone);
                    }
                }
            }
        } finally {
            this.anvil$inFlight.set(false);
        }
    }

    @Override
    public LightChunk anvilGetChunkForLight(int chunkX, int chunkZ) {
        return this.getChunk(chunkX, chunkZ);
    }

    @Override
    public void anvilClearLightChunkCache() {
        this.clearChunkCache();
    }

    @Override
    public LayerLightSectionStorage<?> anvilGetLightStorage() {
        return this.storage;
    }

    @Override
    public LongOpenHashSet anvilGetBlockNodesToCheck() {
        return this.blockNodesToCheck;
    }

    @Override
    public LongArrayFIFOQueue anvilGetDecreaseQueue() {
        return this.decreaseQueue;
    }

    @Override
    public LongArrayFIFOQueue anvilGetIncreaseQueue() {
        return this.increaseQueue;
    }
}
