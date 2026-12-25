// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.item;

import java.util.Objects;

/**
 * Platform-agnostic item creation specification matching vanilla/modded item syntax
 * (e.g. {@code itemId = "tacz:modern_kinetic_gun"}, {@code componentSpec = "[minecraft:custom_data={...}]"}).
 */
public record ItemCreationSpec(
        String itemId,
        String componentSpec,
        int count
) {
    public ItemCreationSpec {
        Objects.requireNonNull(itemId, "itemId");
        itemId = itemId.trim();
        if (itemId.isEmpty()) {
            throw new IllegalArgumentException("itemId must not be blank");
        }
        componentSpec = componentSpec == null ? "" : componentSpec.trim();
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
    }

    public String fullSpec() {
        return this.itemId + this.componentSpec;
    }
}
