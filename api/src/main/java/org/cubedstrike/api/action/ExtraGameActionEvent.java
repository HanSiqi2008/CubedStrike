// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.action;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable FPS tactical/combat action event dispatched to the host plugin so the host
 * can maintain per-round action history and clear it at the end of each round.
 */
public record ExtraGameActionEvent(
        String providerId,
        ExtraGameActionType type,
        String worldKey,
        UUID actorId,
        UUID targetId,
        double x,
        double y,
        double z,
        double radius,
        long durationMs,
        long timestampMs,
        String itemOrWeaponId,
        Map<String, String> attributes
) {
    public ExtraGameActionEvent {
        Objects.requireNonNull(providerId, "providerId");
        if (providerId.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        Objects.requireNonNull(type, "type");
        if (radius < 0.0d) {
            throw new IllegalArgumentException("radius must be >= 0");
        }
        if (durationMs < 0L) {
            throw new IllegalArgumentException("durationMs must be >= 0");
        }
        attributes = attributes == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }

    public boolean hasPosition() {
        return !Double.isNaN(this.x) && !Double.isNaN(this.y) && !Double.isNaN(this.z);
    }

    public boolean isActiveAt(final long nowMs) {
        return this.durationMs <= 0L || (nowMs - this.timestampMs) <= this.durationMs;
    }

    public static Builder builder(final String providerId, final ExtraGameActionType type) {
        return new Builder(providerId, type);
    }

    public static final class Builder {
        private final String providerId;
        private final ExtraGameActionType type;
        private String worldKey;
        private UUID actorId;
        private UUID targetId;
        private double x = Double.NaN;
        private double y = Double.NaN;
        private double z = Double.NaN;
        private double radius;
        private long durationMs;
        private long timestampMs = System.currentTimeMillis();
        private String itemOrWeaponId;
        private final Map<String, String> attributes = new LinkedHashMap<>();

        private Builder(final String providerId, final ExtraGameActionType type) {
            this.providerId = Objects.requireNonNull(providerId, "providerId");
            this.type = Objects.requireNonNull(type, "type");
        }

        public Builder worldKey(final String worldKey) {
            this.worldKey = worldKey;
            return this;
        }

        public Builder actorId(final UUID actorId) {
            this.actorId = actorId;
            return this;
        }

        public Builder targetId(final UUID targetId) {
            this.targetId = targetId;
            return this;
        }

        public Builder position(final double x, final double y, final double z) {
            this.x = x;
            this.y = y;
            this.z = z;
            return this;
        }

        public Builder radius(final double radius) {
            this.radius = radius;
            return this;
        }

        public Builder durationMs(final long durationMs) {
            this.durationMs = durationMs;
            return this;
        }

        public Builder timestampMs(final long timestampMs) {
            this.timestampMs = timestampMs;
            return this;
        }

        public Builder itemOrWeaponId(final String itemOrWeaponId) {
            this.itemOrWeaponId = itemOrWeaponId;
            return this;
        }

        public Builder attribute(final String key, final String value) {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(value, "value");
            this.attributes.put(key, value);
            return this;
        }

        public ExtraGameActionEvent build() {
            return new ExtraGameActionEvent(
                    this.providerId,
                    this.type,
                    this.worldKey,
                    this.actorId,
                    this.targetId,
                    this.x,
                    this.y,
                    this.z,
                    this.radius,
                    this.durationMs,
                    this.timestampMs,
                    this.itemOrWeaponId,
                    this.attributes
            );
        }
    }
}
