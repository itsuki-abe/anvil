package dev.itsuki.anvil.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AnvilConfigHolder {
    private static final Logger LOGGER = LoggerFactory.getLogger("Anvil");
    private static final Object WRITE_LOCK = new Object();

    private static volatile AnvilConfig current = AnvilConfig.defaults();
    private static final AtomicLong generation = new AtomicLong(1L);
    private static volatile Path configPath;
    private static final CopyOnWriteArrayList<Consumer<AnvilConfig>> listeners = new CopyOnWriteArrayList<>();

    private AnvilConfigHolder() {}

    public static AnvilConfig get() {
        return current;
    }

    public static long generation() {
        return generation.get();
    }

    public static Path configPath() {
        return configPath;
    }

    public static void addListener(Consumer<AnvilConfig> listener) {
        if (listener != null) {
            listeners.addIfAbsent(listener);
        }
    }

    public static void removeListener(Consumer<AnvilConfig> listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public static void initialize(Path gameDir) {
        initialize(gameDir, System::getProperty);
    }

    public static void initialize(Path gameDir, UnaryOperator<String> propertyLookup) {
        Path baseDir = gameDir != null ? gameDir : Path.of(".");
        Path target = baseDir.resolve("config").resolve("anvil.json");
        AnvilConfig loaded = AnvilConfig.defaults();

        synchronized (WRITE_LOCK) {
            configPath = target;
            if (Files.isRegularFile(target)) {
                try {
                    String raw = Files.readString(target, StandardCharsets.UTF_8);
                    loaded = AnvilConfig.fromJson(raw);
                    if (AnvilConfig.needsMigration(raw)) {
                        try {
                            writeAtomic(target, loaded);
                        } catch (IOException e) {
                            LOGGER.warn("Failed to save migrated {}: {}", target, e.getMessage());
                        }
                    }
                } catch (RuntimeException | IOException e) {
                    LOGGER.warn("Failed to read {}: {}", target, e.getMessage());
                    loaded = AnvilConfig.defaults();
                }
            } else {
                try {
                    writeAtomic(target, loaded);
                } catch (IOException e) {
                    LOGGER.warn("Failed to write default {}: {}", target, e.getMessage());
                }
            }
        }

        AnvilConfig effective = applyPropertyOverrides(loaded, propertyLookup != null ? propertyLookup : System::getProperty);
        publish(effective);
    }

    public static AnvilConfig updateAndSave(UnaryOperator<AnvilConfig> mutator) {
        Objects.requireNonNull(mutator, "mutator");
        AnvilConfig next;
        synchronized (WRITE_LOCK) {
            AnvilConfig proposed = mutator.apply(current);
            next = proposed != null ? proposed.clamped() : AnvilConfig.defaults();
            Path target = configPath;
            if (target != null) {
                try {
                    writeAtomic(target, next);
                } catch (IOException e) {
                    LOGGER.warn("Failed to save {}: {}", target, e.getMessage());
                }
            }
        }
        publish(next);
        return next;
    }

    public static void setCurrentForTest(AnvilConfig cfg) {
        AnvilConfig next = cfg != null ? cfg.clamped() : AnvilConfig.defaults();
        publish(next);
    }

    private static void publish(AnvilConfig next) {
        current = next;
        generation.incrementAndGet();
        for (Consumer<AnvilConfig> listener : listeners) {
            try {
                listener.accept(next);
            } catch (Throwable t) {
                LOGGER.warn("AnvilConfig listener failed: {}", t.getMessage());
            }
        }
    }

    private static AnvilConfig applyPropertyOverrides(AnvilConfig base, UnaryOperator<String> lookup) {
        AnvilConfig.Builder b = base.toBuilder();
        String shaderpack = lookup.apply("anvil.shaderpack");
        if (shaderpack != null) {
            b.selectedShaderpack(shaderpack);
        }
        Integer unfocusedFps = parseIntProperty(lookup.apply("anvil.client.unfocusedFps"));
        if (unfocusedFps != null) {
            b.unfocusedFps(unfocusedFps);
        }
        Integer minimizedFps = parseIntProperty(lookup.apply("anvil.client.minimizedFps"));
        if (minimizedFps != null) {
            b.minimizedFps(minimizedFps);
        }
        if (isTrue(lookup.apply("anvil.client.disableDynamicFps"))) {
            b.dynamicFpsEnabled(false);
        }
        if (isTrue(lookup.apply("anvil.client.disableFastQuit"))) {
            b.fastQuitEnabled(false);
        }
        return b.build();
    }

    private static Integer parseIntProperty(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isTrue(String raw) {
        return raw != null && "true".equalsIgnoreCase(raw.trim());
    }

    private static void writeAtomic(Path target, AnvilConfig cfg) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, "anvil-", ".json.tmp");
        try {
            Files.writeString(temp, cfg.toJson(), StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
            }
        }
    }
}
