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
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class AnvilVideoSettingsScreen extends Screen {
    private static final int HEADER_HEIGHT = 56;
    private static final int FOOTER_HEIGHT = 36;
    private static final int ROW_HEIGHT = 24;
    private static final int ROW_GAP = 4;
    private static final int CONTROL_WIDTH = 140;
    private static final int PANEL_MAX_WIDTH = 560;

    private static final int COLOR_BG = 0xD00B0F14;
    private static final int COLOR_PANEL = 0xCC131922;
    private static final int COLOR_ROW = 0xB01A222D;
    private static final int COLOR_ACCENT = 0xFF3B82F6;
    private static final int COLOR_TEXT = 0xFFF3F4F6;
    private static final int COLOR_MUTED = 0xFF9CA3AF;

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
    private int panelLeft;
    private int panelRight;
    private int listTop;
    private int listBottom;
    private int totalContentHeight;

    private record RowBinding(AnvilOptionEntry entry, AbstractWidget control, int baseY) {}

    public AnvilVideoSettingsScreen(Screen lastScreen, Minecraft minecraft, Options options) {
        super(Component.literal("Anvil Video Settings"));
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

    @Override
    protected void init() {
        this.clearWidgets();
        this.tabButtons.clear();
        this.visibleRows.clear();

        int panelW = Math.min(PANEL_MAX_WIDTH, this.width - 24);
        this.panelLeft = (this.width - panelW) / 2;
        this.panelRight = this.panelLeft + panelW;
        this.listTop = HEADER_HEIGHT + 4;
        this.listBottom = this.height - FOOTER_HEIGHT - 4;

        Tab[] tabs = Tab.values();
        int shaderBtnW = 92;
        int tabAreaW = Math.max(200, panelW - shaderBtnW - 8);
        int tabW = Math.max(54, tabAreaW / tabs.length - 3);
        int tx = this.panelLeft;
        for (Tab tab : tabs) {
            final Tab target = tab;
            Button btn = Button.builder(Component.literal(tab.displayName()), b -> {
                this.activeTab = target;
                this.scrollOffset = 0.0D;
                this.rebuildOptionRows();
            }).bounds(tx, 8, tabW, 20).build();
            btn.active = tab != this.activeTab || !this.searchQuery.isBlank();
            this.tabButtons.add(btn);
            this.addRenderableWidget(btn);
            tx += tabW + 3;
        }

        Button shaderBtn = Button.builder(Component.literal("Shader Packs..."), b -> {
            AnvilGuiBridge.openShaderPacksScreen(this.minecraft, this);
        }).bounds(this.panelRight - shaderBtnW, 8, shaderBtnW, 20).build();
        this.addRenderableWidget(shaderBtn);

        this.searchBox = new EditBox(
            this.font,
            this.panelLeft,
            32,
            panelW,
            18,
            Component.literal("Search settings...")
        );
        this.searchBox.setHint(Component.literal("Search options..."));
        this.searchBox.setMaxLength(64);
        this.searchBox.setValue(this.searchQuery);
        this.searchBox.setResponder(q -> {
            this.searchQuery = q != null ? q : "";
            this.scrollOffset = 0.0D;
            this.updateTabButtonStates();
            this.rebuildOptionRows();
        });
        this.addRenderableWidget(this.searchBox);

        int footerY = this.height - FOOTER_HEIGHT + 8;
        int btnH = 20;
        this.addRenderableWidget(
            Button.builder(Component.literal("Vanilla Video..."), b -> {
                AnvilGuiBridge.openVanillaVideoSettings(this.minecraft, this.lastScreen);
            }).bounds(this.panelLeft, footerY, 96, btnH).build()
        );
        this.addRenderableWidget(
            Button.builder(Component.literal("Reset Defaults"), b -> {
                AnvilConfig defaults = AnvilConfig.defaults();
                AnvilConfig.Builder reset = defaults.toBuilder();
                applyBuilderCopy(reset);
                this.dirty = true;
                this.chunkRebuildNeeded = true;
                if (this.applyButton != null) {
                    this.applyButton.active = true;
                }
                this.rebuildOptionRows();
            }).bounds(this.panelLeft + 102, footerY, 96, btnH).build()
        );
        this.applyButton = Button.builder(Component.literal("Apply"), b -> this.applyChanges())
            .bounds(this.panelRight - 146, footerY, 70, btnH)
            .build();
        this.applyButton.active = this.dirty;
        this.addRenderableWidget(this.applyButton);

        this.addRenderableWidget(
            Button.builder(Component.literal("Done"), b -> {
                if (this.dirty) {
                    this.applyChanges();
                }
                this.onClose();
            }).bounds(this.panelRight - 70, footerY, 70, btnH).build()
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

        List<AnvilOptionEntry> filtered = AnvilOptionCatalog.filter(this.activeTab, this.searchQuery);
        int y = this.listTop + 4;
        int controlX = this.panelRight - CONTROL_WIDTH - 12;

        for (AnvilOptionEntry entry : filtered) {
            AbstractWidget control = createControl(entry, controlX, y);
            this.visibleRows.add(new RowBinding(entry, control, y));
            this.addRenderableWidget(control);
            y += ROW_HEIGHT + ROW_GAP;
        }

        this.totalContentHeight = Math.max(0, y - (this.listTop + 4));
        this.clampScroll();
        this.layoutRowPositions();
    }

    private AbstractWidget createControl(AnvilOptionEntry entry, int x, int y) {
        return switch (entry.kind()) {
            case BOOLEAN -> Button.builder(
                Component.literal(entry.getBool(this.entryContext) ? "ON" : "OFF"),
                b -> {
                    entry.toggleBool(this.entryContext);
                    b.setMessage(Component.literal(entry.getBool(this.entryContext) ? "ON" : "OFF"));
                }
            ).bounds(x, y + 2, CONTROL_WIDTH, 20).tooltip(Component.literal(entry.tooltip())).build();
            case ENUM -> Button.builder(
                Component.literal(entry.getEnumText(this.entryContext)),
                b -> {
                    entry.cycleEnum(this.entryContext, 1);
                    b.setMessage(Component.literal(entry.getEnumText(this.entryContext)));
                }
            ).bounds(x, y + 2, CONTROL_WIDTH, 20).tooltip(Component.literal(entry.tooltip())).build();
            case INT_SLIDER -> new AbstractSliderButton(
                x, y + 2, CONTROL_WIDTH, 20,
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
            case FLOAT_SLIDER -> new AbstractSliderButton(
                x, y + 2, CONTROL_WIDTH, 20,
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
        };
    }

    private void clampScroll() {
        int viewport = Math.max(1, this.listBottom - this.listTop);
        int maxScroll = Math.max(0, this.totalContentHeight - viewport);
        if (this.scrollOffset < 0.0D) {
            this.scrollOffset = 0.0D;
        } else if (this.scrollOffset > maxScroll) {
            this.scrollOffset = maxScroll;
        }
    }

    private void layoutRowPositions() {
        int scroll = (int) Math.round(this.scrollOffset);
        for (RowBinding row : this.visibleRows) {
            int rowY = row.baseY() - scroll;
            row.control().setY(rowY + 2);
            row.control().setVisible((rowY + ROW_HEIGHT) > this.listTop && rowY < this.listBottom);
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
        if (mouseY >= this.listTop && mouseY <= this.listBottom) {
            this.scrollOffset -= verticalAmount * (ROW_HEIGHT + ROW_GAP);
            this.clampScroll();
            this.layoutRowPositions();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        graphics.fill(0, 0, this.width, this.height, COLOR_BG);
        graphics.fill(this.panelLeft - 2, this.listTop, this.panelRight + 2, this.listBottom, COLOR_PANEL);
        graphics.fill(this.panelLeft, HEADER_HEIGHT - 1, this.panelRight, HEADER_HEIGHT, COLOR_ACCENT);

        int scroll = (int) Math.round(this.scrollOffset);
        boolean searching = !this.searchQuery.isBlank();

        graphics.enableScissor(this.panelLeft, this.listTop, this.panelRight, this.listBottom);
        for (RowBinding row : this.visibleRows) {
            int rowY = row.baseY() - scroll;
            if ((rowY + ROW_HEIGHT) <= this.listTop || rowY >= this.listBottom) {
                continue;
            }
            graphics.fill(this.panelLeft + 4, rowY, this.panelRight - 4, rowY + ROW_HEIGHT, COLOR_ROW);
            graphics.text(this.font, row.entry().label(), this.panelLeft + 12, rowY + 8, COLOR_TEXT, true);
            if (searching) {
                String tag = "[" + row.entry().tab().displayName() + "]";
                int tagX = this.panelRight - CONTROL_WIDTH - 20 - this.font.width(tag);
                if (tagX > this.panelLeft + 150) {
                    graphics.text(this.font, tag, tagX, rowY + 8, COLOR_MUTED, false);
                }
            }
        }
        if (this.visibleRows.isEmpty()) {
            String empty = "No matching settings.";
            graphics.text(
                this.font,
                empty,
                this.panelLeft + ((this.panelRight - this.panelLeft) - this.font.width(empty)) / 2,
                this.listTop + 20,
                COLOR_MUTED,
                false
            );
        }
        graphics.disableScissor();

        int viewport = Math.max(1, this.listBottom - this.listTop);
        if (this.totalContentHeight > viewport) {
            int trackX = this.panelRight - 3;
            int thumbH = Math.max(16, (int) ((double) viewport * viewport / this.totalContentHeight));
            int maxScroll = Math.max(1, this.totalContentHeight - viewport);
            int thumbY = this.listTop + (int) ((this.scrollOffset / maxScroll) * (viewport - thumbH));
            graphics.fill(trackX, this.listTop + 2, trackX + 2, this.listBottom - 2, 0x40FFFFFF);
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
