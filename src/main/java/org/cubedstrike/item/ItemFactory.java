// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.item;

import net.kyori.adventure.text.Component;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.item.ItemCreationSpec;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.data.DataRegistration;
import org.spongepowered.api.data.Key;
import org.spongepowered.api.data.value.Value;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.lifecycle.RegisterDataEvent;
import org.spongepowered.api.item.ItemType;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.item.inventory.equipment.EquipmentType;
import org.spongepowered.api.item.inventory.equipment.EquipmentTypes;
import org.spongepowered.api.item.inventory.transaction.InventoryTransactionResult;
import org.spongepowered.api.registry.RegistryTypes;
import org.spongepowered.plugin.PluginContainer;

import java.util.List;
import java.util.Optional;

/**
 * Creates configured items via the active {@link org.cubedstrike.api.item.ItemCreationProvider}
 * in {@link PlatformSpecializedRegistry} (NeoForge direct {@code ItemParser} when available,
 * or the default Sponge staging fallback) and attaches CubedStrike persistent markers.
 */
public final class ItemFactory {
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
        final ItemCreationSpec spec = new ItemCreationSpec(itemId, component, count);
        final Optional<Object> created = PlatformSpecializedRegistry.createNativeItemStack(
                player == null ? null : player.uniqueId(), spec);
        if (created.isEmpty() || !(created.get() instanceof ItemStack rawStack)) {
            return Optional.empty();
        }
        final ItemStack generated = rawStack.copy();
        if (generated.isEmpty()) {
            return Optional.empty();
        }
        if (marker != null) {
            if (this.markerKey == null
                    || !generated.offer(this.markerKey, marker.createTag()).isSuccessful()) {
                return Optional.empty();
            }
        }
        final int platformMax = PlatformSpecializedRegistry.maxStackSize(generated);
        final int maxStack = Math.max(1,
                platformMax > 0 ? platformMax : generated.maxStackQuantity());
        generated.setQuantity(Math.min(count, maxStack));
        return Optional.of(generated);
    }

    public Optional<ItemMarker> marker(final ItemStack stack) {
        if (this.markerKey == null) {
            return Optional.empty();
        }
        return stack.get(this.markerKey).flatMap(ItemMarker::parse);
    }

    public boolean setSlot(final ServerPlayer player, final int slot,
            final ItemStack stack) {
        final EquipmentType equipmentType = equipmentTypeForSlot(slot);
        final boolean success;
        if (equipmentType != null) {
            success = player.equip(equipmentType, stack);
            if (success) {
                PlatformSpecializedRegistry.syncPlayerInventory(player.uniqueId());
            }
            return success;
        }
        return player.inventory().set(slot, stack).type()
                == InventoryTransactionResult.Type.SUCCESS;
    }

    private static EquipmentType equipmentTypeForSlot(final int slot) {
        return switch (slot) {
            case 36 -> EquipmentTypes.FEET.get();
            case 37 -> EquipmentTypes.LEGS.get();
            case 38 -> EquipmentTypes.CHEST.get();
            case 39 -> EquipmentTypes.HEAD.get();
            case 40 -> EquipmentTypes.OFFHAND.get();
            default -> null;
        };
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
