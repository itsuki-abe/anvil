package dev.itsuki.anvil.server.tick;

import dev.itsuki.anvil.config.AnvilConfig;

public final class AnvilActivationRangeHelper {
    public enum MobCategoryKind {
        MONSTER,
        ANIMAL,
        MISC
    }

    private AnvilActivationRangeHelper() {}

    public static int rangeFor(AnvilConfig config, MobCategoryKind kind) {
        return switch (kind) {
            case MONSTER -> config.monsterActivationRange();
            case ANIMAL -> config.animalActivationRange();
            case MISC -> config.miscActivationRange();
        };
    }

    public static boolean shouldThrottleAi(
        boolean isBossOrImportant,
        boolean isLeashed,
        boolean isRaider,
        double nearestPlayerDistSq,
        int activationRange,
        int tickCount,
        int entityId
    ) {
        if (isBossOrImportant || isLeashed || isRaider) {
            return false;
        }
        double rangeSq = (double) activationRange * (double) activationRange;
        if (nearestPlayerDistSq <= rangeSq) {
            return false;
        }
        return ((tickCount + entityId) & 3) != 0;
    }
}
