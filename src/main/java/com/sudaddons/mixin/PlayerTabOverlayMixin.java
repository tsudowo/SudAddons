package com.sudaddons.mixin;

import com.mojang.authlib.GameProfile;
import com.sudaddons.cosmetics.CosmeticsManager;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
    @Inject(method = "getNameForDisplay", at = @At("RETURN"), cancellable = true)
    private void sudaddons$applyTabCosmetics(PlayerInfo info, CallbackInfoReturnable<Component> cir) {
        Component original = cir.getReturnValue();
        if (info == null || original == null) return;
        GameProfile profile = info.getProfile();
        Component updated = CosmeticsManager.applyNameCosmeticsForPlayer(
                profile.id(),
                profile.name(),
                original,
                System.currentTimeMillis()
        );
        if (updated != original) {
            cir.setReturnValue(updated);
        }
    }
}
