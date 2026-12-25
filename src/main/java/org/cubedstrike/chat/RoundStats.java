// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.chat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Per-round combat telemetry collected for {@link RoundDiagnosticEngine}.
 * Cleared at the start of every round.
 */
public final class RoundStats {
    private static final long COMBAT_WINDOW_MS = 5_000L;

    private final Map<UUID, String> names = new HashMap<>();
    private final Map<UUID, Integer> kills = new LinkedHashMap<>();
    private final Map<UUID, Integer> headshotKills = new HashMap<>();
    private final Map<UUID, Map<UUID, Double>> damageTakenByVictim = new HashMap<>();
    private final Map<UUID, Long> lastDamagedAtMs = new HashMap<>();
    private final Map<UUID, Map<UUID, Integer>> stolenKillsByOwner = new LinkedHashMap<>();

    private String defuserName;
    private int defuseRemainingSeconds = -1;
    private LowHealthKill lowHealthKill;
    private String knifeInGunfightVictim;

    public void reset() {
        this.names.clear();
        this.kills.clear();
        this.headshotKills.clear();
        this.damageTakenByVictim.clear();
        this.lastDamagedAtMs.clear();
        this.stolenKillsByOwner.clear();
        this.defuserName = null;
        this.defuseRemainingSeconds = -1;
        this.lowHealthKill = null;
        this.knifeInGunfightVictim = null;
    }

    public void recordDefuse(final UUID defuserId, final String defuserName,
            final int remainingSeconds) {
        this.names.put(defuserId, defuserName);
        this.defuserName = defuserName;
        this.defuseRemainingSeconds = remainingSeconds;
    }

    public void recordDamage(final UUID victimId, final String victimName,
            final UUID attackerId, final String attackerName,
            final double damage, final long nowMs) {
        if (victimId == null || damage <= 0.0d) {
            return;
        }
        this.names.put(victimId, victimName);
        if (attackerId != null && !attackerId.equals(victimId)) {
            this.names.put(attackerId, attackerName);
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

    public void recordKill(
            final UUID killerId,
            final String killerName,
            final UUID victimId,
            final String victimName,
            final boolean headshot,
            final double killerHealth,
            final boolean victimHeldKnifeInCombat
    ) {
        this.names.put(killerId, killerName);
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
        final Map<UUID, Double> contributors = this.damageTakenByVictim.get(victimId);
        if (contributors != null && !contributors.isEmpty()) {
            UUID topContributor = null;
            double topDamage = 0.0d;
            double killerDamage = contributors.getOrDefault(killerId, 0.0d);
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

    public record DefuseEvent(String defuserName, int remainingSeconds) {
    }

    public record LowHealthKill(String killerName, String victimName, double killerHealth) {
    }

    public record StolenKillSummary(String ownerName, String thiefName, int count) {
    }
}
