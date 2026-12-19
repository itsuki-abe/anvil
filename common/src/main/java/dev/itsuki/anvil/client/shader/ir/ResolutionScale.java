package dev.itsuki.anvil.client.shader.ir;

import java.util.Locale;
import java.util.Objects;

public record ResolutionScale(Kind kind, int fixedWidth, int fixedHeight) {
    public enum Kind {
        FULL,
        HALF,
        QUARTER,
        EIGHTH,
        FIXED
    }

    private static final ResolutionScale FULL_INSTANCE = new ResolutionScale(Kind.FULL, 0, 0);
    private static final ResolutionScale HALF_INSTANCE = new ResolutionScale(Kind.HALF, 0, 0);
    private static final ResolutionScale QUARTER_INSTANCE = new ResolutionScale(Kind.QUARTER, 0, 0);
    private static final ResolutionScale EIGHTH_INSTANCE = new ResolutionScale(Kind.EIGHTH, 0, 0);

    public ResolutionScale {
        Objects.requireNonNull(kind, "kind");
        if (kind == Kind.FIXED && (fixedWidth <= 0 || fixedHeight <= 0)) {
            throw new IllegalArgumentException("Fixed resolution must be positive: " + fixedWidth + "x" + fixedHeight);
        }
    }

    public static ResolutionScale full() {
        return FULL_INSTANCE;
    }

    public static ResolutionScale half() {
        return HALF_INSTANCE;
    }

    public static ResolutionScale quarter() {
        return QUARTER_INSTANCE;
    }

    public static ResolutionScale eighth() {
        return EIGHTH_INSTANCE;
    }

    public static ResolutionScale fixed(int width, int height) {
        return new ResolutionScale(Kind.FIXED, width, height);
    }

    public static ResolutionScale parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return FULL_INSTANCE;
        }
        String norm = raw.trim().toUpperCase(Locale.ROOT);
        return switch (norm) {
            case "FULL", "1", "1.0" -> FULL_INSTANCE;
            case "HALF", "0.5", "1/2" -> HALF_INSTANCE;
            case "QUARTER", "0.25", "1/4" -> QUARTER_INSTANCE;
            case "EIGHTH", "0.125", "1/8" -> EIGHTH_INSTANCE;
            default -> {
                int x = norm.indexOf('X');
                if (x > 0 && x < norm.length() - 1) {
                    int w = Integer.parseInt(norm.substring(0, x).trim());
                    int h = Integer.parseInt(norm.substring(x + 1).trim());
                    yield fixed(w, h);
                }
                throw new IllegalArgumentException("Unsupported resolution scale: " + raw);
            }
        };
    }

    public int resolveWidth(int baseWidth) {
        return switch (kind) {
            case FULL -> Math.max(1, baseWidth);
            case HALF -> Math.max(1, (baseWidth + 1) / 2);
            case QUARTER -> Math.max(1, (baseWidth + 3) / 4);
            case EIGHTH -> Math.max(1, (baseWidth + 7) / 8);
            case FIXED -> Math.max(1, fixedWidth);
        };
    }

    public int resolveHeight(int baseHeight) {
        return switch (kind) {
            case FULL -> Math.max(1, baseHeight);
            case HALF -> Math.max(1, (baseHeight + 1) / 2);
            case QUARTER -> Math.max(1, (baseHeight + 3) / 4);
            case EIGHTH -> Math.max(1, (baseHeight + 7) / 8);
            case FIXED -> Math.max(1, fixedHeight);
        };
    }
}
