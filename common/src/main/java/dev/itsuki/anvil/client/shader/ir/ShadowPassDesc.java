package dev.itsuki.anvil.client.shader.ir;

public record ShadowPassDesc(
    boolean enabled,
    int resolution,
    float distance,
    float sunPathRotationDegrees,
    String vertexSource,
    String fragmentSource,
    String vertexPath,
    String fragmentPath
) {
    public ShadowPassDesc {
        if (resolution < 256) {
            resolution = 256;
        }
        if (resolution > 2048) {
            resolution = 2048;
        }
    }

    public long estimateBytes() {
        if (!enabled) {
            return 0L;
        }
        return (long) resolution * (long) resolution * TextureFormatSpec.D32F.bytesPerPixel();
    }
}
