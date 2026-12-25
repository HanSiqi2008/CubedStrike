// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.item;

import org.cubedstrike.config.InventoryType;

import java.util.Optional;
public enum ItemMarker {
    SHOP(true, InventoryType.SHOP),
    TEAM_SELECTOR(true, InventoryType.SHOP),
    C4(true, InventoryType.SPECIAL),
    DEFUSER(true, InventoryType.SPECIAL),
    MAIN(false, InventoryType.MAIN),
    SUB(false, InventoryType.SUB),
    KNIFE(false, InventoryType.KNIFE),
    THROWABLE(false, InventoryType.THROWABLE),
    SPECIAL(false, InventoryType.SPECIAL),
    MAIN_AMMO(false, InventoryType.MAIN_AMMO),
    SUB_AMMO(false, InventoryType.SUB_AMMO),
    HELMET(false, InventoryType.HELMET),
    CHESTPLATE(false, InventoryType.CHESTPLATE),
    LEGGINGS(false, InventoryType.LEGGINGS),
    BOOTS(false, InventoryType.BOOTS),
    SUB_HAND(false, InventoryType.SUB_HAND);

    private final boolean unique;
    private final InventoryType inventoryType;

    ItemMarker(final boolean unique, final InventoryType inventoryType) {
        this.unique = unique;
        this.inventoryType = inventoryType;
    }

    public String createTag() {
        return "cubedstrike:" + this.name();
    }

    public Optional<InventoryType> inventoryType() {
        return Optional.of(this.inventoryType);
    }

    public static ItemMarker forInventoryType(final InventoryType type) {
        return switch (type) {
            case SHOP -> SHOP;
            case SPECIAL -> SPECIAL;
            case MAIN -> MAIN;
            case SUB -> SUB;
            case KNIFE -> KNIFE;
            case THROWABLE -> THROWABLE;
            case MAIN_AMMO -> MAIN_AMMO;
            case SUB_AMMO -> SUB_AMMO;
            case HELMET -> HELMET;
            case CHESTPLATE -> CHESTPLATE;
            case LEGGINGS -> LEGGINGS;
            case BOOTS -> BOOTS;
            case SUB_HAND -> SUB_HAND;
        };
    }

    public static Optional<ItemMarker> parse(final String value) {
        if (value == null) {
            return Optional.empty();
        }
        final String trimmed = value.trim();
        final String type = trimmed.startsWith("cubedstrike:")
                ? trimmed.substring("cubedstrike:".length())
                : trimmed.substring(0, trimmed.indexOf(':') < 0
                        ? trimmed.length() : trimmed.indexOf(':'));
        try {
            return Optional.of(ItemMarker.valueOf(type));
        } catch (final IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }
}
