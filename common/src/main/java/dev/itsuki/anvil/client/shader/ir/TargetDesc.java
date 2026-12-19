package dev.itsuki.anvil.client.shader.ir;

import java.util.Arrays;
import java.util.Objects;

public record TargetDesc(
    int slot,
    String name,
    TextureFormatSpec format,
    ResolutionScale scale,
    boolean persistentHistory,
    boolean clearEachFrame,
    float[] clearColor
) {
    private static final float[] DEFAULT_CLEAR = new float[] { 0.0f, 0.0f, 0.0f, 1.0f };

    public TargetDesc {
        if (slot < 0 || slot >= 16) {
            throw new IllegalArgumentException("Target slot out of range: " + slot);
        }
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Target name must not be blank");
        }
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(scale, "scale");
        clearColor = clearColor == null ? DEFAULT_CLEAR.clone() : Arrays.copyOf(clearColor, 4);
    }

    public TargetDesc(int slot, String name, TextureFormatSpec format, ResolutionScale scale, boolean persistentHistory) {
        this(slot, name, format, scale, persistentHistory, true, DEFAULT_CLEAR);
    }

    public long estimateBytes(int baseWidth, int baseHeight, boolean doubleBuffered) {
        int w = scale.resolveWidth(baseWidth);
        int h = scale.resolveHeight(baseHeight);
        long single = (long) w * (long) h * format.bytesPerPixel();
        return doubleBuffered ? single * 2L : single;
    }

    public long estimateBytes(int baseWidth, int baseHeight) {
        return estimateBytes(baseWidth, baseHeight, persistentHistory);
    }
}
