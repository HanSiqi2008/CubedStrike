// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.scoreboard;

import org.cubedstrike.config.ArenaConfig;
import org.cubedstrike.config.MainConfig;
import org.cubedstrike.game.ArenaRuntime;
import org.cubedstrike.game.GameTeam;
import org.cubedstrike.game.PlayerMatchState;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Implements the documented {@code ${cs-sponge:name}} placeholder syntax.
 */
public final class CubedStrikePlaceholders {
    private CubedStrikePlaceholders() {
    }

    public static String render(final String template, final ServerPlayer player,
            final ArenaRuntime arena, final MainConfig main) {
        final ArenaConfig config = arena.config();
        final PlayerMatchState state = arena.player(player.uniqueId());
        final Map<String, String> values = new LinkedHashMap<>();
        values.put("display-name", config.map().displayName());
        values.put("arena-player", Integer.toString(arena.players().size()));
        values.put("min-player", Integer.toString(config.rule().minPlayer()));
        values.put("max-player", Integer.toString(config.rule().maxPlayer()));
        values.put("server-address", main.game().serverAddress());
        values.put("cd_lobby-waiting-time", Integer.toString(arena.countdown()));
        values.put("ct-win", Integer.toString(arena.ctWins()));
        values.put("t-win", Integer.toString(arena.tWins()));
        values.put("cd_prepare-time", Integer.toString(arena.countdown()));
        values.put("ct-live", Integer.toString(arena.aliveCount(GameTeam.CT)));
        values.put("t-live", Integer.toString(arena.aliveCount(GameTeam.T)));
        values.put("eco", Integer.toString(state == null ? 0 : state.money()));
        values.put("player-team", state == null || state.team() == null
                ? "" : state.team().symbol());
        values.put("cd_round-time", Integer.toString(arena.countdown()));
        values.put("cd_c4-time", Integer.toString(arena.countdown()));
        values.put("winner", arena.finalWinner() == null
                ? "" : arena.finalWinner().symbol());

        String result = template;
        for (Map.Entry<String, String> value : values.entrySet()) {
            result = result.replace("${cs-sponge:" + value.getKey() + "}",
                    value.getValue());
        }
        return result;
    }
}
