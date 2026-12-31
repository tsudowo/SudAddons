package com.sudaddons.mixin;

import com.sudaddons.rend.RendTracker;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
    @Inject(method = "handleSoundEvent", at = @At("TAIL"))
    private void sudaddons$onSoundEvent(ClientboundSoundPacket packet, CallbackInfo ci) {
        RendTracker.onSoundPacket(packet);
    }

    @Inject(method = "handleParticleEvent", at = @At("TAIL"))
    private void sudaddons$onParticleEvent(ClientboundLevelParticlesPacket packet, CallbackInfo ci) {
        RendTracker.onParticlePacket(packet);
    }
}
