// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.NavMesh;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared per-arena, per-team tactical blackboard coordinating intel callouts, trade-kill
 * calls, cleared-area visibility memory, tactical spot reservations, utility cooldowns,
 * and active C4 defuser locks across all bots on the same team.
 */
public final class TeamBlackboard {

    public record TeamIntel(
            BotPosition pos,
            long timestampMs,
            UUID reporterId,
            boolean teammateDied
    ) {
    }

    public record TradeCall(
            UUID allyId,
            BotPosition enemyPos,
            BotPosition allyPos,
            long timestampMs,
            boolean allyDied
    ) {
    }

    private static final ConcurrentHashMap<String, UUID> RESERVED_SPOTS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, TeamIntel> TEAM_INTEL =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, UUID> ACTIVE_DEFUSERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, ConcurrentHashMap<Integer, Long>> TEAM_CLEARED_AREAS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, ConcurrentHashMap<String, Long>> TEAM_SPOT_THROWN_TICK =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, TradeCall> TEAM_TRADE_CALLS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> TEAM_INTEL_THROWN_MS =
            new ConcurrentHashMap<>();

    private static final Map<String, AttackPlan> ATTACK_PLANS = new ConcurrentHashMap<>();

    static AttackPlan attackPlan(ArenaBotSnapshot arena, long salt) {
        int count = arena.c4PlantZones().size();
        return ATTACK_PLANS.compute(arena.arenaName(), (key, old) ->
                old != null && old.round() == arena.roundNumber() && old.site() < count
                        ? old : AttackPlan.initial(salt, arena.roundNumber(), count));
    }

    static void announceSite(ArenaBotSnapshot arena, int site) {
        ATTACK_PLANS.put(arena.arenaName(), new AttackPlan(arena.roundNumber(), site));
    }

    private static final Map<String, Defense.Roster> DEFENDERS = new ConcurrentHashMap<>();

    static Defense.Roster defenders(String arena) {
        return DEFENDERS.computeIfAbsent(arena, key -> new Defense.Roster());
    }

    private TeamBlackboard() {
    }

    public static String teamKey(final String arenaName, final String team) {
        return arenaName + "|" + team;
    }

    public static void clearTeamForNewRound(final String arenaName, final String team) {
        if (arenaName == null || team == null || "NONE".equals(team)) {
            return;
        }
        final String key = teamKey(arenaName, team);
        if ("T".equals(team)) ATTACK_PLANS.remove(arenaName);
        if ("CT".equals(team)) DEFENDERS.remove(arenaName);
        TEAM_INTEL.remove(key);
        TEAM_CLEARED_AREAS.remove(key);
        TEAM_SPOT_THROWN_TICK.remove(key);
        TEAM_TRADE_CALLS.remove(key);
        TEAM_INTEL_THROWN_MS.remove(key);
    }

    // ---- Active C4 Defuser Lock ----

    public static UUID activeDefuser(final String arenaName) {
        return ACTIVE_DEFUSERS.get(arenaName);
    }

    public static void setActiveDefuser(final String arenaName, final UUID botId) {
        if (arenaName != null && botId != null) {
            ACTIVE_DEFUSERS.put(arenaName, botId);
        }
    }

    public static void removeActiveDefuser(final String arenaName, final UUID botId) {
        if (arenaName != null && botId != null) {
            ACTIVE_DEFUSERS.remove(arenaName, botId);
        }
    }

    // ---- Team Intel ----

    public static TeamIntel intel(final String arenaName, final String team) {
        return TEAM_INTEL.get(teamKey(arenaName, team));
    }

    public static void reportIntel(
            final String arenaName,
            final String team,
            final BotPosition pos,
            final UUID reporterId,
            final boolean teammateDied
    ) {
        if (arenaName == null || pos == null || team == null || "NONE".equals(team)) {
            return;
        }
        TEAM_INTEL.put(teamKey(arenaName, team),
                new TeamIntel(pos, System.currentTimeMillis(), reporterId, teammateDied));
    }

    public static Long lastIntelThrownMs(final String arenaName, final String team) {
        return TEAM_INTEL_THROWN_MS.get(teamKey(arenaName, team));
    }

