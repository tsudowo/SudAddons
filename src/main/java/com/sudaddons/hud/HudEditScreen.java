package com.sudaddons.hud;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

public class HudEditScreen extends Screen {
    private boolean dragging = false;
    private double dragOffsetX = 0.0;
    private double dragOffsetY = 0.0;

    public HudEditScreen() {
        super(Component.literal("SudAddons HUD Editor"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        boolean selected = dragging || isOverHud(mouseX, mouseY);
        SudHudRenderer.renderOverlay(graphics, true, selected);

        String hint = dragging
                ? "X: " + SudConfig.hudX + "  Y: " + SudConfig.hudY + "  Scale: "
                        + Math.round(SudHudRenderer.getRenderedScale() * 100) + "%"
                : "Drag to move | Scroll over HUD to resize | ESC to exit";
        graphics.centeredText(this.font, hint, this.width / 2, 16, 0xFFE2E8F0);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 1) {
            double mx = event.x();
            double my = event.y();
            int bx = SudConfig.hudX;
            int by = SudConfig.hudY;
            int bw = SudHudRenderer.lastBoxWidth;
            int bh = SudHudRenderer.lastBoxHeight;
            if (mx >= bx && mx <= bx + bw && my >= by && my <= by + bh) {
                dragging = true;
                dragOffsetX = mx - bx;
                dragOffsetY = my - by;
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (dragging && event.button() == 1) {
            SudConfig.hudX = (int) Math.round(event.x() - dragOffsetX);
            SudConfig.hudY = (int) Math.round(event.y() - dragOffsetY);
            SudHudRenderer.clampPosition(this.width, this.height);
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (dragging && event.button() == 1) {
            dragging = false;
            SudConfig.save();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (verticalAmount != 0.0 && isOverHud(mouseX, mouseY)) {
            double direction = Math.signum(verticalAmount);
            double scale = Math.round((SudHudRenderer.getRenderedScale() + direction * 0.1) * 10.0) / 10.0;
            SudConfig.hudScale = SudConfig.clampHudScale(scale);
            SudHudRenderer.updateScaledBounds(this.width, this.height);
            SudHudRenderer.clampPosition(this.width, this.height);
            SudConfig.save();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    private boolean isOverHud(double mouseX, double mouseY) {
        return mouseX >= SudConfig.hudX
                && mouseX <= SudConfig.hudX + SudHudRenderer.lastBoxWidth
                && mouseY >= SudConfig.hudY
                && mouseY <= SudConfig.hudY + SudHudRenderer.lastBoxHeight;
    }

    @Override
    public void onClose() {
        SudConfig.save();
        super.onClose();
    }
}
