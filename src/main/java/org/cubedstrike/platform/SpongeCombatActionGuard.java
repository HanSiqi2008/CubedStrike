// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.platform;

import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.combat.CombatActionContext;
import org.cubedstrike.api.combat.CombatActionGuard;
import org.cubedstrike.api.combat.CombatActionResult;
import org.cubedstrike.api.combat.CombatActionType;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.entity.InteractEntityEvent;
import org.spongepowered.api.event.item.inventory.InteractItemEvent;
import org.spongepowered.api.item.inventory.ItemStack;
import org.spongepowered.api.registry.RegistryTypes;

/**
 * Default Sponge API implementation of {@link CombatActionGuard} registered at
 * {@link PlatformSpecializedRegistry#PRIORITY_DEFAULT_SPONGE} ({@code 2000}).
 */
public final class SpongeCombatActionGuard implements CombatActionGuard {
    public static final String ID = "sponge";

    @Override
    public String id() {
        return ID;
    }

    @Listener
    public void onUseItem(final InteractItemEvent.Secondary event) {
        if (!PlatformSpecializedRegistry.isActiveCombatActionGuard(this)) {
            return;
        }
        final ServerPlayer player = event.cause().first(ServerPlayer.class).orElse(null);
        if (player == null) {
            return;
        }
        final ItemStack stack = event.itemStack().asMutable();
        final String itemId = stack.type().findKey(RegistryTypes.ITEM_TYPE)
                .map(Object::toString)
                .orElse(null);
        final CombatActionContext context = new CombatActionContext(
                ID, player.uniqueId(), CombatActionType.USE_ITEM, itemId, stack);
        if (PlatformSpecializedRegistry.dispatchCombatAction(this, context)
                == CombatActionResult.CANCEL) {
            event.setCancelled(true);
        }
    }

    @Listener
    public void onAttackEntity(final InteractEntityEvent.Primary event) {
        if (!PlatformSpecializedRegistry.isActiveCombatActionGuard(this)) {
            return;
        }
        final ServerPlayer player = event.cause().first(ServerPlayer.class).orElse(null);
        if (player == null) {
            return;
        }
        final CombatActionContext context = new CombatActionContext(
                ID, player.uniqueId(), CombatActionType.ATTACK, null, null);
        if (PlatformSpecializedRegistry.dispatchCombatAction(this, context)
                == CombatActionResult.CANCEL) {
            event.setCancelled(true);
        }
    }
}
