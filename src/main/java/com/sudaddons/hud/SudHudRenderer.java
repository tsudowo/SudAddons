package com.sudaddons.hud;

import com.sudaddons.config.SudConfig;
import com.sudaddons.rend.RendTracker;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;

public final class SudHudRenderer {
    public static int lastBoxWidth = 170;
    public static int lastBoxHeight = 76;
    private static int unscaledBoxWidth = 170;
    private static int unscaledBoxHeight = 76;
    private static double renderedScale = 1.0;

    private record Section(String label, List<String> values) {}

    private SudHudRenderer() {}

    public static void renderHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        if (!SudConfig.rendHelperEnabled) return;
        if (!SudConfig.hudEnabled) return;
        if (!RendTracker.trackingActive && !SudConfig.devDummyMode) return;
        renderOverlay(graphics, false);
    }

    public static void renderOverlay(GuiGraphicsExtractor graphics, boolean previewMode) {
        renderOverlay(graphics, previewMode, false);
    }

    public static void renderOverlay(GuiGraphicsExtractor graphics, boolean previewMode, boolean selected) {
        if (!SudConfig.rendHelperEnabled && !previewMode) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        Font font = mc.font;

        String timer = previewMode && !RendTracker.trackingActive ? "+0.00s" : RendTracker.getElapsedFormatted();
        String header = "§6§lSUDADDONS REND"
                + (SudConfig.devDummyMode ? " §d[DEV]" : "")
                + " §8(" + timer + ")";
        List<Section> sections = new ArrayList<>();
        if (SudConfig.devDummyMode) {
            sections.add(new Section("TARGET", List.of("§f" + RendTracker.targetLabel)));
        }

        String iceSpray = previewMode && !RendTracker.trackingActive
                ? "PlayerA (+1.20s)"
                : RendTracker.iceSprayLine;
        sections.add(new Section("ICE SPRAY", List.of("§f" + iceSpray)));

        List<String> backboneValues = new ArrayList<>();
        if (RendTracker.backboneRows.isEmpty()) {
            backboneValues.add(previewMode ? "§fPlayerA / PlayerB: 48.2M (+1.65s)" : "§8None");
        } else {
            RendTracker.backboneRows.forEach(row -> backboneValues.add("§f" + row));
        }
        sections.add(new Section("BACKBONE", backboneValues));

        List<String> pullValues = new ArrayList<>();
        if (RendTracker.pullRows.isEmpty()) {
            pullValues.add(previewMode ? "§fPlayerA: 185.4M (+2.10s)" : "§8None");
        } else {
            RendTracker.pullRows.forEach(row -> pullValues.add("§f" + row));
        }
        sections.add(new Section("PULLS", pullValues));

        int maxTextWidth = Math.max(150, font.width(header));
        for (Section section : sections) {
            maxTextWidth = Math.max(maxTextWidth, font.width("§7" + section.label()));
            for (String value : section.values()) {
                maxTextWidth = Math.max(maxTextWidth, font.width(value));
            }
        }
        int boxW = maxTextWidth + 18;
        int boxH = 7 + 10 + 6 + 1 + 5 + 7;
        for (Section section : sections) {
            boxH += 8 + section.values().size() * 10 + 4;
        }
        unscaledBoxWidth = boxW;
        unscaledBoxHeight = boxH;
        int screenWidth = mc.getWindow().getGuiScaledWidth();
        int screenHeight = mc.getWindow().getGuiScaledHeight();
        updateScaledBounds(screenWidth, screenHeight);
        clampPosition(screenWidth, screenHeight);

        int x = SudConfig.hudX;
        int y = SudConfig.hudY;
        graphics.pose().pushMatrix();
        try {
            graphics.pose().translate(x, y);
            graphics.pose().scale((float) renderedScale, (float) renderedScale);

            if (selected) {
                graphics.fill(-1, -1, boxW + 1, 0, 0x668FCBFF);
                graphics.fill(-1, boxH, boxW + 1, boxH + 1, 0x668FCBFF);
                graphics.fill(-1, 0, 0, boxH, 0x668FCBFF);
                graphics.fill(boxW, 0, boxW + 1, boxH, 0x668FCBFF);
            }

            int accent = SudConfig.devDummyMode ? 0xFFB879F7 : 0xFFE5AD4B;
            graphics.fill(0, 0, boxW, boxH, 0xAA151D2A);
            graphics.fill(0, 0, 3, boxH, accent);

            int textX = 10;
            int drawY = 7;
            graphics.text(font, header, textX, drawY, 0xFFFFFFFF, true);
            drawY += 16;
            graphics.fill(textX, drawY, boxW - 8, drawY + 1, 0x553B4758);
            drawY += 6;

            for (Section section : sections) {
                graphics.text(font, "§7" + section.label(), textX, drawY, 0xFFFFFFFF, true);
                drawY += 8;
                for (String value : section.values()) {
                    graphics.text(font, value, textX, drawY, 0xFFFFFFFF, true);
                    drawY += 10;
                }
                drawY += 4;
            }
        } finally {
            graphics.pose().popMatrix();
        }
    }

    public static void updateScaledBounds(int screenWidth, int screenHeight) {
        double fitScale = Math.min(
                screenWidth / (double) unscaledBoxWidth,
                screenHeight / (double) unscaledBoxHeight
        );
        renderedScale = Math.min(SudConfig.hudScale, Math.max(0.01, fitScale));
        lastBoxWidth = (int) Math.ceil(unscaledBoxWidth * renderedScale);
        lastBoxHeight = (int) Math.ceil(unscaledBoxHeight * renderedScale);
    }

    public static double getRenderedScale() {
        return renderedScale;
    }

    public static void clampPosition(int screenWidth, int screenHeight) {
        int maxX = Math.max(0, screenWidth - lastBoxWidth);
        int maxY = Math.max(0, screenHeight - lastBoxHeight);
        SudConfig.hudX = Math.max(0, Math.min(maxX, SudConfig.hudX));
        SudConfig.hudY = Math.max(0, Math.min(maxY, SudConfig.hudY));
    }
}
