// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api;

import org.cubedstrike.api.combat.CombatActionContext;
import org.cubedstrike.api.combat.CombatActionGuard;
import org.cubedstrike.api.combat.CombatActionResult;
import org.cubedstrike.api.combat.CombatActionType;
import org.cubedstrike.api.damage.DamageEventHandler;
import org.cubedstrike.api.damage.DamageInfo;
import org.cubedstrike.api.damage.DamageInfoProvider;
import org.cubedstrike.api.damage.DamageResult;
import org.cubedstrike.api.damage.DeathInfo;
import org.cubedstrike.api.damage.HitZone;
import org.cubedstrike.api.item.ItemCreationProvider;
import org.cubedstrike.api.item.ItemCreationSpec;
import org.cubedstrike.api.world.ArenaCleanupProvider;
import org.cubedstrike.api.world.ArenaCleanupScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PlatformSpecializedRegistryTest {
    @AfterEach
    void tearDown() {
        PlatformSpecializedRegistry.clear();
    }

    @Test
    void lowerNumericPriorityWinsRegardlessOfRegistrationOrder() {
        final RecordingProvider neoforge = new RecordingProvider("neoforge");
        final RecordingProvider sponge = new RecordingProvider("sponge");

        // Order 1: NeoForge (1000) registers first, Sponge (2000) registers second.
        PlatformSpecializedRegistry.registerDamageInfoProvider(
                neoforge, PlatformSpecializedRegistry.PRIORITY_PLATFORM_SPECIALIZED);
        PlatformSpecializedRegistry.registerDamageInfoProvider(
                sponge, PlatformSpecializedRegistry.PRIORITY_DEFAULT_SPONGE);

        assertSame(neoforge, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, neoforge.activations);
        assertEquals(0, neoforge.deactivations);
        assertEquals(0, sponge.activations);

        PlatformSpecializedRegistry.clear();

        // Order 2: Sponge (2000) registers first, NeoForge (1000) registers second.
        final RecordingProvider sponge2 = new RecordingProvider("sponge");
        final RecordingProvider neoforge2 = new RecordingProvider("neoforge");

        PlatformSpecializedRegistry.registerDamageInfoProvider(
                sponge2, PlatformSpecializedRegistry.PRIORITY_DEFAULT_SPONGE);
        assertSame(sponge2, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, sponge2.activations);

        PlatformSpecializedRegistry.registerDamageInfoProvider(
                neoforge2, PlatformSpecializedRegistry.PRIORITY_PLATFORM_SPECIALIZED);
        assertSame(neoforge2, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, sponge2.deactivations);
        assertEquals(1, neoforge2.activations);

        // Unregistering NeoForge promotes Sponge back to active.
        assertTrue(PlatformSpecializedRegistry.unregisterDamageInfoProvider("neoforge"));
        assertFalse(PlatformSpecializedRegistry.unregisterDamageInfoProvider("neoforge"));
        assertSame(sponge2, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, neoforge2.deactivations);
        assertEquals(2, sponge2.activations);
    }

    @Test
    void dispatchesOnlyFromActiveProviderAndPreventsDuplicateHandling() {
        final RecordingProvider neoforge = new RecordingProvider("neoforge");
        final RecordingProvider sponge = new RecordingProvider("sponge");
        final List<String> receivedDamageProviders = new ArrayList<>();
        final List<String> receivedDeathProviders = new ArrayList<>();

        PlatformSpecializedRegistry.setDamageHandler(new DamageEventHandler() {
            @Override
            public DamageResult onDamage(final DamageInfo info) {
                receivedDamageProviders.add(info.providerId());
                return info.isHeadshot() ? DamageResult.ALLOW : DamageResult.CANCEL;
            }

            @Override
            public void onDeath(final DeathInfo info) {
                receivedDeathProviders.add(info.providerId());
            }
        });

        PlatformSpecializedRegistry.registerDamageInfoProvider(neoforge, 1000);
        PlatformSpecializedRegistry.registerDamageInfoProvider(sponge, 2000);

        final UUID victim = UUID.randomUUID();
        final UUID attacker = UUID.randomUUID();

        final DamageInfo spongeDamage = DamageInfo.builder("sponge", victim)
                .attackerId(attacker)
                .baseDamage(10.0d)
                .finalDamage(10.0d)
                .build();
        final DamageInfo neoforgeHeadshot = DamageInfo.builder("neoforge", victim)
                .attackerId(attacker)
                .hitZone(HitZone.HEAD)
                .zoneMultiplier(2.0d)
                .baseDamage(6.0d)
                .finalDamage(12.0d)
                .weaponId("mcs2:cs_ak47")
                .multiplier("headshot", 2.0d)
                .tag("armor_piercing")
                .build();

        // Standby Sponge provider is ignored (PASS) and never reaches the handler.
        assertEquals(DamageResult.PASS,
                PlatformSpecializedRegistry.dispatchDamage(sponge, spongeDamage));
        PlatformSpecializedRegistry.dispatchDeath(sponge,
                new DeathInfo("sponge", victim, attacker, true, null));

        // Active NeoForge provider is synchronously dispatched.
        assertEquals(DamageResult.ALLOW,
                PlatformSpecializedRegistry.dispatchDamage(neoforge, neoforgeHeadshot));
        PlatformSpecializedRegistry.dispatchDeath(neoforge,
                new DeathInfo("neoforge", victim, attacker, true, neoforgeHeadshot));

        assertEquals(List.of("neoforge"), receivedDamageProviders);
        assertEquals(List.of("neoforge"), receivedDeathProviders);
        assertEquals(2.0d, neoforgeHeadshot.multiplier("headshot").orElseThrow());
        assertTrue(neoforgeHeadshot.hasTag("armor_piercing"));
    }

    @Test
    void delegatesItemCreationToHighestPriorityProvider() {
        final ItemCreationProvider sponge = new ItemCreationProvider() {
            @Override
            public String id() {
                return "sponge";
            }

            @Override
            public java.util.Optional<Object> createNativeItemStack(
                    final UUID contextPlayerId, final ItemCreationSpec spec) {
                return java.util.Optional.of("sponge:" + spec.fullSpec());
            }
        };
        final ItemCreationProvider neoforge = new ItemCreationProvider() {
            @Override
            public String id() {
                return "neoforge";
            }

            @Override
            public java.util.Optional<Object> createNativeItemStack(
                    final UUID contextPlayerId, final ItemCreationSpec spec) {
                return java.util.Optional.of("neoforge:" + spec.fullSpec());
            }
        };

        PlatformSpecializedRegistry.registerItemCreationProvider(
                sponge, PlatformSpecializedRegistry.PRIORITY_DEFAULT_SPONGE);
        PlatformSpecializedRegistry.registerItemCreationProvider(
                neoforge, PlatformSpecializedRegistry.PRIORITY_PLATFORM_SPECIALIZED);

        final ItemCreationSpec spec = new ItemCreationSpec(
                "tacz:modern_kinetic_gun", "[minecraft:custom_data={GunId:\"mcs2:cs_ak47\"}]", 1);
        assertEquals("neoforge:" + spec.fullSpec(),
                PlatformSpecializedRegistry.createNativeItemStack(null, spec).orElseThrow());

        assertTrue(PlatformSpecializedRegistry.unregisterItemCreationProvider("neoforge"));
        assertEquals("sponge:" + spec.fullSpec(),
                PlatformSpecializedRegistry.createNativeItemStack(UUID.randomUUID(), spec).orElseThrow());
    }

    @Test
    void delegatesArenaCleanupToHighestPriorityProvider() {
        final ArenaCleanupProvider sponge = new ArenaCleanupProvider() {
            @Override
            public String id() {
                return "sponge";
            }

            @Override
            public int cleanup(final String worldKey, final ArenaCleanupScope scope) {
                return 2;
            }
        };
        final ArenaCleanupProvider neoforge = new ArenaCleanupProvider() {
            @Override
            public String id() {
                return "neoforge";
            }

            @Override
            public int cleanup(final String worldKey, final ArenaCleanupScope scope) {
                return 7;
            }
        };

        PlatformSpecializedRegistry.registerArenaCleanupProvider(
                sponge, PlatformSpecializedRegistry.PRIORITY_DEFAULT_SPONGE);
        PlatformSpecializedRegistry.registerArenaCleanupProvider(
                neoforge, PlatformSpecializedRegistry.PRIORITY_PLATFORM_SPECIALIZED);

        assertEquals(7, PlatformSpecializedRegistry.cleanupArena(
                "multiworldplatform:de_dust2", ArenaCleanupScope.PROJECTILES));

        assertTrue(PlatformSpecializedRegistry.unregisterArenaCleanupProvider("neoforge"));
        assertEquals(2, PlatformSpecializedRegistry.cleanupArena(
                "multiworldplatform:de_dust2", ArenaCleanupScope.PROJECTILES));
    }

    @Test
    void dispatchesCombatActionOnlyFromActiveGuard() {
        final CombatActionGuard sponge = () -> "sponge";
        final CombatActionGuard neoforge = () -> "neoforge";
        final List<CombatActionType> handled = new ArrayList<>();

        PlatformSpecializedRegistry.setCombatActionHandler(ctx -> {
            handled.add(ctx.actionType());
            return ctx.actionType() == CombatActionType.SHOOT
                    ? CombatActionResult.CANCEL
                    : CombatActionResult.ALLOW;
        });

        PlatformSpecializedRegistry.registerCombatActionGuard(
                sponge, PlatformSpecializedRegistry.PRIORITY_DEFAULT_SPONGE);
        PlatformSpecializedRegistry.registerCombatActionGuard(
                neoforge, PlatformSpecializedRegistry.PRIORITY_PLATFORM_SPECIALIZED);

        final UUID playerId = UUID.randomUUID();
        assertEquals(CombatActionResult.PASS,
                PlatformSpecializedRegistry.dispatchCombatAction(sponge,
                        new CombatActionContext("sponge", playerId,
                                CombatActionType.USE_ITEM, "minecraft:clock", null)));
        assertEquals(CombatActionResult.CANCEL,
                PlatformSpecializedRegistry.dispatchCombatAction(neoforge,
                        new CombatActionContext("neoforge", playerId,
                                CombatActionType.SHOOT, "tacz:modern_kinetic_gun", null)));
        assertEquals(List.of(CombatActionType.SHOOT), handled);

        assertTrue(PlatformSpecializedRegistry.unregisterCombatActionGuard("neoforge"));
        assertEquals(CombatActionResult.ALLOW,
                PlatformSpecializedRegistry.dispatchCombatAction(sponge,
                        new CombatActionContext("sponge", playerId,
                                CombatActionType.USE_ITEM, "minecraft:clock", null)));
        assertEquals(List.of(CombatActionType.SHOOT, CombatActionType.USE_ITEM), handled);
    }

    private static final class RecordingProvider implements DamageInfoProvider {
        private final String id;
        private int activations;
        private int deactivations;

        private RecordingProvider(final String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return this.id;
        }

        @Override
        public void onActivated() {
            this.activations++;
        }

        @Override
        public void onDeactivated() {
            this.deactivations++;
        }
    }
}
