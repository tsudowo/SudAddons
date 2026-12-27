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
        SudHudRenderer.renderOverlay(graphics, true);

        String hint = "Drag the SudAddons box to reposition. Press ESC to save.";
        int textW = this.font.width(hint);
        graphics.text(this.font, hint, (this.width - textW) / 2, 16, 0xFFFFFFFF, true);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0) {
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
        if (dragging) {
            int maxX = Math.max(0, this.width - SudHudRenderer.lastBoxWidth);
            int maxY = Math.max(0, this.height - SudHudRenderer.lastBoxHeight);
            SudConfig.hudX = (int) Math.max(0, Math.min(maxX, Math.round(event.x() - dragOffsetX)));
            SudConfig.hudY = (int) Math.max(0, Math.min(maxY, Math.round(event.y() - dragOffsetY)));
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (dragging) {
            dragging = false;
            SudConfig.save();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public void onClose() {
        SudConfig.save();
        super.onClose();
    }
}
