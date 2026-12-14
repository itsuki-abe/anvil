package dev.itsuki.anvil.client.culling;

public record AnimatedSpriteStatsSnapshot(
    long spritesTicked,
    long spritesUploaded,
    long spritesCulled,
    long staleRevealsFlushed
) {
    public static final AnimatedSpriteStatsSnapshot ZERO = new AnimatedSpriteStatsSnapshot(0L, 0L, 0L, 0L);

    public AnimatedSpriteStatsSnapshot plus(AnimatedSpriteStatsSnapshot other) {
        return new AnimatedSpriteStatsSnapshot(
            this.spritesTicked + other.spritesTicked,
            this.spritesUploaded + other.spritesUploaded,
            this.spritesCulled + other.spritesCulled,
            this.staleRevealsFlushed + other.staleRevealsFlushed
        );
    }

    public AnimatedSpriteStatsSnapshot minus(AnimatedSpriteStatsSnapshot baseline) {
        return new AnimatedSpriteStatsSnapshot(
            this.spritesTicked - baseline.spritesTicked,
            this.spritesUploaded - baseline.spritesUploaded,
            this.spritesCulled - baseline.spritesCulled,
            this.staleRevealsFlushed - baseline.staleRevealsFlushed
        );
    }
}
