// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.Locale;

/**
 * Difficulty preset controlling reaction time, FOV, turn speed, aim noise, and tactical features.
 */
public enum BotDifficulty {
    SIMPLE(420L, 85.0f, 200.0f, 2.8f, 0.15f, false, false, false, false),
    NORMAL(260L, 95.0f, 300.0f, 1.3f, 0.35f, true, true, true, false),
    HARD(180L, 105.0f, 400.0f, 0.65f, 0.60f, true, true, true, true),
    PROFESSIONAL(105L, 118.0f, 580.0f, 0.22f, 0.85f, true, true, true, true);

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
        final String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("EASY".equals(upper)) {
            return SIMPLE;
        }
        if ("EXPERT".equals(upper) || "PRO".equals(upper)) {
            return PROFESSIONAL;
        }
        try {
            return BotDifficulty.valueOf(upper);
        } catch (final IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
