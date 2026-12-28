// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

import java.util.Objects;
import java.util.UUID;

/**
 * Server-authoritative snapshot of a player participating in an arena.
 */
public record BotPlayerSnapshot(
        UUID uuid,
        String name,
        String team,
        boolean alive,
        boolean spectator,
        boolean connected,
        int money,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        boolean sneaking
) {
    public BotPlayerSnapshot {
        Objects.requireNonNull(uuid, "uuid");
        name = name == null ? uuid.toString() : name;
        team = team == null ? "NONE" : team;
    }

    public BotPosition position() {
        return new BotPosition(this.x, this.y, this.z);
    }
}
