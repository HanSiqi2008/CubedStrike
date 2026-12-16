// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The fixed Counter-Strike-style inventory layout used by CubedStrike.
 *
 * <p>Slot numbers follow the Minecraft player inventory: hotbar 0-8, main
 * inventory 9-35, armor 36-39, and offhand 40.</p>
 */
public enum InventoryType {
    MAIN("main", List.of(0)),
    SUB("sub", List.of(1)),
    KNIFE("knife", List.of(2)),
    THROWABLE("throwable", List.of(3, 4, 5, 6)),
    SPECIAL("special", List.of(7)),
    MAIN_AMMO("main-ammo", List.of(9, 10)),
    SUB_AMMO("sub-ammo", List.of(18, 19)),
    HELMET("helmet", List.of(39)),
    CHESTPLATE("chestplate", List.of(38)),
    LEGGINGS("leggings", List.of(37)),
    BOOTS("boots", List.of(36)),
    SUB_HAND("sub-hand", List.of(40)),
    SHOP("shop", List.of(8));

    private final String configName;
    private final List<Integer> primarySlots;

    InventoryType(final String configName, final List<Integer> primarySlots) {
        this.configName = configName;
        this.primarySlots = primarySlots;
    }

    public String configName() {
        return this.configName;
    }

    /**
     * Gets all inventory slots into which this type may be placed. Ammo types
     * intentionally have two slots and throwables have four.
     */
    public List<Integer> allowedSlots() {
        return this.primarySlots;
    }

    public int defaultSlot() {
        return this.primarySlots.get(0);
    }

    public static InventoryType parse(final String value) {
        if (value == null) {
            throw new IllegalArgumentException("inventory-type is required");
        }
        final String normalized = value.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(type -> type.configName.equals(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unknown inventory-type '" + value + "'"));
    }
}

