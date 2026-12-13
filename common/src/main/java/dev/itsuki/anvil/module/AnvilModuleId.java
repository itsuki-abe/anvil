package dev.itsuki.anvil.module;

import java.util.List;

public enum AnvilModuleId {
    OFFHEAP_CORE("offheap_core", List.of("ferritecore"), true),
    ENTITY_SPATIAL("entity_spatial", List.of("lithium"), true),
    WORLDGEN_IO("worldgen_io", List.of("c2me"), false),
    LIGHTING_REDSTONE("lighting_redstone", List.of("lithium"), false),
    ASSET_STARTUP("asset_startup", List.of(), false),
    CLIENT_CULLING("client_culling", List.of("sodium", "entityculling"), false),
    NETWORK_CODEC("network_codec", List.of("krypton"), false);

    private final String key;
    private final List<String> conflictingModIds;
    private final boolean nativeKernelImplemented;

    AnvilModuleId(String key, List<String> conflictingModIds, boolean nativeKernelImplemented) {
        this.key = key;
        this.conflictingModIds = List.copyOf(conflictingModIds);
        this.nativeKernelImplemented = nativeKernelImplemented;
    }

    public String key() {
        return key;
    }

    public List<String> conflictingModIds() {
        return conflictingModIds;
    }

    public boolean nativeKernelImplemented() {
        return nativeKernelImplemented;
    }
}
