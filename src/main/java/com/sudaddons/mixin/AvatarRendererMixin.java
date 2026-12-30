package com.sudaddons.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.sudaddons.cosmetics.CosmeticRenderStateAccess;
import com.sudaddons.cosmetics.CosmeticsManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin {
    @Inject(
            method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;"
                    + "Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
            at = @At("TAIL")
    )
    private void sudaddons$applyNameCosmetics(
            Avatar entity,
            AvatarRenderState state,
            float partialTick,
            CallbackInfo ci
    ) {
        CosmeticRenderStateAccess cosmeticState = (CosmeticRenderStateAccess) state;
        cosmeticState.sudaddons$setCosmetic(null);
        Minecraft minecraft = Minecraft.getInstance();
        if (!(entity instanceof Player player)
                || minecraft == null
                || minecraft.player == null
                || minecraft.level == null
                || minecraft.getCameraEntity() == entity) {
            return;
        }

        CosmeticsManager.Cosmetic cosmetic = CosmeticsManager.get(player.getUUID());
        if (cosmetic == null) return;

        cosmeticState.sudaddons$setCosmetic(cosmetic);
        if (state.nameTag != null) {
            String name = cosmetic.nameOverride() == null
                    ? state.nameTag.getString()
                    : CosmeticsManager.stripLegacyCodes(cosmetic.nameOverride());
            state.nameTag = CosmeticsManager.buildName(name, cosmetic, System.currentTimeMillis());
        }
        if (cosmetic.heightScale() != 1.0 && state.nameTagAttachment != null) {
            double heightOffset = state.boundingBoxHeight * (cosmetic.heightScale() - 1.0);
            state.nameTagAttachment = state.nameTagAttachment.add(0.0, heightOffset, 0.0);
        }
    }

    @Inject(
            method = "scale(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;"
                    + "Lcom/mojang/blaze3d/vertex/PoseStack;)V",
            at = @At("TAIL")
    )
    private void sudaddons$scalePlayerVisually(
            AvatarRenderState state,
            PoseStack poseStack,
            CallbackInfo ci
    ) {
        CosmeticsManager.Cosmetic cosmetic =
                ((CosmeticRenderStateAccess) state).sudaddons$getCosmetic();
        if (cosmetic == null) return;
        float scale = (float) cosmetic.scale();
        poseStack.scale(scale, scale * (float) cosmetic.heightScale(), scale);
    }
}
