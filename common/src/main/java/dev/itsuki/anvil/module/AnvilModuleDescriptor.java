package dev.itsuki.anvil.module;

import java.util.Objects;

public record AnvilModuleDescriptor(
    AnvilModuleId id,
    ModuleState state,
    String detail
) {
    public AnvilModuleDescriptor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(state, "state");
        detail = detail == null ? "" : detail;
    }
}
