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

    private SudHudRenderer() {}

    public static void renderHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        if (!SudConfig.hudEnabled) return;
        if (!RendTracker.trackingActive && !SudConfig.devDummyMode) return;
        renderOverlay(graphics, false);
    }

    public static void renderOverlay(GuiGraphicsExtractor graphics, boolean previewMode) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        Font font = mc.font;

        List<String> lines = new ArrayList<>();
        String modeTag = SudConfig.devDummyMode ? " §d[DEV]" : "";
        String timer = previewMode && !RendTracker.trackingActive ? "+0.00s" : RendTracker.getElapsedFormatted();
        lines.add("§6§lSudAddons Rend" + modeTag + " §7(" + timer + ")");

        if (SudConfig.devDummyMode) {
            lines.add("§8Target: §f" + RendTracker.targetLabel);
        }

        lines.add("§bIce Spray: §f" + (previewMode && !RendTracker.trackingActive
                ? "PlayerA (+1.20s)"
                : RendTracker.iceSprayLine));

        lines.add("§eBackbone:");
        if (RendTracker.backboneRows.isEmpty()) {
            lines.add(previewMode ? "  §fPlayerA / PlayerB: 48.2M (+1.65s)" : "  §7None");
        } else {
            for (String row : RendTracker.backboneRows) {
                lines.add("  §f" + row);
            }
        }

        lines.add("§cPulls:");
        if (RendTracker.pullRows.isEmpty()) {
            lines.add(previewMode ? "  §fPlayerA: 185.4M (+2.10s)" : "  §7None");
        } else {
            for (String row : RendTracker.pullRows) {
                lines.add("  §f" + row);
            }
        }

        int padding = 5;
        int lineHeight = 10;
        int maxTextWidth = 140;
        for (String line : lines) {
            int w = font.width(line);
            if (w > maxTextWidth) maxTextWidth = w;
        }

        int x = SudConfig.hudX;
        int y = SudConfig.hudY;
        int boxW = maxTextWidth + padding * 2;
        int boxH = lines.size() * lineHeight + padding * 2;

        lastBoxWidth = boxW;
        lastBoxHeight = boxH;

        graphics.fill(x, y, x + boxW, y + boxH, 0x9910141A);
        graphics.outline(x, y, boxW, boxH, previewMode ? 0xFFFFD700 : 0x88556677);

        int drawY = y + padding;
        for (String line : lines) {
            graphics.text(font, line, x + padding, drawY, 0xFFFFFFFF, true);
            drawY += lineHeight;
        }
    }
}
