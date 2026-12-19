package dev.itsuki.anvil.client.ebe;

import net.minecraft.client.renderer.state.LightmapRenderState;
import org.joml.Vector3fc;

public final class AnvilLightmapCache {
    private boolean valid;
    private int skyFactorBits;
    private int blockFactorBits;
    private int nightVisionIntensityBits;
    private int darknessScaleBits;
    private int bossDarkeningBits;
    private int brightnessBits;

    private int blockTintXBits;
    private int blockTintYBits;
    private int blockTintZBits;

    private int skyColorXBits;
    private int skyColorYBits;
    private int skyColorZBits;

    private int ambientXBits;
    private int ambientYBits;
    private int ambientZBits;

    private int nightVisionColorXBits;
    private int nightVisionColorYBits;
    private int nightVisionColorZBits;

    private long skippedCount;
    private long renderedCount;

    public boolean shouldSkipRender(boolean cacheEnabled, LightmapRenderState state) {
        if (state == null || !state.needsUpdate) {
            return false;
        }
        return shouldSkipRender(
            cacheEnabled,
            true,
            state.skyFactor,
            state.blockFactor,
            state.nightVisionEffectIntensity,
            state.darknessEffectScale,
            state.bossOverlayWorldDarkening,
            state.brightness,
            state.blockLightTint,
            state.skyLightColor,
            state.ambientColor,
            state.nightVisionColor
        );
    }

    public boolean shouldSkipRender(
        boolean cacheEnabled,
        boolean needsUpdate,
        float skyFactor,
        float blockFactor,
        float nightVisionEffectIntensity,
        float darknessEffectScale,
        float bossOverlayWorldDarkening,
        float brightness,
        Vector3fc blockLightTint,
        Vector3fc skyLightColor,
        Vector3fc ambientColor,
        Vector3fc nightVisionColor
    ) {
        if (!needsUpdate) {
            return false;
        }
        int sf = Float.floatToRawIntBits(skyFactor);
        int bf = Float.floatToRawIntBits(blockFactor);
        int nv = Float.floatToRawIntBits(nightVisionEffectIntensity);
        int ds = Float.floatToRawIntBits(darknessEffectScale);
        int bd = Float.floatToRawIntBits(bossOverlayWorldDarkening);
        int br = Float.floatToRawIntBits(brightness);

        int btx = blockLightTint != null ? Float.floatToRawIntBits(blockLightTint.x()) : 0;
        int bty = blockLightTint != null ? Float.floatToRawIntBits(blockLightTint.y()) : 0;
        int btz = blockLightTint != null ? Float.floatToRawIntBits(blockLightTint.z()) : 0;

        int scx = skyLightColor != null ? Float.floatToRawIntBits(skyLightColor.x()) : 0;
        int scy = skyLightColor != null ? Float.floatToRawIntBits(skyLightColor.y()) : 0;
        int scz = skyLightColor != null ? Float.floatToRawIntBits(skyLightColor.z()) : 0;

        int ax = ambientColor != null ? Float.floatToRawIntBits(ambientColor.x()) : 0;
        int ay = ambientColor != null ? Float.floatToRawIntBits(ambientColor.y()) : 0;
        int az = ambientColor != null ? Float.floatToRawIntBits(ambientColor.z()) : 0;

        int ncx = nightVisionColor != null ? Float.floatToRawIntBits(nightVisionColor.x()) : 0;
        int ncy = nightVisionColor != null ? Float.floatToRawIntBits(nightVisionColor.y()) : 0;
        int ncz = nightVisionColor != null ? Float.floatToRawIntBits(nightVisionColor.z()) : 0;

        if (cacheEnabled
            && this.valid
            && this.skyFactorBits == sf
            && this.blockFactorBits == bf
            && this.nightVisionIntensityBits == nv
            && this.darknessScaleBits == ds
            && this.bossDarkeningBits == bd
            && this.brightnessBits == br
            && this.blockTintXBits == btx
            && this.blockTintYBits == bty
            && this.blockTintZBits == btz
            && this.skyColorXBits == scx
            && this.skyColorYBits == scy
            && this.skyColorZBits == scz
            && this.ambientXBits == ax
            && this.ambientYBits == ay
            && this.ambientZBits == az
            && this.nightVisionColorXBits == ncx
            && this.nightVisionColorYBits == ncy
            && this.nightVisionColorZBits == ncz) {
            this.skippedCount++;
            return true;
        }

        this.valid = true;
        this.skyFactorBits = sf;
        this.blockFactorBits = bf;
        this.nightVisionIntensityBits = nv;
        this.darknessScaleBits = ds;
        this.bossDarkeningBits = bd;
        this.brightnessBits = br;
        this.blockTintXBits = btx;
        this.blockTintYBits = bty;
        this.blockTintZBits = btz;
        this.skyColorXBits = scx;
        this.skyColorYBits = scy;
        this.skyColorZBits = scz;
        this.ambientXBits = ax;
        this.ambientYBits = ay;
        this.ambientZBits = az;
        this.nightVisionColorXBits = ncx;
        this.nightVisionColorYBits = ncy;
        this.nightVisionColorZBits = ncz;
        this.renderedCount++;
        return false;
    }

    public void invalidate() {
        this.valid = false;
    }

    public boolean isValid() {
        return this.valid;
    }

    public long skippedCount() {
        return this.skippedCount;
    }

    public long renderedCount() {
        return this.renderedCount;
    }
}
