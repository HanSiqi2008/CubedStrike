// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.game;

import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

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

    public boolean isPlayerFlashed(final UUID playerId, final long nowMs) {
        return this.remainingFlashMs(playerId, nowMs) > 0L;
    }

    public long remainingFlashMs(final UUID playerId, final long nowMs) {
        if (playerId == null || this.actions.isEmpty()) {
            return 0L;
        }
        long maxRemaining = 0L;
        for (int i = this.actions.size() - 1; i >= 0; i--) {
            final ExtraGameActionEvent event = this.actions.get(i);
            if (event.type() == ExtraGameActionType.PLAYER_FLASHED
                    && playerId.equals(event.targetId())
                    && event.isActiveAt(nowMs)) {
                final long remaining = (event.timestampMs() + event.durationMs()) - nowMs;
                if (remaining > maxRemaining) {
                    maxRemaining = remaining;
                }
            }
        }
        return maxRemaining;
    }

    public List<ExtraGameActionEvent> activeSmokes(final long nowMs) {
        if (this.actions.isEmpty()) {
            return List.of();
        }
        final List<ExtraGameActionEvent> active = new ArrayList<>();
        for (final ExtraGameActionEvent event : this.actions) {
            if (!event.hasPosition() || event.radius() <= 0.0d) {
                continue;
            }
            if (event.type() == ExtraGameActionType.SMOKE_DEPLOYED && event.isActiveAt(nowMs)) {
                active.add(event);
            } else if (event.type() == ExtraGameActionType.SMOKE_CLEARED) {
                final double rSq = event.radius() * event.radius();
                active.removeIf(smoke -> {
                    final double dx = smoke.x() - event.x();
                    final double dy = smoke.y() - event.y();
                    final double dz = smoke.z() - event.z();
                    return (dx * dx + dy * dy + dz * dz) <= rSq;
                });
            }
        }
        return active;
    }

    public boolean reloadedRecently(final UUID playerId, final long nowMs,
            final long windowMs) {
        if (playerId == null || this.actions.isEmpty()) {
            return false;
        }
        for (int i = this.actions.size() - 1; i >= 0; i--) {
            final ExtraGameActionEvent event = this.actions.get(i);
            if (event.type() == ExtraGameActionType.GUN_RELOADED
                    && playerId.equals(event.actorId())
                    && (nowMs - event.timestampMs()) <= windowMs) {
                return true;
            }
        }
        return false;
    }

    public int shotsFired(final UUID playerId) {
        if (playerId == null || this.actions.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (final ExtraGameActionEvent event : this.actions) {
            if (event.type() == ExtraGameActionType.GUN_FIRED
                    && playerId.equals(event.actorId())) {
                count++;
            }
        }
        return count;
    }

    public void clear() {
        this.actions.clear();
    }
}
