package dev.mentaschannel.justvoice.mixin;

import dev.mentaschannel.justvoice.JustVoiceClient;
import dev.mentaschannel.justvoice.client.render.PlayerSkinCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * /title actionbar uses a dedicated packet and bypasses Fabric's ordinary
 * ClientReceiveMessageEvents. Intercept it before vanilla renders the text.
 *
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
    @Inject(
            method = "setActionBarText",
            at = @At("HEAD"),
            cancellable = true
    )
    private void justvoice$consumeVoiceDirective(
            ClientboundSetActionBarTextPacket packet,
            CallbackInfo callbackInfo
    ) {
        if (JustVoiceClient.consumeActionBarDirective(packet.text())) {
            callbackInfo.cancel();
        }
    }
    @Inject(
            method = "handlePlayerInfoUpdate",
            at = @At("TAIL")
    )
    private void justvoice$cacheUpdatedPlayerSkins(
            ClientboundPlayerInfoUpdatePacket packet,
            CallbackInfo callbackInfo
    ) {
        PlayerSkinCache.capture(Minecraft.getInstance());
    }

    @Inject(
            method = "handlePlayerInfoRemove",
            at = @At("HEAD")
    )
    private void justvoice$cachePlayerSkinsBeforeRemoval(
            ClientboundPlayerInfoRemovePacket packet,
            CallbackInfo callbackInfo
    ) {
        PlayerSkinCache.capture(Minecraft.getInstance());
    }


    /**
     * JustMC can replace the active world instance with a same-dimension respawn
     * while keeping the Minecraft connection open. Close the previous voice
     * session before the new instance starts issuing its own invitation.
     */
    @Inject(
            method = "handleRespawn",
            at = @At("HEAD")
    )
    private void justvoice$closeVoiceSessionOnSameDimensionRespawn(
            ClientboundRespawnPacket packet,
            CallbackInfo callbackInfo
    ) {
        Minecraft client = Minecraft.getInstance();
        if (client.level != null
                && client.player != null
                && !client.player.isDeadOrDying()
                && client.level.dimension().equals(packet.commonPlayerSpawnInfo().dimension())) {
            JustVoiceClient.closeVoiceSessionForWorldInstanceChange();
        }
    }

}
