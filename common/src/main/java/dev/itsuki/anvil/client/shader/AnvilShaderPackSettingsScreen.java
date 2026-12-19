package dev.itsuki.anvil.client.shader;

import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.OptionKind;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ParsedPackOptions;
import dev.itsuki.anvil.client.shader.AnvilShaderOptionParser.ShaderOption;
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
    private static final int ROWS_PER_PAGE = 8;

    private final Screen parent;
    private final Path packPath;
    private final String packName;
    private final String subScreenName;
    private final ParsedPackOptions parsed;
    private final Map<String, String> overrides;
    private int scrollOffset;
    private String statusText = "";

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
        super(Component.literal(subScreenName == null ? packName : packName + " - " + subScreenName));
        this.parent = parent;
        this.packPath = packPath;
        this.packName = packName;
        this.subScreenName = subScreenName;
        if (parsed != null) {
            this.parsed = parsed;
        } else {
            ParsedPackOptions loaded;
            try {
                AnvilShaderpackSource source = AnvilShaderpackSource.load(packPath);
                loaded = AnvilShaderOptionParser.parse(source);
            } catch (IOException e) {
                loaded = new ParsedPackOptions(Map.of(), List.of(), Map.of(), java.util.Set.of(), Map.of(), Map.of(), Map.of(), Map.of());
                this.statusText = "Failed to load pack options: " + e.getMessage();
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
        int centerX = this.width / 2;
        String lang = languageCode();

        if (!parsed.profiles().isEmpty() && subScreenName == null) {
            String activeProfile = parsed.detectActiveProfile(overrides);
            String label = "Profile: " + parsed.profileLabel(activeProfile, lang);
            this.addRenderableWidget(
                Button.builder(Component.literal(label), b -> cycleProfile())
                    .bounds(centerX - 155, 28, 150, 20)
                    .build()
            );
        }

        if (subScreenName == null) {
            this.addRenderableWidget(
                Button.builder(Component.literal("Reset to Pack Defaults"), b -> {
                    overrides.clear();
                    this.statusText = "Reset to defaults (Apply to save)";
                    this.rebuildWidgets();
                }).bounds(centerX + 5, 28, 150, 20).build()
            );
        }

        List<String> entries = currentEntries();
        int maxOffset = Math.max(0, entries.size() - ROWS_PER_PAGE);
        scrollOffset = Math.clamp(scrollOffset, 0, maxOffset);

        int topY = 56;
        int colWidth = 152;
        int rowHeight = 23;

        int endIdx = Math.min(entries.size(), scrollOffset + ROWS_PER_PAGE);
        for (int i = scrollOffset; i < endIdx; i++) {
            String token = entries.get(i);
            int local = i - scrollOffset;
            int col = local % 2;
            int row = local / 2;
            int x = centerX - 155 + col * (colWidth + 6);
            int y = topY + row * rowHeight;

            if (token.startsWith("[") && token.endsWith("]") && token.length() > 2) {
                String subName = token.substring(1, token.length() - 1);
                String text = parsed.screenLabel(subName, lang) + " >";
                this.addRenderableWidget(
                    Button.builder(Component.literal(text), b ->
                        this.minecraft.gui.setScreen(
                            new AnvilShaderPackSettingsScreen(this, packPath, packName, subName, parsed, overrides)
                        )
                    ).bounds(x, y, colWidth, 20).build()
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
                    colWidth,
                    20,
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
                ).bounds(x, y, colWidth, 20);
                if (tooltip != null) {
                    builder.tooltip(tooltip);
                }
                this.addRenderableWidget(builder.build());
            }
        }

        int footerY = this.height - 28;
        this.addRenderableWidget(
            Button.builder(Component.literal("Apply"), b -> saveAndReload())
                .bounds(centerX - 104, footerY, 100, 20)
                .build()
        );
        this.addRenderableWidget(
            Button.builder(subScreenName == null ? CommonComponents.GUI_DONE : CommonComponents.GUI_BACK, b -> onClose())
                .bounds(centerX + 4, footerY, 100, 20)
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
        this.statusText = "Profile: " + nextName + " (Apply to save)";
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
            this.statusText = "Saved & applied";
        } catch (IOException e) {
            this.statusText = "Save failed: " + e.getMessage();
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int maxOffset = Math.max(0, currentEntries().size() - ROWS_PER_PAGE);
        if (maxOffset > 0) {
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
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, 12, 0xFFFFFFFF);
        if (!statusText.isEmpty()) {
            graphics.centeredText(this.font, Component.literal(statusText), this.width / 2, this.height - 44, 0xFFCCCCCC);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.parent);
    }
}
