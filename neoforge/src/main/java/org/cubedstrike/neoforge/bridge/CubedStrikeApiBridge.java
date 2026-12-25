// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import net.neoforged.neoforge.common.NeoForge;
import org.cubedstrike.api.PlatformSpecializedRegistry;
import org.cubedstrike.neoforge.ItemDestroyHook;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Isolated bridge class loaded only after {@link PlatformSpecializedRegistry} is confirmed
 * present on the classpath.
 */
public final class CubedStrikeApiBridge {
    private static final NeoForgeDamageInfoProvider DAMAGE_PROVIDER =
            new NeoForgeDamageInfoProvider();
    private static final NeoForgeItemCreationProvider ITEM_CREATION_PROVIDER =
            new NeoForgeItemCreationProvider();
    private static final NeoForgeArenaCleanupProvider ARENA_CLEANUP_PROVIDER =
            new NeoForgeArenaCleanupProvider();
    private static final NeoForgeCombatActionGuard COMBAT_ACTION_GUARD =
            new NeoForgeCombatActionGuard();
    private static final NeoForgeExtraGameActionProvider EXTRA_GAME_ACTION_PROVIDER =
            new NeoForgeExtraGameActionProvider();
    private static final AtomicBoolean LISTENERS_ATTACHED = new AtomicBoolean(false);

    private CubedStrikeApiBridge() {
    }

    public static void register() {
        PlatformSpecializedRegistry.registerDamageInfoProvider(
                DAMAGE_PROVIDER,
                PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);
        PlatformSpecializedRegistry.registerItemCreationProvider(
                ITEM_CREATION_PROVIDER,
                PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);
        PlatformSpecializedRegistry.registerArenaCleanupProvider(
                ARENA_CLEANUP_PROVIDER,
                PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);
        PlatformSpecializedRegistry.registerCombatActionGuard(
                COMBAT_ACTION_GUARD,
                PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);
        PlatformSpecializedRegistry.registerExtraGameActionProvider(
                EXTRA_GAME_ACTION_PROVIDER,
                PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);
        ItemDestroyHook.setHandler(EXTRA_GAME_ACTION_PROVIDER::onItemDestroyed);
        if (LISTENERS_ATTACHED.compareAndSet(false, true)) {
            NeoForge.EVENT_BUS.addListener(DAMAGE_PROVIDER::onLivingIncomingDamage);
            NeoForge.EVENT_BUS.addListener(DAMAGE_PROVIDER::onLivingDeath);
            NeoForge.EVENT_BUS.addListener(COMBAT_ACTION_GUARD::onRightClickItem);
            NeoForge.EVENT_BUS.addListener(COMBAT_ACTION_GUARD::onAttackEntity);
            NeoForge.EVENT_BUS.addListener(EXTRA_GAME_ACTION_PROVIDER::onMobEffectAdded);
            NeoForge.EVENT_BUS.addListener(EXTRA_GAME_ACTION_PROVIDER::onEntityJoinLevel);
            NeoForge.EVENT_BUS.addListener(EXTRA_GAME_ACTION_PROVIDER::onServerTick);
            NeoForge.EVENT_BUS.addListener(EXTRA_GAME_ACTION_PROVIDER::onEntityLeaveLevel);
            NeoForge.EVENT_BUS.addListener(EXTRA_GAME_ACTION_PROVIDER::onItemExpire);
            TaczCompatBridge.tryAttach(
                    DAMAGE_PROVIDER, COMBAT_ACTION_GUARD, EXTRA_GAME_ACTION_PROVIDER);
        }
    }

    public static void unregister() {
        ItemDestroyHook.setHandler(null);
        PlatformSpecializedRegistry.unregisterDamageInfoProvider(NeoForgeDamageInfoProvider.ID);
        PlatformSpecializedRegistry.unregisterItemCreationProvider(NeoForgeItemCreationProvider.ID);
        PlatformSpecializedRegistry.unregisterArenaCleanupProvider(NeoForgeArenaCleanupProvider.ID);
        PlatformSpecializedRegistry.unregisterCombatActionGuard(NeoForgeCombatActionGuard.ID);
        PlatformSpecializedRegistry.unregisterExtraGameActionProvider(
                NeoForgeExtraGameActionProvider.ID);
        DAMAGE_PROVIDER.clearPending();
        EXTRA_GAME_ACTION_PROVIDER.clearTracked();
    }

    public static NeoForgeDamageInfoProvider damageProvider() {
        return DAMAGE_PROVIDER;
    }

    public static NeoForgeCombatActionGuard combatActionGuard() {
        return COMBAT_ACTION_GUARD;
    }

    public static NeoForgeExtraGameActionProvider extraGameActionProvider() {
        return EXTRA_GAME_ACTION_PROVIDER;
    }
}
