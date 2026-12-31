// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.phys.Vec3;
import org.cubedstrike.api.bot.ActiveSmokeSnapshot;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.api.bot.C4BotSnapshot;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.player.BotInputState;
import org.cubedstrike.bot.player.CsBotPlayer;
import org.cubedstrike.bot.weapon.WeaponAdapter;

import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

/**
 * Combat, weapon management, reload-cover, smoke-spray and hazard-evacuation subsystem
 * extracted from {@link BotBrain}.
 */
public final class BotCombatController {

    @FunctionalInterface
    public interface NavigateCallback {
        void navigateToward(BotPosition goal, NavMesh navMesh, boolean stealth, ArenaBotSnapshot arena);
    }

    private UUID targetEnemyId;
    private BotPosition lastKnownEnemyPos;
    private long targetFirstSeenMs;
    private long targetLastSeenMs;
    private int targetFirstSeenTick;
    private int targetLastSeenTick = -1000;
    private int targetLightPenaltyTicks;
    private boolean engageAimHead;
    private int engageAimSwitchTick;
    private int fireCooldownTicks;
    private final ExpertBurst expertBurst = new ExpertBurst();
    private final FirstShot firstShot = new FirstShot();
    private int reloadCooldownTicks;
    private int emptyReloadAttempts;
    private boolean primaryDepleted;
    private boolean secondaryDepleted;
    private BotPosition reloadCoverPos;
    private Boolean reloadCoverDecision;

    public UUID targetEnemyId() {
        return this.targetEnemyId;
    }

    public BotPosition lastKnownEnemyPos() {
        return this.lastKnownEnemyPos;
    }

    public void setLastKnownEnemyPos(final BotPosition pos) {
        this.lastKnownEnemyPos = pos;
    }

    public long targetLastSeenMs() {
        return this.targetLastSeenMs;
    }

    public int targetLastSeenTick() {
        return this.targetLastSeenTick;
    }

    public void resetForNewRound() {
        this.clearCombatTarget();
        this.reloadCoverPos = null;
        this.reloadCoverDecision = null;
        this.emptyReloadAttempts = 0;
        this.primaryDepleted = false;
        this.secondaryDepleted = false;
        this.fireCooldownTicks = 0;
        this.expertBurst.reset();
        this.reloadCooldownTicks = 0;
    }

    public void onRoundBuySucceeded() {
        this.primaryDepleted = false;
        this.secondaryDepleted = false;
        this.emptyReloadAttempts = 0;
    }

    public void clearCombatTarget() {
        this.targetEnemyId = null;
        this.lastKnownEnemyPos = null;
        this.targetFirstSeenMs = 0L;
        this.targetLastSeenMs = 0L;
        this.targetFirstSeenTick = 0;
        this.targetLastSeenTick = -1000;
        this.targetLightPenaltyTicks = 0;
        this.engageAimSwitchTick = 0;
    }

    public void clearReloadCover() {
        this.reloadCoverPos = null;
        this.reloadCoverDecision = null;
    }

    /**
     * Updates target lock timestamps and low-light reaction penalty when a visible enemy is tracked.
     *
     * @return {@code true} if this is a brand-new enemy target
     */
    public boolean recordEnemySighting(
            final CsBotPlayer bot,
            final BotPerception perception,
            final BotDifficulty difficulty,
            final BotPlayerSnapshot enemy,
            final long nowMs,
            final int tickCounter
    ) {
        final boolean newTarget = !enemy.uuid().equals(this.targetEnemyId);
        final boolean reacquiredAfterBreak = (tickCounter - this.targetLastSeenTick) > 1;
        if (newTarget || reacquiredAfterBreak) {
            this.targetEnemyId = enemy.uuid();
            this.targetFirstSeenMs = nowMs;
            this.targetFirstSeenTick = tickCounter;
            this.targetLightPenaltyTicks = perception.computeTargetLightPenaltyTicks(
                    bot, enemy, tickCounter, difficulty);
            this.firstShot.acquire(tickCounter, difficulty, this.targetLightPenaltyTicks);
            if (newTarget) {
                this.engageAimSwitchTick = 0;
                this.fireCooldownTicks = 0;
            }
        }
        this.targetLastSeenMs = nowMs;
        this.targetLastSeenTick = tickCounter;
        this.lastKnownEnemyPos = enemy.position();
        return newTarget;
    }

