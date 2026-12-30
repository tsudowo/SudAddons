package com.sudaddons.mixin;

import com.sudaddons.cosmetics.CosmeticsManager;
import com.sudaddons.cosmetics.CosmeticRenderStateAccess;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(AvatarRenderState.class)
public abstract class AvatarRenderStateMixin implements CosmeticRenderStateAccess {
    @Unique
    private CosmeticsManager.Cosmetic sudaddons$cosmetic;

    @Override
    public CosmeticsManager.Cosmetic sudaddons$getCosmetic() {
        return sudaddons$cosmetic;
    }

    @Override
    public void sudaddons$setCosmetic(CosmeticsManager.Cosmetic cosmetic) {
        sudaddons$cosmetic = cosmetic;
    }
}
