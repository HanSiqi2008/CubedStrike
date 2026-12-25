// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Assigns lobby players to CT and T teams while respecting team preferences
 * as much as possible and enforcing strict auto-balance (|CT - T| <= 1).
 */
public final class TeamBalancer {
    private TeamBalancer() {
    }

    public record Assignment(
            Map<UUID, GameTeam> teams,
            Set<UUID> rebalancedPlayers
    ) {
    }

    /**
     * Computes a balanced team assignment from players' lobby preferences.
     *
     * <p>A {@code null} preference value indicates no preference (random).</p>
     */
    public static Assignment assign(
            final Map<UUID, GameTeam> preferences,
            final Random random
    ) {
        final List<UUID> preferCt = new ArrayList<>();
        final List<UUID> preferT = new ArrayList<>();
        final List<UUID> preferRandom = new ArrayList<>();

        for (final Map.Entry<UUID, GameTeam> entry : preferences.entrySet()) {
            final GameTeam pref = entry.getValue();
            if (pref == GameTeam.CT) {
                preferCt.add(entry.getKey());
            } else if (pref == GameTeam.T) {
                preferT.add(entry.getKey());
            } else {
                preferRandom.add(entry.getKey());
            }
        }

        final int total = preferences.size();
        final int base = total / 2;
        final boolean odd = (total % 2) != 0;
        final int maxCt;
        final int maxT;
        if (!odd) {
            maxCt = base;
            maxT = base;
        } else if (preferCt.size() > preferT.size()) {
            maxCt = base + 1;
            maxT = base;
        } else if (preferT.size() > preferCt.size()) {
            maxCt = base;
            maxT = base + 1;
        } else if (random.nextBoolean()) {
            maxCt = base + 1;
            maxT = base;
        } else {
            maxCt = base;
            maxT = base + 1;
        }

        final Map<UUID, GameTeam> result = new LinkedHashMap<>();
        final Set<UUID> rebalanced = new LinkedHashSet<>();

        int ctCount = 0;
        int tCount = 0;

        if (preferCt.size() > maxCt) {
            Collections.shuffle(preferCt, random);
            for (int i = 0; i < preferCt.size(); i++) {
                final UUID id = preferCt.get(i);
                if (i < maxCt) {
                    result.put(id, GameTeam.CT);
                    ctCount++;
                } else {
                    result.put(id, GameTeam.T);
                    tCount++;
                    rebalanced.add(id);
                }
            }
        } else {
            for (final UUID id : preferCt) {
                result.put(id, GameTeam.CT);
                ctCount++;
            }
        }

        if (preferT.size() > maxT) {
            Collections.shuffle(preferT, random);
            for (int i = 0; i < preferT.size(); i++) {
                final UUID id = preferT.get(i);
                if (i < maxT) {
                    result.put(id, GameTeam.T);
                    tCount++;
                } else {
                    result.put(id, GameTeam.CT);
                    ctCount++;
                    rebalanced.add(id);
                }
            }
        } else {
            for (final UUID id : preferT) {
                result.put(id, GameTeam.T);
                tCount++;
            }
        }

        Collections.shuffle(preferRandom, random);
        for (final UUID id : preferRandom) {
            if (ctCount < maxCt) {
                result.put(id, GameTeam.CT);
                ctCount++;
            } else {
                result.put(id, GameTeam.T);
                tCount++;
            }
        }

        return new Assignment(
                Collections.unmodifiableMap(result),
                Collections.unmodifiableSet(rebalanced));
    }
}
