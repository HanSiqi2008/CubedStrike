// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import org.cubedstrike.analyzer.MatchAnalyzerRecorder;
import org.cubedstrike.chat.RoundStats;
import org.cubedstrike.config.ArenaConfig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Mutable match state. All access is expected to happen on the server thread.
 */
public final class ArenaRuntime {
    private final String name;
    private ArenaConfig config;
    private ArenaStatus status;
    private GamePhase phase = GamePhase.LOBBY;
    private final LinkedHashMap<UUID, PlayerMatchState> players = new LinkedHashMap<>();
    private final Set<UUID> spectators = new LinkedHashSet<>();
    private final RoundStats roundStats = new RoundStats();
    private final RoundActionTracker extraActions = new RoundActionTracker();
    private MatchAnalyzerRecorder analyzer;
    private int ctWins;
    private int tWins;
    private int roundNumber;
    private int lossStreakCt;
    private int lossStreakT;
    private int countdown;
    private int shoppingRemaining;
    private UUID c4Carrier;
    private C4State c4;
    private RoundResult lastResult;
    private GameTeam finalWinner;
    private boolean halftimeDone;
    private boolean overtime;
    private int overtimeRoundsPlayed;
    private int overtimeCtWins;
    private int overtimeTWins;
    private String restrictionReason;

    public ArenaRuntime(final ArenaConfig config, final ArenaStatus status) {
        this.name = config.name();
        this.config = config;
        this.status = status;
        if (status == ArenaStatus.DISABLED && config.map().enabled()) {
            this.status = ArenaStatus.RESTORING;
        }
    }

    public String name() {
        return this.name;
    }

    public ArenaConfig config() {
        return this.config;
    }

    public void config(final ArenaConfig config) {
        this.config = config;
    }

    public ArenaStatus status() {
        return this.status;
    }

    public void status(final ArenaStatus status) {
        this.status = status;
    }

    public GamePhase phase() {
        return this.phase;
    }

    public void phase(final GamePhase phase) {
        this.phase = phase;
    }

    public Map<UUID, PlayerMatchState> players() {
        return this.players;
    }

    public Set<UUID> spectators() {
        return this.spectators;
    }

    public boolean removeSpectator(final UUID playerId) {
        return this.spectators.remove(playerId);
    }

    public RoundStats roundStats() {
        return this.roundStats;
    }

    public RoundActionTracker extraActions() {
        return this.extraActions;
    }

    public MatchAnalyzerRecorder analyzer() {
        return this.analyzer;
    }

    public void analyzer(final MatchAnalyzerRecorder analyzer) {
        this.analyzer = analyzer;
    }

    public PlayerMatchState player(final UUID playerId) {
        return this.players.get(playerId);
    }

    public List<PlayerMatchState> teamPlayers(final GameTeam team) {
        final List<PlayerMatchState> result = new ArrayList<>();
        for (final PlayerMatchState player : this.players.values()) {
            if (player.team() == team) {
                result.add(player);
            }
        }
        return result;
    }

    public int aliveCount(final GameTeam team) {
        return (int) this.players.values().stream()
                .filter(player -> player.team() == team && player.alive() && player.connected())
                .count();
    }

    public int ctWins() {
        return this.ctWins;
    }

    public int tWins() {
        return this.tWins;
    }

    public void score(final GameTeam team) {
        if (team == GameTeam.CT) {
            this.ctWins++;
            this.overtimeCtWins += this.overtime ? 1 : 0;
        } else {
            this.tWins++;
            this.overtimeTWins += this.overtime ? 1 : 0;
        }
    }

    /**
     * Swaps the side-indexed win counters when the teams switch sides, so each
     * team keeps the rounds it already won（纲要 2.6.2“比分保留”）.
     */
    public void swapScores() {
        final int previousCtWins = this.ctWins;
        this.ctWins = this.tWins;
        this.tWins = previousCtWins;
        final int previousOvertimeCtWins = this.overtimeCtWins;
        this.overtimeCtWins = this.overtimeTWins;
        this.overtimeTWins = previousOvertimeCtWins;
    }

    public void resetMatchScores() {
        this.ctWins = 0;
        this.tWins = 0;
        this.roundNumber = 0;
        this.overtimeCtWins = 0;
        this.overtimeTWins = 0;
        this.overtimeRoundsPlayed = 0;
        this.halftimeDone = false;
        this.overtime = false;
        this.finalWinner = null;
        this.lastResult = null;
        this.resetLossStreaks();
    }

    public int roundNumber() {
        return this.roundNumber;
    }

    public void roundNumber(final int roundNumber) {
        this.roundNumber = roundNumber;
    }

    public int lossStreak(final GameTeam team) {
        return team == GameTeam.CT ? this.lossStreakCt : this.lossStreakT;
    }

    public void recordLoss(final GameTeam team) {
        if (team == GameTeam.CT) {
            this.lossStreakCt++;
            this.lossStreakT = 0;
        } else {
            this.lossStreakT++;
            this.lossStreakCt = 0;
        }
    }

    public void resetLossStreaks() {
        this.lossStreakCt = 0;
        this.lossStreakT = 0;
    }

    public int countdown() {
        return this.countdown;
    }

    public void countdown(final int countdown) {
        this.countdown = Math.max(0, countdown);
    }

    public int shoppingRemaining() {
        return this.shoppingRemaining;
    }

    public void shoppingRemaining(final int shoppingRemaining) {
        this.shoppingRemaining = Math.max(0, shoppingRemaining);
    }

    public UUID c4Carrier() {
        return this.c4Carrier;
    }

    public void c4Carrier(final UUID c4Carrier) {
        this.c4Carrier = c4Carrier;
    }

    public C4State c4() {
        return this.c4;
    }

    public void c4(final C4State c4) {
        this.c4 = c4;
    }

    public RoundResult lastResult() {
        return this.lastResult;
    }

    public void lastResult(final RoundResult lastResult) {
        this.lastResult = lastResult;
    }

    public GameTeam finalWinner() {
        return this.finalWinner;
    }

    public void finalWinner(final GameTeam finalWinner) {
        this.finalWinner = finalWinner;
    }

    public boolean halftimeDone() {
        return this.halftimeDone;
    }

    public void halftimeDone(final boolean halftimeDone) {
        this.halftimeDone = halftimeDone;
    }

    public boolean overtime() {
        return this.overtime;
    }

    public void overtime(final boolean overtime) {
        this.overtime = overtime;
    }

    public int overtimeRoundsPlayed() {
        return this.overtimeRoundsPlayed;
    }

    public void overtimeRoundPlayed() {
        this.overtimeRoundsPlayed++;
    }

    public int overtimeCtWins() {
        return this.overtimeCtWins;
    }

    public int overtimeTWins() {
        return this.overtimeTWins;
    }

    public String restrictionReason() {
        return this.restrictionReason;
    }

    public void restrictionReason(final String restrictionReason) {
        this.restrictionReason = restrictionReason;
    }

    public boolean removePlayer(final UUID playerId) {
        return this.players.remove(playerId) != null;
    }

    public boolean isWaiting() {
        return this.phase == GamePhase.LOBBY;
    }

    public boolean isPlaying() {
        return this.phase == GamePhase.PREPARE || this.phase == GamePhase.LIVE
                || this.phase == GamePhase.CHECK;
    }

    public Optional<UUID> carrier() {
        return Optional.ofNullable(this.c4Carrier);
    }
}
