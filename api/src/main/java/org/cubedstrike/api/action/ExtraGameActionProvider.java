// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.action;

/**
 * Platform-level provider emitting FPS tactical/combat action events (smoke, flashbang,
 * incendiary, gunfire, reload, wallbang, etc.) via
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry#dispatchExtraGameAction}.
 *
 * <p>When no platform mod is installed, the host registers a no-op implementation at
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry#IMPL_PRIORITY_BASE}.</p>
 */
public interface ExtraGameActionProvider {
    String id();

    default void onActivated() {
    }

    default void onDeactivated() {
    }
}
