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

    default void onActivated() {
    }

    default void onDeactivated() {
    }
}
