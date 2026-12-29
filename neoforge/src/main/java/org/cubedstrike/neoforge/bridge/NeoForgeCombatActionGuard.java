// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.api.combat.CombatActionContext;
import org.cubedstrike.api.combat.CombatActionGuard;
import org.cubedstrike.api.combat.CombatActionResult;
import org.cubedstrike.api.combat.CombatActionType;

import java.util.UUID;

/**
 * Platform-specialized NeoForge implementation of {@link CombatActionGuard} registered at
 * {@link PlatformSpecializedRegistry#IMPL_PRIORITY_GAMEPLATFORM}.
 *
 * <p>Intercepts server-side item right-click and melee attack events directly on NeoForge's
 * event bus, and exposes {@link #shouldCancel(UUID, CombatActionType, String, Object)} so
 * modded combat hooks (such as TaCZ {@code GunShootEvent}/{@code GunReloadEvent} or
 * LRTactical throw events) can plug into the exact same phase gating.</p>
 */
public final class NeoForgeCombatActionGuard implements CombatActionGuard {
    public static final String ID = "neoforge";

    @Override
    public String id() {
        return ID;
    }

    public void onRightClickItem(final PlayerInteractEvent.RightClickItem event) {
        if (!PlatformSpecializedRegistry.isActiveCombatActionGuard(this)) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer player) || player.isCreative()) {
            return;
        }
        final ItemStack stack = event.getItemStack();
        final String itemId = stack.isEmpty()
                ? null
                : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (this.shouldCancel(player.getUUID(), CombatActionType.USE_ITEM, itemId, stack)) {
            event.setCanceled(true);
        }
    }

    public void onAttackEntity(final AttackEntityEvent event) {
        if (!PlatformSpecializedRegistry.isActiveCombatActionGuard(this)) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer player) || player.isCreative()) {
            return;
        }
        final ItemStack stack = player.getMainHandItem();
        final String itemId = stack.isEmpty()
                ? null
                : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (this.shouldCancel(player.getUUID(), CombatActionType.ATTACK, itemId, stack)) {
            event.setCanceled(true);
        }
    }

    /**
     * Reusable synchronous guard check for NeoForge and modded firearm/throwable events
     * (e.g. {@link CombatActionType#SHOOT}, {@link CombatActionType#RELOAD},
     * {@link CombatActionType#THROW}).
     */
    public boolean shouldCancel(
            final UUID playerId,
            final CombatActionType actionType,
            final String itemId,
            final Object nativeItemStack
    ) {
        if (!PlatformSpecializedRegistry.isActiveCombatActionGuard(this)) {
            return false;
        }
        final CombatActionContext context = new CombatActionContext(
                ID, playerId, actionType, itemId, nativeItemStack);
        return PlatformSpecializedRegistry.dispatchCombatAction(this, context)
                == CombatActionResult.CANCEL;
    }
}
