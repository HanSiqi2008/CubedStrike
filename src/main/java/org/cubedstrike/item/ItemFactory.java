// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.item;

import net.kyori.adventure.text.Component;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.command.CommandResult;
import org.spongepowered.api.data.DataRegistration;
import org.spongepowered.api.data.Key;
import org.spongepowered.api.data.value.Value;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.lifecycle.RegisterDataEvent;
import org.spongepowered.api.item.ItemType;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.ItemStackSnapshot;
import org.spongepowered.api.registry.RegistryTypes;
import org.spongepowered.plugin.PluginContainer;

import java.util.List;
import java.util.Optional;

/**
 * Creates configured items through the server item command so that vanilla and
 * modded component data is interpreted by the same parser used by /give.
 */
public final class ItemFactory {
    private static final String STAGING_SLOT = "weapon.offhand";

    private final PluginContainer plugin;
    private Key<Value<String>> markerKey;

    public ItemFactory(final PluginContainer plugin) {
        this.plugin = plugin;
    }

    public void registerData(final RegisterDataEvent event) {
        this.markerKey = Key.from(this.plugin, "item_marker", String.class);
        event.register(DataRegistration.of(this.markerKey, ItemStack.class));
    }

    public Optional<ItemType> itemType(final String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return Optional.empty();
        }
        try {
            return Sponge.game().registry(RegistryTypes.ITEM_TYPE)
                    .findValue(ResourceKey.resolve(itemId.trim()));
        } catch (final IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public int maxStackSize(final String itemId) {
        return this.itemType(itemId)
                .map(type -> ItemStack.of(type, 1).maxStackQuantity())
                .orElse(1);
    }

    /**
     * Generates a stack without changing the player's persistent inventory.
     */
    public Optional<ItemStack> create(final ServerPlayer player, final String itemId,
            final String component, final int count, final ItemMarker marker) {
        if (count <= 0) {
            return Optional.empty();
        }
        if (this.itemType(itemId).isEmpty()) {
            return Optional.empty();
        }
        final Optional<org.spongepowered.api.item.inventory.Slot> staging =
                player.inventory().slot(40);
        if (staging.isEmpty()) {
            return Optional.empty();
        }
        final ItemStackSnapshot before = staging.get().peek().asImmutable();
        try {
            if (!this.setSlot(player, STAGING_SLOT, itemId, component, count)) {
                return Optional.empty();
            }
            final ItemStack generated = staging.get().peek().copy();
            if (generated.isEmpty()) {
                return Optional.empty();
            }
            if (marker != null) {
                if (this.markerKey == null
                        || !generated.offer(this.markerKey, marker.createTag()).isSuccessful()) {
                    return Optional.empty();
                }
            }
            generated.setQuantity(Math.min(count, generated.maxStackQuantity()));
            return Optional.of(generated);
        } finally {
            if (before.isEmpty()) {
                player.inventory().set(40, ItemStack.empty());
            } else {
                player.inventory().set(40, before);
            }
        }
    }

    public Optional<ItemMarker> marker(final ItemStack stack) {
        if (this.markerKey == null) {
            return Optional.empty();
        }
        return stack.get(this.markerKey).flatMap(ItemMarker::parse);
    }

    public boolean setSlot(final ServerPlayer player, final String slot,
            final String itemId, final String component, final int count) {
        final String itemSpec = itemId.trim() + (component == null ? "" : component.trim());
        final String command = "item replace entity " + player.name() + " " + slot
                + " with " + itemSpec + " " + count;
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

    public boolean setSlot(final ServerPlayer player, final int slot,
            final ItemStack stack) {
        return player.inventory().set(slot, stack).type()
                == org.spongepowered.api.item.inventory.transaction.InventoryTransactionResult.Type.SUCCESS;
    }

    public void setDisplayMetadata(final ItemStack stack, final String name,
            final String lore) {
        if (!stack.isEmpty()) {
            stack.offer(org.spongepowered.api.data.Keys.CUSTOM_NAME,
                    Component.text(name));
            if (lore != null && !lore.isBlank()) {
                stack.offer(org.spongepowered.api.data.Keys.LORE,
                        List.of(Component.text(lore)));
            }
        }
    }
}
