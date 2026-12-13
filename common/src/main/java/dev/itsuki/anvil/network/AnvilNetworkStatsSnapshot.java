package dev.itsuki.anvil.network;

public record AnvilNetworkStatsSnapshot(
    long framesDecoded,
    long framesPrepended,
    long packetsCompressed,
    long packetsDecompressed,
    long payloadBytesProcessed
) {
    public static final AnvilNetworkStatsSnapshot ZERO = new AnvilNetworkStatsSnapshot(0L, 0L, 0L, 0L, 0L);

    public boolean hasActivity() {
        return framesDecoded > 0L
            || framesPrepended > 0L
            || packetsCompressed > 0L
            || packetsDecompressed > 0L
            || payloadBytesProcessed > 0L;
    }
}
