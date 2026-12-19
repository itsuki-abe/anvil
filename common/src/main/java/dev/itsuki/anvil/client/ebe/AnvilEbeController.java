package dev.itsuki.anvil.client.ebe;

import dev.itsuki.anvil.config.AnvilConfigHolder;
import dev.itsuki.anvil.mixin.client.ebe.BellBlockEntityAccessor;
import dev.itsuki.anvil.platform.PlatformBridge;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;

public final class AnvilEbeController {
    private static final String EBE_MOD_ID = "enhancedblockentities";
    private static final String GAMETEST_PROPERTY = "fabric.client.gametest";
    private static final String FORCE_GAMETEST_PROPERTY = "anvil.ebe.forceInGameTest";

    private static final LongOpenHashSet DYNAMIC_HANDOFF_POSITIONS = new LongOpenHashSet();
    private static final LongAdder STATIC_EVALUATIONS = new LongAdder();
    private static final LongAdder DYNAMIC_HANDOFFS = new LongAdder();
    private static final LongAdder STATIC_RETURNS = new LongAdder();
    private static final LongAdder SECTION_REBUILDS_REQUESTED = new LongAdder();

    private AnvilEbeController() {}

    public static boolean isActive() {
        if (!AnvilConfigHolder.get().enhancedBlockEntities()) {
            return false;
        }
        if (System.getProperty(GAMETEST_PROPERTY) != null && !Boolean.getBoolean(FORCE_GAMETEST_PROPERTY)) {
            return false;
        }
        return !PlatformBridge.current().isModLoaded(EBE_MOD_ID);
    }

    public static boolean isActive(boolean configEnabled, boolean inGameTest, boolean forceInGameTest, boolean modLoaded) {
        if (!configEnabled) {
            return false;
        }
        if (inGameTest && !forceInGameTest) {
            return false;
        }
        return !modLoaded;
    }

    public static boolean isStaticCandidate(BlockEntity blockEntity) {
        return blockEntity instanceof ChestBlockEntity
            || blockEntity instanceof TrappedChestBlockEntity
            || blockEntity instanceof EnderChestBlockEntity
            || blockEntity instanceof ShulkerBoxBlockEntity
            || blockEntity instanceof BellBlockEntity
            || blockEntity instanceof DecoratedPotBlockEntity;
    }

    public static boolean isClosedLid(float openNess0, float openNess1) {
        return openNess0 == 0.0F && openNess1 == 0.0F;
    }

    public static boolean isIdleBell(boolean shaking, boolean resonating) {
        return !shaking && !resonating;
    }

    public static boolean isIdleDecoratedPot(long wobbleStartedAtTick, boolean hasWobbleStyle, long gameTime, int wobbleDuration) {
        if (!hasWobbleStyle || wobbleStartedAtTick <= 0L) {
            return true;
        }
        if (wobbleDuration <= 0 || gameTime < wobbleStartedAtTick) {
            return false;
        }
        return (gameTime - wobbleStartedAtTick) >= wobbleDuration;
    }

    public static boolean isCurrentlyStatic(BlockEntity blockEntity) {
        if (blockEntity == null || !isStaticCandidate(blockEntity)) {
            return false;
        }
        if (blockEntity instanceof LidBlockEntity lid) {
            return isClosedLid(lid.getOpenNess(0.0F), lid.getOpenNess(1.0F));
        }
        if (blockEntity instanceof BellBlockEntity bell) {
            boolean resonating = ((BellBlockEntityAccessor) bell).anvil$isResonating();
            return isIdleBell(bell.shaking, resonating);
        }
        if (blockEntity instanceof DecoratedPotBlockEntity pot) {
            DecoratedPotBlockEntity.WobbleStyle style = pot.lastWobbleStyle;
            if (style == null) {
                return true;
            }
            Level level = pot.getLevel();
            long gameTime = level != null ? level.getGameTime() : pot.wobbleStartedAtTick;
            return isIdleDecoratedPot(pot.wobbleStartedAtTick, true, gameTime, style.duration);
        }
        return false;
    }

    public static boolean evaluateStaticDispatch(BlockPos pos, boolean currentlyStatic, boolean hasCrumblingOverlay) {
        STATIC_EVALUATIONS.increment();
        long key = pos.asLong();
        boolean useStatic = currentlyStatic && !hasCrumblingOverlay;
        boolean changed = false;
        synchronized (DYNAMIC_HANDOFF_POSITIONS) {
            if (!useStatic) {
                if (DYNAMIC_HANDOFF_POSITIONS.add(key)) {
                    DYNAMIC_HANDOFFS.increment();
                    changed = true;
                }
            } else if (DYNAMIC_HANDOFF_POSITIONS.remove(key)) {
                STATIC_RETURNS.increment();
                changed = true;
            }
        }
        if (changed) {
            markSectionDirtyIfClient(pos);
        }
        return useStatic;
    }

    private static void markSectionDirtyIfClient(BlockPos pos) {
        SECTION_REBUILDS_REQUESTED.increment();
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.levelExtractor != null) {
            mc.levelExtractor.setSectionDirty(
                SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getY()),
                SectionPos.blockToSectionCoord(pos.getZ())
            );
        }
    }

    public static boolean isInDynamicHandoff(BlockPos pos) {
        long key = pos.asLong();
        synchronized (DYNAMIC_HANDOFF_POSITIONS) {
            return DYNAMIC_HANDOFF_POSITIONS.contains(key);
        }
    }

    public static void clear() {
        synchronized (DYNAMIC_HANDOFF_POSITIONS) {
            DYNAMIC_HANDOFF_POSITIONS.clear();
        }
        STATIC_EVALUATIONS.reset();
        DYNAMIC_HANDOFFS.reset();
        STATIC_RETURNS.reset();
        SECTION_REBUILDS_REQUESTED.reset();
    }

    public static long staticEvaluations() {
        return STATIC_EVALUATIONS.sum();
    }

    public static long dynamicHandoffs() {
        return DYNAMIC_HANDOFFS.sum();
    }

    public static long staticReturns() {
        return STATIC_RETURNS.sum();
    }

    public static long sectionRebuildsRequested() {
        return SECTION_REBUILDS_REQUESTED.sum();
    }
}
