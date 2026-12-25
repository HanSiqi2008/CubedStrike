// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.neoforge.bridge;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.fml.LogicalSide;
import net.neoforged.neoforge.common.NeoForge;
import org.cubedstrike.api.action.ExtraGameActionEvent;
import org.cubedstrike.api.action.ExtraGameActionType;
import org.cubedstrike.api.combat.CombatActionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Reflection-backed optional integration for TaCZ (Timeless & Classics Zero) 1.21.1.
 *
 * <p>Keeps {@code :neoforge} buildable with zero compile-time dependency on TaCZ while
 * automatically hooking TaCZ's server-side events when TaCZ is installed:</p>
 * <ul>
 *   <li>{@code EntityHurtByGunEvent.Pre} -> headshot, multiplier, base damage &amp; weapon id</li>
 *   <li>{@code GunShootEvent} -> blocks firing in LOBBY/PREPARE via {@link NeoForgeCombatActionGuard}</li>
 *   <li>{@code GunFireEvent} -> emits {@link ExtraGameActionType#GUN_FIRED}</li>
 *   <li>{@code GunReloadEvent} -> blocks reload in LOBBY/PREPARE or emits {@link ExtraGameActionType#GUN_RELOADED}</li>
 * </ul>
 */
public final class TaczCompatBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger(TaczCompatBridge.class);

    private static final String HURT_PRE_CLASS =
            "com.tacz.guns.api.event.common.EntityHurtByGunEvent$Pre";
    private static final String SHOOT_EVENT_CLASS =
            "com.tacz.guns.api.event.common.GunShootEvent";
    private static final String FIRE_EVENT_CLASS =
            "com.tacz.guns.api.event.common.GunFireEvent";
    private static final String RELOAD_EVENT_CLASS =
            "com.tacz.guns.api.event.common.GunReloadEvent";
    private static final String IGUN_CLASS =
            "com.tacz.guns.api.item.IGun";

    private static volatile Method getIGunOrNullMethod;
    private static volatile Method getGunIdMethod;

    private TaczCompatBridge() {
    }

    public static void tryAttach(
            final NeoForgeDamageInfoProvider damageProvider,
            final NeoForgeCombatActionGuard combatGuard,
            final NeoForgeExtraGameActionProvider extraActions
    ) {
        final ClassLoader loader = TaczCompatBridge.class.getClassLoader();
        final Class<? extends Event> hurtPreClass = loadEventClass(HURT_PRE_CLASS, loader);
        if (hurtPreClass == null) {
            LOGGER.info("TaCZ not detected; skipping TaCZ combat hooks.");
            return;
        }
        try {
            initGunIdAccessors(loader);
            attachHurtPre(hurtPreClass, damageProvider);
            final Class<? extends Event> shootClass = loadEventClass(SHOOT_EVENT_CLASS, loader);
            if (shootClass != null) {
                attachShoot(shootClass, combatGuard);
            }
            final Class<? extends Event> fireClass = loadEventClass(FIRE_EVENT_CLASS, loader);
            if (fireClass != null) {
                attachFire(fireClass, extraActions);
            }
            final Class<? extends Event> reloadClass = loadEventClass(RELOAD_EVENT_CLASS, loader);
            if (reloadClass != null) {
                attachReload(reloadClass, combatGuard, extraActions);
            }
            LOGGER.info("Attached TaCZ combat hooks (headshot/damage, shoot/reload guard, fire/reload actions).");
        } catch (final Throwable t) {
            LOGGER.error("Detected TaCZ but failed to attach combat hooks", t);
        }
    }

    private static void attachHurtPre(
            final Class<? extends Event> eventClass,
            final NeoForgeDamageInfoProvider damageProvider
    ) throws NoSuchMethodException {
        final Method getLogicalSide = eventClass.getMethod("getLogicalSide");
        final Method getHurtEntity = eventClass.getMethod("getHurtEntity");
        final Method getAttacker = eventClass.getMethod("getAttacker");
        final Method getGunId = eventClass.getMethod("getGunId");
        final Method getBaseAmount = eventClass.getMethod("getBaseAmount");
        final Method getAmount = eventClass.getMethod("getAmount");
        final Method isHeadShot = eventClass.getMethod("isHeadShot");
        final Method getHeadshotMultiplier = eventClass.getMethod("getHeadshotMultiplier");

        addListener(eventClass, EventPriority.HIGH, event -> {
            try {
                if (getLogicalSide.invoke(event) != LogicalSide.SERVER) {
                    return;
                }
                final Object hurt = getHurtEntity.invoke(event);
                if (!(hurt instanceof ServerPlayer victim)) {
                    return;
                }
                final Object attackerObj = getAttacker.invoke(event);
                final UUID attackerId = attackerObj instanceof Entity e ? e.getUUID() : null;
                final Object gunIdObj = getGunId.invoke(event);
                final String weaponId = gunIdObj == null ? null : gunIdObj.toString();
                final boolean headshot = Boolean.TRUE.equals(isHeadShot.invoke(event));
                final double headshotMultiplier = ((Number) getHeadshotMultiplier.invoke(event)).doubleValue();
                final double baseDamage = ((Number) getBaseAmount.invoke(event)).doubleValue();
                final double finalDamage = ((Number) getAmount.invoke(event)).doubleValue();
                final long tick = victim.server.getTickCount();
                damageProvider.recordGunHit(
                        victim.getUUID(), attackerId, headshot,
                        headshotMultiplier, baseDamage, finalDamage, weaponId, tick);
            } catch (final Throwable t) {
                LOGGER.warn("Error handling TaCZ EntityHurtByGunEvent.Pre", t);
            }
        });
    }

    private static void attachShoot(
            final Class<? extends Event> eventClass,
            final NeoForgeCombatActionGuard combatGuard
    ) throws NoSuchMethodException {
        final Method getLogicalSide = eventClass.getMethod("getLogicalSide");
        final Method getShooter = eventClass.getMethod("getShooter");
        final Method getGunItemStack = eventClass.getMethod("getGunItemStack");

        addListener(eventClass, EventPriority.HIGH, event -> {
            try {
                if (getLogicalSide.invoke(event) != LogicalSide.SERVER) {
                    return;
                }
                if (!(getShooter.invoke(event) instanceof ServerPlayer player)) {
                    return;
                }
                final ItemStack stack = (ItemStack) getGunItemStack.invoke(event);
                if (combatGuard.shouldCancel(player.getUUID(), CombatActionType.SHOOT,
                        "tacz:modern_kinetic_gun", stack)
                        && event instanceof ICancellableEvent cancellable) {
                    cancellable.setCanceled(true);
                }
            } catch (final Throwable t) {
                LOGGER.warn("Error handling TaCZ GunShootEvent", t);
            }
        });
    }

    private static void attachFire(
            final Class<? extends Event> eventClass,
            final NeoForgeExtraGameActionProvider extraActions
    ) throws NoSuchMethodException {
        final Method getLogicalSide = eventClass.getMethod("getLogicalSide");
        final Method getShooter = eventClass.getMethod("getShooter");
        final Method getGunItemStack = eventClass.getMethod("getGunItemStack");

        addListener(eventClass, EventPriority.LOWEST, event -> {
            try {
                if (event instanceof ICancellableEvent c && c.isCanceled()) {
                    return;
                }
                if (getLogicalSide.invoke(event) != LogicalSide.SERVER) {
                    return;
                }
                if (!(getShooter.invoke(event) instanceof ServerPlayer player)) {
                    return;
                }
                final ItemStack stack = (ItemStack) getGunItemStack.invoke(event);
                final String itemId = resolveItemId(stack);
                final String gunId = resolveGunId(stack);
                final ExtraGameActionEvent.Builder builder = ExtraGameActionEvent.builder(
                                NeoForgeExtraGameActionProvider.ID, ExtraGameActionType.GUN_FIRED)
                        .worldKey(player.serverLevel().dimension().location().toString())
                        .actorId(player.getUUID())
                        .position(player.getX(), player.getY(), player.getZ())
                        .itemOrWeaponId(itemId);
                if (gunId != null) {
                    builder.attribute("detail", gunId);
                }
                extraActions.emit(builder.build());
            } catch (final Throwable t) {
                LOGGER.warn("Error handling TaCZ GunFireEvent", t);
            }
        });
    }

    private static void attachReload(
            final Class<? extends Event> eventClass,
            final NeoForgeCombatActionGuard combatGuard,
            final NeoForgeExtraGameActionProvider extraActions
    ) throws NoSuchMethodException {
        final Method getLogicalSide = eventClass.getMethod("getLogicalSide");
        final Method getEntity = eventClass.getMethod("getEntity");
        final Method getGunItemStack = eventClass.getMethod("getGunItemStack");

        addListener(eventClass, EventPriority.HIGH, event -> {
            try {
                if (getLogicalSide.invoke(event) != LogicalSide.SERVER) {
                    return;
                }
                if (!(getEntity.invoke(event) instanceof ServerPlayer player)) {
                    return;
                }
                final ItemStack stack = (ItemStack) getGunItemStack.invoke(event);
                if (combatGuard.shouldCancel(player.getUUID(), CombatActionType.RELOAD,
                        "tacz:modern_kinetic_gun", stack)
                        && event instanceof ICancellableEvent cancellable) {
                    cancellable.setCanceled(true);
                    return;
                }
                final String itemId = resolveItemId(stack);
                final String gunId = resolveGunId(stack);
                final ExtraGameActionEvent.Builder builder = ExtraGameActionEvent.builder(
                                NeoForgeExtraGameActionProvider.ID, ExtraGameActionType.GUN_RELOADED)
                        .worldKey(player.serverLevel().dimension().location().toString())
                        .actorId(player.getUUID())
                        .position(player.getX(), player.getY(), player.getZ())
                        .itemOrWeaponId(itemId);
                if (gunId != null) {
                    builder.attribute("detail", gunId);
                }
                extraActions.emit(builder.build());
            } catch (final Throwable t) {
                LOGGER.warn("Error handling TaCZ GunReloadEvent", t);
            }
        });
    }

    private static void initGunIdAccessors(final ClassLoader loader) {
        try {
            final Class<?> iGunClass = Class.forName(IGUN_CLASS, false, loader);
            getIGunOrNullMethod = iGunClass.getMethod("getIGunOrNull", ItemStack.class);
            getGunIdMethod = iGunClass.getMethod("getGunId", ItemStack.class);
        } catch (final Throwable t) {
            LOGGER.warn("Could not resolve TaCZ IGun#getGunId accessor", t);
        }
    }

    private static String resolveItemId(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "tacz:modern_kinetic_gun";
        }
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private static String resolveGunId(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        final Method getIGun = getIGunOrNullMethod;
        final Method getGunId = getGunIdMethod;
        if (getIGun == null || getGunId == null) {
            return null;
        }
        try {
            final Object iGun = getIGun.invoke(null, stack);
            if (iGun == null) {
                return null;
            }
            final Object id = getGunId.invoke(iGun, stack);
            return id == null ? null : id.toString();
        } catch (final Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Event> void addListener(
            final Class<? extends Event> rawClass,
            final EventPriority priority,
            final Consumer<Event> handler
    ) {
        final Class<T> eventClass = (Class<T>) rawClass;
        final Consumer<T> typed = handler::accept;
        NeoForge.EVENT_BUS.addListener(priority, false, eventClass, typed);
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Event> loadEventClass(
            final String name,
            final ClassLoader loader
    ) {
        try {
            final Class<?> loaded = Class.forName(name, false, loader);
            return Event.class.isAssignableFrom(loaded) ? (Class<? extends Event>) loaded : null;
        } catch (final ClassNotFoundException | LinkageError ignored) {
            return null;
        }
    }
}
