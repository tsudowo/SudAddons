package com.sudaddons.hud;

import com.sudaddons.config.SudConfig;
import com.sudaddons.kuudra.LastBreathTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

public class HudEditScreen extends Screen {
    private enum DragTarget {
        NONE,
        REND,
        LAST_BREATH
    }

    private DragTarget dragging = DragTarget.NONE;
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
        boolean rendSelected = dragging == DragTarget.REND
                || (dragging == DragTarget.NONE && isOverRendHud(mouseX, mouseY) && !isOverLbHud(mouseX, mouseY));
        boolean lbSelected = dragging == DragTarget.LAST_BREATH
                || (dragging == DragTarget.NONE && isOverLbHud(mouseX, mouseY));

        SudHudRenderer.renderOverlay(graphics, true, rendSelected);
        LastBreathTracker.renderOverlay(graphics, true, lbSelected);

        String hint = switch (dragging) {
            case REND -> "Rend — X: " + SudConfig.hudX + "  Y: " + SudConfig.hudY + "  Scale: "
                    + Math.round(SudHudRenderer.getRenderedScale() * 100) + "%";
            case LAST_BREATH -> "Last Breath — X: " + SudConfig.lbHudX + "  Y: " + SudConfig.lbHudY + "  Scale: "
                    + Math.round(LastBreathTracker.getRenderedScale() * 100) + "%";
            case NONE -> "Drag to move | Scroll over HUD to resize | ESC to exit";
        };
        graphics.centeredText(this.font, hint, this.width / 2, 16, 0xFFE2E8F0);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 1) {
            double mx = event.x();
            double my = event.y();
            if (isOverLbHud(mx, my)) {
                dragging = DragTarget.LAST_BREATH;
                dragOffsetX = mx - SudConfig.lbHudX;
                dragOffsetY = my - SudConfig.lbHudY;
                return true;
            }
            if (isOverRendHud(mx, my)) {
                dragging = DragTarget.REND;
                dragOffsetX = mx - SudConfig.hudX;
                dragOffsetY = my - SudConfig.hudY;
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (dragging != DragTarget.NONE && event.button() == 1) {
            if (dragging == DragTarget.LAST_BREATH) {
                SudConfig.lbHudX = (int) Math.round(event.x() - dragOffsetX);
                SudConfig.lbHudY = (int) Math.round(event.y() - dragOffsetY);
                LastBreathTracker.clampPosition(this.width, this.height);
            } else {
                SudConfig.hudX = (int) Math.round(event.x() - dragOffsetX);
                SudConfig.hudY = (int) Math.round(event.y() - dragOffsetY);
                SudHudRenderer.clampPosition(this.width, this.height);
            }
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (dragging != DragTarget.NONE && event.button() == 1) {
            dragging = DragTarget.NONE;
            SudConfig.save();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (verticalAmount != 0.0) {
            double direction = Math.signum(verticalAmount);
            if (isOverLbHud(mouseX, mouseY)) {
                double scale = Math.round((LastBreathTracker.getRenderedScale() + direction * 0.1) * 10.0) / 10.0;
                SudConfig.lbHudScale = SudConfig.clampHudScale(scale);
                LastBreathTracker.updateScaledBounds(this.width, this.height);
                LastBreathTracker.clampPosition(this.width, this.height);
                SudConfig.save();
                return true;
            }
            if (isOverRendHud(mouseX, mouseY)) {
                double scale = Math.round((SudHudRenderer.getRenderedScale() + direction * 0.1) * 10.0) / 10.0;
                SudConfig.hudScale = SudConfig.clampHudScale(scale);
                SudHudRenderer.updateScaledBounds(this.width, this.height);
                SudHudRenderer.clampPosition(this.width, this.height);
                SudConfig.save();
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    private boolean isOverRendHud(double mouseX, double mouseY) {
        return mouseX >= SudConfig.hudX
                && mouseX <= SudConfig.hudX + SudHudRenderer.lastBoxWidth
                && mouseY >= SudConfig.hudY
                && mouseY <= SudConfig.hudY + SudHudRenderer.lastBoxHeight;
    }

    private boolean isOverLbHud(double mouseX, double mouseY) {
        return mouseX >= SudConfig.lbHudX
                && mouseX <= SudConfig.lbHudX + LastBreathTracker.lastBoxWidth
                && mouseY >= SudConfig.lbHudY
                && mouseY <= SudConfig.lbHudY + LastBreathTracker.lastBoxHeight;
    }

    @Override
    public void onClose() {
        SudConfig.save();
        super.onClose();
    }
}
