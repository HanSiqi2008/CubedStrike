// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import net.neoforged.neoforge.common.NeoForge;
import org.cubedstrike.api.PlatformSpecializedRegistry;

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
    private static final AtomicBoolean LISTENERS_ATTACHED = new AtomicBoolean(false);

    private CubedStrikeApiBridge() {
    }

    public static void register() {
        PlatformSpecializedRegistry.registerDamageInfoProvider(
                DAMAGE_PROVIDER,
                PlatformSpecializedRegistry.PRIORITY_PLATFORM_SPECIALIZED);
        PlatformSpecializedRegistry.registerItemCreationProvider(
                ITEM_CREATION_PROVIDER,
                PlatformSpecializedRegistry.PRIORITY_PLATFORM_SPECIALIZED);
        PlatformSpecializedRegistry.registerArenaCleanupProvider(
                ARENA_CLEANUP_PROVIDER,
                PlatformSpecializedRegistry.PRIORITY_PLATFORM_SPECIALIZED);
        if (LISTENERS_ATTACHED.compareAndSet(false, true)) {
            NeoForge.EVENT_BUS.addListener(DAMAGE_PROVIDER::onLivingIncomingDamage);
            NeoForge.EVENT_BUS.addListener(DAMAGE_PROVIDER::onLivingDeath);
        }
    }

    public static void unregister() {
        PlatformSpecializedRegistry.unregisterDamageInfoProvider(NeoForgeDamageInfoProvider.ID);
        PlatformSpecializedRegistry.unregisterItemCreationProvider(NeoForgeItemCreationProvider.ID);
        PlatformSpecializedRegistry.unregisterArenaCleanupProvider(NeoForgeArenaCleanupProvider.ID);
    }

    public static NeoForgeDamageInfoProvider damageProvider() {
        return DAMAGE_PROVIDER;
    }
}
