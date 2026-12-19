package dev.itsuki.anvil.server.tick;

import java.util.EnumSet;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;

public final class AnvilGoalSelectorHelper {
    public static final int FLAG_COUNT = Goal.Flag.values().length;

    private AnvilGoalSelectorHelper() {}

    public static int toMask(EnumSet<Goal.Flag> flags) {
        int mask = 0;
        for (Goal.Flag flag : flags) {
            mask |= (1 << flag.ordinal());
        }
        return mask;
    }

    public static boolean containsAnyFlag(EnumSet<Goal.Flag> goalFlags, int disabledMask) {
        if (disabledMask == 0 || goalFlags.isEmpty()) {
            return false;
        }
        for (Goal.Flag flag : goalFlags) {
            if ((disabledMask & (1 << flag.ordinal())) != 0) {
                return true;
            }
        }
        return false;
    }

    public static boolean canBeReplacedForAllFlags(
        WrappedGoal goal,
        WrappedGoal[] lockedFlagArray,
        WrappedGoal noGoal
    ) {
        for (Goal.Flag flag : goal.getFlags()) {
            WrappedGoal current = lockedFlagArray[flag.ordinal()];
            if (current == null) {
                current = noGoal;
            }
            if (!current.canBeReplacedBy(goal)) {
                return false;
            }
        }
        return true;
    }
}
