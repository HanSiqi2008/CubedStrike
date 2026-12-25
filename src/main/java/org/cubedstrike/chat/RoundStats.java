// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.chat;

import org.cubedstrike.game.GameTeam;
import org.cubedstrike.game.RoundEndReason;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Per-round combat telemetry collected for {@link RoundDiagnosticEngine}.
 * Cleared at the start of every round.
 */
public final class RoundStats {
    private static final long COMBAT_WINDOW_MS = 5_000L;
    private static final long FLASH_GROUP_WINDOW_MS = 1_500L;

    private final Map<UUID, String> names = new HashMap<>();
    private final Map<UUID, GameTeam> teams = new HashMap<>();
    private final Map<UUID, Integer> kills = new LinkedHashMap<>();
    private final Map<UUID, Integer> headshotKills = new HashMap<>();
    private final Map<UUID, Double> damageDealtByPlayer = new LinkedHashMap<>();
    private final Map<UUID, Integer> shotsFiredByPlayer = new LinkedHashMap<>();
    private final Map<UUID, Map<UUID, Double>> damageTakenByVictim = new HashMap<>();
    private final Map<UUID, Long> lastDamagedAtMs = new HashMap<>();
    private final Map<UUID, Map<UUID, Integer>> stolenKillsByOwner = new LinkedHashMap<>();
    private final Map<UUID, FlashBurst> activeTeamFlashes = new HashMap<>();
    private final Map<GameTeam, ClutchCandidate> clutchCandidates = new HashMap<>();

    private long roundLiveStartMs;
    private int initialCtCount;
    private int initialTCount;

    private String defuserName;
    private int defuseRemainingSeconds = -1;
    private LowHealthKill lowHealthKill;
    private String knifeInGunfightVictim;
    private String reloadCaughtVictim;
    private EarlyDeath firstDeath;
    private TeamKill teamKill;
    private TeamFlashSummary worstTeamFlash;
    private int c4ExplosionKills;
    private String c4LastDropperName;
    private long c4LastDropMs;
    private boolean c4DroppedOnGround;
    private C4ManualVoid c4ManualVoid;

    private GameTeam winner;
    private RoundEndReason endReason;
    private int roundDurationSeconds = -1;
    private int winnerAliveCount;
    private int winnerInitialCount;
    private int tAliveAtEnd;
    private boolean c4Planted;

    public void reset() {
        this.names.clear();
        this.teams.clear();
        this.kills.clear();
        this.headshotKills.clear();
        this.damageDealtByPlayer.clear();
        this.shotsFiredByPlayer.clear();
        this.damageTakenByVictim.clear();
        this.lastDamagedAtMs.clear();
        this.stolenKillsByOwner.clear();
        this.activeTeamFlashes.clear();
        this.clutchCandidates.clear();
        this.roundLiveStartMs = 0L;
        this.initialCtCount = 0;
        this.initialTCount = 0;
        this.defuserName = null;
        this.defuseRemainingSeconds = -1;
        this.lowHealthKill = null;
        this.knifeInGunfightVictim = null;
        this.reloadCaughtVictim = null;
        this.firstDeath = null;
        this.teamKill = null;
        this.worstTeamFlash = null;
        this.c4ExplosionKills = 0;
        this.c4LastDropperName = null;
        this.c4LastDropMs = 0L;
        this.c4DroppedOnGround = false;
        this.c4ManualVoid = null;
        this.winner = null;
        this.endReason = null;
        this.roundDurationSeconds = -1;
        this.winnerAliveCount = 0;
        this.winnerInitialCount = 0;
        this.tAliveAtEnd = 0;
        this.c4Planted = false;
    }

    public void markLiveStart(final long nowMs, final int ctCount, final int tCount) {
        this.roundLiveStartMs = nowMs;
        this.initialCtCount = ctCount;
        this.initialTCount = tCount;
    }

    public int initialCtCount() {
        return this.initialCtCount;
    }

    public int initialTCount() {
        return this.initialTCount;
    }

    public void markC4Planted() {
        this.c4Planted = true;
        this.c4DroppedOnGround = false;
    }

    public void recordC4Dropped(final String dropperName, final long nowMs) {
        if (dropperName == null || dropperName.isBlank()) {
            return;
        }
        this.c4LastDropperName = dropperName;
        this.c4LastDropMs = nowMs;
        this.c4DroppedOnGround = true;
    }

    public void recordC4PickedUp() {
        this.c4DroppedOnGround = false;
    }

    public boolean c4DroppedOnGround() {
        return this.c4DroppedOnGround;
    }

