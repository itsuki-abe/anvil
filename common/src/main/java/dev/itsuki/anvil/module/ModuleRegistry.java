package dev.itsuki.anvil.module;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

public final class ModuleRegistry {
    private static final ModuleRegistry GLOBAL = new ModuleRegistry();

    private static final Map<String, AnvilModuleId> MIXIN_OWNER_MAP = Map.of(
        "EntityMixin", AnvilModuleId.ENTITY_SPATIAL,
        "EntitySectionMixin", AnvilModuleId.ENTITY_SPATIAL,
        "EntitySectionStorageMixin", AnvilModuleId.ENTITY_SPATIAL,
        "LevelMixin", AnvilModuleId.ENTITY_SPATIAL,
        "LevelEntityGetterAdapterMixin", AnvilModuleId.ENTITY_SPATIAL,
        "PersistentEntitySectionManagerMixin", AnvilModuleId.ENTITY_SPATIAL
    );

    private final EnumMap<AnvilModuleId, AnvilModuleDescriptor> descriptors = new EnumMap<>(AnvilModuleId.class);
    private boolean earlyEvaluated;
    private volatile boolean entitySpatialNativeFastPath;
    private volatile boolean forceFallbackOverride;
    private volatile int syncEpoch;

    public ModuleRegistry() {
        for (AnvilModuleId id : AnvilModuleId.values()) {
            descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.UNINITIALIZED, "pending"));
        }
    }

    public static ModuleRegistry global() {
        return GLOBAL;
    }

    public synchronized void evaluateEarly(
        Predicate<String> isModLoaded,
        Function<String, String> propertyLookup
    ) {
        Objects.requireNonNull(isModLoaded, "isModLoaded");
        Objects.requireNonNull(propertyLookup, "propertyLookup");

        boolean globalEnabled = !isFalse(propertyLookup.apply("anvil.enabled"));
        boolean ignoreConflicts = "true".equalsIgnoreCase(propertyLookup.apply("anvil.ignoreConflicts"));

        for (AnvilModuleId id : AnvilModuleId.values()) {
            AnvilModuleDescriptor current = descriptors.get(id);
            if (current.state() != ModuleState.UNINITIALIZED) {
                continue;
            }
            if (!globalEnabled || isFalse(propertyLookup.apply("anvil.module." + id.key() + ".enabled"))) {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.DISABLED_CONFIG, "disabled by property"));
                continue;
            }

            String conflictHit = null;
            if (!ignoreConflicts) {
                for (String conflictMod : id.conflictingModIds()) {
                    if (isModLoaded.test(conflictMod)) {
                        conflictHit = conflictMod;
                        break;
                    }
                }
            }

            if (conflictHit != null) {
                descriptors.put(
                    id,
                    new AnvilModuleDescriptor(id, ModuleState.YIELDED_CONFLICT, "yielded to " + conflictHit)
                );
            }
        }
        this.earlyEvaluated = true;
        refreshFastPathFlag();
    }

    public synchronized void activateRuntime(boolean nativeAvailable, String nativeDetail) {
        if (!earlyEvaluated) {
            evaluateEarly(modId -> false, System::getProperty);
        }
        String fallbackReason = (nativeDetail == null || nativeDetail.isBlank()) ? "java fallback" : nativeDetail;

        for (AnvilModuleId id : AnvilModuleId.values()) {
            AnvilModuleDescriptor current = descriptors.get(id);
            if (current.state() == ModuleState.YIELDED_CONFLICT || current.state() == ModuleState.DISABLED_CONFIG) {
                continue;
            }
            if (nativeAvailable && id.nativeKernelImplemented()) {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.ACTIVE_NATIVE, "zig native active"));
            } else if (!id.nativeKernelImplemented()) {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.FALLBACK_JAVA, "phase1 scheduled"));
            } else {
                descriptors.put(id, new AnvilModuleDescriptor(id, ModuleState.FALLBACK_JAVA, fallbackReason));
            }
        }
        refreshFastPathFlag();
    }

    public synchronized boolean shouldApplyMixin(String mixinClassName) {
        String simpleName = simpleClassName(mixinClassName);
        AnvilModuleId owner = MIXIN_OWNER_MAP.get(simpleName);
        if (owner == null) {
            return true;
        }
        return descriptors.get(owner).state().allowsMixinInjection();
    }

    public synchronized AnvilModuleDescriptor descriptor(AnvilModuleId id) {
        return descriptors.get(id);
    }

    public synchronized ModuleState state(AnvilModuleId id) {
        if (id == AnvilModuleId.ENTITY_SPATIAL && forceFallbackOverride) {
            AnvilModuleDescriptor d = descriptors.get(id);
            if (d.state() == ModuleState.ACTIVE_NATIVE) {
                return ModuleState.FALLBACK_JAVA;
            }
        }
        return descriptors.get(id).state();
    }

    public synchronized List<AnvilModuleDescriptor> snapshot() {
        return List.copyOf(descriptors.values());
    }

    public boolean isEntitySpatialNativeActive() {
        return entitySpatialNativeFastPath;
    }

    public synchronized void setForceFallbackOverride(boolean forceFallback) {
        if (this.forceFallbackOverride != forceFallback) {
            this.forceFallbackOverride = forceFallback;
            this.syncEpoch++;
            refreshFastPathFlag();
        }
    }

    public int syncEpoch() {
        return syncEpoch;
    }

    private void refreshFastPathFlag() {
        AnvilModuleDescriptor d = descriptors.get(AnvilModuleId.ENTITY_SPATIAL);
        this.entitySpatialNativeFastPath = !forceFallbackOverride && d != null && d.state() == ModuleState.ACTIVE_NATIVE;
    }

    private static boolean isFalse(String value) {
        return value != null && "false".equalsIgnoreCase(value.trim());
    }

    private static String simpleClassName(String fqcn) {
        int idx = fqcn.lastIndexOf('.');
        return idx >= 0 ? fqcn.substring(idx + 1) : fqcn;
    }
}
