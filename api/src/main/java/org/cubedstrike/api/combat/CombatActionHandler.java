// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.combat;

/**
 * Host-side handler evaluating whether a player combat action is permitted in the current
 * arena phase and state.
 */
public interface CombatActionHandler {
    CombatActionResult onCombatAction(CombatActionContext context);
}
