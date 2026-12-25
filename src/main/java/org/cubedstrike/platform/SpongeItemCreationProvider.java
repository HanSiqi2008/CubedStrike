// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.platform;

import org.cubedstrike.api.item.ItemCreationProvider;
import org.cubedstrike.api.item.ItemCreationSpec;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.command.CommandResult;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.ItemStackSnapshot;
import org.spongepowered.api.item.inventory.Slot;
import org.spongepowered.plugin.PluginContainer;

import java.util.Optional;
import java.util.UUID;

/**
 * Default Sponge API implementation of {@link ItemCreationProvider} registered at
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry#IMPL_PRIORITY_BASE}.
 *
 * <p>Uses {@code /item replace} against the player's offhand staging slot so vanilla and
 * modded 1.21.1 component strings are parsed by the server. Superseded automatically when
 * a higher-priority platform provider (such as NeoForge's direct {@code ItemParser}
 * implementation at {@code IMPL_PRIORITY_GAMEPLATFORM}) is registered.</p>
 */
public final class SpongeItemCreationProvider implements ItemCreationProvider {
    public static final String ID = "sponge";
    private static final String STAGING_SLOT = "weapon.offhand";
    private static final int OFFHAND_SLOT_INDEX = 40;

    private final PluginContainer plugin;

    public SpongeItemCreationProvider(final PluginContainer plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Optional<Object> createNativeItemStack(
            final UUID contextPlayerId,
            final ItemCreationSpec spec
    ) {
        if (contextPlayerId == null) {
            return Optional.empty();
        }
        final ServerPlayer player = Sponge.server().player(contextPlayerId).orElse(null);
        if (player == null) {
            return Optional.empty();
        }
        final Optional<Slot> staging = player.inventory().slot(OFFHAND_SLOT_INDEX);
        if (staging.isEmpty()) {
            return Optional.empty();
        }
        final ItemStackSnapshot before = staging.get().peek().asImmutable();
        try {
            if (!this.replaceStagingSlot(player, spec)) {
                return Optional.empty();
            }
            final ItemStack generated = staging.get().peek().copy();
            if (generated.isEmpty()) {
                return Optional.empty();
            }
            generated.setQuantity(Math.min(spec.count(), generated.maxStackQuantity()));
            return Optional.of(generated);
        } finally {
            if (before.isEmpty()) {
                player.inventory().set(OFFHAND_SLOT_INDEX, ItemStack.empty());
            } else {
                player.inventory().set(OFFHAND_SLOT_INDEX, before);
            }
        }
    }

    private boolean replaceStagingSlot(final ServerPlayer player, final ItemCreationSpec spec) {
        final String itemSpec = spec.fullSpec();
        final String command = "item replace entity " + player.name() + " " + STAGING_SLOT
                + " with " + itemSpec + " " + spec.count();
        try {
            final CommandResult result = Sponge.server().commandManager()
                    .process(Sponge.systemSubject(), Sponge.systemSubject(), command);
            return result.isSuccess();
        } catch (final Exception error) {
            this.plugin.logger().error("Could not create item '{}' for {}: {}",
                    itemSpec, player.name(), error.getMessage());
            return false;
        }
    }
}
