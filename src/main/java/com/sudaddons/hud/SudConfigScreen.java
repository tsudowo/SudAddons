package com.sudaddons.hud;

import com.sudaddons.config.SudConfig;
import com.sudaddons.kuudra.KuudraEtherwarpSolver;
import com.sudaddons.kuudra.KuudraTentacleTracker;
import com.sudaddons.rend.RendTracker;
import com.sudaddons.stats.DungeonStatsSettingsScreen;
import com.sudaddons.updater.ReleaseUpdateChecker;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

public class SudConfigScreen extends Screen {
    private static final int PANEL_WIDTH = 250;
    private static final int PANEL_HEIGHT = 362;
    private static final int ROW_HEIGHT = 22;
    private static final int ROW_GAP = 4;

    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;

    public SudConfigScreen() {
        super(Component.literal("SudAddons Settings"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(PANEL_WIDTH, Math.max(1, this.width - 16));
        panelHeight = Math.min(PANEL_HEIGHT, Math.max(1, this.height - 16));
        panelX = (this.width - panelWidth) / 2;
        panelY = (this.height - panelHeight) / 2;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, 0xB0151D2A);
        graphics.fill(panelX, panelY, panelX + 3, panelY + panelHeight,
                SudConfig.devDummyMode ? 0xDDB879F7 : 0xDDE5AD4B);
        graphics.text(this.font, "§6§lSUDADDONS", panelX + 13, panelY + 8, 0xFFFFFFFF, true);
        graphics.text(this.font, "§8REND TRACKER SETTINGS", panelX + 14, panelY + 20, 0xFFFFFFFF, true);
        String version = "v" + FabricLoader.getInstance().getModContainer("sudaddons")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
        graphics.text(this.font, version, panelX + panelWidth - this.font.width(version) - 13,
                panelY + 8, 0xFF9AA7B8);
        graphics.fill(panelX + 12, panelY + 34, panelX + panelWidth - 10, panelY + 35, 0x553B4758);

        drawToggleRow(graphics, mouseX, mouseY, 0, "REND HELPER", SudConfig.rendHelperEnabled);
        drawToggleRow(graphics, mouseX, mouseY, 1, "HUD OVERLAY", SudConfig.hudEnabled);
        drawToggleRow(graphics, mouseX, mouseY, 2, "DEV DUMMY MODE", SudConfig.devDummyMode);
        drawToggleRow(graphics, mouseX, mouseY, 3, "DEBUG CHAT", SudConfig.debugChat);
        drawToggleRow(graphics, mouseX, mouseY, 4, "AUTO UPDATE RELEASES",
                SudConfig.autoUpdateFromReleases);
        drawToggleRow(graphics, mouseX, mouseY, 5, "ETHERWARP PRE-LOOK",
                SudConfig.etherwarpPreLookEnabled);
        drawToggleRow(graphics, mouseX, mouseY, 6, "LAST BREATH TRACKER",
                SudConfig.lastBreathTrackerEnabled);
        drawToggleRow(graphics, mouseX, mouseY, 7, "HIDE LB AFTER BUILD",
                SudConfig.lbHideAfterBuild);
        drawActionRow(graphics, mouseX, mouseY, 8, "EDIT HUD POSITION / SIZE");
        drawActionRow(graphics, mouseX, mouseY, 9, "DUNGEON STATS SETTINGS");
        drawActionRow(graphics, mouseX, mouseY, 10, "DONE");
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() != 1) {
            return super.mouseClicked(event, doubleClick);
        }

        for (int row = 0; row < 11; row++) {
            if (!isInsideRow(event.x(), event.y(), row)) continue;
            switch (row) {
                case 0 -> {
                    SudConfig.rendHelperEnabled = !SudConfig.rendHelperEnabled;
                    if (SudConfig.rendHelperEnabled && SudConfig.devDummyMode) {
                        RendTracker.startSession("Dev Dummy Mode");
                    } else if (!SudConfig.rendHelperEnabled) {
                        RendTracker.stopSession();
                    }
                }
                case 1 -> SudConfig.hudEnabled = !SudConfig.hudEnabled;
                case 2 -> {
                    SudConfig.devDummyMode = !SudConfig.devDummyMode;
                    if (SudConfig.devDummyMode) {
                        RendTracker.startSession("Dev Dummy Mode");
                    } else {
                        RendTracker.stopSession();
                    }
                }
                case 3 -> SudConfig.debugChat = !SudConfig.debugChat;
                case 4 -> {
                    SudConfig.autoUpdateFromReleases = !SudConfig.autoUpdateFromReleases;
                    if (SudConfig.autoUpdateFromReleases) {
                        ReleaseUpdateChecker.checkForUpdates();
                    }
                }
                case 5 -> {
                    SudConfig.etherwarpPreLookEnabled = !SudConfig.etherwarpPreLookEnabled;
                    if (!SudConfig.etherwarpPreLookEnabled) {
                        KuudraTentacleTracker.reset();
                        KuudraEtherwarpSolver.reset();
                    }
                }
                case 6 -> {
                    SudConfig.lastBreathTrackerEnabled = !SudConfig.lastBreathTrackerEnabled;
                    if (!SudConfig.lastBreathTrackerEnabled) {
                        com.sudaddons.kuudra.LastBreathTracker.reset();
                    }
                }
                case 7 -> SudConfig.lbHideAfterBuild = !SudConfig.lbHideAfterBuild;
                case 8 -> Minecraft.getInstance().gui.setScreen(new HudEditScreen());
                case 9 -> Minecraft.getInstance().gui.setScreen(new DungeonStatsSettingsScreen(this));
                case 10 -> this.onClose();
                default -> throw new IllegalStateException("Unexpected settings row: " + row);
            }
            if (row < 8) SudConfig.save();
            return true;
        }

        return super.mouseClicked(event, doubleClick);
    }

