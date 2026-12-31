// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

/** Trigger requests in server ticks. TaCZ still enforces the weapon's own rate of fire. */
final class ExpertBurst {
    private int nextTick;
    private int shots;

    void reset() {
        nextTick = 0;
        shots = 0;
    }

    boolean ready(int tick) {
        return tick >= nextTick;
    }

    void fired(int tick, double distance) {
        if (tick > nextTick + 3) {
            shots = 0;
        }
        if (distance <= 6) {
            shots = 0;
            nextTick = tick + 1;
            return;
        }
        final boolean far = distance >= 22;
        if (++shots >= (far ? 2 : 4)) {
            shots = 0;
            nextTick = tick + (far ? 5 : 4);
        } else {
            nextTick = tick + 2;
        }
    }
}
