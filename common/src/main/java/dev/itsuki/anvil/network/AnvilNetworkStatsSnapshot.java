package dev.itsuki.anvil.network;

public record AnvilNetworkStatsSnapshot(
    long framesDecoded,
    long framesPrepended,
    long packetsCompressed,
    long packetsDecompressed,
    long payloadBytesProcessed
) {
}