    public void recordC4ManualVoid(final long nowMs) {
        if (!this.c4DroppedOnGround || this.c4LastDropperName == null || this.c4ManualVoid != null) {
            return;
        }
        this.c4DroppedOnGround = false;
        final int dropSeconds = this.roundLiveStartMs > 0L && this.c4LastDropMs >= this.roundLiveStartMs
                ? (int) ((this.c4LastDropMs - this.roundLiveStartMs) / 1000L)
                : 0;
        final int voidSeconds = this.roundLiveStartMs > 0L && nowMs >= this.roundLiveStartMs
                ? Math.max(dropSeconds, (int) ((nowMs - this.roundLiveStartMs) / 1000L))
                : dropSeconds;
        this.c4ManualVoid = new C4ManualVoid(this.c4LastDropperName, dropSeconds, voidSeconds);
    }

    public Optional<C4ManualVoid> c4ManualVoid() {
        return Optional.ofNullable(this.c4ManualVoid);
    }

    public void markRoundEnd(
            final GameTeam winner,
            final RoundEndReason reason,
            final long nowMs,
            final int winnerAliveCount,
            final int tAliveAtEnd
    ) {
        this.winner = winner;
        this.endReason = reason;
        this.winnerAliveCount = winnerAliveCount;
        this.winnerInitialCount = winner == GameTeam.CT
                ? this.initialCtCount : this.initialTCount;
        this.tAliveAtEnd = tAliveAtEnd;
        if (this.roundLiveStartMs > 0L && nowMs >= this.roundLiveStartMs) {
            this.roundDurationSeconds = (int) ((nowMs - this.roundLiveStartMs) / 1000L);
        }
    }

    public void recordDefuse(final UUID defuserId, final String defuserName,
            final int remainingSeconds) {
        this.names.put(defuserId, defuserName);
        this.defuserName = defuserName;
        this.defuseRemainingSeconds = remainingSeconds;
    }

    public void recordShotFired(final UUID playerId, final String playerName) {
        if (playerId == null) {
            return;
        }
        if (playerName != null) {
            this.names.put(playerId, playerName);
        }
        this.shotsFiredByPlayer.merge(playerId, 1, Integer::sum);
    }

    public void recordTeamFlash(final UUID actorId, final String actorName,
            final UUID victimId, final long nowMs) {
        if (actorId == null || victimId == null || actorId.equals(victimId)) {
            return;
        }
        if (actorName != null) {
            this.names.put(actorId, actorName);
        }
        FlashBurst burst = this.activeTeamFlashes.get(actorId);
        if (burst == null || (nowMs - burst.startedAtMs) > FLASH_GROUP_WINDOW_MS) {
            burst = new FlashBurst(nowMs);
            this.activeTeamFlashes.put(actorId, burst);
        }
        burst.victims.add(victimId);
        final int count = burst.victims.size();
        if (count >= 2 && (this.worstTeamFlash == null || count > this.worstTeamFlash.count())) {
            final String resolvedName = actorName != null
                    ? actorName : this.names.getOrDefault(actorId, "Unknown");
            this.worstTeamFlash = new TeamFlashSummary(resolvedName, count);
        }
    }

    public void recordDamage(final UUID victimId, final String victimName,
            final UUID attackerId, final String attackerName,
            final double damage, final long nowMs) {
        if (victimId == null || damage <= 0.0d) {
            return;
        }
        this.names.put(victimId, victimName);
        if (attackerId != null && !attackerId.equals(victimId)) {
            if (attackerName != null) {
                this.names.put(attackerId, attackerName);
            }
            this.damageDealtByPlayer.merge(attackerId, damage, Double::sum);
            this.damageTakenByVictim
                    .computeIfAbsent(victimId, ignored -> new LinkedHashMap<>())
                    .merge(attackerId, damage, Double::sum);
            this.lastDamagedAtMs.put(victimId, nowMs);
        }
    }

    public boolean inRecentCombat(final UUID playerId, final long nowMs) {
        final Long last = this.lastDamagedAtMs.get(playerId);
        return last != null && (nowMs - last) <= COMBAT_WINDOW_MS;
    }

    public void recordDeathTiming(final String victimName, final long nowMs) {
        if (this.firstDeath == null && this.roundLiveStartMs > 0L
                && nowMs >= this.roundLiveStartMs) {
            final int elapsed = (int) ((nowMs - this.roundLiveStartMs) / 1000L);
            this.firstDeath = new EarlyDeath(victimName, elapsed);
        }
    }

    public void recordC4ExplosionDeath() {
        this.c4ExplosionKills++;
    }

