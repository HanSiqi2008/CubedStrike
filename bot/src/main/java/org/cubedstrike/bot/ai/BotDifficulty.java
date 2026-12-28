// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.Locale;

/**
 * Difficulty preset controlling reaction time, FOV, turn speed, aim noise, and tactical features.
 */
public enum BotDifficulty {
    EASY(450L, 85.0f, 180.0f, 4.5f, 0.15f, false, false, false, false),
    NORMAL(300L, 95.0f, 260.0f, 2.5f, 0.35f, false, true, true, false),
    HARD(200L, 105.0f, 360.0f, 1.2f, 0.60f, true, true, true, true),
    EXPERT(130L, 115.0f, 520.0f, 0.45f, 0.85f, true, true, true, true);

    private final long reactionTimeMs;
    private final float fovDegrees;
    private final float maxTurnSpeedDegPerSec;
    private final float aimNoiseDegrees;
    private final float headshotBias;
    private final boolean counterStrafe;
    private final boolean useAds;
    private final boolean hearingEnabled;
    private final boolean useUtility;

    BotDifficulty(
            final long reactionTimeMs,
            final float fovDegrees,
            final float maxTurnSpeedDegPerSec,
            final float aimNoiseDegrees,
            final float headshotBias,
            final boolean counterStrafe,
            final boolean useAds,
            final boolean hearingEnabled,
            final boolean useUtility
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
    }

    public long reactionTimeMs() {
        return this.reactionTimeMs;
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

    public static BotDifficulty parseOrDefault(final String raw, final BotDifficulty fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return BotDifficulty.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (final IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
