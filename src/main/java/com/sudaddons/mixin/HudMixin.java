package com.sudaddons.mixin;

import com.sudaddons.cosmetics.CosmeticsManager;
import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Team;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Hud.class)
public abstract class HudMixin {
    @ModifyVariable(method = "setOverlayMessage", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Component sudaddons$applyOverlayCosmetics(Component message) {
        return CosmeticsManager.applyNameCosmetics(message, System.currentTimeMillis());
    }

    @ModifyVariable(method = "setTitle", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Component sudaddons$applyTitleCosmetics(Component title) {
        return CosmeticsManager.applyNameCosmetics(title, System.currentTimeMillis());
    }

    @ModifyVariable(method = "setSubtitle", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Component sudaddons$applySubtitleCosmetics(Component subtitle) {
        return CosmeticsManager.applyNameCosmetics(subtitle, System.currentTimeMillis());
    }

    @Redirect(
            method = "lambda$displayScoreboardSidebar$1",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/scores/PlayerTeam;formatNameForTeam("
                            + "Lnet/minecraft/world/scores/Team;"
                            + "Lnet/minecraft/network/chat/Component;)"
                            + "Lnet/minecraft/network/chat/MutableComponent;"
            )
    )
    private MutableComponent sudaddons$applyScoreboardCosmetics(Team team, Component name) {
        MutableComponent formatted = PlayerTeam.formatNameForTeam(team, name);
        Component updated = CosmeticsManager.applyNameCosmetics(formatted, System.currentTimeMillis());
        return updated instanceof MutableComponent mutable ? mutable : updated.copy();
    }
}
