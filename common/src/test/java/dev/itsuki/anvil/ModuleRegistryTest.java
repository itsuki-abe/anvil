package dev.itsuki.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.itsuki.anvil.module.AnvilModuleId;
import dev.itsuki.anvil.module.ModuleRegistry;
import dev.itsuki.anvil.module.ModuleState;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ModuleRegistryTest {
    @Test
    void yieldsToEveryDeclaredConflictModBeforeMixinInjection() {
        Set<String> loaded = Set.of("lithium", "c2me", "ferritecore", "krypton", "sodium", "entityculling");
        ModuleRegistry registry = new ModuleRegistry();
        registry.evaluateEarly(loaded::contains, k -> null);

        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.OFFHEAP_CORE));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.ENTITY_SPATIAL));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.WORLDGEN_IO));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.LIGHTING_REDSTONE));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.CLIENT_CULLING));
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.NETWORK_CODEC));
        assertEquals(ModuleState.UNINITIALIZED, registry.state(AnvilModuleId.ASSET_STARTUP));

        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.EntityMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.EntitySectionMixin"));
        assertFalse(registry.shouldApplyMixin("dev.itsuki.anvil.mixin.EntitySectionStorageMixin"));

        registry.activateRuntime(true, "loaded");
        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.ENTITY_SPATIAL));
        assertFalse(registry.isEntitySpatialNativeActive());
    }

    @Test
    void entitycullingAloneYieldsClientCullingWithoutDisablingEntitySpatial() {
        ModuleRegistry registry = new ModuleRegistry();
        registry.evaluateEarly(Set.of("entityculling")::contains, k -> null);
        registry.activateRuntime(true, "loaded");

        assertEquals(ModuleState.YIELDED_CONFLICT, registry.state(AnvilModuleId.CLIENT_CULLING));
        assertTrue(registry.descriptor(AnvilModuleId.CLIENT_CULLING).detail().contains("entityculling"));
        assertEquals(ModuleState.ACTIVE_NATIVE, registry.state(AnvilModuleId.ENTITY_SPATIAL));
        assertTrue(registry.isEntitySpatialNativeActive());
    }

    @Test
    void configDisableSkipsMixinsAndFallsBackCleanlyWhenNativeMissing() {
        ModuleRegistry disabled = new ModuleRegistry();
        disabled.evaluateEarly(id -> false, Map.of("anvil.module.entity_spatial.enabled", "false")::get);
        assertEquals(ModuleState.DISABLED_CONFIG, disabled.state(AnvilModuleId.ENTITY_SPATIAL));
        assertFalse(disabled.shouldApplyMixin("dev.itsuki.anvil.mixin.EntitySectionStorageMixin"));

        ModuleRegistry fallback = new ModuleRegistry();
        fallback.evaluateEarly(id -> false, k -> null);
        assertTrue(fallback.shouldApplyMixin("dev.itsuki.anvil.mixin.EntitySectionStorageMixin"));
        fallback.activateRuntime(false, "unsupported platform");
        assertEquals(ModuleState.FALLBACK_JAVA, fallback.state(AnvilModuleId.OFFHEAP_CORE));
        assertEquals(ModuleState.FALLBACK_JAVA, fallback.state(AnvilModuleId.ENTITY_SPATIAL));
        assertFalse(fallback.isEntitySpatialNativeActive());
    }
}
