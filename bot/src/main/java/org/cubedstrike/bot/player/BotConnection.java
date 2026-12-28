// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.player;

import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import org.jetbrains.annotations.Nullable;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * Dummy in-memory network connection for {@link CsBotPlayer}.
 * Passes itself into {@link EmbeddedChannel} so {@code Connection.channel} is always non-null,
 * while suppressing all outbound packet serialization and pipeline reconfigurations.
 */
public final class BotConnection extends Connection {
    private static final SocketAddress DUMMY_ADDRESS =
            InetSocketAddress.createUnresolved("127.0.0.1", 0);

    private final EmbeddedChannel embeddedChannel;
    private volatile boolean open = true;

    public BotConnection() {
        super(PacketFlow.SERVERBOUND);
        // Passing `this` to EmbeddedChannel triggers channelActive() immediately,
        // initializing the private `Connection.channel` field.
        this.embeddedChannel = new EmbeddedChannel(this);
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
    public <T extends PacketListener> void setupInboundProtocol(
            final ProtocolInfo<T> protocolInfo,
            final T packetInfo
    ) {
        // No-op: fake player does not receive client network packets.
    }

    @Override
    public void setupOutboundProtocol(final ProtocolInfo<?> protocolInfo) {
        // No-op: fake player drops all outbound packets.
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
    public void flushChannel() {
        // No-op.
    }

    @Override
    public void setReadOnly() {
        // No-op.
    }

    @Override
    public void tick() {
        // No network queue to flush.
    }

    @Override
    public void disconnect(final Component message) {
        this.open = false;
    }

    @Override
    public void disconnect(final DisconnectionDetails details) {
        this.open = false;
    }

    @Override
    public void handleDisconnection() {
        this.open = false;
    }

    public void closeBotConnection() {
        this.open = false;
        try {
            this.embeddedChannel.finishAndReleaseAll();
        } catch (final Throwable ignored) {
        }
    }
}
