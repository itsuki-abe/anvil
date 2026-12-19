package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.OptionKind;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ParsedPackOptions;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ShaderOption;
import dev.itsuki.anvil.client.shader.ir.CompiledShaderGraph;
import dev.itsuki.anvil.client.shader.ir.ShaderOptionSchema;
import dev.itsuki.anvil.client.shader.nativepack.AnvilNativePackLoader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

public final class AnvilShaderPackSettingsScreen extends Screen {
    public static final int ROW_HEIGHT = 22;
    private static final int BUTTON_HEIGHT = 20;
    private static final int GAP = 4;

    private static final int COLOR_SCROLL_TRACK = 0x40FFFFFF;
    private static final int COLOR_SCROLL_THUMB = 0xFF3B82F6;

    public record Rect(int x, int y, int width, int height) {}

    public record Layout(
        int panelLeft,
        int panelWidth,
        int titleY,
        int gridTop,
        int gridBottom,
        int visibleRows,
        int rowsPerPage,
        int colWidth,
        int statusY,
        int footerY,
        Rect profileRect,
        Rect resetRect,
        Rect applyRect,
        Rect doneRect
    ) {}

    private final Screen parent;
    private final Path packPath;
    private final String packName;
    private final String subScreenName;
    private final ParsedPackOptions parsed;
    private final Map<String, String> overrides;
    private int scrollOffset;
    private String statusText = "";
    private Layout currentLayout;

    public AnvilShaderPackSettingsScreen(Screen parent, Path packPath, String packName) {
        this(parent, packPath, packName, null, null, null);
    }

    private AnvilShaderPackSettingsScreen(
        Screen parent,
        Path packPath,
        String packName,
        String subScreenName,
        ParsedPackOptions parsed,
        Map<String, String> overrides
    ) {
        super(Component.literal(subScreenName == null ? packName : packName + " / " + subScreenName));
        this.parent = parent;
        this.packPath = packPath;
        this.packName = packName;
        this.subScreenName = subScreenName;
        if (parsed != null) {
            this.parsed = parsed;
        } else {
            ParsedPackOptions loaded;
            try {
                if (AnvilNativePackLoader.isBuiltinId(packName)) {
                    CompiledShaderGraph graph = AnvilNativePackLoader.loadBuiltin(null, Map.of());
                    loaded = fromOptionSchema(graph.optionSchema());
                } else if (packPath != null && AnvilNativePackLoader.isNativePack(packPath)) {
                    CompiledShaderGraph graph = AnvilNativePackLoader.loadFromPath(packPath, null, Map.of());
                    loaded = fromOptionSchema(graph.optionSchema());
                } else {
                    AnvilShaderpackSource source = AnvilShaderpackSource.load(packPath);
                    loaded = AnvilShaderOptionParser.parse(source);
                }
            } catch (IOException | RuntimeException e) {
                loaded = new ParsedPackOptions(Map.of(), List.of(), Map.of(), java.util.Set.of(), Map.of(), Map.of(), Map.of(), Map.of());
                this.statusText = Component.translatableWithFallback("anvil.shaders.settings.load_failed", "Failed to load pack options: %s", e.getMessage()).getString();
            }
            this.parsed = loaded;
        }
        if (overrides != null) {
            this.overrides = overrides;
        } else {
            Path gameDir = this.minecraft != null && this.minecraft.gameDirectory != null
                ? this.minecraft.gameDirectory.toPath()
                : Path.of(".");
            this.overrides = new LinkedHashMap<>(
                AnvilShaderOptionParser.loadOverrides(AnvilShaderOptionParser.optionConfigPath(gameDir, packName))
            );
        }
    }

