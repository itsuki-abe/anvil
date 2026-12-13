package dev.itsuki.anvil.asset;

public record AnvilAssetStatsSnapshot(
    long documentsParsed,
    long bytesScanned,
    long tokensEmitted,
    long stringsUnescaped
) {
    public static final AnvilAssetStatsSnapshot ZERO = new AnvilAssetStatsSnapshot(0L, 0L, 0L, 0L);

    public AnvilAssetStatsSnapshot minus(AnvilAssetStatsSnapshot baseline) {
        return new AnvilAssetStatsSnapshot(
            this.documentsParsed - baseline.documentsParsed,
            this.bytesScanned - baseline.bytesScanned,
            this.tokensEmitted - baseline.tokensEmitted,
            this.stringsUnescaped - baseline.stringsUnescaped
        );
    }
}
