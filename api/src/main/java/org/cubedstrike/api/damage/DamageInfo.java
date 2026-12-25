// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api.damage;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;

/**
 * Platform-agnostic, immutable damage payload emitted by the active {@link DamageInfoProvider}.
 */
public record DamageInfo(
        String providerId,
        UUID victimId,
        UUID attackerId,
        String damageTypeId,
        boolean explosion,
        double baseDamage,
        double finalDamage,
        HitZone hitZone,
        double zoneMultiplier,
        String weaponId,
        Map<String, Double> multipliers,
        Set<String> tags
) {
    public DamageInfo {
        Objects.requireNonNull(providerId, "providerId");
        if (providerId.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
        }
        Objects.requireNonNull(victimId, "victimId");
        hitZone = hitZone == null ? HitZone.UNKNOWN : hitZone;
        multipliers = multipliers == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(multipliers));
        tags = tags == null
                ? Set.of()
                : Collections.unmodifiableSet(new LinkedHashSet<>(tags));
    }

    public boolean isHeadshot() {
        return this.hitZone == HitZone.HEAD;
    }

    public OptionalDouble multiplier(final String name) {
        final Double value = this.multipliers.get(name);
        return value == null ? OptionalDouble.empty() : OptionalDouble.of(value);
    }

    public boolean hasTag(final String tag) {
        return this.tags.contains(tag);
    }

    public static Builder builder(final String providerId, final UUID victimId) {
        return new Builder(providerId, victimId);
    }

    public static final class Builder {
        private final String providerId;
        private final UUID victimId;
        private UUID attackerId;
        private String damageTypeId;
        private boolean explosion;
        private double baseDamage = Double.NaN;
        private double finalDamage = Double.NaN;
        private HitZone hitZone = HitZone.UNKNOWN;
        private double zoneMultiplier = 1.0d;
        private String weaponId;
        private final Map<String, Double> multipliers = new LinkedHashMap<>();
        private final Set<String> tags = new LinkedHashSet<>();

        private Builder(final String providerId, final UUID victimId) {
            this.providerId = Objects.requireNonNull(providerId, "providerId");
            this.victimId = Objects.requireNonNull(victimId, "victimId");
        }

        public Builder attackerId(final UUID attackerId) {
            this.attackerId = attackerId;
            return this;
        }

        public Builder damageTypeId(final String damageTypeId) {
            this.damageTypeId = damageTypeId;
            return this;
        }

        public Builder explosion(final boolean explosion) {
            this.explosion = explosion;
            return this;
        }

        public Builder baseDamage(final double baseDamage) {
            this.baseDamage = baseDamage;
            return this;
        }

        public Builder finalDamage(final double finalDamage) {
            this.finalDamage = finalDamage;
            return this;
        }

        public Builder hitZone(final HitZone hitZone) {
            this.hitZone = hitZone == null ? HitZone.UNKNOWN : hitZone;
            return this;
        }

        public Builder zoneMultiplier(final double zoneMultiplier) {
            this.zoneMultiplier = zoneMultiplier;
            return this;
        }

        public Builder weaponId(final String weaponId) {
            this.weaponId = weaponId;
            return this;
        }

        public Builder multiplier(final String name, final double value) {
            Objects.requireNonNull(name, "name");
            this.multipliers.put(name, value);
            return this;
        }

        public Builder tag(final String tag) {
            Objects.requireNonNull(tag, "tag");
            this.tags.add(tag);
            return this;
        }

        public DamageInfo build() {
            return new DamageInfo(
                    this.providerId,
                    this.victimId,
                    this.attackerId,
                    this.damageTypeId,
                    this.explosion,
                    this.baseDamage,
                    this.finalDamage,
                    this.hitZone,
                    this.zoneMultiplier,
                    this.weaponId,
                    this.multipliers,
                    this.tags
            );
        }
    }
}
