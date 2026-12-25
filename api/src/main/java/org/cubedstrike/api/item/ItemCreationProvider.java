// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.item;

import java.util.Optional;
import java.util.UUID;

/**
 * Platform-level item creation provider capable of parsing vanilla/modded 1.21+ item
 * component syntax into a native {@code ItemStack} instance.
 *
 * <p>On SpongeNeo, {@code net.minecraft.world.item.ItemStack} implements Sponge's
 * {@code org.spongepowered.api.item.inventory.ItemStack} via mixin, so returning the
 * native stack avoids any command execution or player offhand staging.</p>
 */
public interface ItemCreationProvider {
    /**
     * Stable unique identifier for this provider (e.g. {@code "sponge"}, {@code "neoforge"}).
     */
    String id();

    /**
     * Creates a native {@code ItemStack} for the given specification.
     *
     * @param contextPlayerId optional player UUID (needed only by fallback implementations
     *                        that stage via commands; platform implementations like NeoForge
     *                        may ignore it and parse directly via {@code ItemParser})
     * @param spec            item id, component string, and requested stack count
     * @return native item stack object, or {@link Optional#empty()} if creation failed
     */
    Optional<Object> createNativeItemStack(UUID contextPlayerId, ItemCreationSpec spec);

    /**
     * Returns the effective max stack size of a native {@code ItemStack} (honoring
     * 1.21+ {@code minecraft:max_stack_size} data components), or {@code -1} if unsupported.
     */
    default int maxStackSize(final Object nativeItemStack) {
        return -1;
    }

    /**
     * Extracts a modded sub-identifier (such as TaCZ {@code GunId}/{@code AmmoId} or
     * LRTactical {@code MeleeWeaponId}/{@code ThrowableId}) from a native {@code ItemStack}'s
     * {@code minecraft:custom_data} component, if present.
     */
    default Optional<String> itemDetailId(final Object nativeItemStack) {
        return Optional.empty();
    }

    /**
     * Forces an immediate client sync of the player's own inventory menu (including armor
     * slots 36-39 and offhand slot 40) even while another container menu (such as the shop
     * chest GUI) is currently open.
     */
    default void syncPlayerInventory(final UUID playerId) {
    }

    default void onActivated() {
    }

    default void onDeactivated() {
    }
}
