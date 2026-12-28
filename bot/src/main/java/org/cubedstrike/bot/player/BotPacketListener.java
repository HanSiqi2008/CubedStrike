// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.player;

import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Dummy packet listener for {@link CsBotPlayer} that suppresses keep-alive timeout kicks
 * and outbound packet serialization while still driving {@code player.doTick()}.
 */
public final class BotPacketListener extends ServerGamePacketListenerImpl {
    private final Consumer<CsBotPlayer> onDisconnectCallback;

    public BotPacketListener(
            final MinecraftServer server,
            final Connection connection,
            final CsBotPlayer player,
            final CommonListenerCookie cookie,
            final Consumer<CsBotPlayer> onDisconnectCallback
    ) {
        super(server, connection, player, cookie);
        this.onDisconnectCallback = onDisconnectCallback;
    }

    @Override
    public void tick() {
        // Skip vanilla keep-alive timeout checks; still run player.doTick() for potion effects,
        // invulnerability ticks, item use timers, and block-break progress.
        if (this.player instanceof CsBotPlayer bot && !bot.isRemoved()) {
            bot.doTick();
        }
    }

    @Override
    public void send(final Packet<?> packet) {
        // No-op.
    }

    @Override
    public void send(
            final Packet<?> packet,
            @Nullable final PacketSendListener listener
    ) {
        // No-op.
    }

    @Override
    public void disconnect(final DisconnectionDetails details) {
        if (this.player instanceof CsBotPlayer bot) {
            this.onDisconnectCallback.accept(bot);
        }
    }

    @Override
    public void disconnect(final Component reason) {
        if (this.player instanceof CsBotPlayer bot) {
            this.onDisconnectCallback.accept(bot);
        }
    }
}
