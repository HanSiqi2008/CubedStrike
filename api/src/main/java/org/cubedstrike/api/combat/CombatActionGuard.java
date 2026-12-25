// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.combat;

/**
 * Platform-level guard intercepting combat/item actions (e.g. default Sponge interaction
 * listeners at priority {@code 2000}, or NeoForge + TaCZ/LRTactical event guards at
 * priority {@code 1000}).
 */
public interface CombatActionGuard {
    String id();

    default void onActivated() {
    }

    default void onDeactivated() {
    }
}
