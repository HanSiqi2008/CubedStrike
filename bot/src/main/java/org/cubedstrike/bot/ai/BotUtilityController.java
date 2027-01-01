// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.cubedstrike.api.bot.ActiveSmokeSnapshot;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.api.bot.C4BotSnapshot;
import org.cubedstrike.bot.nav.FunnelSmoother;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.player.BotInputState;
import org.cubedstrike.bot.player.CsBotPlayer;
import org.cubedstrike.bot.weapon.WeaponAdapter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Tactical utility / grenade subsystem extracted from {@link BotBrain}.
 *
 * <p>Owns grenade selection, intent gating (smoke / flash / HE / molotov),
 * friendly-flash safety checks, {@link BallisticSolver} trajectory solving,
 * high-tier grenade cooking, execution ticks, and released projectile trail tracking.</p>
 */
public final class BotUtilityController {

    private List<FunnelSmoother.SmoothWaypoint> plannedPath = List.of();
    private int plannedIndex;
    private BotPosition plannedGoal;

    private boolean safeImpact(CsBotPlayer bot, String id, BotPosition pos) {
        return id != null && ThrowSafety.safe(id, new BotPosition(bot.getX(), bot.getY(), bot.getZ()),
                pos, plannedPath, plannedIndex, plannedGoal);
    }

    private int activeThrowSlot = -1;
    private BotPosition throwTargetPos;
    private String throwIntent = "";
    private String throwItemName = "";
    private BotPosition throwPredictedLanding;
    private List<double[]> throwTrajectory = List.of();
    private BotBrain.ThrowDebugSnapshot lastReleasedThrowDebug;
    private int lastReleasedThrowExpireTick;
    private UUID trackedThrownEntityId;
    private final List<double[]> actualThrowTrail = new ArrayList<>();
    private int trackedThrownTicks;
    private float solvedThrowYaw;
    private float solvedThrowPitch;
    private int throwHoldTicks;
    private int throwReleaseUsingTicks = 17;
    private int throwCooldownTicks;
    private final Set<Integer> thrownSpotAreaIds = new HashSet<>();

    public boolean hasActiveThrow() {
        return this.activeThrowSlot >= 0;
    }

    public void decrementCooldown() {
        if (this.throwCooldownTicks > 0) {
            this.throwCooldownTicks--;
        }
    }

    public void resetForNewRound(final CsBotPlayer bot) {
        this.cancelActiveThrow(bot);
        this.lastReleasedThrowDebug = null;
        this.lastReleasedThrowExpireTick = 0;
        this.trackedThrownEntityId = null;
        this.actualThrowTrail.clear();
        this.trackedThrownTicks = 0;
        this.throwCooldownTicks = 40;
        this.thrownSpotAreaIds.clear();
    }

    public void cancelActiveThrow(final CsBotPlayer bot) {
        if (this.activeThrowSlot >= 0) {
            bot.stopUsingMainHandItem();
        }
        this.activeThrowSlot = -1;
        this.throwTargetPos = null;
        this.throwHoldTicks = 0;
        this.throwReleaseUsingTicks = 17;
    }

    public BotBrain.ThrowDebugSnapshot throwDebugSnapshot(
            final CsBotPlayer bot,
            final AimController aim,
            final int tickCounter
    ) {
        if (this.activeThrowSlot >= 0 && this.throwTargetPos != null) {
            return new BotBrain.ThrowDebugSnapshot(
                    this.throwItemName,
                    this.throwIntent,
                    this.throwTargetPos,
                    this.throwPredictedLanding,
                    this.throwTrajectory,
                    List.of(),
                    this.throwHoldTicks,
                    bot.getTicksUsingItem(),
                    this.throwReleaseUsingTicks,
                    this.solvedThrowYaw,
                    this.solvedThrowPitch,
                    aim.isAligned(this.solvedThrowYaw, this.solvedThrowPitch, 0.5f),
                    false
            );
        }
        if (this.lastReleasedThrowDebug != null && tickCounter <= this.lastReleasedThrowExpireTick) {
            return this.lastReleasedThrowDebug;
        }
        return null;
    }

    /**
     * BrainLink debug helper: ensures the bot has the requested throwable in hotbar slots 3..6
     * (spawning a matching LRTactical throwable stack if missing) and immediately begins a
     * solved throw toward {@code target}.
     */
    public String orderBrainlinkThrow(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty,
            final Random random,
            final String kindRaw,
            final BotPosition target,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        if (target == null || arena == null || self == null) {
            return "目标或竞技场快照无效。";
        }
        final String k = kindRaw == null ? "" : kindRaw.trim().toLowerCase(Locale.ROOT);
        final String keyword;
        final String lrtId;
        if (k.startsWith("smoke")) {
            keyword = "smoke";
            lrtId = "lrtactical:smoke_grenade";
        } else if (k.startsWith("flash")) {
            keyword = "flash";
            lrtId = "lrtactical:flash_grenade";
        } else if (k.equals("he") || k.contains("m67") || k.contains("frag") || k.contains("grenade")) {
            keyword = "m67";
            lrtId = "lrtactical:m67";
        } else if (k.startsWith("mol") || k.startsWith("fire") || k.startsWith("inc")) {
            keyword = "molotov";
            lrtId = "lrtactical:molotov";
        } else {
            return "不支持的投掷物类型 '" + kindRaw + "'，可选: smoke / flash / he / molotov。";
        }

        int slot = findThrowableSlot(bot, keyword);
        if (slot < 0) {
            final Item item = BuiltInRegistries.ITEM.get(ResourceLocation.parse("lrtactical:throwable"));
            if (item == Items.AIR) {
                return "服务端未注册 lrtactical:throwable，且 Bot 背包中无 " + keyword + "。";
            }
            slot = 6;
            for (int s = 3; s <= 6; s++) {
                if (bot.getInventory().getItem(s).isEmpty()) {
                    slot = s;
                    break;
                }
            }
            final ItemStack stack = new ItemStack(item, 1);
            final CompoundTag tag = new CompoundTag();
            tag.putString("ThrowableId", lrtId);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            bot.getInventory().setItem(slot, stack);
        }

        this.cancelActiveThrow(bot);
        bot.abortMining();
        bot.input().resetMovement();
        plannedPath = List.of();
        plannedGoal = null;
        final boolean ok = this.tryBeginSolvedThrow(
                bot, weapons, difficulty, random,
                slot, target, "BRAINLINK:" + keyword.toUpperCase(Locale.ROOT), arena, self);
        if (!ok) {
            return "弹道解算器无法从当前位置投向目标点（可能距离过远或被完全遮挡）。";
        }
        return null;
    }

