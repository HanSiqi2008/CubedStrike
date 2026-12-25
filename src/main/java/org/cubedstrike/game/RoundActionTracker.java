// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Host-owned per-round store of {@link ExtraGameActionEvent} instances for an arena.
 * Cleared at the end of every round (and on round start / arena close).
 */
public final class RoundActionTracker {
    private final List<ExtraGameActionEvent> actions = new ArrayList<>();

    public void record(final ExtraGameActionEvent event) {
        this.actions.add(Objects.requireNonNull(event, "event"));
    }

    public List<ExtraGameActionEvent> actions() {
        return Collections.unmodifiableList(this.actions);
    }

    public boolean isInActiveSmoke(final double x, final double y, final double z,
            final long nowMs) {
        if (this.actions.isEmpty()) {
            return false;
        }
        boolean inside = false;
        for (final ExtraGameActionEvent event : this.actions) {
            if (!event.hasPosition() || event.radius() <= 0.0d) {
                continue;
            }
            final double dx = x - event.x();
            final double dy = y - event.y();
            final double dz = z - event.z();
            final double distSq = dx * dx + dy * dy + dz * dz;
            final double rSq = event.radius() * event.radius();
            if (event.type() == ExtraGameActionType.SMOKE_DEPLOYED
                    && event.isActiveAt(nowMs) && distSq <= rSq) {
                inside = true;
            } else if (event.type() == ExtraGameActionType.SMOKE_CLEARED && distSq <= rSq) {
                inside = false;
            }
        }
        return inside;
    }

    public void clear() {
        this.actions.clear();
    }
}
