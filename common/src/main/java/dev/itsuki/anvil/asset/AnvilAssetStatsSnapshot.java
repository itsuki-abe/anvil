package dev.itsuki.anvil.asset;

public record AnvilAssetStatsSnapshot(
    long documentsParsed,
    long bytesScanned,
    long tokensEmitted,
    long stringsUnescaped
) {
    public AnvilAssetStatsSnapshot minus(AnvilAssetStatsSnapshot baseline) {
        return new AnvilAssetStatsSnapshot(
            this.documentsParsed - baseline.documentsParsed,
            this.bytesScanned - baseline.bytesScanned,
            this.tokensEmitted - baseline.tokensEmitted,
            this.stringsUnescaped - baseline.stringsUnescaped
        );
    }
}
