// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.Locale;

/**
 * Difficulty preset controlling reaction time, FOV, turn speed, aim noise, fire cadence,
 * utility discipline, fire-hazard reaction, reload cover, and tactical awareness.
 */
public enum BotDifficulty {
    SIMPLE(400L, 85.0f, 200.0f, 2.8f, 0.15f, false, false, false, false,
            5, 240, 0.20d, 0.15d, 16, 0.0d, 18, 0.25d),
    NORMAL(300L, 95.0f, 300.0f, 1.3f, 0.35f, true, true, true, false,
            4, 180, 0.50d, 0.45d, 10, 14.0d, 35, 0.55d),
    HARD(250L, 105.0f, 400.0f, 0.65f, 0.60f, true, true, true, true,
            3, 130, 0.80d, 0.80d, 6, 18.0d, 50, 0.85d),
    PROFESSIONAL(200L, 118.0f, 580.0f, 0.22f, 0.85f, true, true, true, true,
            2, 100, 0.95d, 0.95d, 4, 22.0d, 60, 0.95d),
    GOD(0L, 150.0f, 1800.0f, 0.0f, 1.0f, true, true, true, true,
            1, 55, 1.00d, 1.00d, 1, 28.0d, 80, 1.00d);

    private final long reactionTimeMs;
    private final float fovDegrees;
    private final float maxTurnSpeedDegPerSec;
    private final float aimNoiseDegrees;
    private final float headshotBias;
    private final boolean counterStrafe;
    private final boolean useAds;
    private final boolean hearingEnabled;
    private final boolean useUtility;
    private final int fireCooldownTicks;
    private final int throwCooldownTicks;
    private final double tacticalUtilityChance;
    private final double reloadCoverChance;
    private final int fireScanIntervalTicks;
    private final double hearingRange;
    private final int hurtTurnWindowTicks;
    private final double ambushDisciplineChance;

    BotDifficulty(
            final long reactionTimeMs,
            final float fovDegrees,
            final float maxTurnSpeedDegPerSec,
            final float aimNoiseDegrees,
            final float headshotBias,
            final boolean counterStrafe,
            final boolean useAds,
            final boolean hearingEnabled,
            final boolean useUtility,
            final int fireCooldownTicks,
            final int throwCooldownTicks,
            final double tacticalUtilityChance,
            final double reloadCoverChance,
            final int fireScanIntervalTicks,
            final double hearingRange,
            final int hurtTurnWindowTicks,
            final double ambushDisciplineChance
    ) {
        this.reactionTimeMs = reactionTimeMs;
        this.fovDegrees = fovDegrees;
        this.maxTurnSpeedDegPerSec = maxTurnSpeedDegPerSec;
        this.aimNoiseDegrees = aimNoiseDegrees;
        this.headshotBias = headshotBias;
        this.counterStrafe = counterStrafe;
        this.useAds = useAds;
        this.hearingEnabled = hearingEnabled;
        this.useUtility = useUtility;
        this.fireCooldownTicks = fireCooldownTicks;
        this.throwCooldownTicks = throwCooldownTicks;
        this.tacticalUtilityChance = tacticalUtilityChance;
        this.reloadCoverChance = reloadCoverChance;
        this.fireScanIntervalTicks = fireScanIntervalTicks;
        this.hearingRange = hearingRange;
        this.hurtTurnWindowTicks = hurtTurnWindowTicks;
        this.ambushDisciplineChance = ambushDisciplineChance;
    }

    public long reactionTimeMs() {
        return this.reactionTimeMs;
    }

    public int reactionTicks() {
        return (int) Math.round(this.reactionTimeMs / 50.0d);
    }

    public float fovDegrees() {
        return this.fovDegrees;
    }

    public float maxTurnSpeedDegPerSec() {
        return this.maxTurnSpeedDegPerSec;
    }

    public float aimNoiseDegrees() {
        return this.aimNoiseDegrees;
    }

    public float headshotBias() {
        return this.headshotBias;
    }

    public boolean counterStrafe() {
        return this.counterStrafe;
    }

    public boolean useAds() {
        return this.useAds;
    }

    public boolean hearingEnabled() {
        return this.hearingEnabled;
    }

    public boolean useUtility() {
        return this.useUtility;
    }

    public int fireCooldownTicks() {
        return this.fireCooldownTicks;
    }

    public int throwCooldownTicks() {
        return this.throwCooldownTicks;
    }

    public double tacticalUtilityChance() {
        return this.tacticalUtilityChance;
    }

    public double reloadCoverChance() {
        return this.reloadCoverChance;
    }

    public int fireScanIntervalTicks() {
        return this.fireScanIntervalTicks;
    }

    public double hearingRange() {
        return this.hearingRange;
    }

    public int hurtTurnWindowTicks() {
        return this.hurtTurnWindowTicks;
    }

    public double ambushDisciplineChance() {
        return this.ambushDisciplineChance;
    }

    public boolean isHighTier() {
        return this == HARD || this == PROFESSIONAL || this == GOD;
    }

    public static BotDifficulty parseOrDefault(final String raw, final BotDifficulty fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        final String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("EASY".equals(upper)) {
            return SIMPLE;
        }
        if ("EXPERT".equals(upper) || "PRO".equals(upper)) {
            return PROFESSIONAL;
        }
        if ("MAX".equals(upper) || "INSANE".equals(upper)) {
            return GOD;
        }
        try {
            return BotDifficulty.valueOf(upper);
        } catch (final IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
