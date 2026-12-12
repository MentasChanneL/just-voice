package dev.mentaschannel.justvoice.mixin;

import dev.mentaschannel.justvoice.JustVoiceClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * JustMC can replace the active ClientLevel while keeping the play connection
 * open. Close the previous voice session at the point where Minecraft changes
 * its level, before the new world is installed.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "setLevel", at = @At("HEAD"))
    private void justvoice$closeVoiceSessionOnWorldChange(
            ClientLevel newLevel,
            ReceivingLevelScreen.Reason reason,
            CallbackInfo callbackInfo
    ) {
        Minecraft client = (Minecraft) (Object) this;
        if (client.level != newLevel) {
            JustVoiceClient.closeVoiceSessionForWorldInstanceChange();
        }
    }
}
