package dev.itsuki.anvil.client.ebe;

import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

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
    private static final LongAdder EMITTED_QUAD_COUNT = new LongAdder();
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
        return bucket != null;
    }

    public static boolean hasSheetMatch(AtlasBucket bucket, Identifier boundAtlas) {
        if (boundAtlas == null || bucket == null) {
            return false;
        }
        String path = boundAtlas.getPath();
        return switch (bucket) {
            case BLOCKS -> path.endsWith("atlas/blocks.png");
            case CHEST -> path.endsWith("atlas/chest.png") || path.endsWith("atlas/chests.png") || path.endsWith("atlas/blocks.png");
            case SHULKER -> path.endsWith("atlas/shulker_boxes.png") || path.endsWith("atlas/blocks.png");
            case DECORATED_POT -> path.endsWith("atlas/decorated_pot.png") || path.endsWith("atlas/blocks.png");
        };
    }

    public static boolean emitBlockEntityIntoSection(
        SectionPos sectionPos,
        RenderSectionRegion region,
        SectionBufferBuilder builder,
        BlockEntity blockEntity
    ) {
        if (blockEntity == null || builder == null || !AnvilEbeController.isCurrentlyStatic(blockEntity)) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getAtlasManager() == null) {
            return false;
        }
        TextureAtlas blocksAtlas = mc.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
        if (blocksAtlas == null) {
            return false;
        }
        List<BakedQuad> quads = buildQuadsForBlockEntity(blockEntity, blocksAtlas);
        if (quads == null || quads.isEmpty()) {
            SKIPPED_WRONG_ATLAS.increment();
            recordEntry(blockEntity.getBlockPos(), resolveAtlasBucket(blockEntity), false);
            return false;
        }

        BlockPos pos = blockEntity.getBlockPos();
        float lx = pos.getX() - sectionPos.minBlockX();
        float ly = pos.getY() - sectionPos.minBlockY();
        float lz = pos.getZ() - sectionPos.minBlockZ();
        int blockLight = 0;
        int skyLight = 15;
        CardinalLighting cardinalLighting = null;
        if (region != null) {
            blockLight = region.getLightEngine().getLayerListener(LightLayer.BLOCK).getLightValue(pos);
            skyLight = region.getLightEngine().getLayerListener(LightLayer.SKY).getLightValue(pos);
            cardinalLighting = region.cardinalLighting();
        }
        int packedLight = (skyLight << 20) | (blockLight << 4);
        QuadInstance qi = new QuadInstance();
        qi.setColor(-1);
        qi.setOverlayCoords(0);
        qi.setLightCoords(packedLight);

        for (BakedQuad quad : quads) {
            short brightness = cardinalLighting != null
                ? (short) Math.round(cardinalLighting.byFace(quad.direction()) * 255.0F)
                : (short) 255;
            qi.setBrightness(brightness);
            builder.addQuad(lx, ly, lz, quad, qi);
        }
        EMITTED_QUAD_COUNT.add(quads.size());
        recordEntry(pos, resolveAtlasBucket(blockEntity), true);
        return true;
    }

    private static List<BakedQuad> buildQuadsForBlockEntity(BlockEntity blockEntity, TextureAtlas blocksAtlas) {
        BlockState state = blockEntity.getBlockState();
        if (blockEntity instanceof EnderChestBlockEntity) {
            TextureAtlasSprite sprite = resolveNonMissingSprite(blocksAtlas, AnvilEbeQuadBuilder.chestSpriteId(AnvilEbeQuadBuilder.ChestVariant.ENDER, ChestType.SINGLE));
            if (sprite == null) {
                return null;
            }
            Direction facing = state.hasProperty(ChestBlock.FACING) ? state.getValue(ChestBlock.FACING) : Direction.NORTH;
            return AnvilEbeQuadBuilder.buildChestQuads(ChestType.SINGLE, facing, sprite, sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1());
        }
        if (blockEntity instanceof ChestBlockEntity) {
            AnvilEbeQuadBuilder.ChestVariant variant = blockEntity instanceof TrappedChestBlockEntity
                ? AnvilEbeQuadBuilder.ChestVariant.TRAPPED
                : AnvilEbeQuadBuilder.ChestVariant.NORMAL;
            ChestType chestType = state.hasProperty(ChestBlock.TYPE) ? state.getValue(ChestBlock.TYPE) : ChestType.SINGLE;
            Direction facing = state.hasProperty(ChestBlock.FACING) ? state.getValue(ChestBlock.FACING) : Direction.NORTH;
            TextureAtlasSprite sprite = resolveNonMissingSprite(blocksAtlas, AnvilEbeQuadBuilder.chestSpriteId(variant, chestType));
            if (sprite == null) {
                return null;
            }
            return AnvilEbeQuadBuilder.buildChestQuads(chestType, facing, sprite, sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1());
        }
        if (blockEntity instanceof ShulkerBoxBlockEntity shulker) {
            TextureAtlasSprite sprite = resolveNonMissingSprite(blocksAtlas, AnvilEbeQuadBuilder.shulkerSpriteId(shulker.getColor()));
            if (sprite == null) {
                return null;
            }
            Direction facing = state.hasProperty(ShulkerBoxBlock.FACING) ? state.getValue(ShulkerBoxBlock.FACING) : Direction.UP;
            return AnvilEbeQuadBuilder.buildShulkerQuads(facing, sprite, sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1());
        }
        if (blockEntity instanceof BellBlockEntity) {
            TextureAtlasSprite sprite = resolveNonMissingSprite(blocksAtlas, AnvilEbeQuadBuilder.bellSpriteId());
            if (sprite == null) {
                return null;
            }
            Direction facing = state.hasProperty(BellBlock.FACING) ? state.getValue(BellBlock.FACING) : Direction.NORTH;
            return AnvilEbeQuadBuilder.buildBellQuads(facing, sprite, sprite.getU0(), sprite.getV0(), sprite.getU1(), sprite.getV1());
        }
        if (blockEntity instanceof DecoratedPotBlockEntity pot) {
            TextureAtlasSprite baseSprite = resolveNonMissingSprite(blocksAtlas, AnvilEbeQuadBuilder.decoratedPotBaseSpriteId());
            TextureAtlasSprite sideSprite = resolveNonMissingSprite(blocksAtlas, AnvilEbeQuadBuilder.decoratedPotSideSpriteId());
            if (baseSprite == null || sideSprite == null) {
                return null;
            }
            return AnvilEbeQuadBuilder.buildDecoratedPotQuads(
                pot.getDirection(),
                baseSprite,
                baseSprite.getU0(),
                baseSprite.getV0(),
                baseSprite.getU1(),
                baseSprite.getV1(),
                sideSprite,
                sideSprite.getU0(),
                sideSprite.getV0(),
                sideSprite.getU1(),
                sideSprite.getV1()
            );
        }
        return null;
    }

    private static TextureAtlasSprite resolveNonMissingSprite(TextureAtlas atlas, Identifier id) {
        TextureAtlasSprite sprite = atlas.getSprite(id);
        if (sprite == null || sprite == atlas.missingSprite()) {
            return null;
        }
        return sprite;
    }

    public static void recordSectionBlockEntity(BlockEntity blockEntity) {
        if (blockEntity == null || !AnvilEbeController.isStaticCandidate(blockEntity)) {
            return;
        }
        recordEntry(blockEntity.getBlockPos(), resolveAtlasBucket(blockEntity), false);
    }

    public static void recordEntry(BlockPos pos, AtlasBucket bucket, boolean bakedOnMatchingAtlas) {
        long sectionKey = SectionPos.asLong(pos);
        long posKey = pos.asLong();
        BakedBlockEntityEntry entry = new BakedBlockEntityEntry(posKey, bucket, bakedOnMatchingAtlas);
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
        EMITTED_QUAD_COUNT.reset();
        SKIPPED_WRONG_ATLAS.reset();
        CACHE_HITS.reset();
    }

    public static long registeredCount() {
        return REGISTERED_COUNT.sum();
    }

    public static long emittedQuadCount() {
        return EMITTED_QUAD_COUNT.sum();
    }

    public static long skippedWrongAtlasCount() {
        return SKIPPED_WRONG_ATLAS.sum();
    }

    public static long cacheHits() {
        return CACHE_HITS.sum();
    }
}