    static ParsedPackOptions fromOptionSchema(ShaderOptionSchema schema) {
        Map<String, ShaderOption> options = new LinkedHashMap<>();
        List<String> rootEntries = new ArrayList<>();
        java.util.Set<String> sliders = new java.util.LinkedHashSet<>();
        for (ShaderOptionSchema.OptionEntry e : schema.options()) {
            OptionKind kind = switch (e.kind()) {
                case BOOL -> OptionKind.BOOLEAN;
                case INT -> OptionKind.INT;
                case FLOAT -> OptionKind.FLOAT;
                case ENUM -> OptionKind.STRING_OR_ENUM;
            };
            List<String> allowed = e.allowedValues();
            if (allowed.isEmpty() && (kind == OptionKind.FLOAT || kind == OptionKind.INT) && e.step() > 0.0f) {
                List<String> gen = new ArrayList<>();
                for (float v = e.minValue(); v <= e.maxValue() + 1e-4f; v += e.step()) {
                    if (kind == OptionKind.INT) {
                        gen.add(Integer.toString(Math.round(v)));
                    } else {
                        gen.add(String.format(java.util.Locale.ROOT, "%.2f", v));
                    }
                }
                allowed = gen;
            }
            options.put(e.key(), new ShaderOption(e.key(), kind, e.defaultValue(), allowed, e.slider(), true, ""));
            rootEntries.add(e.key());
            if (e.slider()) {
                sliders.add(e.key());
            }
        }
        return new ParsedPackOptions(
            options,
            rootEntries,
            Map.of(),
            sliders,
            schema.presets(),
            schema.labelsEnUs(),
            schema.labelsJaJp(),
            Map.of()
        );
    }

    public static Layout computeLayout(int width, int height, boolean showTopBar) {
        int panelWidth = Math.min(360, Math.max(200, width - 16));
        int panelLeft = (width - panelWidth) / 2;
        int titleY = 8;
        int topBarY = 22;
        int gridTop = showTopBar ? 46 : 24;
        int footerY = height - 24;
        int statusY = footerY - 14;
        int gridBottom = Math.max(gridTop + ROW_HEIGHT, statusY - 4);
        int visibleRows = Math.max(1, (gridBottom - gridTop) / ROW_HEIGHT);
        int rowsPerPage = visibleRows * 2;
        int colWidth = (panelWidth - GAP) / 2;

        Rect profileRect = showTopBar ? new Rect(panelLeft, topBarY, colWidth, BUTTON_HEIGHT) : null;
        Rect resetRect = showTopBar ? new Rect(panelLeft + colWidth + GAP, topBarY, panelWidth - GAP - colWidth, BUTTON_HEIGHT) : null;

        int footerBtnW = Math.min(120, (panelWidth - GAP) / 2);
        int footerLeft = (width - (footerBtnW * 2 + GAP)) / 2;
        Rect applyRect = new Rect(footerLeft, footerY, footerBtnW, BUTTON_HEIGHT);
        Rect doneRect = new Rect(footerLeft + footerBtnW + GAP, footerY, footerBtnW, BUTTON_HEIGHT);

        return new Layout(
            panelLeft,
            panelWidth,
            titleY,
            gridTop,
            gridBottom,
            visibleRows,
            rowsPerPage,
            colWidth,
            statusY,
            footerY,
            profileRect,
            resetRect,
            applyRect,
            doneRect
        );
    }

    private Path gameDir() {
        return this.minecraft != null && this.minecraft.gameDirectory != null
            ? this.minecraft.gameDirectory.toPath()
            : Path.of(".");
    }

    private String languageCode() {
        return this.minecraft != null && this.minecraft.options != null
            ? this.minecraft.options.languageCode
            : "en_us";
    }

