// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.mixin;

import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import org.cubedstrike.bot.CubedStrikeBotMod;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class QuerySwingMixin {
    @Shadow public ServerPlayer player;

    // LeftClickEmpty is client-only. At RETURN the packet has passed the main-thread check.
    @Inject(method = "handleAnimate", at = @At("RETURN"))
    private void cubedstrike$querySwing(ServerboundSwingPacket packet, CallbackInfo ci) {
        if (packet.getHand() == InteractionHand.MAIN_HAND) {
            CubedStrikeBotMod.querySwing.accept(player);
        }
    }
}
