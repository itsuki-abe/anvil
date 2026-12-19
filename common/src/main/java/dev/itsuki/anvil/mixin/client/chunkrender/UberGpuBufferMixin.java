package dev.itsuki.anvil.mixin.client.chunkrender;

import com.mojang.blaze3d.vertex.StagingBuffer;
import com.mojang.blaze3d.vertex.UberGpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import dev.itsuki.anvil.client.chunkrender.AnvilCachedLayerSlice;
import dev.itsuki.anvil.client.chunkrender.AnvilRenderSectionEpochs;
import dev.itsuki.anvil.client.culling.AnvilCompiledSectionMeshAccess;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.lang.reflect.Field;
import java.util.Iterator;
import java.util.Map;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(UberGpuBuffer.class)
public abstract class UberGpuBufferMixin {
    @Unique
    private static final int ANVIL$MIN_UPLOADS_PER_FRAME = 8;

    @Unique
    private static final long ANVIL$MAX_UPLOAD_BYTES_PER_FRAME = 12L * 1024L * 1024L;

    @Unique
    private static Field anvil$entryBufferField;

    @Unique
    private static Field anvil$handleSizeField;

    @Unique
    private static boolean anvil$reflectionResolved;

    @Shadow
    @Final
    private Object2ObjectOpenHashMap<Object, Object> stagedAllocations;

    @Shadow
    @Final
    private ObjectOpenHashSet<Object> skippedStagedAllocations;

    @Unique
    private final Object2ObjectOpenHashMap<Object, Object> anvil$deferredStaged = new Object2ObjectOpenHashMap<>();

    @Unique
    private static long anvil$entrySizeBytes(Object entry) {
        if (entry == null) {
            return 0L;
        }
        try {
            if (!anvil$reflectionResolved) {
                anvil$reflectionResolved = true;
                Field bf = entry.getClass().getDeclaredField("buffer");
                bf.setAccessible(true);
                anvil$entryBufferField = bf;
                Object handle = bf.get(entry);
                if (handle != null) {
                    Field sf = handle.getClass().getDeclaredField("size");
                    sf.setAccessible(true);
                    anvil$handleSizeField = sf;
                }
            }
            Field bf = anvil$entryBufferField;
            if (bf == null) {
                return 0L;
            }
            Object handle = bf.get(entry);
            if (handle == null) {
                return 0L;
            }
            Field sf = anvil$handleSizeField;
            if (sf != null) {
                return sf.getLong(handle);
            }
            if (handle instanceof StagingBuffer.BufferHandle bh) {
                return bh.size();
            }
            return 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    @Unique
    private static void anvil$closeEntry(Object entry) {
        if (entry instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ignored) {
            }
        }
    }

    @Inject(method = "uploadStagedAllocations", at = @At("HEAD"))
    private void anvil$budgetStagedUploads(
        GpuDevice device,
        StagingBuffer.Uploader uploader,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (this.stagedAllocations == null || this.stagedAllocations.size() <= ANVIL$MIN_UPLOADS_PER_FRAME) {
            return;
        }
        int kept = 0;
        long keptBytes = 0L;
        Iterator<Map.Entry<Object, Object>> it = this.stagedAllocations.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Object, Object> e = it.next();
            Object key = e.getKey();
            Object value = e.getValue();
            if (this.skippedStagedAllocations != null && this.skippedStagedAllocations.contains(key)) {
                continue;
            }
            long sz = anvil$entrySizeBytes(value);
            if (kept >= ANVIL$MIN_UPLOADS_PER_FRAME && keptBytes + sz > ANVIL$MAX_UPLOAD_BYTES_PER_FRAME) {
                Object prev = this.anvil$deferredStaged.put(key, value);
                if (prev != null && prev != value) {
                    anvil$closeEntry(prev);
                }
                it.remove();
            } else {
                kept++;
                keptBytes += sz;
            }
        }
    }

    @Inject(method = "uploadStagedAllocations", at = @At("RETURN"))
    private void anvil$restoreDeferredUploads(
        GpuDevice device,
        StagingBuffer.Uploader uploader,
        CallbackInfoReturnable<Boolean> cir
    ) {
        if (this.anvil$deferredStaged.isEmpty()) {
            return;
        }
        for (Map.Entry<Object, Object> e : this.anvil$deferredStaged.entrySet()) {
            Object key = e.getKey();
            Object value = e.getValue();
            if (this.skippedStagedAllocations != null && this.skippedStagedAllocations.contains(key)) {
                anvil$closeEntry(value);
                continue;
            }
            Object existing = this.stagedAllocations.putIfAbsent(key, value);
            if (existing != null) {
                anvil$closeEntry(value);
            }
        }
        this.anvil$deferredStaged.clear();
    }

    @Inject(method = "freeAllocation", at = @At("HEAD"))
    private void anvil$invalidateCachedSliceOnFree(Object key, CallbackInfo ci) {
        Object deferred = this.anvil$deferredStaged.remove(key);
        if (deferred != null) {
            anvil$closeEntry(deferred);
        }
        if (key instanceof AnvilCompiledSectionMeshAccess access) {
            access.anvil$invalidateAllLayerSlices();
        }
        AnvilRenderSectionEpochs.bumpMeshEpoch();
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void anvil$bumpEpochOnClose(CallbackInfo ci) {
        if (!this.anvil$deferredStaged.isEmpty()) {
            for (Object entry : this.anvil$deferredStaged.values()) {
                anvil$closeEntry(entry);
            }
            this.anvil$deferredStaged.clear();
        }
        AnvilCachedLayerSlice.bumpUberCloseEpoch();
    }
}
