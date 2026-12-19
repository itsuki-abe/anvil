package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.client.shader.AnvilShaderPipelineController.PipelineStatus;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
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
    public static final int ROW_HEIGHT = 22;
    private static final int BUTTON_HEIGHT = 20;
    private static final int GAP = 4;

    private static final int COLOR_SCROLL_TRACK = 0x40FFFFFF;
    private static final int COLOR_SCROLL_THUMB = 0xFF3B82F6;
    private static final int COLOR_HINT = 0xFF9CA3AF;

    public record Rect(int x, int y, int width, int height) {}

    public record Layout(
        int panelLeft,
        int panelWidth,
        int titleY,
        int listTop,
        int listBottom,
        int visibleRows,
        int controlsY,
        int actionY,
        int statusY,
        int footerY,
        Rect toggleRect,
        Rect shadowSliderRect,
        Rect openFolderRect,
        Rect settingsRect,
        Rect reloadRect,
        Rect applyRect,
        Rect doneRect
    ) {}

    private final Screen parent;
    private final List<String> availablePacks = new ArrayList<>();
    private int scrollOffset;
    private String selectedPackName;
    private String statusText = "";
    private Layout currentLayout;

    public AnvilShaderPacksScreen(Screen parent) {
        super(Component.translatableWithFallback("anvil.shaders.title", "Shader Packs"));
        this.parent = parent;
        this.selectedPackName = AnvilConfigHolder.get().selectedShaderpack();
        refreshStatusFromController();
    }

    public static Layout computeLayout(int width, int height) {
        int panelWidth = Math.min(360, Math.max(200, width - 16));
        int panelLeft = (width - panelWidth) / 2;
        int titleY = 8;
        int headerH = 26;
        int footerY = height - 24;
        int statusY = footerY - 14;
        int actionY = statusY - 22;
        int controlsY = actionY - 24;
        int listTop = headerH;
        int listBottom = Math.max(listTop + ROW_HEIGHT, controlsY - 4);
        int visibleRows = Math.max(1, (listBottom - listTop) / ROW_HEIGHT);

        int toggleW = (panelWidth - GAP) / 2;
        int sliderW = panelWidth - GAP - toggleW;
        Rect toggleRect = new Rect(panelLeft, controlsY, toggleW, BUTTON_HEIGHT);
        Rect shadowSliderRect = new Rect(panelLeft + toggleW + GAP, controlsY, sliderW, BUTTON_HEIGHT);

        int actionInner = panelWidth - GAP * 2;
        int openW = (actionInner * 30) / 100;
        int reloadW = (actionInner * 22) / 100;
        int settingsW = actionInner - openW - reloadW;
        Rect openFolderRect = new Rect(panelLeft, actionY, openW, BUTTON_HEIGHT);
        Rect settingsRect = new Rect(panelLeft + openW + GAP, actionY, settingsW, BUTTON_HEIGHT);
        Rect reloadRect = new Rect(panelLeft + openW + GAP + settingsW + GAP, actionY, reloadW, BUTTON_HEIGHT);

        int footerBtnW = Math.min(120, (panelWidth - GAP) / 2);
        int footerLeft = (width - (footerBtnW * 2 + GAP)) / 2;
        Rect applyRect = new Rect(footerLeft, footerY, footerBtnW, BUTTON_HEIGHT);
        Rect doneRect = new Rect(footerLeft + footerBtnW + GAP, footerY, footerBtnW, BUTTON_HEIGHT);

        return new Layout(
            panelLeft,
            panelWidth,
            titleY,
            listTop,
            listBottom,
            visibleRows,
            controlsY,
            actionY,
            statusY,
            footerY,
            toggleRect,
            shadowSliderRect,
            openFolderRect,
            settingsRect,
            reloadRect,
            applyRect,
            doneRect
        );
    }

    public String selectedPackName() {
        return selectedPackName;
    }

    public void selectPackForTest(String packName) {
        this.selectedPackName = packName != null ? packName : "";
    }

    private Path gameDir() {
        return this.minecraft != null && this.minecraft.gameDirectory != null
            ? this.minecraft.gameDirectory.toPath()
            : Path.of(".");
    }

    private Path shaderpacksDir() {
        return gameDir().resolve("shaderpacks");
    }

    private void refreshStatusFromController() {
        PipelineStatus status = AnvilShaderPipelineController.status();
        if (status == PipelineStatus.FALLBACK_UNSUPPORTED) {
            String reason = AnvilShaderPipelineController.fallbackReason();
            this.statusText = (reason != null && !reason.isBlank())
                ? reason
                : status.name();
        } else if (status == PipelineStatus.ACTIVE_PACK) {
            String active = AnvilConfigHolder.get().selectedShaderpack();
            this.statusText = active.isEmpty() ? "" : active;
        } else if (status == PipelineStatus.YIELDED_CONFLICT) {
            this.statusText = status.name();
        } else {
            this.statusText = "";
        }
    }

    private static String formatPackLabel(String entry, String selected, String active, boolean shadersEnabled) {
        String display;
        if (entry.isEmpty()) {
            display = Component.translatableWithFallback("anvil.shaders.off", "(Off)").getString();
        } else if (AnvilNativePackLoader.isBuiltinId(entry)) {
            display = AnvilNativePackLoader.BUILTIN_NATIVE_4K_DISPLAY + " [Native]";
        } else {
            display = entry;
        }
        boolean isSelected = entry.equals(selected);
        boolean isActive = entry.equals(active) && (entry.isEmpty() || shadersEnabled);
        if (isSelected && isActive) {
            return "> * " + display + " * <";
        }
        if (isSelected) {
            return "> " + display + " <";
        }
        if (isActive) {
            return "* " + display;
        }
        return display;
    }

    @Override
    protected void init() {
        AnvilConfig cfg = AnvilConfigHolder.get();
        if (this.selectedPackName == null) {
            this.selectedPackName = cfg.selectedShaderpack();
        }
        refreshPackList();

        Layout layout = computeLayout(this.width, this.height);
        this.currentLayout = layout;

        int maxOffset = Math.max(0, availablePacks.size() - layout.visibleRows());
        scrollOffset = Math.clamp(scrollOffset, 0, maxOffset);

        int listWidth = availablePacks.size() > layout.visibleRows()
            ? layout.panelWidth() - 6
            : layout.panelWidth();

        for (int i = 0; i < layout.visibleRows(); i++) {
            int idx = scrollOffset + i;
            if (idx >= availablePacks.size()) {
                break;
            }
            String entry = availablePacks.get(idx);
            String display = formatPackLabel(entry, this.selectedPackName, cfg.selectedShaderpack(), cfg.shadersEnabled());
            int rowY = layout.listTop() + i * ROW_HEIGHT;
            this.addRenderableWidget(
                Button.builder(Component.literal(display), b -> {
                    this.selectedPackName = entry;
                    this.rebuildWidgets();
                }).bounds(layout.panelLeft(), rowY, listWidth, BUTTON_HEIGHT).build()
            );
        }

        Rect toggleRect = layout.toggleRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback(
                    cfg.shadersEnabled() ? "anvil.shaders.toggle.on" : "anvil.shaders.toggle.off",
                    "Shaders: " + (cfg.shadersEnabled() ? "ON" : "OFF")
                ),
                b -> {
                    AnvilConfig next = AnvilConfigHolder.updateAndSave(
                        c -> c.toBuilder().shadersEnabled(!c.shadersEnabled()).build()
                    );
                    AnvilShaderPipelineController.applyConfigAndReload(gameDir());
                    refreshStatusFromController();
                    if (this.statusText.isEmpty()) {
                        this.statusText = next.shadersEnabled()
                            ? Component.translatableWithFallback("anvil.shaders.status.enabled", "Shaders enabled").getString()
                            : Component.translatableWithFallback("anvil.shaders.status.disabled", "Shaders disabled").getString();
                    }
                    this.rebuildWidgets();
                }
            ).bounds(toggleRect.x(), toggleRect.y(), toggleRect.width(), toggleRect.height()).build()
        );

        Rect sliderRect = layout.shadowSliderRect();
        double sliderNorm = (double) (cfg.maxShadowDistance() - MIN_SHADOW_DIST) / (double) (MAX_SHADOW_DIST - MIN_SHADOW_DIST);
        this.addRenderableWidget(
            new AbstractSliderButton(
                sliderRect.x(),
                sliderRect.y(),
                sliderRect.width(),
                sliderRect.height(),
                Component.translatableWithFallback(
                    "anvil.shaders.shadow_dist",
                    "Shadow: %d",
                    cfg.maxShadowDistance()
                ),
                Math.clamp(sliderNorm, 0.0, 1.0)
            ) {
                @Override
                protected void updateMessage() {
                    int dist = MIN_SHADOW_DIST + (int) Math.round(this.value * (MAX_SHADOW_DIST - MIN_SHADOW_DIST));
                    this.setMessage(Component.translatableWithFallback("anvil.shaders.shadow_dist", "Shadow: %d", dist));
                }

                @Override
                protected void applyValue() {
                    int dist = MIN_SHADOW_DIST + (int) Math.round(this.value * (MAX_SHADOW_DIST - MIN_SHADOW_DIST));
                    AnvilConfigHolder.updateAndSave(c -> c.toBuilder().maxShadowDistance(dist).build());
                }
            }
        );

        Rect openRect = layout.openFolderRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("anvil.shaders.open_folder", "Folder"),
                b -> openShaderpacksFolder()
            ).bounds(openRect.x(), openRect.y(), openRect.width(), openRect.height()).build()
        );

        Rect settingsRect = layout.settingsRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("anvil.shaders.settings", "Pack Settings..."),
                b -> openPackSettings()
            ).bounds(settingsRect.x(), settingsRect.y(), settingsRect.width(), settingsRect.height()).build()
        );

        Rect reloadRect = layout.reloadRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("anvil.shaders.reload", "Reload"),
                b -> {
                    AnvilShaderPipelineController.reloadActivePack(gameDir());
                    refreshStatusFromController();
                    this.rebuildWidgets();
                }
            ).bounds(reloadRect.x(), reloadRect.y(), reloadRect.width(), reloadRect.height()).build()
        );

        Rect applyRect = layout.applyRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("anvil.gui.apply", "Apply"),
                b -> {
                    boolean enable = this.selectedPackName != null && !this.selectedPackName.isEmpty();
                    AnvilConfigHolder.updateAndSave(c -> c.toBuilder()
                        .selectedShaderpack(this.selectedPackName != null ? this.selectedPackName : "")
                        .shadersEnabled(enable)
                        .build());
                    AnvilShaderPipelineController.applyConfigAndReload(gameDir());
                    refreshStatusFromController();
                    this.rebuildWidgets();
                }
            ).bounds(applyRect.x(), applyRect.y(), applyRect.width(), applyRect.height()).build()
        );

        Rect doneRect = layout.doneRect();
        this.addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(doneRect.x(), doneRect.y(), doneRect.width(), doneRect.height())
                .build()
        );
    }

    public static boolean isShaderpackDirectory(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        if (Files.isRegularFile(dir.resolve(AnvilNativePackLoader.MANIFEST_NAME))
            || Files.isDirectory(dir.resolve("shaders"))
            || Files.isRegularFile(dir.resolve("shaders.properties"))) {
            return true;
        }
        try (Stream<Path> children = Files.list(dir)) {
            List<Path> subDirs = children.filter(Files::isDirectory).limit(2).toList();
            if (subDirs.size() == 1) {
                Path child = subDirs.get(0);
                return Files.isDirectory(child.resolve("shaders")) || Files.isRegularFile(child.resolve("shaders.properties"));
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    private void refreshPackList() {
        availablePacks.clear();
        availablePacks.add("");
        availablePacks.add(AnvilNativePackLoader.BUILTIN_NATIVE_4K_ID);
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
                    return isShaderpackDirectory(p);
                })
                .map(p -> p.getFileName().toString())
                .sorted(Comparator.naturalOrder())
                .toList();
            availablePacks.addAll(found);
        } catch (IOException ignored) {
        }
    }

    private void openPackSettings() {
        String target = (selectedPackName != null && !selectedPackName.isEmpty())
            ? selectedPackName
            : AnvilConfigHolder.get().selectedShaderpack();
        if (target == null || target.isEmpty()) {
            this.statusText = Component.translatableWithFallback("anvil.shaders.status.select_first", "Select a shaderpack first").getString();
            return;
        }
        if (AnvilNativePackLoader.isBuiltinId(target)) {
            this.minecraft.gui.setScreen(new AnvilShaderPackSettingsScreen(this, null, target));
            return;
        }
        Path packPath = shaderpacksDir().resolve(target);
        if (!Files.exists(packPath)) {
            this.statusText = Component.translatableWithFallback("anvil.shaders.status.not_found", "Pack not found: %s", target).getString();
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
            this.statusText = Component.translatableWithFallback("anvil.shaders.status.open_failed", "Could not open folder: %s", e.getMessage()).getString();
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
                boolean isPackDir = isShaderpackDirectory(src);
                if (isZip) {
                    Files.copy(src, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                } else if (isPackDir) {
                    copyDirectory(src, dir.resolve(name));
                }
            }
            this.statusText = Component.translatableWithFallback("anvil.shaders.status.imported", "Imported shaderpack(s)").getString();
            this.rebuildWidgets();
        } catch (IOException e) {
            this.statusText = Component.translatableWithFallback("anvil.shaders.status.import_failed", "Import failed: %s", e.getMessage()).getString();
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
        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height);
        int maxOffset = Math.max(0, availablePacks.size() - layout.visibleRows());
        if (maxOffset > 0 && mouseY >= layout.listTop() && mouseY <= layout.listBottom()) {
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
        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height);
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, layout.titleY(), 0xFFFFFFFF);

        int maxOffset = Math.max(0, availablePacks.size() - layout.visibleRows());
        if (maxOffset > 0) {
            int trackX = layout.panelLeft() + layout.panelWidth() - 3;
            int trackTop = layout.listTop();
            int trackHeight = Math.max(12, layout.visibleRows() * ROW_HEIGHT - 2);
            int thumbH = Math.max(12, (trackHeight * layout.visibleRows()) / availablePacks.size());
            int thumbY = trackTop + (scrollOffset * (trackHeight - thumbH)) / maxOffset;
            graphics.fill(trackX, trackTop, trackX + 2, trackTop + trackHeight, COLOR_SCROLL_TRACK);
            graphics.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, COLOR_SCROLL_THUMB);
        }

        int listUsedBottom = layout.listTop() + Math.min(availablePacks.size(), layout.visibleRows()) * ROW_HEIGHT;
        if (layout.listBottom() - listUsedBottom >= 12) {
            Component hint = Component.translatableWithFallback("anvil.shaders.drop_hint", "Drop .zip shaderpacks here");
            graphics.centeredText(this.font, hint, this.width / 2, listUsedBottom + 2, COLOR_HINT);
        }

        if (!statusText.isEmpty()) {
            String trimmed = this.font.plainSubstrByWidth(statusText, Math.max(40, this.width - 20));
            int color = AnvilShaderPipelineController.status() == PipelineStatus.FALLBACK_UNSUPPORTED
                ? 0xFFFF8888
                : 0xFFCCCCCC;
            graphics.centeredText(this.font, Component.literal(trimmed), this.width / 2, layout.statusY(), color);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