    public void recordTeamKill(final String killerName, final String victimName) {
        if (this.teamKill == null) {
            this.teamKill = new TeamKill(killerName, victimName);
        }
    }

    public void recordPotentialClutch(final UUID survivorId, final String survivorName,
            final GameTeam team, final int enemiesAlive) {
        if (survivorId == null || team == null || enemiesAlive < 2) {
            return;
        }
        this.clutchCandidates.putIfAbsent(team,
                new ClutchCandidate(survivorName, team, enemiesAlive));
    }

    public void recordKill(
            final UUID killerId,
            final String killerName,
            final GameTeam killerTeam,
            final UUID victimId,
            final String victimName,
            final boolean headshot,
            final double killerHealth,
            final boolean victimHeldKnifeInCombat,
            final boolean victimReloading
    ) {
        this.names.put(killerId, killerName);
        if (killerTeam != null) {
            this.teams.put(killerId, killerTeam);
        }
        this.names.put(victimId, victimName);
        this.kills.merge(killerId, 1, Integer::sum);
        if (headshot) {
            this.headshotKills.merge(killerId, 1, Integer::sum);
        }
        if (killerHealth > 0.0d && killerHealth <= 2.0d && this.lowHealthKill == null) {
            this.lowHealthKill = new LowHealthKill(killerName, victimName, killerHealth);
        }
        if (victimHeldKnifeInCombat && this.knifeInGunfightVictim == null) {
            this.knifeInGunfightVictim = victimName;
        }
        if (victimReloading && this.reloadCaughtVictim == null) {
            this.reloadCaughtVictim = victimName;
        }
        final Map<UUID, Double> contributors = this.damageTakenByVictim.get(victimId);
        if (contributors != null && !contributors.isEmpty()) {
            UUID topContributor = null;
            double topDamage = 0.0d;
            final double killerDamage = contributors.getOrDefault(killerId, 0.0d);
            for (final Map.Entry<UUID, Double> entry : contributors.entrySet()) {
                if (entry.getValue() > topDamage) {
                    topDamage = entry.getValue();
                    topContributor = entry.getKey();
                }
            }
            if (topContributor != null && !topContributor.equals(killerId)
                    && topDamage > killerDamage) {
                this.stolenKillsByOwner
                        .computeIfAbsent(topContributor, ignored -> new LinkedHashMap<>())
                        .merge(killerId, 1, Integer::sum);
            }
        }
    }

    public boolean isAceKill(final UUID killerId, final GameTeam killerTeam) {
        final int enemyInitial = killerTeam == GameTeam.CT
                ? this.initialTCount : this.initialCtCount;
        final int required = Math.max(3, enemyInitial);
        return this.kills.getOrDefault(killerId, 0) >= required && enemyInitial > 0;
    }

    public Optional<String> acePlayer() {
        for (final Map.Entry<UUID, Integer> entry : this.kills.entrySet()) {
            final GameTeam team = this.teams.get(entry.getKey());
            if (team != null && this.isAceKill(entry.getKey(), team)) {
                return Optional.ofNullable(this.names.get(entry.getKey()));
            }
        }
        return Optional.empty();
    }

