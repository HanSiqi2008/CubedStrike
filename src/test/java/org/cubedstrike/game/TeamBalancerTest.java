// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TeamBalancerTest {

    @Test
    void respectsExactBalancedPreferencesWithoutRebalancing() {
        final UUID p1 = UUID.randomUUID();
        final UUID p2 = UUID.randomUUID();
        final UUID p3 = UUID.randomUUID();
        final UUID p4 = UUID.randomUUID();

        final Map<UUID, GameTeam> prefs = new LinkedHashMap<>();
        prefs.put(p1, GameTeam.CT);
        prefs.put(p2, GameTeam.CT);
        prefs.put(p3, GameTeam.T);
        prefs.put(p4, GameTeam.T);

        final TeamBalancer.Assignment assignment = TeamBalancer.assign(prefs, new Random(42L));
        assertEquals(GameTeam.CT, assignment.teams().get(p1));
        assertEquals(GameTeam.CT, assignment.teams().get(p2));
        assertEquals(GameTeam.T, assignment.teams().get(p3));
        assertEquals(GameTeam.T, assignment.teams().get(p4));
        assertTrue(assignment.rebalancedPlayers().isEmpty());
    }

    @Test
    void autoBalancesWhenEveryonePicksSameTeam() {
        final Map<UUID, GameTeam> prefs = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) {
            prefs.put(UUID.randomUUID(), GameTeam.CT);
        }

        final TeamBalancer.Assignment assignment = TeamBalancer.assign(prefs, new Random(7L));
        final long ct = assignment.teams().values().stream().filter(t -> t == GameTeam.CT).count();
        final long t = assignment.teams().values().stream().filter(team -> team == GameTeam.T).count();

        assertEquals(3L, ct);
        assertEquals(3L, t);
        assertEquals(3, assignment.rebalancedPlayers().size());
        for (final UUID moved : assignment.rebalancedPlayers()) {
            assertEquals(GameTeam.T, assignment.teams().get(moved));
        }
    }

    @Test
    void givesExtraSlotToLargerPreferenceGroupOnOddPlayerCount() {
        final UUID c1 = UUID.randomUUID();
        final UUID c2 = UUID.randomUUID();
        final UUID c3 = UUID.randomUUID();
        final UUID r1 = UUID.randomUUID();
        final UUID r2 = UUID.randomUUID();

        final Map<UUID, GameTeam> prefs = new LinkedHashMap<>();
        prefs.put(c1, GameTeam.CT);
        prefs.put(c2, GameTeam.CT);
        prefs.put(c3, GameTeam.CT);
        prefs.put(r1, null);
        prefs.put(r2, null);

        final TeamBalancer.Assignment assignment = TeamBalancer.assign(prefs, new Random(1L));
        assertEquals(GameTeam.CT, assignment.teams().get(c1));
        assertEquals(GameTeam.CT, assignment.teams().get(c2));
        assertEquals(GameTeam.CT, assignment.teams().get(c3));
        assertEquals(GameTeam.T, assignment.teams().get(r1));
        assertEquals(GameTeam.T, assignment.teams().get(r2));
        assertTrue(assignment.rebalancedPlayers().isEmpty());
    }

    @Test
    void autoBalancesOddCountWhenOneSideOverflows() {
        final UUID t1 = UUID.randomUUID();
        final UUID t2 = UUID.randomUUID();
        final UUID t3 = UUID.randomUUID();
        final UUID t4 = UUID.randomUUID();
        final UUID c1 = UUID.randomUUID();

        final Map<UUID, GameTeam> prefs = new LinkedHashMap<>();
        prefs.put(t1, GameTeam.T);
        prefs.put(t2, GameTeam.T);
        prefs.put(t3, GameTeam.T);
        prefs.put(t4, GameTeam.T);
        prefs.put(c1, GameTeam.CT);

        final TeamBalancer.Assignment assignment = TeamBalancer.assign(prefs, new Random(99L));
        final long ct = assignment.teams().values().stream().filter(team -> team == GameTeam.CT).count();
        final long t = assignment.teams().values().stream().filter(team -> team == GameTeam.T).count();

        assertEquals(2L, ct);
        assertEquals(3L, t);
        assertEquals(GameTeam.CT, assignment.teams().get(c1));
        assertEquals(1, assignment.rebalancedPlayers().size());
        final UUID moved = assignment.rebalancedPlayers().iterator().next();
        assertEquals(GameTeam.CT, assignment.teams().get(moved));
    }

    @Test
    void balancesAllRandomPlayersEvenly() {
        final Map<UUID, GameTeam> prefs = new LinkedHashMap<>();
        for (int i = 0; i < 5; i++) {
            prefs.put(UUID.randomUUID(), null);
        }

        final TeamBalancer.Assignment assignment = TeamBalancer.assign(prefs, new Random(123L));
        final long ct = assignment.teams().values().stream().filter(team -> team == GameTeam.CT).count();
        final long t = assignment.teams().values().stream().filter(team -> team == GameTeam.T).count();

        assertEquals(5, assignment.teams().size());
        assertTrue(Math.abs(ct - t) <= 1);
        assertTrue(assignment.rebalancedPlayers().isEmpty());
    }
}
