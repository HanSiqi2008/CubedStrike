// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.weapon;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * Abstraction for operating weapons (TaCZ guns or vanilla fallback) without hard compile
 * dependencies on third-party gun mods.
 */
public interface WeaponAdapter {

    boolean isGun(ItemStack stack);

    void onEquipSlot(ServerPlayer bot, int slot);

    void setAiming(ServerPlayer bot, boolean aiming);

    boolean isAiming(ServerPlayer bot);

    /**
     * Attempts to fire the currently held gun. Returns {@code true} if a shot was requested.
     */
    boolean shoot(ServerPlayer bot, float pitch, float yaw);

    void reload(ServerPlayer bot);

    default boolean isReloading(final ServerPlayer bot) {
        return false;
    }

    /**
     * Returns remaining ammo in current magazine, or {@code -1} if unknown / not a gun.
     */
    int currentMagazineAmmo(ItemStack stack);
}
