// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

/** Confirm a visible target and settle the crosshair once per target lock. */
final class FirstShot {
    private int earliest;
    private int alignedSince;
    private int lastAligned;
    private boolean fired;

    static boolean needsConfirmation(boolean changedTarget, int ticksSinceSight) {
        return changedTarget || ticksSinceSight > 6;
    }

    void acquire(int tick, BotDifficulty difficulty, int lightPenalty) {
        // Perception/turning can start before the trigger decision.
        earliest = tick + difficulty.reactionTicks() + lightPenalty + 4;
        lastAligned = tick - 2;
        fired = false;
    }

    boolean ready(int tick, boolean clearAndAligned) {
        if (!clearAndAligned) return false;
        if (fired) return true;
        if (tick - lastAligned > 1) alignedSince = tick;
        lastAligned = tick;
        return tick >= earliest && tick - alignedSince >= 2;
    }

    void accepted() {
        fired = true;
    }
}
