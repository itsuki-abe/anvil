package dev.itsuki.anvil;

public final class AnvilStrictParity {
    private static final boolean STRICT_PARITY = Boolean.getBoolean("anvil.strictParity");

    private AnvilStrictParity() {}

    public static boolean isEnabled() {
        return STRICT_PARITY;
    }
}
