// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.world;

/**
 * Scope of arena entity cleanup requested between rounds or matches.
 */
public enum ArenaCleanupScope {
    /**
     * Dropped item entities on the ground.
     */
    DROPPED_ITEMS,
    /**
     * Projectiles and lingering tactical/effect entities (arrows, bullets, grenades, clouds).
     */
    PROJECTILES,
    /**
     * Both dropped items and projectiles/lingering entities.
     */
    ALL
}
