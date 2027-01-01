// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.api.bot.C4BotSnapshot;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.player.CsBotPlayer;
import org.cubedstrike.bot.weapon.WeaponAdapter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Tactical decision & objective subsystem extracted from {@link BotBrain}.
 *
 * <p>Owns T/CT objective handling (C4 pickup/plant/jitter/guard/save, CT retake staging/defuse/save),
 * role-based goal selection, Buddy Follow, Trade-Kill swing, static camp-spot reservation & rotation,
 * and late-round anti-stalemate sweeps.</p>
 */
public final class BotTacticalDirector {

    private static final long SESSION_TACTIC_SALT = System.nanoTime();

    public interface BrainHooks {
        void setState(BotBrain.State state);
        void navigateToward(BotPosition goal, NavMesh navMesh, boolean stealth, ArenaBotSnapshot arena);
        void aimAtOpenWatchAngle(ArenaBotSnapshot arena, NavMesh navMesh);
        void clearCurrentPath();
    }

    private final FailedGoals failed = new FailedGoals();

    void beginTick(NavMesh mesh, int tick) {
        failed.advance(mesh, tick);
    }

    boolean unavailable(BotPosition goal) {
        return failed.excludes(goal);
    }

    void rejectGoal(CsBotPlayer bot, BotPosition goal) {
        failed.reject(goal);
        if (failed.excludes(roundPlantSite)) {
            roundPlantSite = null;
            plantAttemptTicks = plantJitterTicks = 0;
        }
        if (failed.excludes(retakeStagingPos)) {
            retakeStagingPos = null;
            retakeStagingDone = true;
        }
        if (failed.excludes(c4EscapePos)) c4EscapePos = null;
        if (failed.excludes(roundGuardPos)) {
            roundGuardPos = null;
            guardShiftTick = 0;
            releaseReservedSpot(bot);
        }
        if (failed.excludes(roundAssignedGoal)) {
            if (reservedSpotKey != null) visitedSpotKeys.add(reservedSpotKey);
            releaseReservedSpot(bot);
            roundAssignedGoal = null;
        }
        if (failed.excludes(tradeTargetPos)) {
            tradeTargetPos = null;
            tradeSwingUntilTick = 0;
        }
    }

    private BotPosition roundAssignedGoal;
    private BotPosition roundPlantSite;
    private int nextPlantSearch;
    private int assignedAttackSite = -1;
    private int plantAttemptTicks;
    private int plantJitterTicks;
    private double plantJitterDx;
    private double plantJitterDz;
    private BotPosition roundGuardPos;
    private BotPosition c4EscapePos;
    private Boolean c4SaveForTeammateDecision;
    private Boolean c4SaveForNoTimeDecision;
    private Boolean c4SaveForTBlastDecision;
    private String reservedSpotKey;
    private String reservedLocation;
    private SpotChoice selectedSpot;

    org.cubedstrike.bot.nav.TacticalPoint watchPoint(NavMesh mesh, BotPosition goal) {
        if (selectedSpot == null || !selectedSpot.position().equals(goal)) return null;
        var point = selectedSpot.anchor();
        return point != null && mesh.points().contains(point) ? point : null;
    }
    private final Set<String> visitedSpotKeys = new HashSet<>();
    private int lastContactTick = -1000;
    private boolean hadContactAtCurrentSpot;
    private long lastRotatedIntelMs;
    private long roundRouteSeed = 1L;
    private boolean retakeRoutePicked;
    private BotPosition retakeStagingPos;
    private int retakeStageArriveTick = -1;
    private boolean retakeStagingDone;
    private int patrolHoldUntilTick;
    private int guardShiftTick;
    private int supportUntilTick;
    private BotPosition rotationSite;

    BotPosition rotationSite() { return rotationSite; }
    private BotPosition tradeTargetPos;
    private int tradeSwingUntilTick;
    private long lastHandledTradeCallMs;
    private UUID followingBuddyId;
    private Boolean ambushDisciplineDecision;

    public BotPosition roundAssignedGoal() {
        return this.roundAssignedGoal;
    }

    public void clearRoundAssignedGoal() {
        this.roundAssignedGoal = null;
    }

    public BotPosition roundPlantSite() {
        return this.roundPlantSite;
    }

    public String reservedSpotKey() {
        return this.reservedSpotKey;
    }

    public long roundRouteSeed() {
        return this.roundRouteSeed;
    }

    public BotPosition tradeTargetPos() {
        return this.tradeTargetPos;
    }

    public boolean isTradeSwinging(final int tickCounter) {
        return this.tradeTargetPos != null && tickCounter <= this.tradeSwingUntilTick;
    }

    public boolean isFollowingBuddy() {
        return this.followingBuddyId != null;
    }

    public void recordEnemyContact(final int tickCounter, BotPosition position) {
        this.lastContactTick = tickCounter;
        BotPosition post = roundGuardPos != null ? roundGuardPos : roundAssignedGoal;
        if (post != null && post.distanceSquared(position) <= 6.25) {
            this.hadContactAtCurrentSpot = true;
        }
    }


    public void resetForDebug(final CsBotPlayer bot) {
        this.releaseReservedSpot(bot);
        this.tradeTargetPos = null;
        this.tradeSwingUntilTick = 0;
        this.followingBuddyId = null;
    }

    public void resetForNewRound(final CsBotPlayer bot, final Random random) {
        this.releaseReservedSpot(bot);
        this.visitedSpotKeys.clear();
        failed.clear();
        this.lastContactTick = -1000;
        this.hadContactAtCurrentSpot = false;
        this.lastRotatedIntelMs = 0L;
        this.c4EscapePos = null;
        this.c4SaveForTeammateDecision = null;
        this.c4SaveForNoTimeDecision = null;
        this.c4SaveForTBlastDecision = null;
        this.tradeTargetPos = null;
        this.tradeSwingUntilTick = 0;
        this.lastHandledTradeCallMs = 0L;
        this.followingBuddyId = null;
        this.roundAssignedGoal = null;
        this.roundPlantSite = null;
        nextPlantSearch = 0;
        assignedAttackSite = -1;
        this.plantAttemptTicks = 0;
        this.plantJitterTicks = 0;
        this.roundGuardPos = null;
        this.guardShiftTick = 0;
        this.roundRouteSeed = random.nextLong();
        if (this.roundRouteSeed == 0L) {
            this.roundRouteSeed = 1L;
        }
        this.retakeRoutePicked = false;
        this.retakeStagingPos = null;
        this.retakeStageArriveTick = -1;
        this.retakeStagingDone = false;
        this.patrolHoldUntilTick = 0;
        this.ambushDisciplineDecision = null;
    }

    public void releaseReservedSpot(final CsBotPlayer bot) {
        patrolHoldUntilTick = 0;
        supportUntilTick = 0;
        rotationSite = null;
        hadContactAtCurrentSpot = false;
        if (this.reservedSpotKey != null) {
            TeamBlackboard.releaseSpot(this.reservedSpotKey, bot.getUUID());
            TeamBlackboard.releaseSpot(this.reservedLocation, bot.getUUID());
            this.reservedLocation = null;
            this.selectedSpot = null;
            this.reservedSpotKey = null;
        }
    }

