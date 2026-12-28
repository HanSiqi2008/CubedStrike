// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

import java.util.List;
import java.util.Objects;

/**
 * Server-authoritative snapshot of an arena for bot navigation and tactical decisions.
 */
public record ArenaBotSnapshot(
        String arenaName,
        String worldKey,
        String status,
        String phase,
        int roundNumber,
        int ctScore,
        int tScore,
        int phaseRemainingSeconds,
        int shoppingRemainingSeconds,
        double c4PlantRadius,
        BotPosition lobby,
        List<BotPosition> ctSpawns,
        List<BotPosition> tSpawns,
        List<BotPosition> c4PlantZones,
        C4BotSnapshot c4,
        List<BotPlayerSnapshot> players
) {
    public ArenaBotSnapshot {
        Objects.requireNonNull(arenaName, "arenaName");
        worldKey = worldKey == null ? "" : worldKey;
        status = status == null ? "UNKNOWN" : status;
        phase = phase == null ? "LOBBY" : phase;
        ctSpawns = ctSpawns == null ? List.of() : List.copyOf(ctSpawns);
        tSpawns = tSpawns == null ? List.of() : List.copyOf(tSpawns);
        c4PlantZones = c4PlantZones == null ? List.of() : List.copyOf(c4PlantZones);
        c4 = c4 == null ? C4BotSnapshot.none() : c4;
        players = players == null ? List.of() : List.copyOf(players);
    }
}