    /**
     * Evaluates and starts a tactical grenade throw if warranted by current combat/nav context.
     */
    public boolean tryStartTacticalThrow(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotPerception perception,
            final BotDifficulty difficulty,
            final Random random,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs,
            final int tickCounter,
            final int liveTicks,
            final BotPosition lastKnownEnemyPos,
            final long targetLastSeenMs,
            final BotPosition roundPlantSite,
            final List<FunnelSmoother.SmoothWaypoint> currentPath,
            final int pathIndex,
            final BotPosition currentGoal,
            final BotPosition roundAssignedGoal
    ) {
        if (this.throwCooldownTicks > 0 || bot.isMiningBlock()) {
            return false;
        }
        if (!hasLivingEnemy(arena, self)) {
            return false;
        }
        plannedPath = currentPath;
        plannedIndex = pathIndex;
        plannedGoal = currentGoal != null ? currentGoal : roundAssignedGoal;
        final BotPerception.SoundCue activeCue = perception.lastHeardCue();
        if (activeCue != null
                && activeCue.kind() == BotPerception.SoundKind.PLANT_OR_DEFUSE
                && (tickCounter - activeCue.tick()) <= 45) {
            return false;
        }
        if (difficulty.tacticalUtilityChance() < 1.0d
                && random.nextDouble() >= difficulty.tacticalUtilityChance()) {
            this.throwCooldownTicks = 25;
            return false;
        }

        // If CT is rushing a planted C4 with tight time (<= 14s), only allow a defuse cover smoke
        // (and only if >= 9s remain), never stop to throw unrelated offensive utility.
        final boolean ctUrgentDefuse = "CT".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().remainingSeconds() <= 14;
        if (ctUrgentDefuse) {
            if (arena.c4().remainingSeconds() >= 9) {
                return this.tryThrowSelfCoverSmoke(
                        bot, weapons, perception, difficulty, random, arena, self, navMesh, smokes,
                        nowMs, tickCounter, liveTicks, lastKnownEnemyPos, targetLastSeenMs,
                        roundPlantSite, currentPath, pathIndex, currentGoal, roundAssignedGoal);
            }
            return false;
        }

        // 1. Self-cover smoke (C4 defuse/plant cover, under-fire disengage, or contested SMOKE_SPOT on our route).
        if (this.tryThrowSelfCoverSmoke(
                bot, weapons, perception, difficulty, random, arena, self, navMesh, smokes,
                nowMs, tickCounter, liveTicks, lastKnownEnemyPos, targetLastSeenMs,
                roundPlantSite, currentPath, pathIndex, currentGoal, roundAssignedGoal)) {
            return true;
        }

        // 2. Intent-driven early FLASH_SPOT: only when heading there during early contest,
        //    near active threat intel, or into an uncleared area (never blindly flashing cleared empty lanes).
        if (navMesh != null && liveTicks >= 40
                && this.tryThrowIntentFlashSpot(
                        bot, weapons, perception, difficulty, random, arena, self, navMesh,
                        nowMs, tickCounter, liveTicks, lastKnownEnemyPos, targetLastSeenMs,
                        currentPath, pathIndex, currentGoal, roundAssignedGoal)) {
            return true;
        }

        // 3. Offensive utility toward a FRESH last-known enemy behind cover (7..22 blocks away).
        final boolean freshEnemyPos = lastKnownEnemyPos != null
                && ((nowMs - targetLastSeenMs) <= 4_500L
                || (activeCue != null && (tickCounter - activeCue.tick()) <= 50));
        if (freshEnemyPos) {
            final double d2 = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(),
                    lastKnownEnemyPos.x(), lastKnownEnemyPos.z());
            if (d2 >= 49.0d && d2 <= 484.0d) {
                final int heSlot = findThrowableSlot(bot, "m67");
                if (heSlot >= 0 && this.tryBeginSolvedThrow(
                        bot, weapons, difficulty, random, heSlot, lastKnownEnemyPos, "ENEMY_COVER", arena, self)) {
                    return true;
                }
                if (!perception.isAlreadyOnFire(bot, lastKnownEnemyPos)) {
                    final int mollySlot = findThrowableSlot(bot, "molotov");
                    if (mollySlot >= 0 && this.tryBeginSolvedThrow(
                            bot, weapons, difficulty, random, mollySlot, lastKnownEnemyPos, "ENEMY_COVER", arena, self)) {
                        return true;
                    }
                }
                final int flashSlot = findThrowableSlot(bot, "flash");
                if (flashSlot >= 0 && this.tryBeginSolvedThrow(
                        bot, weapons, difficulty, random, flashSlot, lastKnownEnemyPos, "ENEMY_COVER", arena, self)) {
                    return true;
                }
            }
        }

        // 4. Hand-authored offensive utility spots (HE_SPOT / MOLOTOV_SPOT):
        //    only throw when contested along our own early route OR supported by recent enemy intel.
        if (navMesh != null && liveTicks >= 60) {
            if (this.tryThrowAtFlaggedSpot(
                    bot, weapons, perception, difficulty, random, arena, self, navMesh,
                    "HE_SPOT", "m67", false, nowMs, tickCounter, liveTicks,
                    lastKnownEnemyPos, targetLastSeenMs, currentPath, pathIndex, currentGoal, roundAssignedGoal)) {
                return true;
            }
            if (this.tryThrowAtFlaggedSpot(
                    bot, weapons, perception, difficulty, random, arena, self, navMesh,
                    "MOLOTOV_SPOT", "molotov", true, nowMs, tickCounter, liveTicks,
                    lastKnownEnemyPos, targetLastSeenMs, currentPath, pathIndex, currentGoal, roundAssignedGoal)) {
                return true;
            }
        }

