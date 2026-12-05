package com.autyism.printer.mixin.printer.mc;

import com.autyism.printer.utils.PacketCounter;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public abstract class MixinConnectionPacketCounter {
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"))
    private void litematica_printer$countOutbound(Packet<?> packet, CallbackInfo ci) {
        PacketCounter.onSend(packet);
    }
}
