// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.mixin;

import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.cubedstrike.bot.player.BotConnection;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Drops all outbound packets for {@link BotConnection} before NeoForge's
 * {@code NetworkRegistry.checkPacket} runs, so modded payloads (such as TaCZ gun-pack sync)
 * during {@code PlayerList#placeNewPlayer} never fail on fake bot connections.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class ServerCommonPacketListenerBotMixin {

    @Shadow
    @Final
    protected Connection connection;

    @Inject(
            method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void cubedstrike$dropBotOutboundPackets(
            final Packet<?> packet,
            @Nullable final PacketSendListener listener,
            final CallbackInfo ci
    ) {
        if (this.connection instanceof BotConnection) {
            ci.cancel();
        }
    }
}
