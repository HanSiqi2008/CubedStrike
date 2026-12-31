// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.ai.TeamBlackboard;
import org.cubedstrike.bot.player.CsBotPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** One tracker per active arena. Only ally positions are shared. */
final class HumanSignals {
    private final Map<UUID, BotPlayerSnapshot> alive = new HashMap<>();
    private final Map<UUID, Integer> lastHurt = new HashMap<>();
    private int round;

    void scan(final MinecraftServer server, final ArenaBotSnapshot arena) {
        scan(arena, server.getTickCount(), mate -> {
            final ServerPlayer player = server.getPlayerList().getPlayer(mate.uuid());
            if (player == null || player instanceof CsBotPlayer || player.hurtTime <= 0
                    || player.getLastDamageSource() == null
                    || !(player.getLastDamageSource().getEntity() instanceof ServerPlayer attacker)) {
                return false;
            }
            final String opponent = "CT".equals(mate.team()) ? "T" : "CT";
            return arena.players().stream().anyMatch(p -> p.uuid().equals(attacker.getUUID())
                    && opponent.equals(p.team()) && p.connected());
        }, id -> {
            final ServerPlayer player = server.getPlayerList().getPlayer(id);
            return player != null && !(player instanceof CsBotPlayer);
        });
    }

    void scan(final ArenaBotSnapshot arena, final int tick, final Predicate<BotPlayerSnapshot> hurt,
              final Predicate<UUID> human) {
        if (round != arena.roundNumber()) {
            alive.clear();
            lastHurt.clear();
            round = arena.roundNumber();
        }
        final Map<UUID, BotPlayerSnapshot> current = new HashMap<>();
        for (final BotPlayerSnapshot mate : arena.players()) {
            if (!mate.connected() || "NONE".equals(mate.team())) {
                continue;
            }
            final UUID id = mate.uuid();
            // The host marks dead players as spectators. Their entity may already have respawned.
            if (!mate.alive()) {
                final BotPlayerSnapshot previous = alive.get(id);
                if (previous != null && previous.team().equals(mate.team())) {
                    report(arena, previous, true);
                }
            } else if (!mate.spectator() && human.test(id)) {
                current.put(id, mate);
                final Integer last = lastHurt.get(id);
                if ((last == null || tick - last >= 12) && hurt.test(mate)) {
                    lastHurt.put(id, tick);
                    report(arena, mate, false);
                }
            }
        }
        alive.clear();
        alive.putAll(current);
        lastHurt.keySet().retainAll(current.keySet());
    }

    private static void report(final ArenaBotSnapshot arena, final BotPlayerSnapshot mate, final boolean died) {
        final BotPosition area = mate.position();
        TeamBlackboard.reportTradeCall(arena.arenaName(), mate.team(), mate.uuid(), area, area, died);
    }
}
