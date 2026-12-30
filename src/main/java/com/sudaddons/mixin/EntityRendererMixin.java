package com.sudaddons.mixin;

import com.sudaddons.cosmetics.CosmeticsManager;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin<T extends Entity, S extends EntityRenderState> {
    @Inject(
            method = "extractNameTags(Lnet/minecraft/world/entity/Entity;"
                    + "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;FDD)V",
            at = @At("TAIL")
    )
    private void sudaddons$applyEntityNameTagCosmetics(
            T entity,
            S state,
            float partialTick,
            double maxNameDist,
            double maxScoreDist,
            CallbackInfo ci
    ) {
        if (state.nameTag == null || entity instanceof Player) return;
        Component updated = CosmeticsManager.applyNameCosmetics(state.nameTag, System.currentTimeMillis());
        if (updated != state.nameTag) {
            state.nameTag = updated;
        }
    }
}
