// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.platform;

import org.cubedstrike.api.world.ArenaCleanupProvider;
import org.cubedstrike.api.world.ArenaCleanupScope;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.entity.Entity;
import org.spongepowered.api.entity.Item;
import org.spongepowered.api.entity.projectile.arrow.Arrow;
import org.spongepowered.api.entity.projectile.arrow.SpectralArrow;
import org.spongepowered.api.world.server.ServerWorld;

import java.util.List;

/**
 * Default Sponge API implementation of {@link ArenaCleanupProvider} registered at
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry#PRIORITY_DEFAULT_SPONGE} ({@code 2000}).
 */
public final class SpongeArenaCleanupProvider implements ArenaCleanupProvider {
    public static final String ID = "sponge";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public int cleanup(final String worldKey, final ArenaCleanupScope scope) {
        final ResourceKey key;
        try {
            key = ResourceKey.resolve(worldKey);
        } catch (final IllegalArgumentException ignored) {
            return 0;
        }
        final ServerWorld world = Sponge.server().worldManager().world(key).orElse(null);
        if (world == null) {
            return 0;
        }
        final boolean clearItems = scope == ArenaCleanupScope.DROPPED_ITEMS
                || scope == ArenaCleanupScope.ALL;
        final boolean clearProjectiles = scope == ArenaCleanupScope.PROJECTILES
                || scope == ArenaCleanupScope.ALL;

        final List<? extends Entity> targets = world.entities().stream()
                .filter(entity -> (clearItems && entity instanceof Item)
                        || (clearProjectiles && (entity instanceof Arrow
                        || entity instanceof SpectralArrow)))
                .toList();
        for (final Entity entity : targets) {
            entity.remove();
        }
        return targets.size();
    }
}
