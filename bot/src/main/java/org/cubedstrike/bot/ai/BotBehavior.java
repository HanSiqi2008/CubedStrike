// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

/**
 * Single prioritized behavior step in {@link BotBrain}'s explicit behavior pipeline.
 *
 * <p>Behaviors are evaluated in strict priority order each live tick; the first behavior whose
 * {@link #tryExecute(BotTickContext)} returns {@code true} owns the bot's input for that tick.</p>
 */
@FunctionalInterface
public interface BotBehavior {
    boolean tryExecute(BotTickContext ctx);
}
