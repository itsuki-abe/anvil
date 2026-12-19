package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

public final class AnvilShaderPacksScreen extends Screen {
    private static final int MIN_SHADOW_DIST = 16;
    private static final int MAX_SHADOW_DIST = 512;
    private static final int ROW_HEIGHT = 22;
    private static final int VISIBLE_PACK_ROWS = 6;

    private final Screen parent;
    private final List<String> availablePacks = new ArrayList<>();
    private int scrollOffset;
    private String selectedPackName = "";
    private String statusText = "";

    public AnvilShaderPacksScreen(Screen parent) {
        super(Component.literal("Shader Packs"));
        this.parent = parent;
    }

    private Path gameDir() {
        return this.minecraft != null && this.minecraft.gameDirectory != null
            ? this.minecraft.gameDirectory.toPath()
            : Path.of(".");
    }

    private Path shaderpacksDir() {
        return gameDir().resolve("shaderpacks");
    }

    @Override
    protected void init() {
        AnvilConfig cfg = AnvilConfigHolder.get();
        this.selectedPackName = cfg.selectedShaderpack();
        refreshPackList();

        int centerX = this.width / 2;
        int listLeft = centerX - 155;
        int listWidth = 310;
        int listTop = 36;

        int maxOffset = Math.max(0, availablePacks.size() - VISIBLE_PACK_ROWS);
        scrollOffset = Math.clamp(scrollOffset, 0, maxOffset);

        for (int i = 0; i < VISIBLE_PACK_ROWS; i++) {
            int idx = scrollOffset + i;
            if (idx >= availablePacks.size()) {
                break;
            }
            String entry = availablePacks.get(idx);
            String display = entry.isEmpty() ? "(Off)" : entry;
            if (entry.equals(selectedPackName)) {
                display = "> " + display + " <";
            }
            int rowY = listTop + i * ROW_HEIGHT;
            this.addRenderableWidget(
                Button.builder(Component.literal(display), b -> {
                    this.selectedPackName = entry;
                    this.rebuildWidgets();
                }).bounds(listLeft, rowY, listWidth, 20).build()
            );
        }

        int controlsY = listTop + VISIBLE_PACK_ROWS * ROW_HEIGHT + 8;

        this.addRenderableWidget(
            Button.builder(
                Component.literal("Shaders: " + (cfg.shadersEnabled() ? "ON" : "OFF")),
                b -> {
                    AnvilConfig next = AnvilConfigHolder.updateAndSave(c -> c.toBuilder().shadersEnabled(!c.shadersEnabled()).build());
                    AnvilShaderPipelineController.applyConfigAndReload(gameDir());
                    this.statusText = next.shadersEnabled() ? "Shaders enabled" : "Shaders disabled";
                    this.rebuildWidgets();
                }
            ).bounds(centerX - 155, controlsY, 150, 20).build()
        );

        double sliderNorm = (double) (cfg.maxShadowDistance() - MIN_SHADOW_DIST) / (double) (MAX_SHADOW_DIST - MIN_SHADOW_DIST);
        this.addRenderableWidget(
            new AbstractSliderButton(
                centerX + 5,
                controlsY,
                150,
                20,
                Component.literal("Shadow Dist: " + cfg.maxShadowDistance()),
                Math.clamp(sliderNorm, 0.0, 1.0)
            ) {
                @Override
                protected void updateMessage() {
                    int dist = MIN_SHADOW_DIST + (int) Math.round(this.value * (MAX_SHADOW_DIST - MIN_SHADOW_DIST));
                    this.setMessage(Component.literal("Shadow Dist: " + dist));
                }

                @Override
                protected void applyValue() {
                    int dist = MIN_SHADOW_DIST + (int) Math.round(this.value * (MAX_SHADOW_DIST - MIN_SHADOW_DIST));
                    AnvilConfigHolder.updateAndSave(c -> c.toBuilder().maxShadowDistance(dist).build());
                }
            }
        );

        int toggleRowY = controlsY + 24;
        this.addRenderableWidget(
            Button.builder(
                Component.literal("Entity Shadows: " + (cfg.entityShadowsInShader() ? "ON" : "OFF")),
                b -> {
                    AnvilConfigHolder.updateAndSave(c -> c.toBuilder().entityShadowsInShader(!c.entityShadowsInShader()).build());
                    this.rebuildWidgets();
                }
            ).bounds(centerX - 155, toggleRowY, 150, 20).build()
        );

        this.addRenderableWidget(
            Button.builder(
                Component.literal("Block Entity Shadows: " + (cfg.blockEntityShadowsInShader() ? "ON" : "OFF")),
                b -> {
                    AnvilConfigHolder.updateAndSave(c -> c.toBuilder().blockEntityShadowsInShader(!c.blockEntityShadowsInShader()).build());
                    this.rebuildWidgets();
                }
            ).bounds(centerX + 5, toggleRowY, 150, 20).build()
        );

        int actionY = toggleRowY + 26;
        this.addRenderableWidget(
            Button.builder(Component.literal("Open Folder"), b -> openShaderpacksFolder())
                .bounds(centerX - 155, actionY, 98, 20)
                .build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal("Shader Pack Settings..."), b -> openPackSettings())
                .bounds(centerX - 52, actionY, 152, 20)
                .build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal("Reload"), b -> {
                AnvilShaderPipelineController.reloadActivePack(gameDir());
                this.statusText = "Status: " + AnvilShaderPipelineController.status();
            }).bounds(centerX + 105, actionY, 50, 20).build()
        );

        int footerY = this.height - 28;
        this.addRenderableWidget(
            Button.builder(Component.literal("Apply"), b -> {
                AnvilConfigHolder.updateAndSave(c -> c.toBuilder()
                    .selectedShaderpack(selectedPackName)
                    .shadersEnabled(!selectedPackName.isEmpty() && c.shadersEnabled())
                    .build());
                AnvilShaderPipelineController.applyConfigAndReload(gameDir());
                this.statusText = "Status: " + AnvilShaderPipelineController.status();
            }).bounds(centerX - 104, footerY, 100, 20).build()
        );

        this.addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(centerX + 4, footerY, 100, 20)
                .build()
        );
    }

    private void refreshPackList() {
        availablePacks.clear();
        availablePacks.add("");
        Path dir = shaderpacksDir();
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            List<String> found = stream
                .filter(p -> {
                    if (Files.isRegularFile(p)) {
                        return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip");
                    }
                    if (Files.isDirectory(p)) {
                        return Files.isDirectory(p.resolve("shaders")) || Files.isRegularFile(p.resolve("shaders.properties"));
                    }
                    return false;
                })
                .map(p -> p.getFileName().toString())
                .sorted(Comparator.naturalOrder())
                .toList();
            availablePacks.addAll(found);
        } catch (IOException ignored) {
        }
    }

    private void openPackSettings() {
        String target = !selectedPackName.isEmpty()
            ? selectedPackName
            : AnvilConfigHolder.get().selectedShaderpack();
        if (target == null || target.isEmpty()) {
            this.statusText = "Select a shaderpack first";
            return;
        }
        Path packPath = shaderpacksDir().resolve(target);
        if (!Files.exists(packPath)) {
            this.statusText = "Pack not found: " + target;
            return;
        }
        this.minecraft.gui.setScreen(new AnvilShaderPackSettingsScreen(this, packPath, target));
    }

    private void openShaderpacksFolder() {
        Path dir = shaderpacksDir();
        try {
            Files.createDirectories(dir);
            Util.OS os = Util.getPlatform();
            String pathStr = dir.toAbsolutePath().toString();
            if (os == Util.OS.WINDOWS) {
                new ProcessBuilder("explorer.exe", pathStr).start();
            } else if (os == Util.OS.OSX) {
                new ProcessBuilder("open", pathStr).start();
            } else {
                new ProcessBuilder("xdg-open", pathStr).start();
            }
        } catch (IOException e) {
            this.statusText = "Could not open folder: " + e.getMessage();
        }
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        Path dir = shaderpacksDir();
        try {
            Files.createDirectories(dir);
            for (Path src : paths) {
                if (src == null || !Files.exists(src)) {
                    continue;
                }
                String name = src.getFileName().toString();
                boolean isZip = Files.isRegularFile(src) && name.toLowerCase(Locale.ROOT).endsWith(".zip");
                boolean isPackDir = Files.isDirectory(src)
                    && (Files.isDirectory(src.resolve("shaders")) || Files.isRegularFile(src.resolve("shaders.properties")));
                if (isZip) {
                    Files.copy(src, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                } else if (isPackDir) {
                    copyDirectory(src, dir.resolve(name));
                }
            }
            this.statusText = "Imported shaderpack(s)";
            this.rebuildWidgets();
        } catch (IOException e) {
            this.statusText = "Import failed: " + e.getMessage();
        }
    }

    private static void copyDirectory(Path src, Path dst) throws IOException {
        try (Stream<Path> walk = Files.walk(src)) {
            for (Path p : walk.toList()) {
                Path target = dst.resolve(src.relativize(p));
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    if (target.getParent() != null) {
                        Files.createDirectories(target.getParent());
                    }
                    Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int maxOffset = Math.max(0, availablePacks.size() - VISIBLE_PACK_ROWS);
        if (maxOffset > 0) {
            int next = Math.clamp(scrollOffset - (int) Math.signum(scrollY), 0, maxOffset);
            if (next != scrollOffset) {
                scrollOffset = next;
                this.rebuildWidgets();
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, 14, 0xFFFFFFFF);
        if (!statusText.isEmpty()) {
            graphics.centeredText(this.font, Component.literal(statusText), this.width / 2, this.height - 44, 0xFFCCCCCC);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
