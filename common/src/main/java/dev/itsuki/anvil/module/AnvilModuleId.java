package dev.itsuki.anvil.module;

import java.util.List;

public enum AnvilModuleId {
    OFFHEAP_CORE("offheap_core", false, true, List.of("ferritecore", "modernfix")),
    ENTITY_SPATIAL("entity_spatial", false, true, List.of("lithium")),
    WORLDGEN_IO("worldgen_io", false, true, List.of("c2me")),
    LIGHTING_REDSTONE("lighting_redstone", false, true, List.of("scalablelux", "starlight", "alternate-current", "alternate_current")),
    ASSET_STARTUP("asset_startup", false, true, List.of()),
    NETWORK_CODEC("network_codec", false, true, List.of("krypton")),
    CHUNK_RENDER("chunk_render", true, true, List.of("sodium", "embeddium")),
    CLIENT_CULLING("client_culling", true, true, List.of("entityculling", "moreculling")),
    BATCH_IMMEDIATE("batch_immediate", true, true, List.of("immediatelyfast")),
    SHADER_PIPELINE("shader_pipeline", true, true, List.of("iris", "oculus", "optifine"));

    private final String key;
    private final boolean clientOnly;
    private final boolean nativeKernelImplemented;
    private final List<String> conflictingModIds;

    AnvilModuleId(String key, boolean clientOnly, boolean nativeKernelImplemented, List<String> conflictingModIds) {
        this.key = key;
        this.clientOnly = clientOnly;
        this.nativeKernelImplemented = nativeKernelImplemented;
        this.conflictingModIds = List.copyOf(conflictingModIds);
    }

    public String key() {
        return key;
    }

    public boolean clientOnly() {
        return clientOnly;
    }

    public boolean nativeKernelImplemented() {
        return nativeKernelImplemented;
    }

    public List<String> conflictingModIds() {
        return conflictingModIds;
    }
}