        // 5. Proactive offensive utility toward a fresh team callout:
        //    - GOD retains cross-map (8..28m) pinpoint precision-guided strikes.
        //    - Other difficulties use realistic close-range (8..16m) single-responder support
        //      with natural callout estimation offset.
        if (difficulty.useUtility() && liveTicks >= 60) {
            final TeamBlackboard.TeamIntel intel = TeamBlackboard.intel(arena.arenaName(), self.team());
            final boolean isGod = difficulty == BotDifficulty.GOD;
            final boolean fromHuman = intel != null
                    && BotPerception.isHumanPlayer(bot.serverLevel(), intel.reporterId());
            final Long lastIntelThrow = TeamBlackboard.lastIntelThrownMs(arena.arenaName(), self.team());
            final boolean allowedByTeam = isGod
                    || (intel != null && (lastIntelThrow == null || lastIntelThrow != intel.timestampMs())
                    && isClosestTeammateTo(bot, arena, self, intel.pos(), 1));
            final long maxAgeMs = isGod ? 7_000L : (fromHuman ? 5_500L : 4_500L);
            if (intel != null && (nowMs - intel.timestampMs()) <= maxAgeMs && allowedByTeam) {
                final double d2 = BotPerception.horizontalDistSq(
                        bot.getX(), bot.getZ(), intel.pos().x(), intel.pos().z());
                final double maxRangeSq = isGod ? (28.0d * 28.0d)
                        : (fromHuman ? (22.0d * 22.0d) : (16.0d * 16.0d));
                final double throwChance = fromHuman ? 0.65d : 0.35d;
                if (d2 >= 64.0d && d2 <= maxRangeSq && (isGod || random.nextDouble() < throwChance)) {
                    final BotPosition targetPos;
                    if (isGod) {
                        targetPos = intel.pos();
                    } else {
                        final double ang = random.nextDouble() * Math.PI * 2.0d;
                        final double rad = 1.2d + random.nextDouble() * 1.5d;
                        targetPos = new BotPosition(
                                intel.pos().x() + Math.cos(ang) * rad,
                                intel.pos().y(),
                                intel.pos().z() + Math.sin(ang) * rad);
                    }
                    final int heSlot = findThrowableSlot(bot, "m67");
                    if (heSlot >= 0 && this.tryBeginSolvedThrow(
                            bot, weapons, difficulty, random, heSlot, targetPos, "TEAM_INTEL", arena, self)) {
                        if (!isGod) {
                            TeamBlackboard.markIntelThrownMs(arena.arenaName(), self.team(), intel.timestampMs());
                        }
                        return true;
                    }
                    if (!perception.isAlreadyOnFire(bot, targetPos)) {
                        final int mollySlot = findThrowableSlot(bot, "molotov");
                        if (mollySlot >= 0 && this.tryBeginSolvedThrow(
                                bot, weapons, difficulty, random, mollySlot, targetPos, "TEAM_INTEL", arena, self)) {
                            if (!isGod) {
                                TeamBlackboard.markIntelThrownMs(arena.arenaName(), self.team(), intel.timestampMs());
                            }
                            return true;
                        }
                    }
                    final int flashSlot = findThrowableSlot(bot, "flash");
                    if (flashSlot >= 0 && this.tryBeginSolvedThrow(
                            bot, weapons, difficulty, random, flashSlot, targetPos, "TEAM_INTEL", arena, self)) {
                        if (!isGod) {
                            TeamBlackboard.markIntelThrownMs(arena.arenaName(), self.team(), intel.timestampMs());
                        }
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public boolean tickActiveThrow(
            final CsBotPlayer bot,
            final AimController aim,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty,
            final Random random,
            final int tickCounter,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final boolean enemyVisible,
            final Runnable equipBestWeapon
    ) {
        if (this.activeThrowSlot < 0 || this.throwTargetPos == null) {
            this.cancelActiveThrow(bot);
            return false;
        }
        final ItemStack stack = bot.getInventory().getItem(this.activeThrowSlot);
        final String throwId = throwableIdOf(stack);
        if (stack.isEmpty() || throwId == null) {
            this.finishThrow(bot, weapons, difficulty, tickCounter, equipBestWeapon);
            return false;
        }
        if (ThrowSafety.shouldAbort(++this.throwHoldTicks, this.throwReleaseUsingTicks,
                bot.isUsingItem(), bot.getTicksUsingItem(), enemyVisible, throwIntent.startsWith("BRAINLINK:"))) {
            this.cancelActiveThrow(bot);
            this.throwCooldownTicks = 40;
            equipBestWeapon.run();
            return false;
        }
        bot.selectHotbarSlot(this.activeThrowSlot);
        final BotInputState input = bot.input();
        input.resetMovement();

        aim.stepToward(
                this.solvedThrowYaw, this.solvedThrowPitch,
                difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
        input.yaw = aim.yaw();
        input.pitch = aim.pitch();

        if (this.throwHoldTicks == 1 || !bot.isUsingItem()) {
            bot.useMainHandItem();
            return true;
        }
        // Re-solve from the settled stationary eye position at tick 12 so running slide/drift
        // during the pin-pull never shifts the landing spot, and re-verify friendly-flash safety.
        if (this.throwHoldTicks == 12 || bot.getTicksUsingItem() >= this.throwReleaseUsingTicks) {
            final BallisticSolver.Solution refined = solveBallisticSolution(bot, difficulty, this.activeThrowSlot, this.throwTargetPos);
            if (refined == null) {
                this.cancelActiveThrow(bot);
                this.throwCooldownTicks = 40;
                equipBestWeapon.run();
                return false;
            }
            final BotPosition refinedLanding = new BotPosition(
                    refined.landingX(), refined.landingY(), refined.landingZ());
            if (!safeImpact(bot, throwId, refinedLanding)
                    || (throwId.contains("flash") && !isFlashThrowSafe(bot, difficulty, arena, self, refinedLanding))) {
                this.cancelActiveThrow(bot);
                this.throwCooldownTicks = 40;
                equipBestWeapon.run();
                return false;
            }
            this.throwPredictedLanding = refinedLanding;
            this.throwTrajectory = refined.trajectory();
            this.solvedThrowYaw = refined.yaw();
            this.solvedThrowPitch = refined.pitch();
            // Clamp cook target if the refined trajectory has a longer flight time so we never overcook.
            if (this.throwReleaseUsingTicks > 17) {
                this.throwReleaseUsingTicks = Math.min(
                        this.throwReleaseUsingTicks,
                        maxUsingTicksForFlight(throwId, refined.flightTicks()));
            }
        }
        final int usingTicks = bot.getTicksUsingItem();
        final boolean pinPulled = usingTicks >= 17;
        final boolean isCooking = this.throwReleaseUsingTicks > 17;
        final boolean cookedReady = usingTicks >= this.throwReleaseUsingTicks;
        final boolean overcookGuard = isCooking && pinPulled && usingTicks >= this.throwReleaseUsingTicks + 2;
        final boolean hurtWhileCooking = pinPulled
                && isCooking
                && (bot.tickCount - bot.lastHurtTick()) <= 4;
        final boolean stationary = bot.onGround();
        final float alignTol = 0.35f;
        if (cookedReady && stationary
                && aim.isAligned(this.solvedThrowYaw, this.solvedThrowPitch, alignTol)) {
            bot.setDeltaMovement(0.0d, 0.0d, 0.0d);
            bot.setYRot(this.solvedThrowYaw);
            bot.setXRot(this.solvedThrowPitch);
            bot.releaseMainHandItem();
            this.beginTrackReleasedProjectile(bot);
            this.finishThrow(bot, weapons, difficulty, tickCounter, equipBestWeapon);
            return false;
        }
        if ((this.throwHoldTicks >= Math.max(30, this.throwReleaseUsingTicks + 8) && pinPulled)
                || overcookGuard
                || hurtWhileCooking) {
            this.cancelActiveThrow(bot);
            this.throwCooldownTicks = 40;
            equipBestWeapon.run();
            return false;
        }
        return true;
    }

    public void tickTrackedThrowProjectile(final CsBotPlayer bot) {
        if (this.trackedThrownEntityId == null) {
            return;
        }
        final Entity e = bot.serverLevel().getEntity(this.trackedThrownEntityId);
        if (e == null || !e.isAlive() || this.trackedThrownTicks >= 60) {
            this.trackedThrownEntityId = null;
            return;
        }
        this.trackedThrownTicks++;
        this.actualThrowTrail.add(new double[]{e.getX(), e.getY(), e.getZ()});
        if (this.lastReleasedThrowDebug != null) {
            final BotBrain.ThrowDebugSnapshot prev = this.lastReleasedThrowDebug;
            this.lastReleasedThrowDebug = new BotBrain.ThrowDebugSnapshot(
                    prev.throwableId(), prev.intent(), prev.targetPos(),
                    prev.predictedLanding(), prev.trajectory(),
                    List.copyOf(this.actualThrowTrail),
                    prev.holdTicks(), prev.usingTicks(), prev.prepareTicks(),
                    prev.solvedYaw(), prev.solvedPitch(), prev.aligned(), prev.released());
        }
    }

    private boolean tryThrowSelfCoverSmoke(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotPerception perception,
            final BotDifficulty difficulty,
            final Random random,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs,
            final int tickCounter,
            final int liveTicks,
            final BotPosition lastKnownEnemyPos,
            final long targetLastSeenMs,
            final BotPosition roundPlantSite,
            final List<FunnelSmoother.SmoothWaypoint> currentPath,
            final int pathIndex,
            final BotPosition currentGoal,
            final BotPosition roundAssignedGoal
    ) {
        final int slot = findThrowableSlot(bot, "smoke");
        if (slot < 0) {
            return false;
        }
        // (1) CT defuse cover smoke on planted C4 (including covering a defusing human CT).
        if ("CT".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().position() != null) {
            final BotPosition c4Pos = arena.c4().position();
            final boolean humanDefusing = BotPerception.findHumanDefuser(bot.serverLevel(), arena, self) != null;
            final double minDistSq = humanDefusing ? (3.5d * 3.5d) : 30.25d;
            final double d2 = BotPerception.horizontalDistSq(bot.getX(), bot.getZ(), c4Pos.x(), c4Pos.z());
            if (d2 >= minDistSq && d2 <= 676.0d && !BotPerception.isAlreadySmoked(smokes, c4Pos, nowMs)) {
                final String intent = humanDefusing ? "HUMAN_DEFUSE_SMOKE" : "C4_DEFUSE_SMOKE";
                if (this.tryBeginSolvedThrow(bot, weapons, difficulty, random, slot, c4Pos, intent, arena, self)) {
                    return true;
                }
            }
        }
        // (2) T C4 carrier plant cover smoke on the target bombsite, or covering a planting human T.
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.CARRIED) {
            if (self.uuid().equals(arena.c4().carrierId()) && roundPlantSite != null) {
                final double d2 = BotPerception.horizontalDistSq(
                        bot.getX(), bot.getZ(), roundPlantSite.x(), roundPlantSite.z());
                if (d2 >= 42.25d && d2 <= 484.0d && !BotPerception.isAlreadySmoked(smokes, roundPlantSite, nowMs)) {
                    if (this.tryBeginSolvedThrow(bot, weapons, difficulty, random, slot, roundPlantSite, "C4_PLANT_SMOKE", arena, self)) {
                        return true;
                    }
                }
            } else {
                final BotPlayerSnapshot humanPlanter = BotPerception.findHumanPlanter(bot.serverLevel(), arena, self);
                if (humanPlanter != null) {
                    final BotPosition plantPos = humanPlanter.position();
                    final double d2 = BotPerception.horizontalDistSq(
                            bot.getX(), bot.getZ(), plantPos.x(), plantPos.z());
                    if (d2 >= 20.25d && d2 <= 576.0d && !BotPerception.isAlreadySmoked(smokes, plantPos, nowMs)) {
                        if (this.tryBeginSolvedThrow(bot, weapons, difficulty, random, slot, plantPos, "HUMAN_PLANT_SMOKE", arena, self)) {
                            return true;
                        }
                    }
                }
            }
        }
        // (3) Self-preservation screening smoke when hurt or low HP with a known threat direction.
        final boolean recentlyHurt = (bot.tickCount - bot.lastHurtTick()) <= 80;
        if (lastKnownEnemyPos != null && (recentlyHurt || bot.getHealth() < 13.0f)) {
            final double d2 = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(), lastKnownEnemyPos.x(), lastKnownEnemyPos.z());
            if (d2 >= 81.0d && d2 <= 900.0d) {
                final double sx = bot.getX() + (lastKnownEnemyPos.x() - bot.getX()) * 0.45d;
                final double sy = Math.min(bot.getY(), lastKnownEnemyPos.y());
                final double sz = bot.getZ() + (lastKnownEnemyPos.z() - bot.getZ()) * 0.45d;
                final BotPosition screenPos = new BotPosition(sx, sy, sz);
                if (!BotPerception.isAlreadySmoked(smokes, screenPos, nowMs)
                        && this.tryBeginSolvedThrow(bot, weapons, difficulty, random, slot, screenPos, "SELF_COVER_SMOKE", arena, self)) {
                    return true;
                }
            }
        }
        // (4) Authored SMOKE_SPOT that covers our own upcoming path/goal during an active threat/contest.
        final boolean earlyContest = liveTicks >= 40 && liveTicks <= 280;
        final boolean c4Active = arena.c4().state() == C4BotSnapshot.State.PLANTED
                || (arena.c4().state() == C4BotSnapshot.State.CARRIED
                && self.uuid().equals(arena.c4().carrierId()));
        if (navMesh != null && liveTicks >= 40) {
            final List<NavMesh.FlagCluster> clusters = navMesh.findFlagClusters("SMOKE_SPOT");
            for (final NavMesh.FlagCluster cluster : clusters) {
                if (this.isSpotOnTeamCooldown(bot, arena, self, "SMOKE_SPOT", cluster)) {
                    continue;
                }
                final double d2 = BotPerception.horizontalDistSq(
                        bot.getX(), bot.getZ(), cluster.centerX(), cluster.centerZ());
                if (d2 < 49.0d || d2 > 900.0d) {
                    continue;
                }
                if (!isPathApproachingCluster(cluster, 8.5d, currentPath, pathIndex, currentGoal, roundAssignedGoal)) {
                    continue;
                }
                if (!earlyContest && !c4Active && !recentlyHurt
                        && !hasThreatNearPoint(perception, arena, self, cluster.centerX(), cluster.centerZ(),
                        20.0d, nowMs, tickCounter, lastKnownEnemyPos, targetLastSeenMs)) {
                    continue;
                }
                final BotPosition target = new BotPosition(
                        cluster.centerX(), cluster.centerY(), cluster.centerZ());
                if (BotPerception.isAlreadySmoked(smokes, target, nowMs)) {
                    continue;
                }
                if (this.tryBeginSolvedThrow(bot, weapons, difficulty, random, slot, target, "SPOT:SMOKE_SPOT", arena, self)) {
                    this.markSpotThrownByTeam(bot, arena, self, "SMOKE_SPOT", cluster);
                    return true;
                }
            }
        }
        return false;
    }

    private boolean tryThrowIntentFlashSpot(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotPerception perception,
            final BotDifficulty difficulty,
            final Random random,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final long nowMs,
            final int tickCounter,
            final int liveTicks,
            final BotPosition lastKnownEnemyPos,
            final long targetLastSeenMs,
            final List<FunnelSmoother.SmoothWaypoint> currentPath,
            final int pathIndex,
            final BotPosition currentGoal,
            final BotPosition roundAssignedGoal
    ) {
        final int slot = findThrowableSlot(bot, "flash");
        if (slot < 0) {
            return false;
        }
        final List<NavMesh.FlagCluster> clusters = navMesh.findFlagClusters("FLASH_SPOT");
        if (clusters.isEmpty()) {
            return false;
        }
        final boolean earlyContest = liveTicks <= 300;
        final List<NavMesh.FlagCluster> candidates = new ArrayList<>();
        for (final NavMesh.FlagCluster cluster : clusters) {
            if (this.isSpotOnTeamCooldown(bot, arena, self, "FLASH_SPOT", cluster)) {
                continue;
            }
            final double d2 = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(), cluster.centerX(), cluster.centerZ());
            if (d2 < 90.25d || d2 > 1156.0d) { // 9.5m .. 34m
                continue;
            }
            if (!isPathApproachingCluster(cluster, 6.5d, currentPath, pathIndex, currentGoal, roundAssignedGoal)) {
                continue;
            }
            final boolean hasLocalThreat = hasThreatNearPoint(
                    perception, arena, self, cluster.centerX(), cluster.centerZ(),
                    16.0d, nowMs, tickCounter, lastKnownEnemyPos, targetLastSeenMs);
            final boolean clusterUnclear = isClusterUncleared(bot, arena, self, cluster, 200L);
            if (!earlyContest && !hasLocalThreat && !clusterUnclear) {
                continue;
            }
            candidates.add(cluster);
        }
        if (candidates.isEmpty()) {
            return false;
        }
        candidates.sort((a, b) -> Double.compare(
                BotPerception.horizontalDistSq(bot.getX(), bot.getZ(), b.centerX(), b.centerZ()),
                BotPerception.horizontalDistSq(bot.getX(), bot.getZ(), a.centerX(), a.centerZ())));
        for (final NavMesh.FlagCluster cluster : candidates) {
            final BotPosition target = new BotPosition(
                    cluster.centerX(), cluster.centerY(), cluster.centerZ());
            if (this.tryBeginSolvedThrow(bot, weapons, difficulty, random, slot, target, "SPOT:FLASH_SPOT", arena, self)) {
                this.markSpotThrownByTeam(bot, arena, self, "FLASH_SPOT", cluster);
                return true;
            }
        }
        return false;
    }

    private boolean tryThrowAtFlaggedSpot(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotPerception perception,
            final BotDifficulty difficulty,
            final Random random,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final String spotFlag,
            final String throwableKeyword,
            final boolean skipIfBurning,
            final long nowMs,
            final int tickCounter,
            final int liveTicks,
            final BotPosition lastKnownEnemyPos,
            final long targetLastSeenMs,
            final List<FunnelSmoother.SmoothWaypoint> currentPath,
            final int pathIndex,
            final BotPosition currentGoal,
            final BotPosition roundAssignedGoal
    ) {
        final int slot = findThrowableSlot(bot, throwableKeyword);
        if (slot < 0) {
            return false;
        }
        final List<NavMesh.FlagCluster> clusters = navMesh.findFlagClusters(spotFlag);
        if (clusters.isEmpty()) {
            return false;
        }
        final boolean earlyContest = liveTicks >= 60 && liveTicks <= 280;
        final int startIdx = random.nextInt(clusters.size());
        for (int i = 0; i < clusters.size(); i++) {
            final NavMesh.FlagCluster cluster = clusters.get((startIdx + i) % clusters.size());
            if (this.isSpotOnTeamCooldown(bot, arena, self, spotFlag, cluster)) {
                continue;
            }
            final double d2 = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(), cluster.centerX(), cluster.centerZ());
            if (d2 < 49.0d || d2 > 1156.0d) {
                continue;
            }
            final boolean supportedByIntel = hasThreatNearPoint(
                    perception, arena, self, cluster.centerX(), cluster.centerZ(),
                    12.0d, nowMs, tickCounter, lastKnownEnemyPos, targetLastSeenMs);
            final boolean earlyOnOwnLane = earlyContest
                    && isPathApproachingCluster(cluster, 10.0d, currentPath, pathIndex, currentGoal, roundAssignedGoal);
            if (!supportedByIntel && !earlyOnOwnLane) {
                continue;
            }
            final BotPosition target = new BotPosition(
                    cluster.centerX(), cluster.centerY(), cluster.centerZ());
            if (skipIfBurning && perception.isAlreadyOnFire(bot, target)) {
                continue;
            }
            if (this.tryBeginSolvedThrow(bot, weapons, difficulty, random, slot, target, "SPOT:" + spotFlag, arena, self)) {
                this.markSpotThrownByTeam(bot, arena, self, spotFlag, cluster);
                return true;
            }
        }
        return false;
    }

    private boolean tryBeginSolvedThrow(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty,
            final Random random,
            final int slot,
            final BotPosition target,
            final String intent,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        if (!safeImpact(bot, throwableIdOf(bot.getInventory().getItem(slot)), target)) return false;
        final BallisticSolver.Solution sol = solveBallisticSolution(bot, difficulty, slot, target);
        if (sol == null) {
            return false;
        }
        final String rawId = throwableIdOf(bot.getInventory().getItem(slot));
        final BotPosition predictedLanding = new BotPosition(sol.landingX(), sol.landingY(), sol.landingZ());
        if (!safeImpact(bot, rawId, predictedLanding)) return false;
        if (rawId.contains("flash")
                && !isFlashThrowSafe(bot, difficulty, arena, self, predictedLanding)) {
            return false;
        }
        final float throwJitterDeg = throwJitterForDifficulty(difficulty);
        this.activeThrowSlot = slot;
        this.throwTargetPos = target;
        this.throwIntent = intent == null ? "UTILITY" : intent;
        this.throwItemName = rawId == null ? "throwable" : rawId.replace("lrtactical:", "");
        this.throwPredictedLanding = predictedLanding;
        this.throwTrajectory = sol.trajectory();
        this.solvedThrowYaw = sol.yaw() + (float) (random.nextGaussian() * throwJitterDeg);
        this.solvedThrowPitch = Mth.clamp(
                sol.pitch() + (float) (random.nextGaussian() * throwJitterDeg),
                -82.0f, 30.0f);
        this.throwHoldTicks = 0;
        this.throwReleaseUsingTicks = computeReleaseUsingTicks(difficulty, random, rawId, sol.flightTicks());
        weapons.setAiming(bot, false);
        bot.selectHotbarSlot(slot);
        return true;
    }

    private void beginTrackReleasedProjectile(final CsBotPlayer bot) {
        this.trackedThrownEntityId = null;
        this.actualThrowTrail.clear();
        this.trackedThrownTicks = 0;
        final ServerLevel level = bot.serverLevel();
        final List<Projectile> found = level.getEntitiesOfClass(
                Projectile.class,
                bot.getBoundingBox().inflate(3.0d),
                p -> p.isAlive() && bot.equals(p.getOwner()));
        Projectile newest = null;
        for (final Projectile p : found) {
            if (newest == null || p.tickCount < newest.tickCount) {
                newest = p;
            }
        }
        if (newest != null) {
            this.trackedThrownEntityId = newest.getUUID();
            this.actualThrowTrail.add(new double[]{newest.getX(), newest.getY(), newest.getZ()});
        }
    }

    private void finishThrow(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty,
            final int tickCounter,
            final Runnable equipBestWeapon
    ) {
        if (this.throwTargetPos != null) {
            this.lastReleasedThrowDebug = new BotBrain.ThrowDebugSnapshot(
                    this.throwItemName,
                    this.throwIntent,
                    this.throwTargetPos,
                    this.throwPredictedLanding,
                    this.throwTrajectory,
                    List.copyOf(this.actualThrowTrail),
                    this.throwHoldTicks,
                    17,
                    17,
                    this.solvedThrowYaw,
                    this.solvedThrowPitch,
                    true,
                    true
            );
            this.lastReleasedThrowExpireTick = tickCounter + 60;
        }
        this.activeThrowSlot = -1;
        this.throwTargetPos = null;
        this.throwPredictedLanding = null;
        this.throwTrajectory = List.of();
        this.throwHoldTicks = 0;
        this.throwReleaseUsingTicks = 17;
        this.throwCooldownTicks = difficulty.throwCooldownTicks();
        equipBestWeapon.run();
        weapons.onEquipSlot(bot, bot.getInventory().selected);
    }

    private boolean isClusterAlreadyThrown(final NavMesh.FlagCluster cluster) {
        for (final NavArea a : cluster.areas()) {
            if (this.thrownSpotAreaIds.contains(a.id())) {
                return true;
            }
        }
        return false;
    }

    private void markClusterThrown(final NavMesh.FlagCluster cluster) {
        for (final NavArea a : cluster.areas()) {
            this.thrownSpotAreaIds.add(a.id());
        }
    }

    private boolean isSpotOnTeamCooldown(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String spotFlag,
            final NavMesh.FlagCluster cluster
    ) {
        if (this.isClusterAlreadyThrown(cluster)) {
            return true;
        }
        if (arena == null || self == null) {
            return false;
        }
        return TeamBlackboard.isSpotOnCooldown(
                arena.arenaName(), self.team(), spotFlag, cluster,
                bot.serverLevel().getGameTime(), 400L);
    }

    private void markSpotThrownByTeam(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String spotFlag,
            final NavMesh.FlagCluster cluster
    ) {
        this.markClusterThrown(cluster);
        if (arena == null || self == null) {
            return;
        }
        TeamBlackboard.markSpotThrown(
                arena.arenaName(), self.team(), spotFlag, cluster,
                bot.serverLevel().getGameTime());
    }

    private static boolean isPathApproachingCluster(
            final NavMesh.FlagCluster cluster,
            final double radius,
            final List<FunnelSmoother.SmoothWaypoint> currentPath,
            final int pathIndex,
            final BotPosition currentGoal,
            final BotPosition roundAssignedGoal
    ) {
        final double radiusSq = radius * radius;
        if (!currentPath.isEmpty() && pathIndex < currentPath.size()) {
            for (int i = pathIndex; i < currentPath.size(); i++) {
                final FunnelSmoother.SmoothWaypoint wp = currentPath.get(i);
                if (Math.abs(wp.y() - cluster.centerY()) <= 3.0d
                        && BotPerception.horizontalDistSq(wp.x(), wp.z(), cluster.centerX(), cluster.centerZ()) <= radiusSq) {
                    return true;
                }
            }
        }
        if (currentGoal != null
                && Math.abs(currentGoal.y() - cluster.centerY()) <= 3.0d
                && BotPerception.horizontalDistSq(currentGoal.x(), currentGoal.z(),
                cluster.centerX(), cluster.centerZ()) <= radiusSq) {
            return true;
        }
        return roundAssignedGoal != null
                && Math.abs(roundAssignedGoal.y() - cluster.centerY()) <= 3.0d
                && BotPerception.horizontalDistSq(roundAssignedGoal.x(), roundAssignedGoal.z(),
                cluster.centerX(), cluster.centerZ()) <= radiusSq;
    }

    private static boolean hasLivingEnemy(final ArenaBotSnapshot arena, final BotPlayerSnapshot self) {
        if (arena == null || self == null) {
            return false;
        }
        for (final BotPlayerSnapshot p : arena.players()) {
            if (p.alive() && !p.spectator() && p.connected()
                    && !p.team().equals(self.team()) && !"NONE".equals(p.team())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasThreatNearPoint(
            final BotPerception perception,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final double x,
            final double z,
            final double radius,
            final long nowMs,
            final int tickCounter,
            final BotPosition lastKnownEnemyPos,
            final long targetLastSeenMs
    ) {
        final double rSq = radius * radius;
        if (lastKnownEnemyPos != null
                && (nowMs - targetLastSeenMs) <= 8_000L
                && BotPerception.horizontalDistSq(lastKnownEnemyPos.x(), lastKnownEnemyPos.z(), x, z) <= rSq) {
            return true;
        }
        final BotPerception.SoundCue recentCue = perception.lastHeardCue();
        if (recentCue != null
                && (tickCounter - recentCue.tick()) <= 100
                && BotPerception.horizontalDistSq(recentCue.pos().x(), recentCue.pos().z(), x, z) <= rSq) {
            return true;
        }
        if (arena != null && self != null) {
            final TeamBlackboard.TeamIntel intel = TeamBlackboard.intel(arena.arenaName(), self.team());
            if (intel != null && (nowMs - intel.timestampMs()) <= 8_000L
                    && BotPerception.horizontalDistSq(intel.pos().x(), intel.pos().z(), x, z) <= rSq) {
                return true;
            }
        }
        return false;
    }

    private static boolean isClusterUncleared(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh.FlagCluster cluster,
            final long staleTicks
    ) {
        if (arena == null || self == null) {
            return true;
        }
        final Map<Integer, Long> clearedMap = TeamBlackboard.clearedAreas(arena.arenaName(), self.team());
        if (clearedMap == null) {
            return true;
        }
        final long gameTick = bot.serverLevel().getGameTime();
        for (final NavArea a : cluster.areas()) {
            final Long last = clearedMap.get(a.id());
            if (last == null || (gameTick - last) >= staleTicks) {
                return true;
            }
        }
        return false;
    }

    private static boolean isClosestTeammateTo(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BotPosition target,
            final int maxRank
    ) {
        final double myDistSq = BotPerception.horizontalDistSq(bot.getX(), bot.getZ(), target.x(), target.z());
        int closerCount = 0;
        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || !other.connected()
                    || !other.team().equals(self.team()) || other.uuid().equals(self.uuid())) {
                continue;
            }
            final double otherDistSq = BotPerception.horizontalDistSq(other.x(), other.z(), target.x(), target.z());
            if (otherDistSq < myDistSq - 0.1d
                    || (Math.abs(otherDistSq - myDistSq) <= 0.1d
                    && other.uuid().compareTo(self.uuid()) < 0)) {
                closerCount++;
            }
        }
        return closerCount < maxRank;
    }

    private static int computeReleaseUsingTicks(
            final BotDifficulty difficulty,
            final Random random,
            final String rawThrowableId,
            final int flightTicks
    ) {
        if (rawThrowableId == null || !difficulty.isHighTier()) {
            return 17;
        }
        final boolean isFlash = rawThrowableId.contains("flash");
        final boolean isM67 = rawThrowableId.contains("m67");
        if (!isFlash && !isM67) {
            return 17;
        }
        final double cookProb = switch (difficulty) {
            case HARD -> 0.50d;
            case PROFESSIONAL -> 0.85d;
            case GOD -> 1.00d;
            default -> 0.0d;
        };
        if (cookProb <= 0.0d || (cookProb < 1.0d && random.nextDouble() >= cookProb)) {
            return 17;
        }
        final int lifeTime = isFlash ? 60 : 75;
        final int effectiveFlight = flightTicks + Math.max(3, flightTicks / 5);
        final int postArrivalMargin = isM67
                ? switch (difficulty) {
                    case HARD -> 9 + random.nextInt(3);
                    case PROFESSIONAL -> 6 + random.nextInt(3);
                    case GOD -> 5;
                    default -> 12;
                }
                : switch (difficulty) {
                    case HARD -> 5 + random.nextInt(3);
                    case PROFESSIONAL -> 3 + random.nextInt(2);
                    case GOD -> 2;
                    default -> 8;
                };
        final int timingError = switch (difficulty) {
            case HARD -> random.nextInt(5) - 2;
            case PROFESSIONAL -> random.nextInt(3) - 1;
            default -> 0;
        };
        final int desiredCook = lifeTime - (effectiveFlight + postArrivalMargin) + timingError;
        final int maxSafeCook = Math.max(0, lifeTime - 14);
        final int cookTicks = Mth.clamp(desiredCook, 0, maxSafeCook);
        return 17 + cookTicks;
    }

    private static int maxUsingTicksForFlight(final String rawThrowableId, final int flightTicks) {
        final boolean isFlash = rawThrowableId != null && rawThrowableId.contains("flash");
        final boolean isM67 = rawThrowableId != null && rawThrowableId.contains("m67");
        if (!isFlash && !isM67) {
            return 17;
        }
        final int lifeTime = isFlash ? 60 : 75;
        final int effectiveFlight = flightTicks + Math.max(3, flightTicks / 5);
        final int minMargin = isM67 ? 5 : 2;
        final int maxCook = Mth.clamp(lifeTime - (effectiveFlight + minMargin), 0, Math.max(0, lifeTime - 14));
        return 17 + maxCook;
    }

    private static boolean isFlashThrowSafe(
            final CsBotPlayer bot,
            final BotDifficulty difficulty,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BotPosition landing
    ) {
        final ServerLevel level = bot.serverLevel();
        final Vec3 flashPos = new Vec3(landing.x(), landing.y() + 1.0d, landing.z());
        final Vec3 selfEye = bot.getEyePosition();
        final double selfDist = selfEye.distanceTo(flashPos);
        if (selfDist < 9.0d) {
            return false;
        }
        if (selfDist < 16.0d && BotPerception.hasLineOfSight(bot, level, selfEye, flashPos)) {
            return false;
        }
        if (arena == null || self == null) {
            return true;
        }
        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || !other.connected()
                    || other.uuid().equals(self.uuid())
                    || !other.team().equals(self.team())) {
                continue;
            }
            final Vec3 mateEye = new Vec3(other.x(), BotPerception.resolvePlayerHeadY(level, other), other.z());
            final double mateDist = mateEye.distanceTo(flashPos);
            if (mateDist < 8.0d) {
                return false;
            }
            if (difficulty != BotDifficulty.SIMPLE
                    && mateDist < 24.0d && BotPerception.hasLineOfSight(bot, level, mateEye, flashPos)) {
                final Entity mateEntity = level.getEntity(other.uuid());
                final float yawToFlash = AimController.computeYaw(
                        flashPos.x - mateEye.x, flashPos.z - mateEye.z);
                if (mateEntity == null) {
                    return false;
                }
                if (AimController.isWithinYawCone(mateEntity.getYRot(), yawToFlash, 100.0f)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static float throwJitterForDifficulty(final BotDifficulty difficulty) {
        return switch (difficulty) {
            case SIMPLE -> 3.5f;
            case NORMAL -> 1.5f;
            case HARD -> 0.6f;
            case PROFESSIONAL -> 0.15f;
            case GOD -> 0.0f;
        };
    }

    private static BallisticSolver.Solution solveBallisticSolution(
            final CsBotPlayer bot,
            final BotDifficulty difficulty,
            final int slot,
            final BotPosition target
    ) {
        final ServerLevel level = bot.serverLevel();
        final Vec3 eye = bot.getEyePosition();
        final float minLobPitch;
        final float pitchStep;
        switch (difficulty) {
            case SIMPLE -> {
                minLobPitch = -40.0f;
                pitchStep = 5.0f;
            }
            case NORMAL -> {
                minLobPitch = -60.0f;
                pitchStep = 3.5f;
            }
            case HARD -> {
                minLobPitch = -75.0f;
                pitchStep = 2.5f;
            }
            case PROFESSIONAL -> {
                minLobPitch = -80.0f;
                pitchStep = 1.5f;
            }
            case GOD -> {
                minLobPitch = -82.0f;
                pitchStep = 1.0f;
            }
            default -> {
                minLobPitch = -60.0f;
                pitchStep = 3.5f;
            }
        }
        final String throwId = throwableIdOf(bot.getInventory().getItem(slot));
        final boolean isMolotov = throwId != null && throwId.contains("molotov");
        final boolean isFlash = throwId != null && throwId.contains("flash");
        final boolean isHe = throwId != null && throwId.contains("m67");
        final double bounceFactor = isMolotov ? 0.55d : 0.70d;
        final int fuseTicks = isFlash ? 58 : (isHe ? 72 : 85);

        final int bankShotLevel = switch (difficulty) {
            case SIMPLE -> 0;
            case NORMAL -> 1;
            case HARD -> 2;
            case PROFESSIONAL, GOD -> 3;
        };

        return BallisticSolver.solveBounceThrow(
                eye.x, eye.y, eye.z,
                target.x(), target.y() + 0.25d, target.z(),
                BallisticSolver.DEFAULT_INITIAL_SPEED,
                BallisticSolver.DEFAULT_GRAVITY,
                BallisticSolver.DEFAULT_DRAG,
                isMolotov,
                bounceFactor,
                fuseTicks,
                minLobPitch,
                pitchStep,
                bankShotLevel,
                (x1, y1, z1, x2, y2, z2) -> {
                    final BlockHitResult hit = level.clip(new ClipContext(
                            new Vec3(x1, y1, z1),
                            new Vec3(x2, y2, z2),
                            ClipContext.Block.COLLIDER,
                            ClipContext.Fluid.NONE,
                            bot));
                    if (hit.getType() != HitResult.Type.BLOCK) {
                        return null;
                    }
                    final Vec3 loc = hit.getLocation();
                    final Direction dir = hit.getDirection();
                    return new BallisticSolver.HitInfo(
                            loc.x, loc.y, loc.z,
                            dir.getStepX(), dir.getStepY(), dir.getStepZ());
                }
        ).orElse(null);
    }

    public static int findThrowableSlot(final CsBotPlayer bot, final String... preferredKeywords) {
        for (final String kw : preferredKeywords) {
            for (int slot = 3; slot <= 6; slot++) {
                final String id = throwableIdOf(bot.getInventory().getItem(slot));
                if (id != null && id.contains(kw)) {
                    return slot;
                }
            }
        }
        return -1;
    }

    public static String throwableIdOf(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        final CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return null;
        }
        final CompoundTag tag = custom.copyTag();
        if (!tag.contains("ThrowableId")) {
            return null;
        }
        return tag.getString("ThrowableId").toLowerCase(Locale.ROOT);
    }
}
