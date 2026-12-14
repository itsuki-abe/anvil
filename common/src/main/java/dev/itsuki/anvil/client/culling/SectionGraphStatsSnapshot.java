package dev.itsuki.anvil.client.culling;

public record SectionGraphStatsSnapshot(
    long traversalsExecuted,
    long bfsNodesPopped,
    long octreeBranchesTested,
    long visibleSectionsEmitted,
    long nearbySectionsEmitted
) {
    public static final SectionGraphStatsSnapshot ZERO = new SectionGraphStatsSnapshot(0L, 0L, 0L, 0L, 0L);

    public SectionGraphStatsSnapshot plus(SectionGraphStatsSnapshot other) {
        return new SectionGraphStatsSnapshot(
            this.traversalsExecuted + other.traversalsExecuted,
            this.bfsNodesPopped + other.bfsNodesPopped,
            this.octreeBranchesTested + other.octreeBranchesTested,
            this.visibleSectionsEmitted + other.visibleSectionsEmitted,
            this.nearbySectionsEmitted + other.nearbySectionsEmitted
        );
    }

    public SectionGraphStatsSnapshot minus(SectionGraphStatsSnapshot baseline) {
        return new SectionGraphStatsSnapshot(
            this.traversalsExecuted - baseline.traversalsExecuted,
            this.bfsNodesPopped - baseline.bfsNodesPopped,
            this.octreeBranchesTested - baseline.octreeBranchesTested,
            this.visibleSectionsEmitted - baseline.visibleSectionsEmitted,
            this.nearbySectionsEmitted - baseline.nearbySectionsEmitted
        );
    }
}