    /**
     * Implicit human-objective cover: when a nearby human teammate is actively planting (T)
     * or defusing (CT), closest bots yield the defuse slot and hold a protective guard angle
     * around the human instead of wandering off or fighting over the C4.
     */
    public boolean tryCoverHumanObjective(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final BrainHooks hooks
    ) {
        if (arena == null || self == null) {
            return false;
        }
        final BotPlayerSnapshot humanObjectiveMate;
        final boolean isDefuseCover;
        if ("T".equals(self.team())) {
            humanObjectiveMate = BotPerception.findHumanPlanter(bot.serverLevel(), arena, self);
            isDefuseCover = false;
        } else if ("CT".equals(self.team())) {
            humanObjectiveMate = BotPerception.findHumanDefuser(bot.serverLevel(), arena, self);
            isDefuseCover = true;
        } else {
            return false;
        }
        if (humanObjectiveMate == null) {
            return false;
        }
        if (isDefuseCover) {
            // Always yield C4 defusal to the human player who is actively defusing.
            TeamBlackboard.removeActiveDefuser(arena.arenaName(), bot.getUUID());
            bot.abortMining();
            // If all Ts are already dead, fall through to tryObjective so CT can still save if desired.
            boolean anyTAlive = false;
            for (final BotPlayerSnapshot p : arena.players()) {
                if ("T".equals(p.team()) && p.alive() && !p.spectator()) {
                    anyTAlive = true;
                    break;
                }
            }
            if (!anyTAlive) {
                return false;
            }
        }
        final double d2 = BotPerception.horizontalDistSq(
                bot.getX(), bot.getZ(), humanObjectiveMate.x(), humanObjectiveMate.z());
        if (d2 > 18.0d * 18.0d || Math.abs(humanObjectiveMate.y() - bot.getY()) > 3.5d) {
            return false;
        }
        if (!isClosestTeammateTo(bot, arena, self, humanObjectiveMate.position(), 2)) {
            return false;
        }
        hooks.setState(BotBrain.State.NAVIGATE);
        if (d2 > 6.5d * 6.5d) {
            final BotPosition guardSpot = computeTrailPositionBehind(bot, humanObjectiveMate, 4.5d, navMesh);
            hooks.navigateToward(guardSpot, navMesh, false, arena);
            return true;
        }
        // Within 6.5m of the planting/defusing human: hold steady and watch open threat angles.
        bot.input().resetMovement();
        bot.input().sneaking = d2 >= 2.5d * 2.5d;
        hooks.aimAtOpenWatchAngle(arena, navMesh);
        return true;
    }

    public boolean tryObjective(
            final CsBotPlayer bot,
            final AimController aim,
            final BotDifficulty difficulty,
            final BotPersonality personality,
            final Random random,
            final int tickCounter,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final BrainHooks hooks
    ) {
        final C4BotSnapshot c4 = arena.c4();

        // T when C4 is dropped on the ground: send the closest living T to retrieve the bomb.
        if ("T".equals(self.team())
                && c4.state() == C4BotSnapshot.State.DROPPED
                && c4.position() != null) {
            final BotPosition dropped = c4.position();
            if (!failed.excludes(dropped) && isClosestTeammateTo(bot, arena, self, dropped, 1)) {
                hooks.setState(BotBrain.State.NAVIGATE);
                hooks.navigateToward(dropped, navMesh, false, arena);
                return true;
            }
        }

        // T carrying C4: move well inside this round's chosen BOMB_SITE and only stop to plant
        // once CubedStrike has switched slot 7 from quartz to GOLDEN_APPLE (authoritative inPlantZone).
        if ("T".equals(self.team())
                && c4.state() == C4BotSnapshot.State.CARRIED
                && bot.getUUID().equals(c4.carrierId())
                && !arena.c4PlantZones().isEmpty()) {
            if (this.roundPlantSite == null) {
                if (tickCounter < nextPlantSearch) return false;
                this.roundPlantSite = this.pickPlantTarget(arena, navMesh, self.position());
                if (roundPlantSite == null) nextPlantSearch = tickCounter + 20;
            }
            final BotPosition site = this.roundPlantSite;
            if (site == null || failed.excludes(site)) {
                this.roundPlantSite = null;
                return false;
            }
            final boolean c4ReadyToPlant = bot.getInventory().getItem(7).is(Items.GOLDEN_APPLE);
            final double distToTargetSq = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(), site.x(), site.z());

            if (this.plantJitterTicks > 0) {
                this.plantJitterTicks--;
                hooks.setState(BotBrain.State.NAVIGATE);
                bot.stopUsingMainHandItem();
                BotNavigationMotor.applyWorldMoveInput(this.plantJitterDx, this.plantJitterDz, bot.input(), 0.9f);
                bot.input().sprinting = false;
                bot.input().sneaking = false;
                bot.input().jumping = false;
                return true;
            }

            if (c4ReadyToPlant && distToTargetSq <= 9.0d) {
                this.plantAttemptTicks++;
                if (this.plantAttemptTicks > 45) {
                    this.plantAttemptTicks = 0;
                    bot.stopUsingMainHandItem();
                    final BotPosition trueCenter = nearestPoint(
                            arena.c4PlantZones(), bot.getX(), bot.getY(), bot.getZ());
                    final double jx = trueCenter != null ? (trueCenter.x() - bot.getX()) : 0.0d;
                    final double jz = trueCenter != null ? (trueCenter.z() - bot.getZ()) : 0.0d;
                    final double jlen = Math.sqrt(jx * jx + jz * jz);
                    final double baseAngle = jlen > 0.3d
                            ? Math.atan2(jz, jx)
                            : (random.nextDouble() * Math.PI * 2.0d);
                    final double angle = baseAngle + (random.nextDouble() - 0.5d) * 1.4d;
                    this.plantJitterDx = Math.cos(angle);
                    this.plantJitterDz = Math.sin(angle);
                    this.plantJitterTicks = 16;
                    return true;
                }
                hooks.setState(BotBrain.State.PLANT_C4);
                bot.input().resetMovement();
                bot.selectHotbarSlot(7);
                bot.useMainHandItem();
                return true;
            }
            this.plantAttemptTicks = 0;
            hooks.setState(BotBrain.State.NAVIGATE);
            hooks.navigateToward(site, navMesh, false, arena);
            return true;
        }

        // T when C4 is planted and about to explode: save equipment outside lethal blast range.
        if ("T".equals(self.team())
                && c4.state() == C4BotSnapshot.State.PLANTED
                && c4.position() != null
                && c4.remainingSeconds() <= 11) {
            if (this.c4SaveForTBlastDecision == null) {
                final double saveProb = switch (difficulty) {
                    case SIMPLE -> 0.30d;
                    case NORMAL -> 0.65d;
                    case HARD -> 0.85d;
                    case PROFESSIONAL -> 0.95d;
                    case GOD -> 1.00d;
                };
                this.c4SaveForTBlastDecision = random.nextDouble() < saveProb;
            }
            if (Boolean.TRUE.equals(this.c4SaveForTBlastDecision)) {
                return this.executeC4SaveRetreat(bot, aim, difficulty, arena, c4.position(), navMesh, hooks);
            }
        }

