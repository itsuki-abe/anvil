package dev.itsuki.anvil.client.gui;

import dev.itsuki.anvil.config.AnvilConfig;
import dev.itsuki.anvil.config.AnvilConfigHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;

public final class AnvilHudOverlay {
    private static final int BG_COLOR = 0x80000000;
    private static final int TEXT_COLOR = 0xFFFFFFFF;
    private static final int PAD_X = 4;
    private static final int PAD_Y = 3;
    private static final int LINE_STEP = 11;

    private AnvilHudOverlay() {}

    public static void render(GuiGraphicsExtractor graphics) {
        if (graphics == null) {
            return;
        }
        AnvilConfig cfg = AnvilConfigHolder.get();
        boolean showFps = cfg.showFpsOverlay();
        boolean showCoords = cfg.showCoordinatesOverlay();
        if (!showFps && !showCoords) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }
        if (mc.getDebugOverlay() != null && mc.getDebugOverlay().showDebugScreen()) {
            return;
        }
        Font font = mc.font;
        if (font == null) {
            return;
        }
        int y = 4;
        if (showFps) {
            String fpsText = mc.getFps() + " fps";
            int w = font.width(fpsText);
            graphics.fill(4, y, 4 + w + PAD_X * 2, y + LINE_STEP, BG_COLOR);
            graphics.text(font, fpsText, 4 + PAD_X, y + 2, TEXT_COLOR, true);
            y += LINE_STEP + 2;
        }
        if (showCoords) {
            LocalPlayer player = mc.player;
            String coordText = String.format(
                "XYZ: %.1f / %.1f / %.1f",
                player.getX(),
                player.getY(),
                player.getZ()
            );
            int w = font.width(coordText);
            graphics.fill(4, y, 4 + w + PAD_X * 2, y + LINE_STEP, BG_COLOR);
            graphics.text(font, coordText, 4 + PAD_X, y + 2, TEXT_COLOR, true);
        }
    }
}
