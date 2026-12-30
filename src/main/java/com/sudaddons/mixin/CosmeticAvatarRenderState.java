package com.sudaddons.mixin;

import com.sudaddons.cosmetics.CosmeticsManager;

public interface CosmeticAvatarRenderState {
    CosmeticsManager.Cosmetic sudaddons$getCosmetic();

    void sudaddons$setCosmetic(CosmeticsManager.Cosmetic cosmetic);
}
