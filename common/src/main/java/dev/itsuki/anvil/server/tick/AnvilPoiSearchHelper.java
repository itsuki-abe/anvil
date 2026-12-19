package dev.itsuki.anvil.server.tick;

public final class AnvilPoiSearchHelper {
    private AnvilPoiSearchHelper() {}

    public static boolean isStrictlyCloser(double candidateDistSq, double bestDistSq) {
        return Double.compare(candidateDistSq, bestDistSq) < 0;
    }

    public static boolean isWithinSquare(int x, int z, int originX, int originZ, int range) {
        return Math.abs(x - originX) <= range && Math.abs(z - originZ) <= range;
    }
}
