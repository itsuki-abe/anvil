package dev.itsuki.anvil;

public final class AnvilStrictParity {
    private static final boolean PROP_STRICT_PARITY = Boolean.getBoolean("anvil.strictParity");
    private static volatile boolean runtimeOverride;

    private AnvilStrictParity() {}

    public static boolean isEnabled() {
        return PROP_STRICT_PARITY || runtimeOverride;
    }

    public static void setRuntimeOverride(boolean enabled) {
        runtimeOverride = enabled;
    }
}
