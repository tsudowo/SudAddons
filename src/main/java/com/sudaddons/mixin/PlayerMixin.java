package com.sudaddons.mixin;

import com.sudaddons.cosmetics.CosmeticsManager;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Player.class)
public abstract class PlayerMixin {
    @Inject(method = "getDisplayName", at = @At("RETURN"), cancellable = true)
    private void sudaddons$applyPlayerDisplayNameCosmetics(CallbackInfoReturnable<Component> cir) {
        Player self = (Player) (Object) this;
        if (!self.level().isClientSide()) return;
        Component original = cir.getReturnValue();
        if (original == null) return;
        Component updated = CosmeticsManager.applyNameCosmeticsForPlayer(
                self.getUUID(),
                self.getGameProfile().name(),
                original,
                System.currentTimeMillis()
        );
        if (updated != original) {
            cir.setReturnValue(updated);
        }
    }
}
