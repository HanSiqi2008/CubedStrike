// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.cubedstrike.api.world.ArenaCleanupProvider;
import org.cubedstrike.api.world.ArenaCleanupScope;

import java.util.ArrayList;
import java.util.List;

/**
 * Platform-specialized NeoForge implementation of {@link ArenaCleanupProvider} registered at
 * {@link org.cubedstrike.api.PlatformSpecializedRegistry#PRIORITY_PLATFORM_SPECIALIZED} ({@code 1000}).
 *
 * <p>Cleans dropped {@link ItemEntity} instances as well as all {@link Projectile} subclasses
 * (covering vanilla projectiles plus modded bullets/throwables such as TaCZ/LRTactical) and
 * {@link AreaEffectCloud} entities.</p>
 */
public final class NeoForgeArenaCleanupProvider implements ArenaCleanupProvider {
    public static final String ID = "neoforge";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public int cleanup(final String worldKey, final ArenaCleanupScope scope) {
        final MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return 0;
        }
        final ResourceLocation location = ResourceLocation.tryParse(worldKey);
        if (location == null) {
            return 0;
        }
        final ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, location);
        final ServerLevel level = server.getLevel(dimension);
        if (level == null) {
            return 0;
        }
        final boolean clearItems = scope == ArenaCleanupScope.DROPPED_ITEMS
                || scope == ArenaCleanupScope.ALL;
        final boolean clearProjectiles = scope == ArenaCleanupScope.PROJECTILES
                || scope == ArenaCleanupScope.ALL;

        final List<Entity> targets = new ArrayList<>();
        for (final Entity entity : level.getAllEntities()) {
            if (clearItems && entity instanceof ItemEntity) {
                targets.add(entity);
            } else if (clearProjectiles
                    && (entity instanceof Projectile || entity instanceof AreaEffectCloud)) {
                targets.add(entity);
            }
        }
        for (final Entity entity : targets) {
            entity.discard();
        }
        return targets.size();
    }
}
