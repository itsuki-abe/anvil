package dev.itsuki.anvil.client.gui;

import dev.itsuki.anvil.client.gui.AnvilOptionEntry.Tab;
import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class AnvilVideoSettingsScreen extends Screen {
    private static final int HEADER_HEIGHT = 52;
    private static final int FOOTER_HEIGHT = 30;
    private static final int ROW_HEIGHT = 24;
    private static final int ROW_GAP = 4;
    private static final int CONTROL_WIDTH = 140;
    private static final int PANEL_MAX_WIDTH = 560;
    private static final int BUTTON_HEIGHT = 20;
    private static final int GAP = 3;

    private static final int COLOR_BG = 0xD00B0F14;
    private static final int COLOR_PANEL = 0xCC131922;
    private static final int COLOR_ROW = 0xB01A222D;
    private static final int COLOR_ACCENT = 0xFF3B82F6;
    private static final int COLOR_TEXT = 0xFFF3F4F6;
    private static final int COLOR_MUTED = 0xFF9CA3AF;

    public record Rect(int x, int y, int width, int height) {}

    public record Layout(
        int panelLeft,
        int panelRight,
        int panelWidth,
        boolean compactHeader,
        int listTop,
        int listBottom,
        int controlWidth,
        int controlX,
        List<Rect> tabRects,
        Rect shaderButtonRect,
        Rect searchBoxRect,
        Rect vanillaVideoRect,
        Rect resetRect,
        Rect applyRect,
        Rect doneRect
    ) {}

    private final Screen lastScreen;
    private final Options options;
    private final AnvilConfig.Builder draft;
    private final AnvilOptionEntry.Context entryContext;

    private Tab activeTab = Tab.GENERAL;
    private String searchQuery = "";
    private double scrollOffset = 0.0D;
    private boolean dirty;
    private boolean chunkRebuildNeeded;

    private EditBox searchBox;
    private Button applyButton;
    private final List<Button> tabButtons = new ArrayList<>();
    private final List<RowBinding> visibleRows = new ArrayList<>();
    private Layout currentLayout;
    private int totalContentHeight;

    private record RowBinding(AnvilOptionEntry entry, AbstractWidget control, int baseY) {}

    public AnvilVideoSettingsScreen(Screen lastScreen, Minecraft minecraft, Options options) {
        super(Component.translatableWithFallback("anvil.video.title", "Anvil Video Settings"));
        this.lastScreen = lastScreen;
        this.options = options != null ? options : (minecraft != null ? minecraft.options : null);
        AnvilGuiBridge.ensureConfigLoaded(minecraft);
        this.draft = AnvilConfigHolder.get().toBuilder();
        this.entryContext = new AnvilOptionEntry.Context() {
            @Override
            public AnvilConfig.Builder draft() {
                return draft;
            }

            @Override
            public Options options() {
                return AnvilVideoSettingsScreen.this.options;
            }

            @Override
            public void markDirty(boolean chunkRebuild) {
                dirty = true;
                if (chunkRebuild) {
                    chunkRebuildNeeded = true;
                }
                if (applyButton != null) {
                    applyButton.active = true;
                }
            }
        };
    }

    public static Layout computeLayout(int width, int height) {
        int panelWidth = Math.min(PANEL_MAX_WIDTH, Math.max(200, width - 16));
        int panelLeft = (width - panelWidth) / 2;
        int panelRight = panelLeft + panelWidth;
        int listTop = HEADER_HEIGHT + 2;
        int listBottom = Math.max(listTop + ROW_HEIGHT, height - FOOTER_HEIGHT - 2);
        int controlWidth = Math.min(CONTROL_WIDTH, Math.max(88, panelWidth / 3));
        int controlX = panelRight - controlWidth - 8;

        int tabCount = Tab.values().length;
        boolean compactHeader = panelWidth < 440;
        List<Rect> tabRects = new ArrayList<>(tabCount);
        Rect shaderButtonRect;
        Rect searchBoxRect;

        if (!compactHeader) {
            int shaderBtnW = 92;
            int tabAreaW = panelWidth - shaderBtnW - GAP;
            int totalTabGaps = GAP * (tabCount - 1);
            int baseTabW = (tabAreaW - totalTabGaps) / tabCount;
            int remainder = (tabAreaW - totalTabGaps) % tabCount;
            int tx = panelLeft;
            for (int i = 0; i < tabCount; i++) {
                int w = baseTabW + (i < remainder ? 1 : 0);
                tabRects.add(new Rect(tx, 6, w, BUTTON_HEIGHT));
                tx += w + GAP;
            }
            shaderButtonRect = new Rect(panelRight - shaderBtnW, 6, shaderBtnW, BUTTON_HEIGHT);
            searchBoxRect = new Rect(panelLeft, 30, panelWidth, 18);
        } else {
            int totalTabGaps = GAP * (tabCount - 1);
            int baseTabW = (panelWidth - totalTabGaps) / tabCount;
            int remainder = (panelWidth - totalTabGaps) % tabCount;
            int tx = panelLeft;
            for (int i = 0; i < tabCount; i++) {
                int w = baseTabW + (i < remainder ? 1 : 0);
                tabRects.add(new Rect(tx, 6, w, BUTTON_HEIGHT));
                tx += w + GAP;
            }
            int shaderBtnW = Math.min(92, Math.max(72, panelWidth / 3));
            int searchW = panelWidth - shaderBtnW - GAP;
            searchBoxRect = new Rect(panelLeft, 30, searchW, 18);
            shaderButtonRect = new Rect(panelRight - shaderBtnW, 29, shaderBtnW, BUTTON_HEIGHT);
        }

        int footerY = height - FOOTER_HEIGHT + 5;
        int footerInner = panelWidth - GAP * 3;
        int vanillaW = (footerInner * 27) / 100;
        int resetW = (footerInner * 25) / 100;
        int applyW = (footerInner * 24) / 100;
        int doneW = footerInner - vanillaW - resetW - applyW;

        int fx = panelLeft;
        Rect vanillaVideoRect = new Rect(fx, footerY, vanillaW, BUTTON_HEIGHT);
        fx += vanillaW + GAP;
        Rect resetRect = new Rect(fx, footerY, resetW, BUTTON_HEIGHT);
        fx += resetW + GAP;
        Rect applyRect = new Rect(fx, footerY, applyW, BUTTON_HEIGHT);
        fx += applyW + GAP;
        Rect doneRect = new Rect(fx, footerY, doneW, BUTTON_HEIGHT);

        return new Layout(
            panelLeft,
            panelRight,
            panelWidth,
            compactHeader,
            listTop,
            listBottom,
            controlWidth,
            controlX,
            List.copyOf(tabRects),
            shaderButtonRect,
            searchBoxRect,
            vanillaVideoRect,
            resetRect,
            applyRect,
            doneRect
        );
    }

    @Override
    protected void init() {
        this.clearWidgets();
        this.tabButtons.clear();
        this.visibleRows.clear();

        Layout layout = computeLayout(this.width, this.height);
        this.currentLayout = layout;

        Tab[] tabs = Tab.values();
        for (int i = 0; i < tabs.length; i++) {
            final Tab target = tabs[i];
            Rect tr = layout.tabRects().get(i);
            Component label = layout.compactHeader()
                ? Component.translatableWithFallback(AnvilOptionCatalog.tabKey(target) + ".short", AnvilOptionCatalog.tabShortFallback(target))
                : Component.translatableWithFallback(AnvilOptionCatalog.tabKey(target), target.displayName());
            Button btn = Button.builder(label, b -> {
                this.activeTab = target;
                this.scrollOffset = 0.0D;
                this.rebuildOptionRows();
            }).bounds(tr.x(), tr.y(), tr.width(), tr.height()).build();
            btn.active = target != this.activeTab || !this.searchQuery.isBlank();
            this.tabButtons.add(btn);
            this.addRenderableWidget(btn);
        }

        Rect sr = layout.shaderButtonRect();
        Button shaderBtn = Button.builder(
            Component.translatableWithFallback("anvil.video.shader_packs", "Shader Packs..."),
            b -> AnvilGuiBridge.openShaderPacksScreen(this.minecraft, this)
        ).bounds(sr.x(), sr.y(), sr.width(), sr.height()).build();
        this.addRenderableWidget(shaderBtn);

        Rect sbr = layout.searchBoxRect();
        this.searchBox = new EditBox(
            this.font,
            sbr.x(),
            sbr.y(),
            sbr.width(),
            sbr.height(),
            Component.translatableWithFallback("anvil.video.search", "Search settings...")
        );
        this.searchBox.setHint(Component.translatableWithFallback("anvil.video.search_hint", "Search options..."));
        this.searchBox.setMaxLength(64);
        this.searchBox.setValue(this.searchQuery);
        this.searchBox.setResponder(q -> {
            this.searchQuery = q != null ? q : "";
            this.scrollOffset = 0.0D;
            this.updateTabButtonStates();
            this.rebuildOptionRows();
        });
        this.addRenderableWidget(this.searchBox);

        Rect vr = layout.vanillaVideoRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("anvil.video.vanilla", "Vanilla Video"),
                b -> AnvilGuiBridge.openVanillaVideoSettings(this.minecraft, this.lastScreen)
            ).bounds(vr.x(), vr.y(), vr.width(), vr.height()).build()
        );

        Rect rr = layout.resetRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("anvil.video.reset", "Reset"),
                b -> {
                    AnvilConfig defaults = AnvilConfig.defaults();
                    applyBuilderCopy(defaults.toBuilder());
                    this.dirty = true;
                    this.chunkRebuildNeeded = true;
                    if (this.applyButton != null) {
                        this.applyButton.active = true;
                    }
                    this.rebuildOptionRows();
                }
            ).bounds(rr.x(), rr.y(), rr.width(), rr.height()).build()
        );

        Rect ar = layout.applyRect();
        this.applyButton = Button.builder(
            Component.translatableWithFallback("anvil.gui.apply", "Apply"),
            b -> this.applyChanges()
        ).bounds(ar.x(), ar.y(), ar.width(), ar.height()).build();
        this.applyButton.active = this.dirty;
        this.addRenderableWidget(this.applyButton);

        Rect dr = layout.doneRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("gui.done", "Done"),
                b -> {
                    if (this.dirty) {
                        this.applyChanges();
                    }
                    this.onClose();
                }
            ).bounds(dr.x(), dr.y(), dr.width(), dr.height()).build()
        );

        this.rebuildOptionRows();
    }

    private void applyBuilderCopy(AnvilConfig.Builder src) {
        AnvilConfig c = src.build();
        this.draft
            .showFpsOverlay(c.showFpsOverlay())
            .showCoordinatesOverlay(c.showCoordinatesOverlay())
            .renderClouds(c.renderClouds())
            .cloudHeightOffset(c.cloudHeightOffset())
            .renderWeather(c.renderWeather())
            .renderVignette(c.renderVignette())
            .leavesQuality(c.leavesQuality())
            .cullInteriorLeaves(c.cullInteriorLeaves())
            .chunkUpdateThreads(c.chunkUpdateThreads())
            .deferChunkUpdates(c.deferChunkUpdates())
            .useBlockFaceCulling(c.useBlockFaceCulling())
            .useFogOcclusion(c.useFogOcclusion())
            .useEntityCulling(c.useEntityCulling())
            .entityCullingMaxDistance(c.entityCullingMaxDistance())
            .animateOnlyVisibleTextures(c.animateOnlyVisibleTextures())
            .translucentFaceSorting(c.translucentFaceSorting())
            .translucentSortCameraDelta(c.translucentSortCameraDelta())
            .enhancedBlockEntities(c.enhancedBlockEntities())
            .cullParticles(c.cullParticles())
            .particlePercent(c.particlePercent())
            .signTextCullDistance(c.signTextCullDistance())
            .itemFrameCullDistance(c.itemFrameCullDistance())
            .cacheLightmap(c.cacheLightmap())
            .skipIdleDebugRenderers(c.skipIdleDebugRenderers())
            .dynamicFpsEnabled(c.dynamicFpsEnabled())
            .unfocusedFps(c.unfocusedFps())
            .minimizedFps(c.minimizedFps())
            .hoveredFps(c.hoveredFps())
            .unfocusedVolumePercent(c.unfocusedVolumePercent())
            .fastQuitEnabled(c.fastQuitEnabled());
    }

    private void updateTabButtonStates() {
        Tab[] tabs = Tab.values();
        boolean searching = !this.searchQuery.isBlank();
        for (int i = 0; i < this.tabButtons.size() && i < tabs.length; i++) {
            this.tabButtons.get(i).active = searching || tabs[i] != this.activeTab;
        }
    }

    private void rebuildOptionRows() {
        for (RowBinding row : this.visibleRows) {
            this.removeWidget(row.control());
        }
        this.visibleRows.clear();
        this.updateTabButtonStates();

        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height);
        List<AnvilOptionEntry> filtered = AnvilOptionCatalog.filter(this.activeTab, this.searchQuery);
        int y = layout.listTop() + 4;

        for (AnvilOptionEntry entry : filtered) {
            AbstractWidget control = createControl(entry, layout.controlX(), y, layout.controlWidth());
            this.visibleRows.add(new RowBinding(entry, control, y));
            this.addRenderableWidget(control);
            y += ROW_HEIGHT + ROW_GAP;
        }

        this.totalContentHeight = Math.max(0, y - (layout.listTop() + 4));
        this.clampScroll();
        this.layoutRowPositions();
    }

    private AbstractWidget createControl(AnvilOptionEntry entry, int x, int y, int controlWidth) {
        Tooltip tooltip = Tooltip.create(
            Component.translatableWithFallback(AnvilOptionCatalog.optionTooltipKey(entry), entry.tooltip())
        );
        return switch (entry.kind()) {
            case BOOLEAN -> Button.builder(
                boolText(entry.getBool(this.entryContext)),
                b -> {
                    entry.toggleBool(this.entryContext);
                    b.setMessage(boolText(entry.getBool(this.entryContext)));
                }
            ).bounds(x, y + 2, controlWidth, BUTTON_HEIGHT).tooltip(tooltip).build();
            case ENUM -> Button.builder(
                Component.literal(entry.getEnumText(this.entryContext)),
                b -> {
                    entry.cycleEnum(this.entryContext, 1);
                    b.setMessage(Component.literal(entry.getEnumText(this.entryContext)));
                }
            ).bounds(x, y + 2, controlWidth, BUTTON_HEIGHT).tooltip(tooltip).build();
            case INT_SLIDER -> {
                AbstractSliderButton slider = new AbstractSliderButton(
                    x, y + 2, controlWidth, BUTTON_HEIGHT,
                    Component.literal(entry.formatInt(this.entryContext)),
                    entry.normalizedInt(this.entryContext)
                ) {
                    @Override
                    protected void updateMessage() {
                        this.setMessage(Component.literal(entry.formatInt(entryContext)));
                    }

                    @Override
                    protected void applyValue() {
                        entry.setIntFromNormalized(entryContext, this.value);
                    }
                };
                slider.setTooltip(tooltip);
                yield slider;
            }
            case FLOAT_SLIDER -> {
                AbstractSliderButton slider = new AbstractSliderButton(
                    x, y + 2, controlWidth, BUTTON_HEIGHT,
                    Component.literal(entry.formatDouble(this.entryContext)),
                    entry.normalizedDouble(this.entryContext)
                ) {
                    @Override
                    protected void updateMessage() {
                        this.setMessage(Component.literal(entry.formatDouble(entryContext)));
                    }

                    @Override
                    protected void applyValue() {
                        entry.setDoubleFromNormalized(entryContext, this.value);
                    }
                };
                slider.setTooltip(tooltip);
                yield slider;
            }
        };
    }

    private static Component boolText(boolean value) {
        return value
            ? Component.translatableWithFallback("options.on", "ON")
            : Component.translatableWithFallback("options.off", "OFF");
    }

    private void clampScroll() {
        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height);
        int viewport = Math.max(1, layout.listBottom() - layout.listTop());
        int maxScroll = Math.max(0, this.totalContentHeight - viewport);
        if (this.scrollOffset < 0.0D) {
            this.scrollOffset = 0.0D;
        } else if (this.scrollOffset > maxScroll) {
            this.scrollOffset = maxScroll;
        }
    }

    private void layoutRowPositions() {
        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height);
        int scroll = (int) Math.round(this.scrollOffset);
        for (RowBinding row : this.visibleRows) {
            int rowY = row.baseY() - scroll;
            row.control().setY(rowY + 2);
            boolean fullyVisible = rowY >= layout.listTop() && (rowY + ROW_HEIGHT) <= layout.listBottom();
            row.control().setVisible(fullyVisible);
            row.control().active = fullyVisible;
        }
    }

    private void applyChanges() {
        final AnvilConfig snapshot = this.draft.build();
        AnvilConfigHolder.updateAndSave(ignored -> snapshot);
        if (this.options != null) {
            this.options.save();
        }
        boolean needsReload = this.chunkRebuildNeeded;
        this.dirty = false;
        this.chunkRebuildNeeded = false;
        if (this.applyButton != null) {
            this.applyButton.active = false;
        }
        AnvilGuiBridge.triggerReloadIfChunkOptionsChanged(this.minecraft, needsReload);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height);
        if (mouseY >= layout.listTop() && mouseY <= layout.listBottom()) {
            this.scrollOffset -= verticalAmount * (ROW_HEIGHT + ROW_GAP);
            this.clampScroll();
            this.layoutRowPositions();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height);
        graphics.fill(0, 0, this.width, this.height, COLOR_BG);
        graphics.fill(layout.panelLeft() - 2, layout.listTop(), layout.panelRight() + 2, layout.listBottom(), COLOR_PANEL);
        graphics.fill(layout.panelLeft(), HEADER_HEIGHT - 1, layout.panelRight(), HEADER_HEIGHT, COLOR_ACCENT);

        int scroll = (int) Math.round(this.scrollOffset);
        boolean searching = !this.searchQuery.isBlank();
        int labelX = layout.panelLeft() + 10;
        int maxLabelWidth = Math.max(40, layout.controlX() - labelX - 6);

        graphics.enableScissor(layout.panelLeft(), layout.listTop(), layout.panelRight(), layout.listBottom());
        for (RowBinding row : this.visibleRows) {
            int rowY = row.baseY() - scroll;
            if ((rowY + ROW_HEIGHT) <= layout.listTop() || rowY >= layout.listBottom()) {
                continue;
            }
            if (rowY < layout.listTop() || (rowY + ROW_HEIGHT) > layout.listBottom()) {
                continue;
            }
            graphics.fill(layout.panelLeft() + 4, rowY, layout.panelRight() - 4, rowY + ROW_HEIGHT, COLOR_ROW);
            String fullLabel = Component.translatableWithFallback(
                AnvilOptionCatalog.optionKey(row.entry()),
                row.entry().label()
            ).getString();
            String drawLabel = this.font.width(fullLabel) > maxLabelWidth
                ? this.font.plainSubstrByWidth(fullLabel, Math.max(20, maxLabelWidth - 8)) + "..."
                : fullLabel;
            graphics.text(this.font, drawLabel, labelX, rowY + 8, COLOR_TEXT, true);
            if (searching) {
                String tabLabel = Component.translatableWithFallback(
                    AnvilOptionCatalog.tabKey(row.entry().tab()),
                    row.entry().tab().displayName()
                ).getString();
                String tag = "[" + tabLabel + "]";
                int tagW = this.font.width(tag);
                int tagX = layout.controlX() - 6 - tagW;
                int drawnLabelRight = labelX + this.font.width(drawLabel) + 6;
                if (tagX > drawnLabelRight) {
                    graphics.text(this.font, tag, tagX, rowY + 8, COLOR_MUTED, false);
                }
            }
        }
        if (this.visibleRows.isEmpty()) {
            Component empty = Component.translatableWithFallback("anvil.video.no_matches", "No matching settings.");
            graphics.text(
                this.font,
                empty,
                layout.panelLeft() + (layout.panelWidth() - this.font.width(empty)) / 2,
                layout.listTop() + 20,
                COLOR_MUTED,
                false
            );
        }
        graphics.disableScissor();

        int viewport = Math.max(1, layout.listBottom() - layout.listTop());
        if (this.totalContentHeight > viewport) {
            int trackX = layout.panelRight() - 3;
            int thumbH = Math.max(16, (int) ((double) viewport * viewport / this.totalContentHeight));
            int maxScroll = Math.max(1, this.totalContentHeight - viewport);
            int thumbY = layout.listTop() + (int) ((this.scrollOffset / maxScroll) * (viewport - thumbH));
            graphics.fill(trackX, layout.listTop() + 2, trackX + 2, layout.listBottom() - 2, 0x40FFFFFF);
            graphics.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, COLOR_ACCENT);
        }

        super.extractRenderState(graphics);
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.lastScreen);
        }
    }
}
