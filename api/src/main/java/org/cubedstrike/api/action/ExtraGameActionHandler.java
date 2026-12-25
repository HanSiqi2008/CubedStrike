// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.action;

/**
 * Host-side listener receiving {@link ExtraGameActionEvent} instances from the active
 * {@link ExtraGameActionProvider} so the host plugin owns per-round action state and cleanup.
 */
public interface ExtraGameActionHandler {
    void onExtraGameAction(ExtraGameActionEvent event);
}
