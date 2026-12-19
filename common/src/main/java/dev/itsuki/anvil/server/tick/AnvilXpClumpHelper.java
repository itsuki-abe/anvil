package dev.itsuki.anvil.server.tick;

public final class AnvilXpClumpHelper {
    private AnvilXpClumpHelper() {}

    public static long combinedTotalXp(int valueA, int countA, int valueB, int countB) {
        long total = (long) Math.max(0, valueA) * Math.max(1, countA)
            + (long) Math.max(0, valueB) * Math.max(1, countB);
        return Math.min(total, Integer.MAX_VALUE);
    }

    public static boolean canClump(boolean removedOther, int selfId, int otherId) {
        if (removedOther) {
            return false;
        }
        return (otherId - selfId) % 40 == 0;
    }
}
