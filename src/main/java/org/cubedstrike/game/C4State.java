package org.cubedstrike.game;

import org.spongepowered.math.vector.Vector3i;

import java.util.UUID;

public record C4State(Vector3i blockPosition, UUID plantedBy) {
}
