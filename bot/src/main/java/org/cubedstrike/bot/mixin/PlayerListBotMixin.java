// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.mixin;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import org.cubedstrike.bot.player.CsBotPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents fake {@link CsBotPlayer} instances from writing persistent playerdata/stats files
 * to disk and preserves the {@link CsBotPlayer} subclass across vanilla {@link PlayerList#respawn}.
 */
@Mixin(PlayerList.class)
public abstract class PlayerListBotMixin {

    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void cubedstrike$skipSavingBotPlayer(final ServerPlayer player, final CallbackInfo ci) {
        if (player instanceof CsBotPlayer) {
            ci.cancel();
        }
    }

    @Redirect(
            method = "respawn",
            at = @At(
                    value = "NEW",
                    target = "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/server/level/ServerLevel;Lcom/mojang/authlib/GameProfile;Lnet/minecraft/server/level/ClientInformation;)Lnet/minecraft/server/level/ServerPlayer;"
            )
    )
    private ServerPlayer cubedstrike$preserveBotPlayerOnRespawn(
            final MinecraftServer server,
            final ServerLevel level,
            final GameProfile profile,
            final ClientInformation clientInfo,
            final ServerPlayer oldPlayer,
            final boolean keepInventory,
            final Entity.RemovalReason removalReason
    ) {
        if (oldPlayer instanceof CsBotPlayer) {
            return new CsBotPlayer(server, level, profile);
        }
        return new ServerPlayer(server, level, profile, clientInfo);
    }
}
