package dev.itsuki.anvil.client.ebe;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;

public final class AnvilEbeBakedMeshEmitter {
    public enum AtlasBucket {
        BLOCKS,
        CHEST,
        SHULKER,
        DECORATED_POT
    }

    public record BakedBlockEntityEntry(long posKey, AtlasBucket atlasBucket, boolean bakedOnMatchingAtlas) {}

    private static final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<BakedBlockEntityEntry>> SECTIONS =
        new Long2ObjectOpenHashMap<>();
    private static final LongAdder REGISTERED_COUNT = new LongAdder();
    private static final LongAdder SKIPPED_WRONG_ATLAS = new LongAdder();
    private static final LongAdder CACHE_HITS = new LongAdder();

    private AnvilEbeBakedMeshEmitter() {}

    public static AtlasBucket resolveAtlasBucket(BlockEntity blockEntity) {
        if (blockEntity instanceof ChestBlockEntity
            || blockEntity instanceof TrappedChestBlockEntity
            || blockEntity instanceof EnderChestBlockEntity) {
            return AtlasBucket.CHEST;
        }
        if (blockEntity instanceof ShulkerBoxBlockEntity) {
            return AtlasBucket.SHULKER;
        }
        if (blockEntity instanceof DecoratedPotBlockEntity) {
            return AtlasBucket.DECORATED_POT;
        }
        if (blockEntity instanceof BellBlockEntity) {
            return AtlasBucket.BLOCKS;
        }
        return AtlasBucket.BLOCKS;
    }

    public static boolean canEmitIntoSectionBlocksAtlas(AtlasBucket bucket) {
        return bucket == AtlasBucket.BLOCKS;
    }

    public static boolean hasSheetMatch(AtlasBucket bucket, Identifier boundAtlas) {
        if (boundAtlas == null) {
            return false;
        }
        String path = boundAtlas.getPath();
        return switch (bucket) {
            case BLOCKS -> path.endsWith("atlas/blocks.png");
            case CHEST -> path.endsWith("atlas/chest.png");
            case SHULKER -> path.endsWith("atlas/shulker_boxes.png");
            case DECORATED_POT -> path.endsWith("atlas/decorated_pot.png");
        };
    }

    public static void recordSectionBlockEntity(BlockEntity blockEntity) {
        if (blockEntity == null || !AnvilEbeController.isStaticCandidate(blockEntity)) {
            return;
        }
        BlockPos pos = blockEntity.getBlockPos();
        long sectionKey = SectionPos.asLong(pos);
        long posKey = pos.asLong();
        AtlasBucket bucket = resolveAtlasBucket(blockEntity);
        boolean bakedIntoBlocks = canEmitIntoSectionBlocksAtlas(bucket);
        if (!bakedIntoBlocks) {
            SKIPPED_WRONG_ATLAS.increment();
        }
        BakedBlockEntityEntry entry = new BakedBlockEntityEntry(posKey, bucket, bakedIntoBlocks);
        synchronized (SECTIONS) {
            Long2ObjectOpenHashMap<BakedBlockEntityEntry> map = SECTIONS.get(sectionKey);
            if (map == null) {
                map = new Long2ObjectOpenHashMap<>();
                SECTIONS.put(sectionKey, map);
            }
            map.put(posKey, entry);
        }
        REGISTERED_COUNT.increment();
    }

    public static BakedBlockEntityEntry lookup(BlockPos pos) {
        long sectionKey = SectionPos.asLong(pos);
        long posKey = pos.asLong();
        synchronized (SECTIONS) {
            Long2ObjectOpenHashMap<BakedBlockEntityEntry> map = SECTIONS.get(sectionKey);
            if (map == null) {
                return null;
            }
            BakedBlockEntityEntry entry = map.get(posKey);
            if (entry != null) {
                CACHE_HITS.increment();
            }
            return entry;
        }
    }

    public static void invalidateSection(long sectionKey) {
        synchronized (SECTIONS) {
            SECTIONS.remove(sectionKey);
        }
    }

    public static void removePosition(BlockPos pos) {
        long sectionKey = SectionPos.asLong(pos);
        long posKey = pos.asLong();
        synchronized (SECTIONS) {
            Long2ObjectOpenHashMap<BakedBlockEntityEntry> map = SECTIONS.get(sectionKey);
            if (map != null) {
                map.remove(posKey);
                if (map.isEmpty()) {
                    SECTIONS.remove(sectionKey);
                }
            }
        }
    }

    public static void clear() {
        synchronized (SECTIONS) {
            SECTIONS.clear();
        }
        REGISTERED_COUNT.reset();
        SKIPPED_WRONG_ATLAS.reset();
        CACHE_HITS.reset();
    }

    public static long registeredCount() {
        return REGISTERED_COUNT.sum();
    }

    public static long skippedWrongAtlasCount() {
        return SKIPPED_WRONG_ATLAS.sum();
    }

    public static long cacheHits() {
        return CACHE_HITS.sum();
    }
}
