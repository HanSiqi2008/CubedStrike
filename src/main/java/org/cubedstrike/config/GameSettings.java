// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

public record GameSettings(String serverAddress, String shopItem, int shoppingRange,
        boolean friendlyFire, double c4ExplodeRange, double c4DamageFalloffRange,
        double c4PlantRange) {

    public GameSettings {
        if (serverAddress == null || serverAddress.isBlank()) {
            throw new IllegalArgumentException("game.server-address is required");
        }
        shopItem = KitItem.requireItemId(shopItem);
        if (shoppingRange < 0) {
            throw new IllegalArgumentException("game.shopping-range cannot be negative");
        }
        if (c4ExplodeRange <= 0 || c4DamageFalloffRange < c4ExplodeRange
                || c4PlantRange <= 0) {
            throw new IllegalArgumentException("C4 ranges are invalid");
        }
    }
}