    public void tickEngage(
            final CsBotPlayer bot,
            final AimController aim,
            final WeaponAdapter weapons,
            final BotPerception perception,
            final BotNavigationMotor motor,
            final BotDifficulty difficulty,
            final BotPersonality personality,
            final float individualAimFactor,
            final double strafeOffset,
            final Random random,
            final int tickCounter,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BotPlayerSnapshot enemy,
            final NavMesh navMesh,
            final long nowMs,
            final boolean holdingCamp,
            final NavigateCallback navCallback
    ) {
        final double dx = enemy.x() - bot.getX();
        final double dz = enemy.z() - bot.getZ();
        final double dyFlat = Math.abs(enemy.y() - bot.getY());
        final double dist = Math.sqrt(dx * dx + dz * dz);

        final boolean bothGunsDepleted = this.primaryDepleted && this.secondaryDepleted;
        if (bothGunsDepleted) {
            final ItemStack knife = bot.getInventory().getItem(2);
            if (!knife.isEmpty() && dist <= 9.0d && dyFlat <= 2.0d) {
                if (bot.getInventory().selected != 2) {
                    bot.selectHotbarSlot(2);
                }
            } else {
                weapons.setAiming(bot, false);
                this.retreatToCoverWhileReloading(
                        bot, aim, difficulty, strafeOffset, random, arena, enemy, navMesh, navCallback);
                return;
            }
        } else {
            this.equipBestWeapon(bot, weapons);
        }

        final BotInputState input = bot.input();
        final ItemStack held = bot.getMainHandItem();
        if (weapons.isGun(held)) {
            final int ammo = weapons.currentMagazineAmmo(held);
            if (ammo == 0 || weapons.isReloading(bot)) {
                weapons.setAiming(bot, false);
                this.tryReloadIfEmpty(bot, weapons);
                this.retreatToCoverWhileReloading(
                        bot, aim, difficulty, strafeOffset, random, arena, enemy, navMesh, navCallback);
                return;
            }
            this.emptyReloadAttempts = 0;
        }
        this.reloadCoverPos = null;
        this.reloadCoverDecision = null;

        final boolean isGod = difficulty == BotDifficulty.GOD;
        final float effectiveHeadBias = isGod
                ? 1.0f
                : Mth.clamp(difficulty.headshotBias() + personality.headshotBiasDelta(), 0.05f, 0.95f);
        final float effectiveAimNoise = isGod
                ? 0.0f
                : difficulty.aimNoiseDegrees()
                * personality.aimNoiseMultiplier() * individualAimFactor;
        if (tickCounter >= this.engageAimSwitchTick) {
            this.engageAimHead = random.nextFloat() < effectiveHeadBias;
            this.engageAimSwitchTick = tickCounter + 12;
        }
        final ServerLevel engageLevel = bot.serverLevel();
        final boolean expert = difficulty == BotDifficulty.PROFESSIONAL;
        final boolean aimHead = perception.preferVisibleHead(this.engageAimHead
                && (isGod || dist < 32 || personality == BotPersonality.SNIPER));
        final double targetAimY = aimHead
                ? BotPerception.resolvePlayerHeadY(engageLevel, enemy)
                : BotPerception.resolvePlayerChestY(engageLevel, enemy);
        final double dy = targetAimY - bot.getEyeY();

        final float targetYaw = AimController.computeYaw(dx, dz);
        final float targetPitch = AimController.computePitch(dx, dy, dz);

        final int engageTicks = Math.max(0, tickCounter - this.targetFirstSeenTick);
        final int requiredReactionTicks = difficulty.reactionTicks() + this.targetLightPenaltyTicks;
        final int aimStartDelayTicks = isGod ? 0 : Math.max(1, requiredReactionTicks / 2);
        if (engageTicks >= aimStartDelayTicks) {
            aim.stepToward(
                    targetYaw,
                    targetPitch,
                    difficulty.maxTurnSpeedDegPerSec(),
                    effectiveAimNoise,
                    random
            );
        }
        input.yaw = aim.yaw();
        input.pitch = aim.pitch();

        final float clearStrafeDir = teammateBlockingFireStrafe(
                bot, arena, self, enemy.x(), targetAimY, enemy.z());
        final boolean teammateBlocking = clearStrafeDir != 0.0f;

        final long engageAgeMs = Math.max(0L, nowMs - this.targetFirstSeenMs);
        final boolean highDiff = difficulty.isHighTier();
        final boolean jumpPeekWindow = highDiff
                && !holdingCamp
                && personality != BotPersonality.SNIPER
                && dist >= 6.0d && dist <= 22.0d
                && engageAgeMs < 320L
                && bot.onGround();

        final boolean escapingFire = perception.isPositionInFire(bot, bot.getX(), bot.getY(), bot.getZ(), 0.25d);
        if (escapingFire) {
            bot.setSprinting(false);
            final double[] away = perception.computeAwayFromFireVector(bot);
            BotNavigationMotor.applyWorldMoveInput(away[0], away[1], input, 1.0f);
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = false;
        } else if (teammateBlocking) {
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = clearStrafeDir * 0.85f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = false;
        } else if (bothGunsDepleted && !weapons.isGun(held)) {
            input.forwardImpulse = 1.0f;
            input.strafeImpulse = 0.0f;
            input.sprinting = dist > 3.5d;
            input.sneaking = false;
            input.jumping = false;
        } else if (holdingCamp || (expert && dist > 6.0d && weapons.isGun(held))) {
            input.resetMovement();
            // Stop for the opening burst. Re-peek only with floor support and clear space.
            int cycle = engageTicks - requiredReactionTicks;
            boolean shift = cycle >= 8 && cycle % 24 >= 18 && bot.onGround();
            if (shift) {
                float side = cycle / 24 % 2 == 0 ? 1 : -1;
                double rad = Math.toRadians(input.yaw);
                double sx = Math.cos(rad)*side, sz = Math.sin(rad)*side;
                var ahead = bot.getBoundingBox().move(sx*0.65, 0, sz*0.65);
                if (engageLevel.noCollision(bot, ahead) && !engageLevel.noCollision(bot, ahead.move(0,-0.35,0))
                        && !perception.isPositionInFire(bot,bot.getX()+sx,bot.getY(),bot.getZ()+sz,0.5)) {
                    input.strafeImpulse = 0.65f*side;
                }
            }
            input.sneaking = !shift && dist < 22 && holdingCamp;
        } else if (jumpPeekWindow && personality.aggression() >= 0.50f) {
            input.forwardImpulse = 0.25f;
            input.strafeImpulse = strafeOffset >= 0.0d ? 0.95f : -0.95f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = true;
        } else if (personality == BotPersonality.BREACHER && dist > 6.5d) {
            input.forwardImpulse = 0.85f;
            input.strafeImpulse = ((tickCounter / 10) % 2 == 0) ? 0.65f : -0.65f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = highDiff && (tickCounter % 28 == 0) && bot.onGround();
        } else if (highDiff && dist > 6.0d) {
            final boolean briefReposition = personality != BotPersonality.SNIPER
                    && (tickCounter % 32) < 5;
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = briefReposition
                    ? (((tickCounter / 32) % 2 == 0) ? 0.85f : -0.85f)
                    : 0.0f;
            input.sprinting = false;
            input.sneaking = !briefReposition;
            input.jumping = false;
        } else if ((difficulty.counterStrafe() || personality == BotPersonality.SNIPER)
                && dist > (personality.aggression() > 0.75f ? 8.0d : 4.5d)) {
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = 0.0f;
            input.sprinting = false;
            input.sneaking = dist > 22.0d || personality == BotPersonality.SNIPER;
            input.jumping = false;
        } else {
            input.forwardImpulse = dist > 12.0d ? 0.45f : (dist < 3.5d ? -0.4f : 0.0f);
            input.strafeImpulse = ((tickCounter / 12) % 2 == 0) ? 0.55f : -0.55f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = false;
        }

        final ItemStack heldCheck = bot.getMainHandItem();
        if (weapons.isGun(heldCheck)) {
            if (this.reloadCooldownTicks > 0) {
                this.reloadCooldownTicks--;
            }

            weapons.setAiming(bot, !escapingFire && shouldUseAdsForGun(difficulty, personality, heldCheck, dist));

            final float distTol = dist < 6.0d ? 7.5f : (dist < 14.0d ? 4.5f : 3.0f);
            final float alignTol = expert
                    ? (float) Math.toDegrees(Math.atan2(0.29d, Math.clamp(dist, 2.0d, 42.0d)))
                    : isGod ? 2.5f : Math.max(distTol, effectiveAimNoise * 2.2f);
            if (this.firstShot.ready(tickCounter,
                    !teammateBlocking && aim.isAligned(targetYaw, targetPitch, alignTol))) {
                if (expert) {
                    if (this.expertBurst.ready(tickCounter) && weapons.shoot(bot, input.pitch, input.yaw)) {
                        this.firstShot.accepted();
                        this.expertBurst.fired(tickCounter, dist);
                    }
                } else if (this.fireCooldownTicks <= 0) {
                    if (weapons.shoot(bot, input.pitch, input.yaw)) {
                        this.firstShot.accepted();
                        this.fireCooldownTicks = difficulty.fireCooldownTicks();
                    }
                } else {
                    this.fireCooldownTicks--;
                }
            }
        } else if (!teammateBlocking && dist <= 3.2d && this.fireCooldownTicks <= 0) {
            bot.swing(InteractionHand.MAIN_HAND);
            final Entity targetEntity = bot.serverLevel().getEntity(enemy.uuid());
            if (targetEntity != null) {
                bot.attack(targetEntity);
            }
            this.fireCooldownTicks = 10;
        } else if (this.fireCooldownTicks > 0) {
            this.fireCooldownTicks--;
        }
    }

