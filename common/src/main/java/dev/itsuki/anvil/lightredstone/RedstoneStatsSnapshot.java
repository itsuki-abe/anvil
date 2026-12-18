package dev.itsuki.anvil.lightredstone;

public record RedstoneStatsSnapshot(
    long networksSolved,
    long wiresEvaluated,
    long edgesRelaxed,
    long wiresChanged
) {
    public static final RedstoneStatsSnapshot ZERO = new RedstoneStatsSnapshot(0L, 0L, 0L, 0L);

    public RedstoneStatsSnapshot add(RedstoneStatsSnapshot other) {
        return new RedstoneStatsSnapshot(
            this.networksSolved + other.networksSolved,
            this.wiresEvaluated + other.wiresEvaluated,
            this.edgesRelaxed + other.edgesRelaxed,
            this.wiresChanged + other.wiresChanged
        );
    }
}
