// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.platform;

import org.cubedstrike.api.action.ExtraGameActionProvider;

/**
 * Default no-op {@link ExtraGameActionProvider} registered at
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry#IMPL_PRIORITY_BASE}
 * when no platform or game-content mod supplies FPS tactical action events.
 */
public final class NoOpExtraGameActionProvider implements ExtraGameActionProvider {
    public static final String ID = "noop";

    @Override
    public String id() {
        return ID;
    }
}