    public Optional<ClutchCandidate> winningClutch() {
        if (this.winner == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(this.clutchCandidates.get(this.winner));
    }

    public Optional<DefuseEvent> clutchDefuse(final int maxRemainingSeconds) {
        if (this.defuserName != null && this.defuseRemainingSeconds >= 0
                && this.defuseRemainingSeconds <= maxRemainingSeconds) {
            return Optional.of(new DefuseEvent(this.defuserName, this.defuseRemainingSeconds));
        }
        return Optional.empty();
    }

    public Optional<String> allHeadshotPlayer(final int minKills) {
        String bestName = null;
        int bestKills = 0;
        for (final Map.Entry<UUID, Integer> entry : this.kills.entrySet()) {
            final int total = entry.getValue();
            final int hs = this.headshotKills.getOrDefault(entry.getKey(), 0);
            if (total >= minKills && hs == total && total > bestKills) {
                bestKills = total;
                bestName = this.names.get(entry.getKey());
            }
        }
        return Optional.ofNullable(bestName);
    }

    public Optional<LowHealthKill> lowHealthKill() {
        return Optional.ofNullable(this.lowHealthKill);
    }

    public Optional<String> knifeInGunfightVictim() {
        return Optional.ofNullable(this.knifeInGunfightVictim);
    }

    public Optional<String> reloadCaughtVictim() {
        return Optional.ofNullable(this.reloadCaughtVictim);
    }

    public Optional<EarlyDeath> earlyFirstDeath(final int maxElapsedSeconds) {
        if (this.firstDeath != null && this.firstDeath.elapsedSeconds() <= maxElapsedSeconds) {
            return Optional.of(this.firstDeath);
        }
        return Optional.empty();
    }

    public Optional<Integer> fastRoundSeconds(final int maxDurationSeconds) {
        if (this.roundDurationSeconds > 0 && this.roundDurationSeconds <= maxDurationSeconds) {
            return Optional.of(this.roundDurationSeconds);
        }
        return Optional.empty();
    }

    public Optional<GameTeam> flawlessWinner() {
        if (this.winner != null && this.winnerInitialCount >= 2
                && this.winnerAliveCount >= this.winnerInitialCount) {
            return Optional.of(this.winner);
        }
        return Optional.empty();
    }

    public Optional<ZeroKillDamageLeader> zeroKillDamageLeader(final double minDamage) {
        ZeroKillDamageLeader best = null;
        for (final Map.Entry<UUID, Double> entry : this.damageDealtByPlayer.entrySet()) {
            if (this.kills.getOrDefault(entry.getKey(), 0) == 0
                    && entry.getValue() >= minDamage) {
                final String name = this.names.get(entry.getKey());
                if (name != null && (best == null || entry.getValue() > best.damage())) {
                    best = new ZeroKillDamageLeader(name, (int) Math.round(entry.getValue()));
                }
            }
        }
        return Optional.ofNullable(best);
    }

    public Optional<ZeroDamageShooter> zeroDamageShooter(final int minShots) {
        ZeroDamageShooter best = null;
        for (final Map.Entry<UUID, Integer> entry : this.shotsFiredByPlayer.entrySet()) {
            final double dealt = this.damageDealtByPlayer.getOrDefault(entry.getKey(), 0.0d);
            if (entry.getValue() >= minShots && dealt <= 0.0d) {
                final String name = this.names.get(entry.getKey());
                if (name != null && (best == null || entry.getValue() > best.shots())) {
                    best = new ZeroDamageShooter(name, entry.getValue());
                }
            }
        }
        return Optional.ofNullable(best);
    }

    public Optional<TeamFlashSummary> worstTeamFlash() {
        return Optional.ofNullable(this.worstTeamFlash);
    }

    public Optional<TeamKill> teamKill() {
        return Optional.ofNullable(this.teamKill);
    }

    public boolean forgotToPlantC4() {
        return this.endReason == RoundEndReason.TIME_EXPIRED
                && !this.c4Planted && this.c4ManualVoid == null && this.tAliveAtEnd > 0;
    }

    public Optional<Integer> c4MultiKill(final int minKills) {
        return this.c4ExplosionKills >= minKills
                ? Optional.of(this.c4ExplosionKills) : Optional.empty();
    }

    public Optional<StolenKillSummary> stolenKills(final int minStolenCount) {
        StolenKillSummary best = null;
        for (final Map.Entry<UUID, Map<UUID, Integer>> ownerEntry :
                this.stolenKillsByOwner.entrySet()) {
            final String ownerName = this.names.get(ownerEntry.getKey());
            if (ownerName == null) {
                continue;
            }
            for (final Map.Entry<UUID, Integer> thiefEntry : ownerEntry.getValue().entrySet()) {
                final int count = thiefEntry.getValue();
                final String thiefName = this.names.get(thiefEntry.getKey());
                if (thiefName != null && count >= minStolenCount
                        && (best == null || count > best.count())) {
                    best = new StolenKillSummary(ownerName, thiefName, count);
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private static final class FlashBurst {
        private final long startedAtMs;
        private final Set<UUID> victims = new HashSet<>();

        private FlashBurst(final long startedAtMs) {
            this.startedAtMs = startedAtMs;
        }
    }

    public record DefuseEvent(String defuserName, int remainingSeconds) {
    }

    public record LowHealthKill(String killerName, String victimName, double killerHealth) {
    }

    public record StolenKillSummary(String ownerName, String thiefName, int count) {
    }

    public record ClutchCandidate(String playerName, GameTeam team, int enemiesAlive) {
    }

    public record EarlyDeath(String victimName, int elapsedSeconds) {
    }

    public record ZeroKillDamageLeader(String playerName, int damage) {
    }

    public record ZeroDamageShooter(String playerName, int shots) {
    }

    public record TeamFlashSummary(String playerName, int count) {
    }

    public record TeamKill(String killerName, String victimName) {
    }

    public record C4ManualVoid(String dropperName, int dropSeconds, int voidSeconds) {
    }
}