        // CT when C4 is planted: decide whether to defuse or save equipment outside lethal C4 blast range.
        if ("CT".equals(self.team())
                && c4.state() == C4BotSnapshot.State.PLANTED
                && c4.position() != null) {
            final BotPosition c4Pos = c4.position();
            final double dx = c4Pos.x() - bot.getX();
            final double dy = c4Pos.y() - bot.getY();
            final double dz = c4Pos.z() - bot.getZ();
            final double distSq = dx * dx + dy * dy + dz * dz;
            final double dist = Math.sqrt(distSq);

            final UUID activeDefuserId = TeamBlackboard.activeDefuser(arena.arenaName());
            boolean anotherTeammateDefusing = BotPerception.findHumanDefuser(bot.serverLevel(), arena, self) != null;
            if (!anotherTeammateDefusing && activeDefuserId != null && !activeDefuserId.equals(self.uuid())) {
                final BotPlayerSnapshot defuserSnap = findPlayer(arena, activeDefuserId);
                if (defuserSnap != null && defuserSnap.alive() && !defuserSnap.spectator()
                        && "CT".equals(defuserSnap.team())) {
                    anotherTeammateDefusing = true;
                } else {
                    TeamBlackboard.removeActiveDefuser(arena.arenaName(), activeDefuserId);
                }
            }
            boolean anyTAlive = false;
            for (final BotPlayerSnapshot p : arena.players()) {
                if ("T".equals(p.team()) && p.alive() && !p.spectator()) {
                    anyTAlive = true;
                    break;
                }
            }

            // Save case 1: CT && all Ts are dead && a teammate is already defusing -> back off safely.
            if (!anyTAlive && anotherTeammateDefusing) {
                if (this.c4SaveForTeammateDecision == null) {
                    final double prob = switch (difficulty) {
                        case SIMPLE -> 0.20d;
                        case NORMAL -> 0.55d;
                        case HARD -> 0.80d;
                        case PROFESSIONAL -> 0.95d;
                        case GOD -> 1.00d;
                    };
                    this.c4SaveForTeammateDecision = random.nextDouble() < prob;
                }
                if (Boolean.TRUE.equals(this.c4SaveForTeammateDecision)) {
                    TeamBlackboard.removeActiveDefuser(arena.arenaName(), bot.getUUID());
                    bot.abortMining();
                    return this.executeC4SaveRetreat(bot, aim, difficulty, arena, c4Pos, navMesh, hooks);
                }
            }

            // Save case 2: remaining C4 time - (travel time + remaining defuse time) < 0 -> impossible to defuse, save!
            final double totalDefuseSec = estimateDefuseSeconds(bot);
            final double remainingDefuseSec = bot.isMiningBlock()
                    ? totalDefuseSec * Math.max(0.0d, 1.0d - bot.miningProgress())
                    : totalDefuseSec;
            final double travelSec = dist <= 3.2d ? 0.0d : (dist - 2.8d) / 4.8d;
            final boolean noTimeToDefuse = (c4.remainingSeconds() - (travelSec + remainingDefuseSec)) < 0.0d;
            if (noTimeToDefuse && !anotherTeammateDefusing) {
                if (this.c4SaveForNoTimeDecision == null) {
                    final double prob = switch (difficulty) {
                        case SIMPLE -> 0.25d;
                        case NORMAL -> 0.60d;
                        case HARD -> 0.85d;
                        case PROFESSIONAL -> 0.95d;
                        case GOD -> 1.00d;
                    };
                    this.c4SaveForNoTimeDecision = random.nextDouble() < prob;
                }
                if (Boolean.TRUE.equals(this.c4SaveForNoTimeDecision)) {
                    TeamBlackboard.removeActiveDefuser(arena.arenaName(), bot.getUUID());
                    bot.abortMining();
                    return this.executeC4SaveRetreat(bot, aim, difficulty, arena, c4Pos, navMesh, hooks);
                }
            }

            if (!this.retakeRoutePicked) {
                this.retakeRoutePicked = true;
                this.roundRouteSeed = random.nextLong();
                if (this.roundRouteSeed == 0L) {
                    this.roundRouteSeed = 1L;
                }
                hooks.clearCurrentPath();
            }
            if (distSq <= 10.5d) {
                hooks.setState(BotBrain.State.DEFUSE_C4);
                TeamBlackboard.setActiveDefuser(arena.arenaName(), bot.getUUID());
                bot.input().resetMovement();
                bot.selectHotbarSlot(7);
                final float yaw = AimController.computeYaw(dx, dz);
                final float pitch = AimController.computePitch(dx, (c4Pos.y() + 0.5d) - bot.getEyeY(), dz);
                aim.stepToward(yaw, pitch, difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
                bot.input().yaw = aim.yaw();
                bot.input().pitch = aim.pitch();
                bot.tickMineBlock(BlockPos.containing(c4Pos.x(), c4Pos.y(), c4Pos.z()));
                return true;
            }
            TeamBlackboard.removeActiveDefuser(arena.arenaName(), bot.getUUID());
            bot.abortMining();

            // Coordinated CT retake staging at authored RETAKE_ENTRY spots.
            if (!this.retakeStagingDone && navMesh != null && c4.remainingSeconds() >= 18 && dist > 10.0d) {
                int aliveCts = 0;
                boolean mateNearSite = false;
                for (final BotPlayerSnapshot p : arena.players()) {
                    if ("CT".equals(p.team()) && p.alive() && !p.spectator()) {
                        aliveCts++;
                        if (!p.uuid().equals(self.uuid())
                                && BotPerception.horizontalDistSq(p.x(), p.z(), c4Pos.x(), c4Pos.z()) <= 14.0d * 14.0d) {
                            mateNearSite = true;
                        }
                    }
                }
                if (aliveCts >= 2 && !mateNearSite) {
                    if (this.retakeStagingPos == null) {
                        this.retakeStagingPos = pickRetakeEntrySpot(bot, c4Pos, navMesh);
                    }
                    if (this.retakeStagingPos != null) {
                        final double dStageSq = BotPerception.horizontalDistSq(
                                bot.getX(), bot.getZ(),
                                this.retakeStagingPos.x(), this.retakeStagingPos.z());
                        if (dStageSq > 2.25d * 2.25d) {
                            hooks.setState(BotBrain.State.NAVIGATE);
                            hooks.navigateToward(this.retakeStagingPos, navMesh, false, arena);
                            return true;
                        }
                        if (this.retakeStageArriveTick < 0) {
                            this.retakeStageArriveTick = tickCounter;
                        }
                        boolean mateAtStage = false;
                        for (final BotPlayerSnapshot p : arena.players()) {
                            if ("CT".equals(p.team()) && p.alive() && !p.spectator()
                                    && !p.uuid().equals(self.uuid())
                                    && BotPerception.horizontalDistSq(p.x(), p.z(),
                                            this.retakeStagingPos.x(), this.retakeStagingPos.z()) <= 7.5d * 7.5d) {
                                mateAtStage = true;
                                break;
                            }
                        }
                        final boolean waitedEnough = (tickCounter - this.retakeStageArriveTick) >= 80;
                        final boolean hurtRecently = (bot.tickCount - bot.lastHurtTick()) <= 20;
                        if (mateAtStage || waitedEnough || hurtRecently) {
                            this.retakeStagingDone = true;
                        } else {
                            hooks.setState(BotBrain.State.NAVIGATE);
                            bot.input().resetMovement();
                            hooks.aimAtOpenWatchAngle(arena, navMesh);
                            return true;
                        }
                    } else {
                        this.retakeStagingDone = true;
                    }
                } else {
                    this.retakeStagingDone = true;
                }
            }

            hooks.setState(BotBrain.State.NAVIGATE);
            final boolean stealthApproach = c4.remainingSeconds() > 22
                    && distSq > 36.0d && distSq < 196.0d
                    && (personality == BotPersonality.LURKER
                    || personality == BotPersonality.SUPPORT);
            hooks.navigateToward(c4Pos, navMesh, stealthApproach, arena);
            return true;
        }

        TeamBlackboard.removeActiveDefuser(arena.arenaName(), bot.getUUID());
        return false;
    }

