package dev.itsuki.anvil.lightredstone;

public record LightRedstoneStatsSnapshot(
    long batchesExecuted,
    long nodesChecked,
    long decreaseSteps,
    long increaseSteps,
    long nibblesWritten
) {
    public static final LightRedstoneStatsSnapshot ZERO = new LightRedstoneStatsSnapshot(0L, 0L, 0L, 0L, 0L);

    public LightRedstoneStatsSnapshot add(LightRedstoneStatsSnapshot other) {
        return new LightRedstoneStatsSnapshot(
            this.batchesExecuted + other.batchesExecuted,
            this.nodesChecked + other.nodesChecked,
            this.decreaseSteps + other.decreaseSteps,
            this.increaseSteps + other.increaseSteps,
            this.nibblesWritten + other.nibblesWritten
        );
    }
}
