package dev.itsuki.anvil.module;

public enum ModuleState {
    UNINITIALIZED,
    YIELDED_CONFLICT,
    DISABLED_CONFIG,
    ACTIVE_NATIVE,
    FALLBACK_JAVA;

    public boolean allowsMixinInjection() {
        return this != YIELDED_CONFLICT && this != DISABLED_CONFIG;
    }
}
