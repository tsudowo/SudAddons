package com.sudaddons.stats;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

public final class DungeonStatsSettingsScreen extends Screen {
    private static final int PANEL_WIDTH = 340;
    private static final int PANEL_HEIGHT = 320;
    private static final int ROW_HEIGHT = 22;
    private static final int ROW_STEP = 25;
    private static final String[] FLOORS = {"F7", "M4", "M5", "M6", "M7"};

    private final Screen parent;
    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;
    private EditBox apiKeyBox;

    public DungeonStatsSettingsScreen(Screen parent) {
        super(Component.literal("Dungeon Stats Settings"));
        this.parent = parent;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(PANEL_WIDTH, Math.max(1, width - 16));
        panelHeight = Math.min(PANEL_HEIGHT, Math.max(1, height - 16));
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;

        apiKeyBox = new EditBox(font, panelX + 12, panelY + 48, panelWidth - 24, 20,
                Component.literal("Hypixel API key"));
        apiKeyBox.setMaxLength(128);
        apiKeyBox.setValue(SudConfig.hypixelApiKey == null ? "" : SudConfig.hypixelApiKey);
        apiKeyBox.setHint(Component.literal("Hypixel API key"));
        addRenderableWidget(apiKeyBox);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, 0xB0151D2A);
        graphics.fill(panelX, panelY, panelX + 3, panelY + panelHeight, 0xDDE5AD4B);
        graphics.text(font, "§6§lDUNGEON STATS", panelX + 13, panelY + 8, 0xFFFFFFFF, true);
        graphics.text(font, "§8HYPIXEL API KEY", panelX + 13, panelY + 34, 0xFFFFFFFF, true);

        drawToggleRow(graphics, mouseX, mouseY, 0, "DEBUG MODE", SudConfig.statsDebugMode);
        drawToggleRow(graphics, mouseX, mouseY, 1, "STATS ON PARTY JOIN", SudConfig.statsOnPartyJoin);
        drawToggleRow(graphics, mouseX, mouseY, 2, "SEND STATS TO PARTY", SudConfig.sendStatsToParty);
        drawToggleRow(graphics, mouseX, mouseY, 3, "SHOW CATA LEVEL", SudConfig.showCataLevel);
        drawToggleRow(graphics, mouseX, mouseY, 4, "SHOW S+ PB", SudConfig.showSPlusPb);
        drawFloorRow(graphics, mouseX, mouseY);
        drawToggleRow(graphics, mouseX, mouseY, 6, "SHOW SECRETS", SudConfig.showSecrets);
        drawToggleRow(graphics, mouseX, mouseY, 7, "SHOW MAGICAL POWER", SudConfig.showMagicalPower);
        drawToggleRow(graphics, mouseX, mouseY, 8, "DONE", false);
        super.extractRenderState(graphics, mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) return true;
        if (event.button() != 1) return false;

        for (int row = 0; row <= 8; row++) {
            if (!isInsideRow(event.x(), event.y(), row)) continue;
            switch (row) {
                case 0 -> SudConfig.statsDebugMode = !SudConfig.statsDebugMode;
                case 1 -> SudConfig.statsOnPartyJoin = !SudConfig.statsOnPartyJoin;
                case 2 -> SudConfig.sendStatsToParty = !SudConfig.sendStatsToParty;
                case 3 -> SudConfig.showCataLevel = !SudConfig.showCataLevel;
                case 4 -> SudConfig.showSPlusPb = !SudConfig.showSPlusPb;
                case 5 -> advanceFloor();
                case 6 -> SudConfig.showSecrets = !SudConfig.showSecrets;
                case 7 -> SudConfig.showMagicalPower = !SudConfig.showMagicalPower;
                case 8 -> {
                    onClose();
                    return true;
                }
                default -> throw new IllegalStateException("Unexpected dungeon stats setting row: " + row);
            }
            saveSettings();
            return true;
        }
        return false;
    }

    @Override
    public void onClose() {
        saveSettings();
        Minecraft.getInstance().gui.setScreen(parent);
    }

    private void advanceFloor() {
        String selected = SudConfig.selectedDungeonFloor == null
                ? "M7"
                : SudConfig.selectedDungeonFloor.toUpperCase(java.util.Locale.ROOT);
        for (int index = 0; index < FLOORS.length; index++) {
            if (FLOORS[index].equals(selected)) {
                SudConfig.selectedDungeonFloor = FLOORS[(index + 1) % FLOORS.length];
                return;
            }
        }
        SudConfig.selectedDungeonFloor = "F7";
    }

    private void saveSettings() {
        if (apiKeyBox != null) SudConfig.hypixelApiKey = apiKeyBox.getValue().trim();
        SudConfig.save();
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
        graphics.text(font, label, x + 9, y + 7, 0xFFE2E8F0, true);
        int badgeWidth = 38;
        int badgeX = x + width - badgeWidth - 6;
        graphics.fill(badgeX, y + 4, badgeX + badgeWidth, y + 18,
                enabled ? 0x99276749 : 0x66475263);
        graphics.centeredText(font, row == 8 ? "OK" : enabled ? "ON" : "OFF",
                badgeX + badgeWidth / 2, y + 7, enabled ? 0xFFB7F7D0 : 0xFFCBD5E1);
    }

    private void drawFloorRow(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int x = panelX + 12;
        int y = rowY(5);
        int width = panelWidth - 24;
        graphics.fill(x, y, x + width, y + ROW_HEIGHT,
                isInsideRow(mouseX, mouseY, 5) ? 0x88354152 : 0x66212B38);
        graphics.text(font, "SELECTED FLOOR", x + 9, y + 7, 0xFFE2E8F0, true);
        graphics.centeredText(font, SudConfig.selectedDungeonFloor,
                x + width - 26, y + 7, 0xFFFFD580);
    }

    private int rowY(int row) {
        return panelY + 76 + row * ROW_STEP;
    }

    private boolean isInsideRow(double mouseX, double mouseY, int row) {
        int x = panelX + 12;
        int y = rowY(row);
        return mouseX >= x && mouseX <= panelX + panelWidth - 12
                && mouseY >= y && mouseY <= y + ROW_HEIGHT;
    }
}
