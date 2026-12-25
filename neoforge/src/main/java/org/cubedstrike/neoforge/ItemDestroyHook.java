// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.item.ItemEntity;

import java.util.function.BiConsumer;

/**
 * Decoupled static hook invoked by {@code ItemEntityMixin} when a dropped item
 * entity is destroyed by damage. Keeps the Mixin free of any direct reference
 * to {@code org.cubedstrike.api.*}.
 */
public final class ItemDestroyHook {
    private static volatile BiConsumer<ItemEntity, DamageSource> handler;

    private ItemDestroyHook() {
    }

    public static void setHandler(final BiConsumer<ItemEntity, DamageSource> newHandler) {
        handler = newHandler;
    }

    public static void onDestroyed(final ItemEntity entity, final DamageSource source) {
        final BiConsumer<ItemEntity, DamageSource> current = handler;
        if (current != null) {
            current.accept(entity, source);
        }
    }
}
