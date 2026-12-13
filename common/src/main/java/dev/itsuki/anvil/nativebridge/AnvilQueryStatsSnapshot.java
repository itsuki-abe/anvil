package dev.itsuki.anvil.nativebridge;

public record AnvilQueryStatsSnapshot(
    long queriesExecuted,
    long dirtySlotsFlushed,
    long sectionsVisited,
    long simdVectorsEvaluated,
    long entitiesTested,
    long intersectionsEmitted
) {
    public static final AnvilQueryStatsSnapshot ZERO = new AnvilQueryStatsSnapshot(0, 0, 0, 0, 0, 0);

    public AnvilQueryStatsSnapshot add(AnvilQueryStatsSnapshot other) {
        return new AnvilQueryStatsSnapshot(
            this.queriesExecuted + other.queriesExecuted,
            this.dirtySlotsFlushed + other.dirtySlotsFlushed,
            this.sectionsVisited + other.sectionsVisited,
            this.simdVectorsEvaluated + other.simdVectorsEvaluated,
            this.entitiesTested + other.entitiesTested,
            this.intersectionsEmitted + other.intersectionsEmitted
        );
    }
}
