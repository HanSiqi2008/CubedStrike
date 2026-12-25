// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.combat;

/**
 * Platform-level guard intercepting combat/item actions (e.g. default Sponge interaction
 * listeners at {@code IMPL_PRIORITY_BASE}, NeoForge at {@code IMPL_PRIORITY_GAMEPLATFORM},
 * or TaCZ/LRTactical guards at {@code IMPL_PRIORITY_GAMECONTENT}).
 */
public interface CombatActionGuard {
    String id();

    default void onActivated() {
    }

    default void onDeactivated() {
    }
}
