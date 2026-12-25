// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.world;

/**
 * Platform-level arena entity cleanup provider.
 *
 * <p>The default Sponge implementation cleans vanilla dropped items and arrows, while
 * a higher-priority NeoForge implementation cleans all {@code Projectile} subclasses
 * (including modded bullets/throwables) and lingering effect clouds.</p>
 */
public interface ArenaCleanupProvider {
    /**
     * Stable unique identifier for this provider (e.g. {@code "sponge"}, {@code "neoforge"}).
     */
    String id();

    /**
     * Removes matching entities from the specified loaded world.
     *
     * @param worldKey namespaced dimension key (e.g. {@code "multiworldplatform:de_dust2"})
     * @param scope    which categories of entities to remove
     * @return number of entities removed
     */
    int cleanup(String worldKey, ArenaCleanupScope scope);

    default void onActivated() {
    }

    default void onDeactivated() {
    }
}
