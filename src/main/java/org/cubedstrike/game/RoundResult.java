// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import java.util.Optional;

public record RoundResult(Optional<GameTeam> winner, RoundEndReason reason) {

    public static RoundResult win(final GameTeam winner, final RoundEndReason reason) {
        return new RoundResult(Optional.of(winner), reason);
    }
}