    /**
     * Allows high-tier T bots that hear a CT defusing inside smoke (no solid wall in between)
     * to spray blindly toward the C4 through the smoke instead of watching a ninja defuse happen.
     */
    public boolean trySmokeSprayDefuser(
            final CsBotPlayer bot,
            final AimController aim,
            final WeaponAdapter weapons,
            final BotPerception perception,
            final BotDifficulty difficulty,
            final Random random,
            final int tickCounter,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        final BotPerception.SoundCue cue = perception.lastHeardCue();
        if (cue == null
                || cue.kind() != BotPerception.SoundKind.PLANT_OR_DEFUSE
                || (tickCounter - cue.tick()) > 35
                || arena.c4().state() != C4BotSnapshot.State.PLANTED
                || arena.c4().position() == null) {
            return false;
        }
        final ItemStack held = bot.getMainHandItem();
        if (!weapons.isGun(held) || weapons.currentMagazineAmmo(held) <= 0
                || weapons.isReloading(bot)) {
            return false;
        }
        final BotPosition c4Pos = arena.c4().position();
        final Vec3 eye = bot.getEyePosition();
        final Vec3 aimPoint = new Vec3(c4Pos.x(), c4Pos.y() + 0.95d, c4Pos.z());
        final double distSq = eye.distanceToSqr(aimPoint);
        if (distSq > 16.0d * 16.0d || distSq < 2.4d * 2.4d) {
            return false;
        }
        final ServerLevel level = bot.serverLevel();
        if (!BotPerception.isOccludedBySmoke(eye, aimPoint, smokes, nowMs)
                || !BotPerception.hasLineOfSight(bot, level, eye, aimPoint)) {
            return false;
        }
        final double dx = aimPoint.x - eye.x;
        final double dy = aimPoint.y - eye.y;
        final double dz = aimPoint.z - eye.z;
        final float targetYaw = AimController.computeYaw(dx, dz);
        final float targetPitch = AimController.computePitch(dx, dy, dz);
        aim.stepToward(targetYaw, targetPitch, difficulty.maxTurnSpeedDegPerSec(), 3.5f, random);
        final BotInputState input = bot.input();
        input.resetMovement();
        input.yaw = aim.yaw();
        input.pitch = aim.pitch();
        input.sneaking = true;
        if (teammateBlockingFireStrafe(bot, arena, self, aimPoint.x, aimPoint.y, aimPoint.z) == 0.0f
                && aim.isAligned(targetYaw, targetPitch, 8.0f)) {
            if (this.fireCooldownTicks <= 0) {
                if (weapons.shoot(bot, input.pitch, input.yaw)) {
                    this.fireCooldownTicks = Math.max(3, difficulty.fireCooldownTicks() + 1);
                }
            } else {
                this.fireCooldownTicks--;
            }
        }
        return true;
    }

