// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot;

import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.bot.ai.TeamBlackboard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class HumanSignalsTest {
    private final UUID id = UUID.randomUUID();
    private final String name = id.toString();
    private final HumanSignals signals = new HumanSignals();

    private ArenaBotSnapshot arena(int round, boolean alive, boolean connected) {
        final var mate = new BotPlayerSnapshot(id, "PlayerA", "T", alive, !alive, connected,
                0, alive ? 5 : 99, 0, 0, 0, 0, false);
        return new ArenaBotSnapshot(name, "", "", "LIVE", round, 0, 0, 0, 0, 0,
                null, null, null, null, null, List.of(mate));
    }

    @AfterEach
    void clear() {
        TeamBlackboard.clearTeamForNewRound(name, "T");
    }

    @Test
    void deathUsesLastLivingPositionOnceEvenAfterRespawn() {
        signals.scan(arena(1, true, true), 0, p -> false, p -> true);
        signals.scan(arena(1, false, true), 1, p -> false, p -> false);
        final var call = TeamBlackboard.tradeCall(name, "T");
        assertTrue(call.allyDied());
        assertEquals(5, call.allyPos().x());
        signals.scan(arena(1, false, true), 2, p -> false, p -> true);
        assertSame(call, TeamBlackboard.tradeCall(name, "T"));
    }

    @Test
    void ignoresDisconnectsBotsAndRoundChanges() {
        signals.scan(arena(1, true, true), 0, p -> true, p -> false);
        signals.scan(arena(1, true, true), 1, p -> false, p -> true);
        signals.scan(arena(1, false, false), 2, p -> false, p -> true);
        signals.scan(arena(1, true, true), 3, p -> false, p -> true);
        signals.scan(arena(2, false, true), 4, p -> false, p -> true);
        assertNull(TeamBlackboard.tradeCall(name, "T"));
    }

    @Test
    void repeatedDamageIsThrottled() {
        signals.scan(arena(1, true, true), 1, p -> true, p -> true);
        final var call = TeamBlackboard.tradeCall(name, "T");
        assertFalse(call.allyDied());
        signals.scan(arena(1, true, true), 2, p -> true, p -> true);
        assertSame(call, TeamBlackboard.tradeCall(name, "T"));
    }
}