    public BotPosition chooseNavigationGoal(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty,
            final BotPersonality personality,
            final Random random,
            final int tickCounter,
            final int liveTicks,
            final BotPosition lastKnownEnemyPos,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final BrainHooks hooks
    ) {
        this.followingBuddyId = null;

        // 0. Active or newly triggered Trade-Kill Swing.
        final BotPosition tradeGoal = this.resolveTradeSwingGoal(
                bot, weapons, difficulty, random, tickCounter, arena, self, hooks);
        if (tradeGoal != null) {
            return tradeGoal;
        }

        final boolean holdingCampSpot = this.reservedSpotKey != null
                && (this.reservedSpotKey.contains("|SNIPER_SPOT|")
                || this.reservedSpotKey.contains("|RAT_SPOT|"));
        if (lastKnownEnemyPos != null && !failed.excludes(lastKnownEnemyPos)) {
            if (holdingCampSpot && this.roundAssignedGoal != null
                    && BotPerception.horizontalDistSq(bot.getX(), bot.getZ(),
                    this.roundAssignedGoal.x(), this.roundAssignedGoal.z()) < 4.0d) {
                if (this.ambushDisciplineDecision == null) {
                    this.ambushDisciplineDecision =
                            random.nextDouble() < difficulty.ambushDisciplineChance();
                }
                if (Boolean.TRUE.equals(this.ambushDisciplineDecision)) {
                    return this.roundAssignedGoal;
                }
            }
            return lastKnownEnemyPos;
        }
        this.ambushDisciplineDecision = null;

        // T after C4 is planted: prefer authored POST_PLANT spots within 28m of C4.
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().position() != null) {
            if (roundGuardPos != null && arena.c4().remainingSeconds() > 9
                    && BotPerception.horizontalDistSq(bot.getX(), bot.getZ(), roundGuardPos.x(), roundGuardPos.z()) < 2.25) {
                if (guardShiftTick == 0) guardShiftTick = tickCounter + 70 + random.nextInt(45);
                if (tickCounter >= guardShiftTick && tickCounter - lastContactTick > 35
                        && (hadContactAtCurrentSpot || Defense.crowded(self, arena.players()))) {
                    if (reservedSpotKey != null) visitedSpotKeys.add(reservedSpotKey);
                    releaseReservedSpot(bot);
                    roundGuardPos = null;
                    guardShiftTick = 0;
                }
            }
            if (failed.excludes(roundGuardPos)) roundGuardPos = null;
            if (this.roundGuardPos == null) {
                releaseReservedSpot(bot);
                BotPosition postPlant = null;
                if (navMesh != null) {
                    final BotPosition candidate = this.pickTaggedAreaPoint(
                            bot, random, arena, self, navMesh, "POST_PLANT", arena.c4().position(), true);
                    if (candidate != null
                            && BotPerception.horizontalDistSq(candidate.x(), candidate.z(),
                                    arena.c4().position().x(), arena.c4().position().z()) <= 28.0d * 28.0d) {
                        postPlant = candidate;
                    }
                }
                this.roundGuardPos = postPlant != null
                        ? postPlant
                        : pickGuardPositionAround(arena.c4().position(), navMesh, random);
            }
            return failed.excludes(roundGuardPos) ? null : roundGuardPos;
        }

        if ("T".equals(self.team()) && !arena.c4PlantZones().isEmpty()) {
            int site = TeamBlackboard.attackPlan(arena, SESSION_TACTIC_SALT).site();
            if (assignedAttackSite >= 0 && assignedAttackSite != site) {
                releaseReservedSpot(bot);
                roundAssignedGoal = null;
            }
            assignedAttackSite = site;
        }