    public static void markIntelThrownMs(final String arenaName, final String team, final long intelTimestampMs) {
        TEAM_INTEL_THROWN_MS.put(teamKey(arenaName, team), intelTimestampMs);
    }

    public static BotBrain.TeamIntelSnapshot intelSnapshot(final String arenaName, final String team) {
        final TeamIntel intel = intel(arenaName, team);
        if (intel == null) {
            return null;
        }
        final long age = Math.max(0L, System.currentTimeMillis() - intel.timestampMs());
        if (age > 12_000L) {
            return null;
        }
        return new BotBrain.TeamIntelSnapshot(intel.pos(), age, intel.teammateDied());
    }

    // ---- Trade-Kill Calls ----

    public static TradeCall tradeCall(final String arenaName, final String team) {
        return TEAM_TRADE_CALLS.get(teamKey(arenaName, team));
    }

    public static void reportTradeCall(
            final String arenaName,
            final String team,
            final UUID allyId,
            final BotPosition enemyPos,
            final BotPosition allyPos,
            final boolean allyDied
    ) {
        if (arenaName == null || team == null || "NONE".equals(team) || enemyPos == null || allyPos == null) {
            return;
        }
        TEAM_TRADE_CALLS.put(teamKey(arenaName, team),
                new TradeCall(allyId, enemyPos, allyPos, System.currentTimeMillis(), allyDied));
    }

    // ---- Cleared Area Visibility Memory ----

    public static ConcurrentHashMap<Integer, Long> clearedAreasMutable(final String arenaName, final String team) {
        return TEAM_CLEARED_AREAS.computeIfAbsent(
                teamKey(arenaName, team), ignored -> new ConcurrentHashMap<>());
    }

    public static Map<Integer, Long> clearedAreas(final String arenaName, final String team) {
        return TEAM_CLEARED_AREAS.get(teamKey(arenaName, team));
    }

    public static Map<Integer, Long> clearedAreasSnapshot(final String arenaName, final String team) {
        final ConcurrentHashMap<Integer, Long> map = TEAM_CLEARED_AREAS.get(teamKey(arenaName, team));
        return map == null ? Map.of() : Collections.unmodifiableMap(map);
    }

    // ---- Tactical Spot Utility Cooldowns ----

    public static boolean isSpotOnCooldown(
            final String arenaName,
            final String team,
            final String flag,
            final NavMesh.FlagCluster cluster,
            final long gameTick,
            final long cooldownTicks
    ) {
        final ConcurrentHashMap<String, Long> map = TEAM_SPOT_THROWN_TICK.get(teamKey(arenaName, team));
        if (map == null) {
            return false;
        }
        final Long last = map.get(flag + "|" + cluster.colorId());
        return last != null && (gameTick - last) < cooldownTicks;
    }

    public static void markSpotThrown(
            final String arenaName,
            final String team,
            final String flag,
            final NavMesh.FlagCluster cluster,
            final long gameTick
    ) {
        TEAM_SPOT_THROWN_TICK
                .computeIfAbsent(teamKey(arenaName, team), ignored -> new ConcurrentHashMap<>())
                .put(flag + "|" + cluster.colorId(), gameTick);
    }

    // ---- Tactical Spot Reservations ----

    public static boolean isSpotTakenByLivingTeammate(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String spotKey
    ) {
        final UUID owner = RESERVED_SPOTS.get(spotKey);
        if (owner == null || owner.equals(self.uuid())) {
            return false;
        }
        for (final BotPlayerSnapshot p : arena.players()) {
            if (p.uuid().equals(owner) && p.alive() && !p.spectator() && p.team().equals(self.team())) {
                return true;
            }
        }
        RESERVED_SPOTS.remove(spotKey, owner);
        return false;
    }

    public static void reserveSpot(final String spotKey, final UUID ownerId) {
        if (spotKey != null && ownerId != null) {
            RESERVED_SPOTS.put(spotKey, ownerId);
        }
    }

    public static void releaseSpot(final String spotKey, final UUID ownerId) {
        if (spotKey != null && ownerId != null) {
            RESERVED_SPOTS.remove(spotKey, ownerId);
        }
    }
}