    public void tryReloadIfEmpty(final CsBotPlayer bot, final WeaponAdapter weapons) {
        final ItemStack held = bot.getMainHandItem();
        if (!weapons.isGun(held)) {
            return;
        }
        if (weapons.currentMagazineAmmo(held) != 0) {
            this.emptyReloadAttempts = 0;
            return;
        }
        if (weapons.isReloading(bot)) {
            this.emptyReloadAttempts = 0;
            return;
        }
        if (this.reloadCooldownTicks <= 0) {
            if (this.emptyReloadAttempts >= 3) {
                final int slot = bot.getInventory().selected;
                if (slot == 0) {
                    this.primaryDepleted = true;
                } else if (slot == 1) {
                    this.secondaryDepleted = true;
                }
                this.emptyReloadAttempts = 0;
                this.equipBestWeapon(bot, weapons);
                return;
            }
            weapons.reload(bot);
            this.emptyReloadAttempts++;
            this.reloadCooldownTicks = 5;
        } else {
            this.reloadCooldownTicks--;
        }
    }

    public void equipBestWeapon(final CsBotPlayer bot, final WeaponAdapter weapons) {
        final ItemStack main = bot.getInventory().getItem(0);
        if (!main.isEmpty() && (!this.primaryDepleted || weapons.currentMagazineAmmo(main) > 0)) {
            if (weapons.currentMagazineAmmo(main) > 0) {
                this.primaryDepleted = false;
            }
            if (bot.getInventory().selected != 0) {
                bot.selectHotbarSlot(0);
                weapons.onEquipSlot(bot, 0);
                this.emptyReloadAttempts = 0;
            }
            return;
        }
        final ItemStack sub = bot.getInventory().getItem(1);
        if (!sub.isEmpty() && (!this.secondaryDepleted || weapons.currentMagazineAmmo(sub) > 0)) {
            if (weapons.currentMagazineAmmo(sub) > 0) {
                this.secondaryDepleted = false;
            }
            if (bot.getInventory().selected != 1) {
                bot.selectHotbarSlot(1);
                weapons.onEquipSlot(bot, 1);
                this.emptyReloadAttempts = 0;
            }
        }
    }

