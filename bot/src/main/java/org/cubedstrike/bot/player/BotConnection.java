// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.player;

import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import org.jetbrains.annotations.Nullable;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * Dummy in-memory network connection for {@link CsBotPlayer}.
 * Drops all outbound packets with zero serialization overhead.
 */
public final class BotConnection extends Connection {
    private static final SocketAddress DUMMY_ADDRESS =
            InetSocketAddress.createUnresolved("127.0.0.1", 0);

    private volatile boolean open = true;

    public BotConnection() {
        super(PacketFlow.SERVERBOUND);
        new EmbeddedChannel().pipeline().addLast("packet_handler", this);
    }

    @Override
    public boolean isConnected() {
        return this.open;
    }

    @Override
    public boolean isConnecting() {
        return false;
    }

    @Override
    public SocketAddress getRemoteAddress() {
        return DUMMY_ADDRESS;
    }

    @Override
    public void send(final Packet<?> packet) {
        // No-op for server-side fake players.
    }

    @Override
    public void send(
            final Packet<?> packet,
            @Nullable final PacketSendListener sendListener
    ) {
        // No-op.
    }

    @Override
    public void send(
            final Packet<?> packet,
            @Nullable final PacketSendListener sendListener,
            final boolean flush
    ) {
        // No-op.
    }

    @Override
    public void tick() {
        // No network queue to flush.
    }

    @Override
    public void handleDisconnection() {
        this.open = false;
    }

    public void closeBotConnection() {
        this.open = false;
    }
}
