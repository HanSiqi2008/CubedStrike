// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.weapon;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * Reflection-backed TaCZ {@code IGunOperator} adapter. Gracefully degrades to no-op when
 * TaCZ is not installed.
 */
public final class TaczWeaponAdapter implements WeaponAdapter {
    private static final Logger LOGGER = LoggerFactory.getLogger(TaczWeaponAdapter.class);
    private static final String GUN_OPERATOR_CLASS = "com.tacz.guns.api.entity.IGunOperator";

    private final boolean available;
    private final Method fromLivingEntity;
    private final Method drawMethod;
    private final Method aimMethod;
    private final Method shootMethod;
    private final Method reloadMethod;
    private final Method getSynIsAimingMethod;
    private final Method getSynReloadStateMethod;
    private final Method reloadStateTypeMethod;
    private final Method stateTypeIsReloadingMethod;

    public TaczWeaponAdapter() {
        Method mFrom = null;
        Method mDraw = null;
        Method mAim = null;
        Method mShoot = null;
        Method mReload = null;
        Method mIsAiming = null;
        Method mReloadState = null;
        Method mReloadStateType = null;
        Method mIsReloading = null;
        boolean ok = false;
        try {
            final Class<?> opClass = Class.forName(GUN_OPERATOR_CLASS);
            mFrom = opClass.getMethod("fromLivingEntity", LivingEntity.class);
            mDraw = opClass.getMethod("draw", Supplier.class);
            mAim = opClass.getMethod("aim", boolean.class);
            mShoot = opClass.getMethod("shoot", Supplier.class, Supplier.class);
            mReload = opClass.getMethod("reload");
            try {
                mIsAiming = opClass.getMethod("getSynIsAiming");
            } catch (final NoSuchMethodException ignored) {
                mIsAiming = null;
            }
            try {
                mReloadState = opClass.getMethod("getSynReloadState");
                mReloadStateType = mReloadState.getReturnType().getMethod("getStateType");
                mIsReloading = mReloadStateType.getReturnType().getMethod("isReloading");
            } catch (final Throwable ignored) {
                mReloadState = null;
                mReloadStateType = null;
                mIsReloading = null;
            }
            ok = true;
            LOGGER.info("TaCZ IGunOperator detected; Bot TaCZ weapon adapter enabled.");
        } catch (final Throwable ignored) {
            LOGGER.info("TaCZ IGunOperator not found; Bot weapon adapter running in fallback mode.");
        }
        this.available = ok;
        this.fromLivingEntity = mFrom;
        this.drawMethod = mDraw;
        this.aimMethod = mAim;
        this.shootMethod = mShoot;
        this.reloadMethod = mReload;
        this.getSynIsAimingMethod = mIsAiming;
        this.getSynReloadStateMethod = mReloadState;
        this.reloadStateTypeMethod = mReloadStateType;
        this.stateTypeIsReloadingMethod = mIsReloading;
    }

    public boolean isAvailable() {
        return this.available;
    }

    @Override
    public boolean isGun(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        final CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return false;
        }
        final CompoundTag tag = custom.copyTag();
        return tag.contains("GunId");
    }

    @Override
    public void onEquipSlot(final ServerPlayer bot, final int slot) {
        if (!this.available || bot == null) {
            return;
        }
        final Object op = this.operator(bot);
        if (op == null) {
            return;
        }
        try {
            final Supplier<ItemStack> supplier = () -> bot.getInventory().getItem(slot);
            this.drawMethod.invoke(op, supplier);
        } catch (final Throwable ignored) {
            // Best-effort draw notification.
        }
    }

    @Override
    public void setAiming(final ServerPlayer bot, final boolean aiming) {
        if (!this.available || bot == null) {
            return;
        }
        final Object op = this.operator(bot);
        if (op == null) {
            return;
        }
        try {
            this.aimMethod.invoke(op, aiming);
        } catch (final Throwable ignored) {
        }
    }

    @Override
    public boolean isAiming(final ServerPlayer bot) {
        if (!this.available || this.getSynIsAimingMethod == null || bot == null) {
            return false;
        }
        final Object op = this.operator(bot);
        if (op == null) {
            return false;
        }
        try {
            final Object res = this.getSynIsAimingMethod.invoke(op);
            return res instanceof Boolean b && b;
        } catch (final Throwable ignored) {
            return false;
        }
    }

    @Override
    public boolean shoot(final ServerPlayer bot, final float pitch, final float yaw) {
        if (!this.available || bot == null) {
            return false;
        }
        final Object op = this.operator(bot);
        if (op == null) {
            return false;
        }
        try {
            final Supplier<Float> pitchSup = () -> pitch;
            final Supplier<Float> yawSup = () -> yaw;
            final Object result = this.shootMethod.invoke(op, pitchSup, yawSup);
            return ShotResult.accepted(result);
        } catch (final Throwable ignored) {
            return false;
        }
    }

    static final class ShotResult {
        static boolean accepted(final Object result) {
            return result instanceof Enum<?> status && "SUCCESS".equals(status.name());
        }
    }

    @Override
    public void reload(final ServerPlayer bot) {
        if (!this.available || bot == null) {
            return;
        }
        final Object op = this.operator(bot);
        if (op == null) {
            return;
        }
        try {
            this.reloadMethod.invoke(op);
        } catch (final Throwable ignored) {
        }
    }

    @Override
    public boolean isReloading(final ServerPlayer bot) {
        if (!this.available || this.getSynReloadStateMethod == null || bot == null) {
            return false;
        }
        final Object op = this.operator(bot);
        if (op == null) {
            return false;
        }
        try {
            final Object state = this.getSynReloadStateMethod.invoke(op);
            if (state == null) {
                return false;
            }
            final Object type = this.reloadStateTypeMethod.invoke(state);
            if (type == null) {
                return false;
            }
            final Object res = this.stateTypeIsReloadingMethod.invoke(type);
            return res instanceof Boolean b && b;
        } catch (final Throwable ignored) {
            return false;
        }
    }

    @Override
    public int currentMagazineAmmo(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return -1;
        }
        final CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return -1;
        }
        final CompoundTag tag = custom.copyTag();
        if (!tag.contains("GunId")) {
            return -1;
        }
        // TaCZ treats a gun without GunCurrentAmmoCount as empty (0).
        return tag.contains("GunCurrentAmmoCount") ? tag.getInt("GunCurrentAmmoCount") : 0;
    }

    private Object operator(final ServerPlayer bot) {
        try {
            return this.fromLivingEntity.invoke(null, bot);
        } catch (final Throwable ignored) {
            return null;
        }
    }
}
