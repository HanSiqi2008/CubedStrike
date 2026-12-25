// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.combat;

/**
 * Combat or item action subject to arena phase/state gating.
 */
public enum CombatActionType {
    /**
     * Secondary/right-click item interaction (shop trigger, C4 use, or weapon/utility use).
     */
    USE_ITEM,
    /**
     * Melee / primary attack against an entity.
     */
    ATTACK,
    /**
     * Modded firearm firing action (e.g. TaCZ GunShootEvent).
     */
    SHOOT,
    /**
     * Modded firearm reload action (e.g. TaCZ GunReloadEvent).
     */
    RELOAD,
    /**
     * Modded throwable / tactical gadget throw action (e.g. LRTactical).
     */
    THROW
}
