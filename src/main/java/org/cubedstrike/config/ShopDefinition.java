// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.config;

import java.nio.file.Path;
import java.util.List;

public record ShopDefinition(String fileName, String name, String lore, int cost,
        int menuSlot, String displayItem, String displayComponent,
        List<ShopEntry> items) {

    public ShopDefinition {
        if (fileName == null || fileName.isBlank()) {
            throw new IllegalArgumentException("Shop file name is required");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(fileName + ": info.name is required");
        }
        lore = lore == null ? "" : lore;
        if (cost < 0) {
            throw new IllegalArgumentException(fileName + ": info.cost cannot be negative");
        }
        if (menuSlot < 0 || menuSlot > 53) {
            throw new IllegalArgumentException(
                    fileName + ": info.menu-slot must be between 0 and 53");
        }
        displayItem = KitItem.requireItemId(displayItem);
        displayComponent = displayComponent == null ? "" : displayComponent;
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException(fileName + ": at least one [[item]] is required");
        }
        items = List.copyOf(items);
    }

    public static Path resolvePath(final Path shopDirectory, final String fileName) {
        return shopDirectory.resolve(fileName).normalize();
    }
}
