// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.api.bot.ActiveSmokeSnapshot;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.player.BotInputState;
import org.cubedstrike.bot.player.CsBotPlayer;

import java.util.List;

/**
 * Per-tick shared execution context passed through {@link BotBrain}'s priority behavior pipeline.
 */
public final class BotTickContext {
    public final BotHostBridge bridge;
    public final ArenaBotSnapshot arena;
    public final BotPlayerSnapshot self;
    public final NavMesh navMesh;
    public final CsBotPlayer bot;
    public final BotInputState input;
    public final String phase;
    public final long nowMs;
    public final boolean flashed;
    public final boolean mustStickDefuse;
    public final List<ActiveSmokeSnapshot> activeSmokes;
    public BotPlayerSnapshot visibleEnemy;

    public BotTickContext(
            final BotHostBridge bridge,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final CsBotPlayer bot,
            final String phase,
            final long nowMs,
            final boolean flashed,
            final boolean mustStickDefuse,
            final List<ActiveSmokeSnapshot> activeSmokes,
            final BotPlayerSnapshot visibleEnemy
    ) {
        this.bridge = bridge;
        this.arena = arena;
        this.self = self;
        this.navMesh = navMesh;
        this.bot = bot;
        this.input = bot.input();
        this.phase = phase;
        this.nowMs = nowMs;
        this.flashed = flashed;
        this.mustStickDefuse = mustStickDefuse;
        this.activeSmokes = activeSmokes;
        this.visibleEnemy = visibleEnemy;
    }
}
