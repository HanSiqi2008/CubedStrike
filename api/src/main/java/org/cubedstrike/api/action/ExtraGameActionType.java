// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.action;

/**
 * Common FPS-oriented tactical and combat actions emitted by an {@link ExtraGameActionProvider}.
 */
public enum ExtraGameActionType {
    /**
     * A smoke grenade/cloud has been deployed at a position with a radius and duration.
     */
    SMOKE_DEPLOYED,
    /**
     * A previously deployed smoke cloud has dissipated or been cleared.
     */
    SMOKE_CLEARED,
    /**
     * A flashbang detonated at a position.
     */
    FLASHBANG_DETONATED,
    /**
     * A specific player was blinded/flashed (targetId = affected player).
     */
    PLAYER_FLASHED,
    /**
     * An incendiary / molotov fire zone has been deployed.
     */
    INCENDIARY_DEPLOYED,
    /**
     * A fragmentation / HE grenade detonated.
     */
    HE_GRENADE_DETONATED,
    /**
     * A player fired a firearm.
     */
    GUN_FIRED,
    /**
     * A player started or performed a firearm reload.
     */
    GUN_RELOADED,
    /**
     * A bullet penetrated a surface/wall and hit a target.
     */
    WALLBANG_HIT,
    /**
     * A dropped item entity disappeared due to damage (fire, lava, explosion, etc.)
     * or natural expiration. Attributes may contain {@code cause}, {@code detail},
     * {@code count}, and {@code entity_id}.
     */
    ITEM_DISAPPEARED,
    /**
     * Extensible custom action distinguished via {@link ExtraGameActionEvent#attributes()}.
     */
    CUSTOM
}