    @Override
    protected void init() {
        boolean showTopBar = subScreenName == null;
        Layout layout = computeLayout(this.width, this.height, showTopBar);
        this.currentLayout = layout;
        String lang = languageCode();

        if (!parsed.profiles().isEmpty() && showTopBar && layout.profileRect() != null) {
            String activeProfile = parsed.detectActiveProfile(overrides);
            String label = Component.translatableWithFallback(
                "anvil.shaders.settings.profile",
                "Profile: %s",
                parsed.profileLabel(activeProfile, lang)
            ).getString();
            Rect pr = layout.profileRect();
            this.addRenderableWidget(
                Button.builder(Component.literal(label), b -> cycleProfile())
                    .bounds(pr.x(), pr.y(), pr.width(), pr.height())
                    .build()
            );
        }

        if (showTopBar && layout.resetRect() != null) {
            Rect rr = layout.resetRect();
            this.addRenderableWidget(
                Button.builder(
                    Component.translatableWithFallback("anvil.shaders.settings.reset", "Reset Defaults"),
                    b -> {
                        overrides.clear();
                        this.statusText = Component.translatableWithFallback("anvil.shaders.settings.reset_status", "Reset to defaults (Apply to save)").getString();
                        this.rebuildWidgets();
                    }
                ).bounds(rr.x(), rr.y(), rr.width(), rr.height()).build()
            );
        }

        List<String> entries = currentEntries();
        int maxOffset = Math.max(0, entries.size() - layout.rowsPerPage());
        scrollOffset = Math.clamp(scrollOffset, 0, maxOffset);

        int colW = entries.size() > layout.rowsPerPage()
            ? (layout.panelWidth() - GAP - 6) / 2
            : layout.colWidth();

        int endIdx = Math.min(entries.size(), scrollOffset + layout.rowsPerPage());
        for (int i = scrollOffset; i < endIdx; i++) {
            String token = entries.get(i);
            int local = i - scrollOffset;
            int col = local % 2;
            int row = local / 2;
            int x = layout.panelLeft() + col * (colW + GAP);
            int y = layout.gridTop() + row * ROW_HEIGHT;

            if (token.startsWith("[") && token.endsWith("]") && token.length() > 2) {
                String subName = token.substring(1, token.length() - 1);
                String text = parsed.screenLabel(subName, lang) + " >";
                this.addRenderableWidget(
                    Button.builder(Component.literal(text), b ->
                        this.minecraft.gui.setScreen(
                            new AnvilShaderPackSettingsScreen(this, packPath, packName, subName, parsed, overrides)
                        )
                    ).bounds(x, y, colW, BUTTON_HEIGHT).build()
                );
                continue;
            }

            ShaderOption opt = parsed.options().get(token);
            if (opt == null) {
                continue;
            }
            String effective = overrides.getOrDefault(opt.key(), opt.defaultValue());
            String displayName = parsed.label(opt.key(), lang);
            String comment = parsed.comment(opt.key(), lang);
            Tooltip tooltip = comment.isEmpty() ? null : Tooltip.create(Component.literal(comment));

            if (opt.slider() && !opt.allowedValues().isEmpty()) {
                int curIdx = Math.max(0, opt.allowedValues().indexOf(effective));
                double norm = opt.allowedValues().size() <= 1
                    ? 0.0
                    : (double) curIdx / (double) (opt.allowedValues().size() - 1);
                String valLabel = parsed.valueLabel(opt.key(), effective, lang);
                AbstractSliderButton slider = new AbstractSliderButton(
                    x,
                    y,
                    colW,
                    BUTTON_HEIGHT,
                    Component.literal(displayName + ": " + valLabel),
                    norm
                ) {
                    @Override
                    protected void updateMessage() {
                        int idx = (int) Math.round(this.value * (opt.allowedValues().size() - 1));
                        idx = Math.clamp(idx, 0, opt.allowedValues().size() - 1);
                        String chosen = opt.allowedValues().get(idx);
                        this.setMessage(Component.literal(displayName + ": " + parsed.valueLabel(opt.key(), chosen, lang)));
                    }

                    @Override
                    protected void applyValue() {
                        int idx = (int) Math.round(this.value * (opt.allowedValues().size() - 1));
                        idx = Math.clamp(idx, 0, opt.allowedValues().size() - 1);
                        overrides.put(opt.key(), opt.allowedValues().get(idx));
                    }
                };
                if (tooltip != null) {
                    slider.setTooltip(tooltip);
                }
                this.addRenderableWidget(slider);
            } else {
                String valLabel = parsed.valueLabel(opt.key(), effective, lang);
                Button.Builder<?> builder = Button.builder(
                    Component.literal(displayName + ": " + valLabel),
                    b -> {
                        cycleOptionValue(opt, effective);
                        this.rebuildWidgets();
                    }
                ).bounds(x, y, colW, BUTTON_HEIGHT);
                if (tooltip != null) {
                    builder.tooltip(tooltip);
                }
                this.addRenderableWidget(builder.build());
            }
        }

        Rect applyRect = layout.applyRect();
        this.addRenderableWidget(
            Button.builder(
                Component.translatableWithFallback("anvil.gui.apply", "Apply"),
                b -> saveAndReload()
            ).bounds(applyRect.x(), applyRect.y(), applyRect.width(), applyRect.height()).build()
        );
        Rect doneRect = layout.doneRect();
        this.addRenderableWidget(
            Button.builder(subScreenName == null ? CommonComponents.GUI_DONE : CommonComponents.GUI_BACK, b -> onClose())
                .bounds(doneRect.x(), doneRect.y(), doneRect.width(), doneRect.height())
                .build()
        );
    }

