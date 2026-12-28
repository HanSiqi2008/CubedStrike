// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

import java.util.Objects;

/**
 * Describes a shop product available to a bot for purchase.
 */
public record ShopCatalogItem(
        String id,
        String displayName,
        String inventoryType,
        int price,
        String itemId,
        String detailId,
        boolean affordable
) {
    public ShopCatalogItem {
        Objects.requireNonNull(id, "id");
        displayName = displayName == null ? id : displayName;
        inventoryType = inventoryType == null ? "" : inventoryType;
        itemId = itemId == null ? "" : itemId;
        detailId = detailId == null ? "" : detailId;
    }
}
