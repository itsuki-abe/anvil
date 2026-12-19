package dev.itsuki.anvil.client.shader.ir;

import com.mojang.renderpearl.api.GpuFormat;
import java.util.Locale;

public enum TextureFormatSpec {
    RGBA8(4, GpuFormat.RGBA8_UNORM),
    RGBA16F(8, GpuFormat.RGBA16_FLOAT),
    RGBA32F(16, GpuFormat.RGBA32_FLOAT),
    RG11B10F(4, GpuFormat.RG11B10_FLOAT),
    RGB10A2(4, GpuFormat.RGB10A2_UNORM),
    R8(1, GpuFormat.R8_UNORM),
    RG8(2, GpuFormat.RG8_UNORM),
    R16F(2, GpuFormat.R16_FLOAT),
    RG16F(4, GpuFormat.RG16_FLOAT),
    R32F(4, GpuFormat.R32_FLOAT),
    D32F(4, GpuFormat.D32_FLOAT);

    private final int bytesPerPixel;
    private final GpuFormat gpuFormat;

    TextureFormatSpec(int bytesPerPixel, GpuFormat gpuFormat) {
        this.bytesPerPixel = bytesPerPixel;
        this.gpuFormat = gpuFormat;
    }

    public int bytesPerPixel() {
        return bytesPerPixel;
    }

    public GpuFormat toGpuFormat() {
        return gpuFormat;
    }

    public static TextureFormatSpec parseStrict(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Texture format is blank");
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "RGBA8", "RGBA8_UNORM", "RGBA" -> RGBA8;
            case "RGBA16F", "RGBA16_FLOAT" -> RGBA16F;
            case "RGBA32F", "RGBA32_FLOAT" -> RGBA32F;
            case "RG11B10F", "R11F_G11F_B10F", "RG11B10_FLOAT" -> RG11B10F;
            case "RGB10A2", "RGB10_A2", "RGB10A2_UNORM" -> RGB10A2;
            case "R8", "R8_UNORM" -> R8;
            case "RG8", "RG8_UNORM" -> RG8;
            case "R16F", "R16_FLOAT" -> R16F;
            case "RG16F", "RG16_FLOAT" -> RG16F;
            case "R32F", "R32_FLOAT" -> R32F;
            case "D32F", "D32_FLOAT" -> D32F;
            default -> throw new IllegalArgumentException("Unsupported texture format: " + raw);
        };
    }

    public static TextureFormatSpec fromGpuFormat(GpuFormat fmt) {
        if (fmt == null) {
            return RGBA8;
        }
        return switch (fmt) {
            case RGBA16_FLOAT -> RGBA16F;
            case RGBA32_FLOAT -> RGBA32F;
            case RG11B10_FLOAT -> RG11B10F;
            case RGB10A2_UNORM -> RGB10A2;
            case R8_UNORM -> R8;
            case RG8_UNORM -> RG8;
            case R16_FLOAT -> R16F;
            case RG16_FLOAT -> RG16F;
            case R32_FLOAT -> R32F;
            case D32_FLOAT -> D32F;
            default -> RGBA8;
        };
    }
}