        // Implicit human-carrier synergy: when a living human T carries C4, non-lurker T bots
        // dynamically align their attack with the bombsite the human carrier is pushing (or escort them).
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.CARRIED
                && arena.c4().carrierId() != null
                && !self.uuid().equals(arena.c4().carrierId())
                && personality != BotPersonality.LURKER
                && !arena.c4PlantZones().isEmpty()
                && BotPerception.isHumanPlayer(bot.serverLevel(), arena.c4().carrierId())) {
            final BotPlayerSnapshot carrier = findPlayer(arena, arena.c4().carrierId());
            if (carrier != null && carrier.alive() && !carrier.spectator()) {
                final BotPosition carrierSite = nearestPoint(
                        arena.c4PlantZones(), carrier.x(), carrier.y(), carrier.z());
                if (carrierSite != null) {
                    if (this.roundAssignedGoal == null
                            || BotPerception.horizontalDistSq(
                                    this.roundAssignedGoal.x(), this.roundAssignedGoal.z(),
                                    carrierSite.x(), carrierSite.z()) > 14.0d * 14.0d) {
                        this.releaseReservedSpot(bot);
                        this.roundAssignedGoal = jitterTarget(carrierSite, 5.5d, navMesh, random);
                    }
                    // Closest 2 non-lurker bots escort the human C4 carrier directly when within 5.5..18m.
                    final double distToCarrierSq = BotPerception.horizontalDistSq(
                            bot.getX(), bot.getZ(), carrier.x(), carrier.z());
                    if (distToCarrierSq >= 5.5d * 5.5d && distToCarrierSq <= 18.0d * 18.0d
                            && Math.abs(carrier.y() - bot.getY()) <= 3.0d
                            && isClosestTeammateTo(bot, arena, self, carrier.position(), 2)) {
                        this.followingBuddyId = carrier.uuid();
                        return computeTrailPositionBehind(bot, carrier, 4.0d, navMesh);
                    }
                }
            }
        }

        // Difficulty-scaled team-callout rotation for CT defenders & camp-spot bots.
        final int ticksSinceContact = tickCounter - this.lastContactTick;
        if ("CT".equals(self.team()) || holdingCampSpot) {
            final int quietThresholdTicks = switch (difficulty) {
                case SIMPLE -> 220;
                case NORMAL -> 140;
                case HARD -> 100;
                case PROFESSIONAL -> 70;
                case GOD -> 40;
            };
            if (ticksSinceContact >= quietThresholdTicks) {
                final TeamBlackboard.TeamIntel intel = TeamBlackboard.intel(arena.arenaName(), self.team());
                if (intel != null
                        && intel.timestampMs() != this.lastRotatedIntelMs
                        && !intel.reporterId().equals(self.uuid())
                        && (System.currentTimeMillis() - intel.timestampMs()) <= 12_000L
                        && BotPerception.horizontalDistSq(bot.getX(), bot.getZ(),
                        intel.pos().x(), intel.pos().z()) > 14.0d * 14.0d) {
                    final int maxResponders = intel.teammateDied() ? 2 : 1;
                    this.lastRotatedIntelMs = intel.timestampMs();
                    if (isClosestTeammateTo(bot, arena, self, intel.pos(), maxResponders)) {
                        final double rotateChance = switch (difficulty) {
                            case SIMPLE -> intel.teammateDied() ? 0.25d : 0.15d;
                            case NORMAL -> intel.teammateDied() ? 0.55d : 0.35d;
                            case HARD -> intel.teammateDied() ? 0.75d : 0.55d;
                            case PROFESSIONAL -> intel.teammateDied() ? 0.85d : 0.70d;
                            case GOD -> intel.teammateDied() ? 0.95d : 0.85d;
                        };
                        if (random.nextDouble() < rotateChance) {
                            if (this.reservedSpotKey != null) {
                                this.visitedSpotKeys.add(this.reservedSpotKey);
                            }
                            this.releaseReservedSpot(bot);
                            this.patrolHoldUntilTick = 0;
                            final double radius = personality == BotPersonality.SNIPER ? 11.0d : 7.5d;
                            this.roundAssignedGoal = jitterTarget(intel.pos(), radius, navMesh, random);
                            supportUntilTick = tickCounter + 180;
                            return this.roundAssignedGoal;
                        }
                    }
                }
            }
        }

        boolean ct = "CT".equals(self.team());
        if (supportUntilTick > 0 && tickCounter >= supportUntilTick && ticksSinceContact >= 60) {
            var latest = TeamBlackboard.intel(arena.arenaName(), self.team());
            if (latest != null && System.currentTimeMillis() - latest.timestampMs() < 3000
                    && roundAssignedGoal != null && latest.pos().horizontalDistanceSquared(roundAssignedGoal) < 225) {
                supportUntilTick = tickCounter + 60;
            } else {
                releaseReservedSpot(bot);
                roundAssignedGoal = null;
            }
        }
        boolean anchored = ct || holdingCampSpot;
        boolean arrived = roundAssignedGoal != null && self.position().distanceSquared(roundAssignedGoal) < 6.25;
        boolean reassign = holdingCampSpot && !ct && liveTicks > 360 && ticksSinceContact >= 80;
        if (arrived) {
            rotationSite = null;
            if (patrolHoldUntilTick == 0) {
                patrolHoldUntilTick = tickCounter + (anchored ? 55 :
                        (int) Math.round((150 + random.nextInt(170)) * personality.holdTimeMultiplier()));
            }
            if (tickCounter >= patrolHoldUntilTick && ticksSinceContact >= 40) {
                if (ct && liveTicks > 240 && ticksSinceContact >= 100 && supportUntilTick == 0
                        && arena.c4().state() != C4BotSnapshot.State.PLANTED
                        && !self.uuid().equals(TeamBlackboard.activeDefuser(arena.arenaName()))) {
                    var roster = TeamBlackboard.defenders(arena.arenaName());
                    long now = bot.serverLevel().getGameTime();
                    roster.update(self.uuid(), now, true, null);
                    BotPosition gap = tickCounter % 20 == 0
                            ? roster.uncoveredSite(self, arena.players(), arena.c4PlantZones(), navMesh, now) : null;
                    if (gap != null && !failed.excludes(gap)) {
                        releaseReservedSpot(bot);
                        rotationSite = gap;
                        roster.update(self.uuid(), now, false, gap);
                        roundAssignedGoal = jitterTarget(gap, 5, navMesh, random);
                        return roundAssignedGoal;
                    }
                }
                reassign |= !anchored || hadContactAtCurrentSpot || Defense.crowded(self, arena.players());
            }
        } else {
            patrolHoldUntilTick = 0;
        }
        if (reassign) {
            if (reservedSpotKey != null) visitedSpotKeys.add(reservedSpotKey);
            releaseReservedSpot(bot);
            roundAssignedGoal = null;
        }
        if (this.roundAssignedGoal == null) {
            this.roundAssignedGoal = this.pickRoleGoal(bot, personality, random, liveTicks, arena, self, navMesh);
        }
        if (failed.excludes(roundAssignedGoal)) {
            releaseReservedSpot(bot);
            roundAssignedGoal = null;
            if (navMesh != null) {
                var here = navMesh.findNearestArea(bot.getX(), bot.getY(), bot.getZ());
                if (here != null) {
                    for (var edge : here.connections()) {
                        var area = navMesh.area(edge.targetAreaId());
                        if (area == null || area.flags().contains("AVOID")
                                || edge.type() != org.cubedstrike.bot.nav.NavLinkType.WALK) continue;
                        var fallback = new BotPosition(area.centerX(), area.y(), area.centerZ());
                        if (!failed.excludes(fallback)) {
                            roundAssignedGoal = fallback;
                            supportUntilTick = tickCounter + 40;
                            break;
                        }
                    }
                }
            }
        }
        if (this.roundAssignedGoal != null && !arrived && !this.isHoldingStaticCampSpot(bot, navMesh)) {
            final BotPosition buddyPos = this.pickBuddyFollowPosition(
                    bot, difficulty, personality, arena, self, this.roundAssignedGoal, navMesh);
            if (buddyPos != null && !failed.excludes(buddyPos)) {
                return buddyPos;
            }
        }
        return this.roundAssignedGoal;
    }

    public boolean shouldStealthDefault(
            final CsBotPlayer bot,
            final BotDifficulty difficulty,
            final BotPersonality personality,
            final int liveTicks,
            final BotPlayerSnapshot self
    ) {
        if (!"T".equals(self.team()) || !difficulty.counterStrafe()) {
            return false;
        }
        if (personality != BotPersonality.LURKER || liveTicks <= 120) {
            return false;
        }
        return this.roundAssignedGoal != null
                && BotPerception.horizontalDistSq(bot.getX(), bot.getZ(),
                this.roundAssignedGoal.x(), this.roundAssignedGoal.z()) < 14.0d * 14.0d;
    }

    public boolean isHoldingStaticCampSpot(final CsBotPlayer bot, final NavMesh navMesh) {
        if (this.reservedSpotKey != null
                && (this.reservedSpotKey.contains("|SNIPER_SPOT|")
                || this.reservedSpotKey.contains("|RAT_SPOT|"))
                && this.roundAssignedGoal != null
                && BotPerception.horizontalDistSq(bot.getX(), bot.getZ(),
                this.roundAssignedGoal.x(), this.roundAssignedGoal.z()) < 4.0d) {
            return true;
        }
        if (navMesh != null) {
            final NavArea cur = navMesh.findNearestArea(bot.getX(), bot.getY(), bot.getZ());
            return cur != null
                    && cur.contains(bot.getX(), bot.getY(), bot.getZ())
                    && (cur.flags().contains("RAT_SPOT") || cur.flags().contains("SNIPER_SPOT"));
        }
        return false;
    }

    private boolean executeC4SaveRetreat(
            final CsBotPlayer bot,
            final AimController aim,
            final BotDifficulty difficulty,
            final ArenaBotSnapshot arena,
            final BotPosition c4Pos,
            final NavMesh navMesh,
            final BrainHooks hooks
    ) {
        final double curDistSq = BotPerception.horizontalDistSq(
                bot.getX(), bot.getZ(), c4Pos.x(), c4Pos.z());
        if (curDistSq >= 34.5d * 34.5d) {
            hooks.setState(BotBrain.State.NAVIGATE);
            bot.input().resetMovement();
            hooks.aimAtOpenWatchAngle(arena, navMesh);
            return true;
        }
        if (this.c4EscapePos == null) {
            this.c4EscapePos = pickC4EscapePosition(bot, c4Pos, navMesh);
        }
        hooks.setState(BotBrain.State.NAVIGATE);
        if (this.c4EscapePos != null) {
            hooks.navigateToward(this.c4EscapePos, navMesh, false, arena);
        } else {
            final double fx = bot.getX() - c4Pos.x();
            final double fz = bot.getZ() - c4Pos.z();
            final double flen = Math.sqrt(fx * fx + fz * fz);
            final double ux = flen > 0.01d ? fx / flen : 1.0d;
            final double uz = flen > 0.01d ? fz / flen : 0.0d;
            final float yaw = AimController.computeYaw(ux, uz);
            aim.stepToward(yaw, 0.0f, difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
            bot.input().yaw = aim.yaw();
            bot.input().pitch = 0.0f;
            BotNavigationMotor.applyWorldMoveInput(ux, uz, bot.input(), 1.0f);
            bot.input().sprinting = true;
            bot.input().sneaking = false;
        }
        return true;
    }

    private BotPosition resolveTradeSwingGoal(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty,
            final Random random,
            final int tickCounter,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BrainHooks hooks
    ) {
        if (failed.excludes(tradeTargetPos)) {
            tradeTargetPos = null;
            tradeSwingUntilTick = 0;
        }
        if (this.tradeTargetPos != null && tickCounter <= this.tradeSwingUntilTick) {
            final double d2 = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(),
                    this.tradeTargetPos.x(), this.tradeTargetPos.z());
            if (d2 <= 2.25d) {
                this.tradeTargetPos = null;
                this.tradeSwingUntilTick = 0;
            } else {
                return this.tradeTargetPos;
            }
        } else if (this.tradeTargetPos != null) {
            this.tradeTargetPos = null;
            this.tradeSwingUntilTick = 0;
        }

        final double tradeChance = difficulty.tradeChance();
        if (tradeChance <= 0.0d || arena == null || self == null || "NONE".equals(self.team())) {
            return null;
        }
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.CARRIED
                && self.uuid().equals(arena.c4().carrierId())) {
            return null;
        }
        final TeamBlackboard.TradeCall call = TeamBlackboard.tradeCall(arena.arenaName(), self.team());
        if (call == null || call.allyId().equals(self.uuid())
                || call.timestampMs() == this.lastHandledTradeCallMs) {
            return null;
        }
        final long ageMs = System.currentTimeMillis() - call.timestampMs();
        if (ageMs > 3_500L) {
            return null;
        }
        final double distToAllySq = BotPerception.horizontalDistSq(
                bot.getX(), bot.getZ(), call.allyPos().x(), call.allyPos().z());
        if (distToAllySq > 15.0d * 15.0d || Math.abs(call.allyPos().y() - bot.getY()) > 3.5d) {
            return null;
        }
        final ItemStack held = bot.getMainHandItem();
        final int ammo = weapons.isGun(held) ? weapons.currentMagazineAmmo(held) : 0;
        if (ammo <= 0 || bot.getHealth() < 8.0f) {
            return null;
        }
        this.lastHandledTradeCallMs = call.timestampMs();
        final double effectiveChance = call.allyDied() ? tradeChance : tradeChance * 0.70d;
        if (random.nextDouble() >= effectiveChance) {
            return null;
        }
        this.releaseReservedSpot(bot);
        this.tradeTargetPos = call.enemyPos();
        this.tradeSwingUntilTick = tickCounter + 70;
        hooks.clearCurrentPath();
        return this.tradeTargetPos;
    }

    private BotPosition pickBuddyFollowPosition(
            final CsBotPlayer bot,
            final BotDifficulty difficulty,
            final BotPersonality personality,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BotPosition myGoal,
            final NavMesh navMesh
    ) {
        if (difficulty.tradeChance() <= 0.0d || arena == null || self == null) {
            return null;
        }
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.CARRIED
                && self.uuid().equals(arena.c4().carrierId())) {
            return null;
        }
        // Implicit human-lead synergy: RIFLER / SUPPORT / BREACHER prioritize trailing a nearby
        // living human teammate (closest 2 bots max) to provide instant 2nd-man trade support
        // regardless of which lane the human chooses to push.
        if (personality == BotPersonality.RIFLER
                || personality == BotPersonality.SUPPORT
                || personality == BotPersonality.BREACHER) {
            BotPlayerSnapshot bestHuman = null;
            double bestHumanDistSq = Double.MAX_VALUE;
            for (final BotPlayerSnapshot mate : arena.players()) {
                if (!mate.alive() || mate.spectator() || !mate.connected()
                        || mate.uuid().equals(self.uuid())
                        || !mate.team().equals(self.team())) {
                    continue;
                }
                if (Math.abs(mate.y() - bot.getY()) > 2.5d) {
                    continue;
                }
                if ("CT".equals(self.team()) && !Defense.supported(self, mate, myGoal)) continue;
                if (!BotPerception.isHumanPlayer(bot.serverLevel(), mate.uuid())) {
                    continue;
                }
                final double d2 = BotPerception.horizontalDistSq(
                        bot.getX(), bot.getZ(), mate.x(), mate.z());
                if (d2 >= 5.0d * 5.0d && d2 <= 18.0d * 18.0d && d2 < bestHumanDistSq
                        && isClosestTeammateTo(bot, arena, self, mate.position(), 2)) {
                    bestHumanDistSq = d2;
                    bestHuman = mate;
                }
            }
            if (bestHuman != null) {
                this.followingBuddyId = bestHuman.uuid();
                return computeTrailPositionBehind(bot, bestHuman, 3.8d, navMesh);
            }
        }
        if (personality != BotPersonality.RIFLER && personality != BotPersonality.SUPPORT) {
            return null;
        }
        final double myGoalDistSq = BotPerception.horizontalDistSq(
                bot.getX(), bot.getZ(), myGoal.x(), myGoal.z());
        if (myGoalDistSq < 36.0d) {
            return null;
        }
        BotPlayerSnapshot bestPoint = null;
        double bestDistSq = Double.MAX_VALUE;
        for (final BotPlayerSnapshot mate : arena.players()) {
            if (!mate.alive() || mate.spectator() || !mate.connected()
                    || mate.uuid().equals(self.uuid())
                    || !mate.team().equals(self.team())) {
                continue;
            }
            if (Math.abs(mate.y() - bot.getY()) > 2.5d) {
                continue;
            }
            final double mateToGoalSq = BotPerception.horizontalDistSq(mate.x(), mate.z(), myGoal.x(), myGoal.z());
            if (mateToGoalSq >= myGoalDistSq - 9.0d) {
                continue;
            }
            final double distToMateSq = BotPerception.horizontalDistSq(
                    bot.getX(), bot.getZ(), mate.x(), mate.z());
            if (distToMateSq >= 5.5d * 5.5d && distToMateSq <= 16.0d * 16.0d && distToMateSq < bestDistSq) {
                bestDistSq = distToMateSq;
                bestPoint = mate;
            }
        }
        if (bestPoint == null) {
            return null;
        }
        this.followingBuddyId = bestPoint.uuid();
        return computeTrailPositionBehind(bot, bestPoint, 3.5d, navMesh);
    }

    private static BotPosition computeTrailPositionBehind(
            final CsBotPlayer bot,
            final BotPlayerSnapshot leader,
            final double trailDist,
            final NavMesh navMesh
    ) {
        final double dx = bot.getX() - leader.x();
        final double dz = bot.getZ() - leader.z();
        final double len = Math.sqrt(dx * dx + dz * dz);
        final double trailX = leader.x() + (len > 0.1d ? (dx / len) * trailDist : 0.0d);
        final double trailZ = leader.z() + (len > 0.1d ? (dz / len) * trailDist : 0.0d);
        if (navMesh != null) {
            final NavArea area = navMesh.findNearestArea(trailX, leader.y(), trailZ);
            if (area != null && Math.abs(area.y() - leader.y()) <= 2.0d) {
                return new BotPosition(
                        Mth.clamp(trailX, area.minX() + 0.45d, area.maxX() + 0.55d),
                        area.y(),
                        Mth.clamp(trailZ, area.minZ() + 0.45d, area.maxZ() + 0.55d));
            }
        }
        return new BotPosition(trailX, leader.y(), trailZ);
    }

    private BotPosition pickRoleGoal(
            final CsBotPlayer bot,
            final BotPersonality personality,
            final Random random,
            final int liveTicks,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh
    ) {
        final List<BotPosition> sites = arena.c4PlantZones();
        if (sites.isEmpty()) {
            final List<BotPosition> fallback = arena.ctSpawns();
            return fallback.isEmpty() ? null : fallback.get(random.nextInt(fallback.size()));
        }

        final int[] slotInfo = teamSlotIndexAndCount(arena, self);
        final int slot = slotInfo[0];
        final int teamSize = Math.max(1, slotInfo[1]);
        final int siteCount = sites.size();
        int primarySiteIdx = "T".equals(self.team())
                ? TeamBlackboard.attackPlan(arena, SESSION_TACTIC_SALT).site() : 0;
        UUID carrier = arena.c4().carrierId();
        if ("T".equals(self.team()) && carrier != null && !BotPerception.isHumanPlayer(bot.serverLevel(), carrier)
                && AttackPlan.escort(self.uuid(), carrier, arena.players().stream()
                .filter(p -> p.alive() && p.connected() && !p.spectator() && "T".equals(p.team()))
                .map(BotPlayerSnapshot::uuid).toList())) {
            return jitterTarget(sites.get(primarySiteIdx), 5, navMesh, random);
        }

        if (navMesh != null) {
            int aliveTotal = 0;
            for (final BotPlayerSnapshot p : arena.players()) {
                if (p.alive() && !p.spectator()) {
                    aliveTotal++;
                }
            }
            final boolean isCt = "CT".equals(self.team());
            final boolean lateOrClutch = liveTicks >= 560 || aliveTotal <= 4;
            if (!lateOrClutch && (isCt || liveTicks < 360)) {
                BotPosition sector = isCt ? sites.get((slot + arena.roundNumber()) % siteCount)
                        : personality == BotPersonality.LURKER ? null : sites.get(primarySiteIdx);
                final double sniperChance = liveTicks < 320
                        ? 0.80d : (isCt ? 0.40d : 0.15d);
                final double ratChance = liveTicks < 320
                        ? 0.70d : (isCt ? 0.35d : 0.20d);
                if (personality == BotPersonality.SNIPER && random.nextDouble() < sniperChance) {
                    final BotPosition sniperSpot = this.pickTaggedAreaPoint(
                            bot, random, arena, self, navMesh, "SNIPER_SPOT", sector, true);
                    if (sniperSpot != null) {
                        return sniperSpot;
                    }
                }
                if ((personality == BotPersonality.LURKER || personality == BotPersonality.BREACHER)
                        && random.nextDouble() < ratChance) {
                    final BotPosition ratSpot = this.pickTaggedAreaPoint(
                            bot, random, arena, self, navMesh, "RAT_SPOT", sector, true);
                    if (ratSpot != null) {
                        return ratSpot;
                    }
                }
            }
        }

        if ("CT".equals(self.team())) {
            if (teamSize >= 3 && slot == teamSize - 1 && siteCount >= 2) {
                if (navMesh != null) {
                    final BotPosition midSpot = this.pickTaggedAreaPoint(
                            bot, random, arena, self, navMesh, "MID_CONTROL", null, true);
                    if (midSpot != null) {
                        return midSpot;
                    }
                }
                final BotPosition mid = computeMidPoint(sites);
                return jitterTarget(mid, 6.0d, navMesh, random);
            }
            final int siteIdx = (slot + arena.roundNumber()) % siteCount;
            final BotPosition assignedSite = sites.get(siteIdx);
            if (navMesh != null) {
                final String holdFlag = "HOLD_" + (char) ('A' + (siteIdx % 26));
                final BotPosition holdSpot = this.pickTaggedAreaPoint(
                        bot, random, arena, self, navMesh, holdFlag, assignedSite, true);
                if (holdSpot != null) {
                    return holdSpot;
                }
            }
            final double radius = personality.preferCloseAnchor()
                    ? 3.0d
                    : (personality == BotPersonality.SNIPER ? 9.0d
                    : ((slot / siteCount) % 2 == 0 ? 3.5d : 7.5d));
            return jitterTarget(assignedSite, radius, navMesh, random);
        }

        final int teamCall = Math.floorMod(
                (int) (SESSION_TACTIC_SALT ^ (arena.roundNumber() * 31L) ^ arena.arenaName().hashCode()),
                4);
        final int altSiteIdx = (primarySiteIdx + 1) % siteCount;

        if (teamCall == 2 && liveTicks < 360) {
            if (slot == teamSize - 1 && siteCount >= 2) {
                return jitterTarget(computeMidPoint(sites), 5.5d, navMesh, random);
            }
            return jitterTarget(sites.get(slot % siteCount), 5.0d, navMesh, random);
        }
        if (teamCall == 1 && teamSize >= 3 && siteCount >= 2) {
            if (slot == teamSize - 1) {
                return jitterTarget(sites.get(primarySiteIdx), 6.0d, navMesh, random);
            }
            if (slot >= 2 && liveTicks < 260) {
                return jitterTarget(computeMidPoint(sites), 5.5d, navMesh, random);
            }
            return jitterTarget(sites.get(altSiteIdx), 4.5d, navMesh, random);
        }
        if (teamCall == 0 && teamSize >= 4 && siteCount >= 2) {
            if (slot == teamSize - 1) {
                return jitterTarget(sites.get(altSiteIdx), 6.0d, navMesh, random);
            }
            if (slot == teamSize - 2 && liveTicks < 240) {
                return jitterTarget(computeMidPoint(sites), 5.5d, navMesh, random);
            }
            return jitterTarget(sites.get(primarySiteIdx), 4.5d, navMesh, random);
        }
        if (liveTicks >= 480 && arena.c4().state() != C4BotSnapshot.State.PLANTED) {
            final List<BotPosition> sweepTargets = new ArrayList<>(sites);
            if (!arena.ctSpawns().isEmpty()) {
                sweepTargets.add(computeMidPoint(arena.ctSpawns()));
            }
            if (sites.size() >= 2) {
                sweepTargets.add(computeMidPoint(sites));
            }
            final List<BotPosition> distant = new ArrayList<>();
            for (final BotPosition cand : sweepTargets) {
                if (BotPerception.horizontalDistSq(bot.getX(), bot.getZ(), cand.x(), cand.z()) >= 144.0d) {
                    distant.add(cand);
                }
            }
            final List<BotPosition> pool = distant.isEmpty() ? sweepTargets : distant;
            return jitterTarget(pool.get(random.nextInt(pool.size())), 4.5d, navMesh, random);
        }
        final BotPosition targetSite = sites.get(primarySiteIdx);
        return jitterTarget(targetSite, 4.5d, navMesh, random);
    }

    private BotPosition pickTaggedAreaPoint(
            final CsBotPlayer bot,
            final Random random,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final String flag,
            final BotPosition biasNear,
            final boolean exclusivePerTeam
    ) {
        var intel = TeamBlackboard.intel(arena.arenaName(), self.team());
        BotPosition threat = intel != null && System.currentTimeMillis() - intel.timestampMs() < 4500
                ? intel.pos() : null;
        NavMesh.FlagCluster chosenCluster = null;
        double best = Double.NEGATIVE_INFINITY;
        for (final NavMesh.FlagCluster cluster : navMesh.findFlagClusters(flag)) {
            final var anchor = navMesh.anchor(cluster.colorId());
            if (anchor != null && !"ANY".equals(anchor.team()) && !self.team().equals(anchor.team())) continue;
            if (biasNear != null && BotPerception.horizontalDistSq(cluster.centerX(), cluster.centerZ(),
                    biasNear.x(), biasNear.z()) > 28.0d * 28.0d) {
                continue;
            }
            if ("CT".equals(self.team()) && (flag.startsWith("HOLD_") || biasNear != null)
                    && BotPerception.horizontalDistSq(bot.getX(), bot.getZ(),
                    cluster.centerX(), cluster.centerZ()) < 9) continue;
            if (exclusivePerTeam && isSpotReservedByLivingTeammate(arena, self, flag, cluster.colorId())) {
                continue;
            }
            if (exclusivePerTeam && this.visitedSpotKeys.contains(spotKey(arena, self, flag, cluster.colorId()))) {
                continue;
            }
            var choice = SpotChoice.of(navMesh, cluster);
            if (failed.excludes(choice.position())) continue;
            if (exclusivePerTeam && TeamBlackboard.isSpotTakenByLivingTeammate(arena, self,
                    choice.locationKey(arena.arenaName(), self.team()))) continue;
            double score = choice.score(self, arena.players(), biasNear, threat) + random.nextDouble()*0.35;
            if (score > best) {
                best = score;
                chosenCluster = cluster;
            }
        }
        if (chosenCluster == null) return null;
        if (exclusivePerTeam) {
            this.claimSpot(bot, arena, self, flag, chosenCluster.colorId());
            selectedSpot = SpotChoice.of(navMesh, chosenCluster);
            reservedLocation = selectedSpot.locationKey(arena.arenaName(), self.team());
            TeamBlackboard.reserveSpot(reservedLocation, bot.getUUID());
        }
        if (navMesh.anchor(chosenCluster.colorId()) != null) {
            return new BotPosition(chosenCluster.centerX(), chosenCluster.centerY(), chosenCluster.centerZ());
        }
        final List<NavArea> areas = chosenCluster.areas();
        double totalArea = 0.0d;
        for (final NavArea a : areas) {
            totalArea += Math.max(1.0d, (a.maxX() - a.minX() + 1.0d) * (a.maxZ() - a.minZ() + 1.0d));
        }
        double roll = random.nextDouble() * totalArea;
        NavArea chosen = areas.get(areas.size() - 1);
        for (final NavArea a : areas) {
            roll -= Math.max(1.0d, (a.maxX() - a.minX() + 1.0d) * (a.maxZ() - a.minZ() + 1.0d));
            if (roll <= 0.0d) {
                chosen = a;
                break;
            }
        }
        final double x = chosen.minX() + 0.5d
                + (chosen.maxX() > chosen.minX() ? random.nextDouble() * (chosen.maxX() - chosen.minX()) : 0.0d);
        final double z = chosen.minZ() + 0.5d
                + (chosen.maxZ() > chosen.minZ() ? random.nextDouble() * (chosen.maxZ() - chosen.minZ()) : 0.0d);
        return new BotPosition(x, chosen.y(), z);
    }

    private void claimSpot(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String flag,
            final int clusterColorId
    ) {
        this.releaseReservedSpot(bot);
        final String key = spotKey(arena, self, flag, clusterColorId);
        TeamBlackboard.reserveSpot(key, self.uuid());
        this.reservedSpotKey = key;
    }

    private BotPosition pickPlantTarget(ArenaBotSnapshot arena, NavMesh mesh, BotPosition from) {
        var sites = arena.c4PlantZones();
        int first = TeamBlackboard.attackPlan(arena, SESSION_TACTIC_SALT).site();
        for (int offset = 0; offset < sites.size(); offset++) {
            int index = (first + offset) % sites.size();
            var point = AttackPlan.plantPosition(mesh, from, sites.get(index), arena.c4PlantRadius(), failed);
            if (point != null) {
                TeamBlackboard.announceSite(arena, index);
                return point;
            }
        }
        return null;
    }

    private static double estimateDefuseSeconds(final CsBotPlayer bot) {
        final ItemStack defuser = bot.getInventory().getItem(7);
        if (!defuser.isEmpty() && (defuser.isEnchanted() || defuser.getHoverName().getString().contains("高级"))) {
            return 5.0d;
        }
        return 9.5d;
    }

    private static BotPosition pickRetakeEntrySpot(
            final CsBotPlayer bot,
            final BotPosition c4Pos,
            final NavMesh navMesh
    ) {
        if (navMesh == null || navMesh.areaCount() == 0) {
            return null;
        }
        BotPosition best = null;
        double bestScore = Double.MAX_VALUE;
        for (final NavArea area : navMesh.areasWithFlag("RETAKE_ENTRY")) {
            if (area.flags().contains("AVOID")) {
                continue;
            }
            final double c4DistSq = BotPerception.horizontalDistSq(area.centerX(), area.centerZ(), c4Pos.x(), c4Pos.z());
            if (c4DistSq < 64.0d || c4DistSq > 784.0d) {
                continue;
            }
            final double myDistSq = BotPerception.horizontalDistSq(area.centerX(), area.centerZ(), bot.getX(), bot.getZ());
            final double score = myDistSq + c4DistSq * 0.25d;
            if (score < bestScore) {
                bestScore = score;
                best = new BotPosition(area.centerX(), area.y(), area.centerZ());
            }
        }
        return best;
    }

    private BotPosition pickC4EscapePosition(
            final CsBotPlayer bot,
            final BotPosition c4Pos,
            final NavMesh navMesh
    ) {
        if (navMesh == null || navMesh.areaCount() == 0) {
            return null;
        }
        BotPosition bestSafe = null;
        double bestSafeMyDistSq = Double.MAX_VALUE;
        BotPosition farthestAny = null;
        double farthestC4DistSq = -1.0d;

        for (final NavArea area : navMesh.areas()) {
            if (area.flags().contains("AVOID")) {
                continue;
            }
            final double c4DistSq = BotPerception.horizontalDistSq(
                    area.centerX(), area.centerZ(), c4Pos.x(), c4Pos.z());
            if (failed.excludes(new BotPosition(area.centerX(), area.y(), area.centerZ()))) continue;
            if (c4DistSq > farthestC4DistSq) {
                farthestC4DistSq = c4DistSq;
                farthestAny = new BotPosition(area.centerX(), area.y(), area.centerZ());
            }
            if (c4DistSq >= 35.5d * 35.5d) {
                final double myDistSq = BotPerception.horizontalDistSq(
                        area.centerX(), area.centerZ(), bot.getX(), bot.getZ());
                if (myDistSq < bestSafeMyDistSq) {
                    bestSafeMyDistSq = myDistSq;
                    bestSafe = new BotPosition(area.centerX(), area.y(), area.centerZ());
                }
            }
        }
        return bestSafe != null ? bestSafe : farthestAny;
    }

    private static BotPosition jitterTarget(
            final BotPosition base,
            final double maxRadius,
            final NavMesh navMesh,
            final Random random
    ) {
        if (maxRadius <= 0.25d) {
            return base;
        }
        for (int attempt = 0; attempt < 6; attempt++) {
            final double angle = random.nextDouble() * Math.PI * 2.0d;
            final double radius = random.nextDouble() * maxRadius;
            final double x = base.x() + Math.cos(angle) * radius;
            final double z = base.z() + Math.sin(angle) * radius;
            if (navMesh == null) {
                return new BotPosition(x, base.y(), z);
            }
            final NavArea area = navMesh.findNearestArea(x, base.y(), z);
            if (area != null && area.contains(x, area.y(), z)
                    && Math.abs(area.y() - base.y()) <= 2.5d) {
                return new BotPosition(x, area.y(), z);
            }
        }
        if (navMesh != null) {
            final NavArea nearest = navMesh.findNearestArea(base.x(), base.y(), base.z());
            if (nearest != null) {
                final double cx = nearest.minX() == nearest.maxX()
                        ? nearest.minX() + 0.5d
                        : Mth.clamp(base.x(), nearest.minX() + 0.45d, nearest.maxX() + 0.55d);
                final double cz = nearest.minZ() == nearest.maxZ()
                        ? nearest.minZ() + 0.5d
                        : Mth.clamp(base.z(), nearest.minZ() + 0.45d, nearest.maxZ() + 0.55d);
                return new BotPosition(cx, nearest.y(), cz);
            }
        }
        return base;
    }

    private BotPosition pickGuardPositionAround(
            final BotPosition center,
            final NavMesh navMesh,
            final Random random
    ) {
        if (navMesh != null) {
            final List<BotPosition> ring = new ArrayList<>();
            for (final NavArea area : navMesh.areas()) {
                if (Math.abs(area.y() - center.y()) > 2.5d) {
                    continue;
                }
                final double d2 = BotPerception.horizontalDistSq(area.centerX(), area.centerZ(), center.x(), center.z());
                if (d2 >= 12.0d && d2 <= 64.0d) {
                    var candidate = new BotPosition(area.centerX(), area.y(), area.centerZ());
                    if (!failed.excludes(candidate) && !area.flags().contains("AVOID")) ring.add(candidate);
                }
            }
            if (!ring.isEmpty()) {
                return ring.get(random.nextInt(ring.size()));
            }
        }
        final double angle = random.nextDouble() * Math.PI * 2.0d;
        return new BotPosition(
                center.x() + Math.cos(angle) * 4.5d,
                center.y(),
                center.z() + Math.sin(angle) * 4.5d
        );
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

    private static int[] teamSlotIndexAndCount(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        final List<UUID> teamIds = new ArrayList<>();
        for (final BotPlayerSnapshot p : arena.players()) {
            if (p.team().equals(self.team())) {
                teamIds.add(p.uuid());
            }
        }
        teamIds.sort(UUID::compareTo);
        final int idx = Math.max(0, teamIds.indexOf(self.uuid()));
        return new int[]{idx, teamIds.size()};
    }

    public static BotPosition computeMidPoint(final List<BotPosition> points) {
        double sx = 0.0d;
        double sy = 0.0d;
        double sz = 0.0d;
        for (final BotPosition p : points) {
            sx += p.x();
            sy += p.y();
            sz += p.z();
        }
        final int n = points.size();
        return new BotPosition(sx / n, sy / n, sz / n);
    }

    private static boolean isSpotReservedByLivingTeammate(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String flag,
            final int clusterColorId
    ) {
        return TeamBlackboard.isSpotTakenByLivingTeammate(arena, self, spotKey(arena, self, flag, clusterColorId));
    }

    private static String spotKey(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String flag,
            final int clusterColorId
    ) {
        return arena.arenaName() + "|" + self.team() + "|" + flag + "|" + clusterColorId;
    }

    private static BotPlayerSnapshot findPlayer(final ArenaBotSnapshot arena, final UUID id) {
        for (final BotPlayerSnapshot p : arena.players()) {
            if (p.uuid().equals(id)) {
                return p;
            }
        }
        return null;
    }

    private static BotPosition nearestPoint(
            final List<BotPosition> points,
            final double x,
            final double y,
            final double z
    ) {
        BotPosition best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (final BotPosition p : points) {
            final double dx = p.x() - x;
            final double dy = p.y() - y;
            final double dz = p.z() - z;
            final double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                best = p;
            }
        }
        return best;
    }
}
