// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

/**
 * One item in a team's initial equipment kit.
 */
public record KitItem(String gotItem, String component, int count, InventoryType inventoryType) {

    public KitItem {
        gotItem = requireItemId(gotItem);
        component = component == null ? "" : component;
        if (count <= 0) {
            throw new IllegalArgumentException("Kit item count must be greater than zero");
        }
        if (inventoryType == null) {
            throw new IllegalArgumentException("Kit item inventory-type is required");
        }
    }

    static String requireItemId(final String value) {
        if (value == null || value.isBlank() || !value.contains(":")) {
            throw new IllegalArgumentException(
                    "Item IDs must use the namespace:path format");
        }
        return value.trim();
    }
}
