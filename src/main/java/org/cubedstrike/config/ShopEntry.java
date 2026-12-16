// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

public record ShopEntry(String gotItem, String component, int count,
        InventoryType inventoryType, boolean inventoryReplace) {

    public ShopEntry {
        gotItem = KitItem.requireItemId(gotItem);
        component = component == null ? "" : component;
        if (count <= 0) {
            throw new IllegalArgumentException("Shop item count must be greater than zero");
        }
        if (inventoryType == null) {
            throw new IllegalArgumentException("Shop item inventory-type is required");
        }
        if (inventoryType == InventoryType.SHOP) {
            throw new IllegalArgumentException("Purchased equipment cannot use inventory-type shop");
        }
    }
}
