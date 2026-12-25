// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionProvider;

/**
 * Platform-specialized NeoForge implementation of {@link ExtraGameActionProvider} registered at
 * {@link PlatformSpecializedRegistry#IMPL_PRIORITY_GAMEPLATFORM}.
 *
 * <p>Provides {@link #emit(ExtraGameActionEvent)} so NeoForge or modded tactical hooks
 * (smoke clouds, flashbangs, gunfire, reloads, wallbangs) can push events into the host
 * plugin's per-round action tracker.</p>
 */
public final class NeoForgeExtraGameActionProvider implements ExtraGameActionProvider {
    public static final String ID = "neoforge";

    @Override
    public String id() {
        return ID;
    }

    public void emit(final ExtraGameActionEvent event) {
        PlatformSpecializedRegistry.dispatchExtraGameAction(this, event);
    }
}
