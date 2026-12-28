// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.cubedstrike.bot.player.CsBotPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents fake {@link CsBotPlayer} instances from writing persistent playerdata/stats files
 * to disk.
 */
@Mixin(PlayerList.class)
public abstract class PlayerListBotMixin {

    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void cubedstrike$skipSavingBotPlayer(final ServerPlayer player, final CallbackInfo ci) {
        if (player instanceof CsBotPlayer) {
            ci.cancel();
        }
    }
}