    private void drawToggleRow(
            GuiGraphicsExtractor graphics,
            int mouseX,
            int mouseY,
            int row,
            String label,
            boolean enabled
    ) {
        int x = panelX + 12;
        int y = rowY(row);
        int width = panelWidth - 24;
        boolean hovered = isInsideRow(mouseX, mouseY, row);
        graphics.fill(x, y, x + width, y + ROW_HEIGHT, hovered ? 0x88354152 : 0x66212B38);
        graphics.text(this.font, label, x + 9, y + 7, 0xFFE2E8F0, true);

        int badgeWidth = 38;
        int badgeX = x + width - badgeWidth - 6;
        int badgeY = y + 4;
        graphics.fill(badgeX, badgeY, badgeX + badgeWidth, badgeY + 14,
                enabled ? 0x99276749 : 0x66475263);
        graphics.centeredText(this.font, enabled ? "ON" : "OFF",
                badgeX + badgeWidth / 2, badgeY + 3, enabled ? 0xFFB7F7D0 : 0xFFCBD5E1);
    }

    private void drawActionRow(
            GuiGraphicsExtractor graphics,
            int mouseX,
            int mouseY,
            int row,
            String label
    ) {
        int x = panelX + 12;
        int y = rowY(row);
        int width = panelWidth - 24;
        boolean hovered = isInsideRow(mouseX, mouseY, row);
        graphics.fill(x, y, x + width, y + ROW_HEIGHT,
                hovered ? 0x883A3444 : 0x662A2D3A);
        graphics.text(this.font, label, x + 9, y + 7,
                row == 8 ? 0xFFCBD5E1 : 0xFFE9D5FF, true);
    }

    private int rowY(int row) {
        return panelY + 42 + row * (ROW_HEIGHT + ROW_GAP);
    }

    private boolean isInsideRow(double mouseX, double mouseY, int row) {
        int x = panelX + 12;
        int y = rowY(row);
        return mouseX >= x && mouseX <= panelX + panelWidth - 12
                && mouseY >= y && mouseY <= y + ROW_HEIGHT;
    }
}
