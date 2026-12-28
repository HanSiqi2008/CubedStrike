// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.bot;

import java.util.UUID;

/**
 * Snapshot of the C4 bomb state inside an arena.
 */
public record C4BotSnapshot(
        State state,
        UUID carrierId,
        BotPosition position,
        int remainingSeconds
) {
    public enum State {
        NONE,
        CARRIED,
        DROPPED,
        PLANTED
    }

    public static C4BotSnapshot none() {
        return new C4BotSnapshot(State.NONE, null, null, 0);
    }

    public static C4BotSnapshot carried(final UUID carrierId, final BotPosition position) {
        return new C4BotSnapshot(State.CARRIED, carrierId, position, 0);
    }

    public static C4BotSnapshot dropped(final BotPosition position) {
        return new C4BotSnapshot(State.DROPPED, null, position, 0);
    }

    public static C4BotSnapshot planted(final BotPosition position, final int remainingSeconds) {
        return new C4BotSnapshot(State.PLANTED, null, position, Math.max(0, remainingSeconds));
    }
}