    private List<String> currentEntries() {
        if (subScreenName != null) {
            return parsed.subScreens().getOrDefault(subScreenName, List.of());
        }
        if (!parsed.rootScreenEntries().isEmpty()) {
            return parsed.rootScreenEntries();
        }
        return new ArrayList<>(parsed.options().keySet());
    }

    private void cycleProfile() {
        List<String> profileNames = new ArrayList<>(parsed.profiles().keySet());
        if (profileNames.isEmpty()) {
            return;
        }
        String current = parsed.detectActiveProfile(overrides);
        int idx = profileNames.indexOf(current);
        String nextName = profileNames.get((idx + 1) % profileNames.size());
        Map<String, String> values = parsed.profiles().get(nextName);
        if (values != null) {
            overrides.putAll(values);
        }
        this.statusText = Component.translatableWithFallback("anvil.shaders.settings.profile_pending", "Profile: %s (Apply to save)", nextName).getString();
        this.rebuildWidgets();
    }

    private void cycleOptionValue(ShaderOption opt, String current) {
        if (opt.kind() == OptionKind.BOOLEAN) {
            boolean curBool = "true".equalsIgnoreCase(current) || "1".equals(current);
            overrides.put(opt.key(), curBool ? "false" : "true");
            return;
        }
        if (!opt.allowedValues().isEmpty()) {
            int idx = opt.allowedValues().indexOf(current);
            String next = opt.allowedValues().get((idx + 1) % opt.allowedValues().size());
            overrides.put(opt.key(), next);
        }
    }

    private void saveAndReload() {
        Path cfgPath = AnvilShaderOptionParser.optionConfigPath(gameDir(), packName);
        try {
            AnvilShaderOptionParser.saveOverrides(cfgPath, overrides);
            AnvilShaderPipelineController.reloadActivePack(gameDir());
            this.statusText = Component.translatableWithFallback("anvil.shaders.settings.saved", "Saved & applied").getString();
        } catch (IOException e) {
            this.statusText = Component.translatableWithFallback("anvil.shaders.settings.save_failed", "Save failed: %s", e.getMessage()).getString();
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height, subScreenName == null);
        int maxOffset = Math.max(0, currentEntries().size() - layout.rowsPerPage());
        if (maxOffset > 0 && mouseY >= layout.gridTop() && mouseY <= layout.gridBottom()) {
            int next = Math.clamp(scrollOffset - (int) Math.signum(scrollY) * 2, 0, maxOffset);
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
        Layout layout = this.currentLayout != null ? this.currentLayout : computeLayout(this.width, this.height, subScreenName == null);
        super.extractRenderState(graphics);
        String titleStr = this.font.plainSubstrByWidth(this.title.getString(), Math.max(60, layout.panelWidth() - 48));
        graphics.centeredText(this.font, Component.literal(titleStr), this.width / 2, layout.titleY(), 0xFFFFFFFF);

        List<String> entries = currentEntries();
        int maxOffset = Math.max(0, entries.size() - layout.rowsPerPage());
        if (maxOffset > 0) {
            int totalPages = (entries.size() + layout.rowsPerPage() - 1) / layout.rowsPerPage();
            int currentPage = (scrollOffset / layout.rowsPerPage()) + 1;
            String pageText = currentPage + "/" + totalPages;
            graphics.text(
                this.font,
                pageText,
                layout.panelLeft() + layout.panelWidth() - this.font.width(pageText),
                layout.titleY(),
                0xFF9CA3AF,
                false
            );
            int trackX = layout.panelLeft() + layout.panelWidth() - 3;
            int trackTop = layout.gridTop();
            int trackHeight = Math.max(12, layout.visibleRows() * ROW_HEIGHT - 2);
            int thumbH = Math.max(12, (trackHeight * layout.rowsPerPage()) / entries.size());
            int thumbY = trackTop + (scrollOffset * (trackHeight - thumbH)) / maxOffset;
            graphics.fill(trackX, trackTop, trackX + 2, trackTop + trackHeight, COLOR_SCROLL_TRACK);
            graphics.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, COLOR_SCROLL_THUMB);
        }

        if (!statusText.isEmpty()) {
            String trimmed = this.font.plainSubstrByWidth(statusText, Math.max(40, this.width - 20));
            graphics.centeredText(this.font, Component.literal(trimmed), this.width / 2, layout.statusY(), 0xFFCCCCCC);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
