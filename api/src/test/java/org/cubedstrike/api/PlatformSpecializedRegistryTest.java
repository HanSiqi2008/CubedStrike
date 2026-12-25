// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.api;

import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionProvider;
import org.cubedstrike.api.action.ExtraGameActionType;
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

        // Order 1: NeoForge (GAMEPLATFORM) registers first, Sponge (BASE) registers second.
        PlatformSpecializedRegistry.registerDamageInfoProvider(
                neoforge, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);
        PlatformSpecializedRegistry.registerDamageInfoProvider(
                sponge, PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);

        assertSame(neoforge, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, neoforge.activations);
        assertEquals(0, neoforge.deactivations);
        assertEquals(0, sponge.activations);

        PlatformSpecializedRegistry.clear();

        // Order 2: Sponge (BASE) -> NeoForge (GAMEPLATFORM) -> TaCZ (GAMECONTENT).
        final RecordingProvider sponge2 = new RecordingProvider("sponge");
        final RecordingProvider neoforge2 = new RecordingProvider("neoforge");
        final RecordingProvider tacz = new RecordingProvider("tacz");

        PlatformSpecializedRegistry.registerDamageInfoProvider(
                sponge2, PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        assertSame(sponge2, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, sponge2.activations);

        PlatformSpecializedRegistry.registerDamageInfoProvider(
                neoforge2, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);
        assertSame(neoforge2, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, sponge2.deactivations);
        assertEquals(1, neoforge2.activations);

        PlatformSpecializedRegistry.registerDamageInfoProvider(
                tacz, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMECONTENT);
        assertSame(tacz, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, neoforge2.deactivations);
        assertEquals(1, tacz.activations);

        // Unregistering TaCZ falls back to NeoForge; unregistering NeoForge falls back to Sponge.
        assertTrue(PlatformSpecializedRegistry.unregisterDamageInfoProvider("tacz"));
        assertSame(neoforge2, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(1, tacz.deactivations);
        assertEquals(2, neoforge2.activations);

        assertTrue(PlatformSpecializedRegistry.unregisterDamageInfoProvider("neoforge"));
        assertFalse(PlatformSpecializedRegistry.unregisterDamageInfoProvider("neoforge"));
        assertSame(sponge2, PlatformSpecializedRegistry.activeDamageInfoProvider().orElseThrow());
        assertEquals(2, neoforge2.deactivations);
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

        PlatformSpecializedRegistry.registerDamageInfoProvider(
                neoforge, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);
        PlatformSpecializedRegistry.registerDamageInfoProvider(
                sponge, PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);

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
                sponge, PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        PlatformSpecializedRegistry.registerItemCreationProvider(
                neoforge, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);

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
                sponge, PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        PlatformSpecializedRegistry.registerArenaCleanupProvider(
                neoforge, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);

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
                sponge, PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        PlatformSpecializedRegistry.registerCombatActionGuard(
                neoforge, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);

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

    @Test
    void dispatchesExtraGameActionsOnlyFromActiveProvider() {
        final ExtraGameActionProvider noop = () -> "noop";
        final ExtraGameActionProvider neoforge = () -> "neoforge";
        final List<ExtraGameActionType> received = new ArrayList<>();

        PlatformSpecializedRegistry.setExtraGameActionHandler(event -> received.add(event.type()));
        PlatformSpecializedRegistry.registerExtraGameActionProvider(
                noop, PlatformSpecializedRegistry.IMPL_PRIORITY_BASE);
        PlatformSpecializedRegistry.registerExtraGameActionProvider(
                neoforge, PlatformSpecializedRegistry.IMPL_PRIORITY_GAMEPLATFORM);

        final ExtraGameActionEvent smoke = ExtraGameActionEvent.builder(
                        "neoforge", ExtraGameActionType.SMOKE_DEPLOYED)
                .worldKey("multiworldplatform:de_dust2")
                .position(10.0, 64.0, 20.0)
                .radius(4.5)
                .durationMs(18_000L)
                .build();

        PlatformSpecializedRegistry.dispatchExtraGameAction(noop, smoke);
        PlatformSpecializedRegistry.dispatchExtraGameAction(neoforge, smoke);

        assertEquals(List.of(ExtraGameActionType.SMOKE_DEPLOYED), received);
        assertTrue(PlatformSpecializedRegistry.unregisterExtraGameActionProvider("neoforge"));
        assertSame(noop, PlatformSpecializedRegistry.activeExtraGameActionProvider().orElseThrow());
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