    public void evacuateHeThreat(
            final CsBotPlayer bot,
            final AimController aim,
            final BotPerception perception,
            final BotNavigationMotor motor,
            final BotDifficulty difficulty,
            final double strafeOffset,
            final BotPosition hePos,
            final NavMesh navMesh
    ) {
        final BotInputState input = bot.input();
        if (navMesh != null) {
            BotPosition bestSafe = null;
            double bestDistSq = Double.MAX_VALUE;
            for (final NavArea area : navMesh.areas()) {
                if (area.flags().contains("AVOID") || Math.abs(area.y() - bot.getY()) > 2.0d) {
                    continue;
                }
                final double heDistSq = BotPerception.horizontalDistSq(
                        area.centerX(), area.centerZ(), hePos.x(), hePos.z());
                if (heDistSq < 7.5d * 7.5d) {
                    continue;
                }
                if (perception.isPositionInFire(bot, area.centerX(), area.y(), area.centerZ(), 0.5d)) {
                    continue;
                }
                final double myDistSq = BotPerception.horizontalDistSq(
                        bot.getX(), bot.getZ(), area.centerX(), area.centerZ());
                if (myDistSq < bestDistSq && myDistSq <= 144.0d) {
                    bestDistSq = myDistSq;
                    bestSafe = new BotPosition(area.centerX(), area.y(), area.centerZ());
                }
            }
            if (bestSafe != null) {
                final double dx = bestSafe.x() - bot.getX();
                final double dz = bestSafe.z() - bot.getZ();
                final float yaw = AimController.computeYaw(dx, dz);
                aim.stepToward(yaw, 0.0f, difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
                input.yaw = aim.yaw();
                input.pitch = 0.0f;
                BotNavigationMotor.applyWorldMoveInput(dx, dz, input, 1.0f);
                input.sprinting = true;
                input.sneaking = false;
                input.jumping = false;
                BotNavigationMotor.handleDynamicObstacleAhead(bot, dx, dz, input, strafeOffset);
                return;
            }
        }
        final double dx = bot.getX() - hePos.x();
        final double dz = bot.getZ() - hePos.z();
        final double len = Math.sqrt(dx * dx + dz * dz);
        final double ux = len > 0.05d ? dx / len : 1.0d;
        final double uz = len > 0.05d ? dz / len : 0.0d;
        final float yaw = AimController.computeYaw(ux, uz);
        aim.stepToward(yaw, 0.0f, difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
        input.yaw = aim.yaw();
        input.pitch = 0.0f;
        BotNavigationMotor.applyWorldMoveInput(ux, uz, input, 1.0f);
        input.sprinting = true;
        input.sneaking = false;
        input.jumping = false;
    }

    public void evacuateFireHazard(
            final CsBotPlayer bot,
            final AimController aim,
            final BotPerception perception,
            final BotNavigationMotor motor,
            final BotDifficulty difficulty,
            final double strafeOffset,
            final NavMesh navMesh,
            final int tick
    ) {
        final BotInputState input = bot.input();
        // Keep the last sightline through brief occlusion. Only the normal visual
        // engagement branch may fire, never this movement-only fallback.
        if (this.targetEnemyId != null && tick - this.targetLastSeenTick <= 6) {
            final double[] away = perception.computeAwayFromFireVector(bot);
            bot.setSprinting(false);
            input.resetMovement();
            input.yaw = aim.yaw();
            input.pitch = aim.pitch();
            BotNavigationMotor.applyWorldMoveInput(away[0], away[1], input, 1.0f);
            BotNavigationMotor.handleDynamicObstacleAhead(bot, away[0], away[1], input, strafeOffset);
            return;
        }
        if (navMesh != null) {
            BotPosition bestSafe = null;
            double bestDistSq = Double.MAX_VALUE;
            for (final NavArea area : navMesh.areas()) {
                if (area.flags().contains("AVOID") || Math.abs(area.y() - bot.getY()) > 2.0d) {
                    continue;
                }
                if (perception.isPositionInFire(bot, area.centerX(), area.y(), area.centerZ(), 1.6d)) {
                    continue;
                }
                final double d2 = BotPerception.horizontalDistSq(
                        bot.getX(), bot.getZ(), area.centerX(), area.centerZ());
                if (d2 < bestDistSq && d2 <= 144.0d) {
                    bestDistSq = d2;
                    bestSafe = new BotPosition(area.centerX(), area.y(), area.centerZ());
                }
            }
            if (bestSafe != null) {
                final double dx = bestSafe.x() - bot.getX();
                final double dz = bestSafe.z() - bot.getZ();
                final float yaw = AimController.computeYaw(dx, dz);
                aim.stepToward(yaw, 0.0f, difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
                input.yaw = aim.yaw();
                input.pitch = 0.0f;
                BotNavigationMotor.applyWorldMoveInput(dx, dz, input, 1.0f);
                input.sprinting = true;
                input.sneaking = false;
                input.jumping = false;
                BotNavigationMotor.handleDynamicObstacleAhead(bot, dx, dz, input, strafeOffset);
                return;
            }
        }
        final double[] away = perception.computeAwayFromFireVector(bot);
        final float yaw = AimController.computeYaw(away[0], away[1]);
        aim.stepToward(yaw, 0.0f, difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
        input.yaw = aim.yaw();
        input.pitch = 0.0f;
        BotNavigationMotor.applyWorldMoveInput(away[0], away[1], input, 1.0f);
        input.sprinting = true;
        input.sneaking = false;
        input.jumping = false;
    }

    private void retreatToCoverWhileReloading(
            final CsBotPlayer bot,
            final AimController aim,
            final BotDifficulty difficulty,
            final double strafeOffset,
            final Random random,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot enemy,
            final NavMesh navMesh,
            final NavigateCallback navCallback
    ) {
        final BotInputState input = bot.input();
        if (this.reloadCoverDecision == null) {
            this.reloadCoverDecision = random.nextDouble() < difficulty.reloadCoverChance();
        }
        if (Boolean.TRUE.equals(this.reloadCoverDecision) && navMesh != null && this.reloadCoverPos == null) {
            this.reloadCoverPos = findCoverFromEnemy(bot, navMesh, enemy);
        }
        if (this.reloadCoverPos != null) {
            final double d2 = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(),
                    this.reloadCoverPos.x(), this.reloadCoverPos.z());
            if (d2 > 0.6d) {
                navCallback.navigateToward(this.reloadCoverPos, navMesh, false, arena);
                return;
            }
            input.resetMovement();
            input.sneaking = true;
            return;
        }
        final double dx = enemy.x() - bot.getX();
        final double dz = enemy.z() - bot.getZ();
        final float yaw = AimController.computeYaw(dx, dz);
        aim.stepToward(yaw, 0.0f, difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
        input.yaw = aim.yaw();
        input.pitch = 0.0f;
        input.forwardImpulse = -0.95f;
        input.strafeImpulse = strafeOffset >= 0.0d ? 0.85f : -0.85f;
        input.sprinting = false;
        input.sneaking = false;
        input.jumping = false;
    }

    private static BotPosition findCoverFromEnemy(
            final CsBotPlayer bot,
            final NavMesh navMesh,
            final BotPlayerSnapshot enemy
    ) {
        final ServerLevel level = bot.serverLevel();
        final Vec3 enemyEye = new Vec3(enemy.x(), BotPerception.resolvePlayerHeadY(level, enemy), enemy.z());
        BotPosition best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (final NavArea area : navMesh.areas()) {
            if (area.flags().contains("AVOID") || Math.abs(area.y() - bot.getY()) > 2.5d) {
                continue;
            }
            final double d2 = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(), area.centerX(), area.centerZ());
            if (d2 < 2.25d || d2 > 144.0d || d2 >= bestDistSq) {
                continue;
            }
            final Vec3 candidateEye = new Vec3(area.centerX(), area.y() + 1.45d, area.centerZ());
            if (!BotPerception.hasLineOfSight(bot, level, candidateEye, enemyEye)) {
                bestDistSq = d2;
                best = new BotPosition(area.centerX(), area.y(), area.centerZ());
            }
        }
        return best;
    }

    private static boolean shouldUseAdsForGun(
            final BotDifficulty difficulty,
            final BotPersonality personality,
            final ItemStack held,
            final double dist
    ) {
        if (!difficulty.useAds() && personality != BotPersonality.SNIPER) {
            return false;
        }
        final CustomData custom = held.get(DataComponents.CUSTOM_DATA);
        if (custom != null) {
            final String gunId = custom.copyTag().getString("GunId").toLowerCase(Locale.ROOT);
            if (gunId.contains("awp") || gunId.contains("aug") || gunId.contains("scout") || gunId.contains("sg55")) {
                return dist > 5.0d;
            }
            if (gunId.startsWith("mcs2:")) {
                return false;
            }
        }
        return (difficulty.useAds() && dist > 8.0d)
                || (personality == BotPersonality.SNIPER && dist > 5.0d);
    }

    public static float teammateBlockingFireStrafe(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final double targetX,
            final double targetY,
            final double targetZ
    ) {
        if (arena == null || self == null) {
            return 0.0f;
        }
        final Vec3 eye = bot.getEyePosition();
        final Vec3 seg = new Vec3(targetX - eye.x, targetY - eye.y, targetZ - eye.z);
        final double segLenSq = seg.lengthSqr();
        if (segLenSq < 1e-4d) {
            return 0.0f;
        }
        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || other.uuid().equals(self.uuid())) {
                continue;
            }
            if (!other.team().equals(self.team())) {
                continue;
            }
            final Vec3 mateCenter = new Vec3(other.x(), other.y() + 1.0d, other.z());
            final Vec3 toMate = mateCenter.subtract(eye);
            final double t = toMate.dot(seg) / segLenSq;
            if (t <= 0.02d || t >= 0.98d) {
                continue;
            }
            final Vec3 closest = eye.add(seg.scale(t));
            if (closest.distanceToSqr(mateCenter) < 0.78d * 0.78d) {
                final double crossY = seg.x * toMate.z - seg.z * toMate.x;
                return crossY >= 0.0d ? 1.0f : -1.0f;
            }
        }
        return 0.0f;
    }
}
