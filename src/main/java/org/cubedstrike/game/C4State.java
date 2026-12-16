// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import org.spongepowered.api.ResourceKey;
import org.spongepowered.math.vector.Vector3i;

import java.util.UUID;

/**
 * A planted C4. The world key is part of the record: coordinates alone are not
 * unique across dimensions, so every comparison must also match the world.
 */
public record C4State(ResourceKey world, Vector3i blockPosition, UUID plantedBy) {
}
