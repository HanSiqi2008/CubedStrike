// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.damage;

/**
 * Platform-level damage & death event provider (e.g. default Sponge implementation or
 * specialized NeoForge/TaCZ implementation).
 *
 * <p>Multiple providers may be registered with different priorities in
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry}. Only the single highest-priority
 * (lowest numeric priority value) provider is active at any time.</p>
 */
public interface DamageInfoProvider {
    /**
     * Stable unique identifier for this provider (e.g. {@code "sponge"}, {@code "neoforge"}).
     */
    String id();

    /**
     * Invoked when this provider becomes the active provider in the registry.
     */
    default void onActivated() {
    }

    /**
     * Invoked when this provider is superseded by a higher-priority provider or unregistered.
     */
    default void onDeactivated() {
    }
}
