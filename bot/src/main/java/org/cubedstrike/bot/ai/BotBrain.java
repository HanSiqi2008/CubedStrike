// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.cubedstrike.api.bot.ActiveSmokeSnapshot;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.api.bot.C4BotSnapshot;
import org.cubedstrike.bot.nav.FunnelSmoother;
import org.cubedstrike.bot.nav.NavLinkType;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshManager;
import org.cubedstrike.bot.nav.NavMeshPathfinder;
import org.cubedstrike.bot.player.BotInputState;
import org.cubedstrike.bot.player.CsBotPlayer;
import org.cubedstrike.bot.weapon.WeaponAdapter;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Per-bot tactical brain combining server-assisted perception with fairness filters,
 * NavMesh path following, spring-damped aim control, TaCZ combat, and C4 plant/defuse.
 */
public final class BotBrain {
    public enum State {
        IDLE,
        BUYING,
        NAVIGATE,
        ENGAGE,
        PLANT_C4,
        DEFUSE_C4,
        DEAD
    }

    public record ThrowDebugSnapshot(
            String throwableId,
            String intent,
            BotPosition targetPos,
            BotPosition predictedLanding,
            List<double[]> trajectory,
            List<double[]> actualTrajectory,
            int holdTicks,
            int usingTicks,
            int prepareTicks,
            float solvedYaw,
            float solvedPitch,
            boolean aligned,
            boolean released
    ) {
    }

    public record TeamIntelSnapshot(BotPosition pos, long ageMs, boolean teammateDied) {
    }

    public record AudioCueSnapshot(BotPosition pos, String kind, int ageTicks) {
    }

    private CsBotPlayer bot;
    private final WeaponAdapter weapons;
    private final AimController aim;
    private final BotPerception perception = new BotPerception();
    private final BotNavigationMotor motor = new BotNavigationMotor();
    private final LedgeTraversal ledge = new LedgeTraversal();
    private final BotUtilityController utility = new BotUtilityController();
    private final BotCombatController combat = new BotCombatController();
    private final BotTacticalDirector tactics = new BotTacticalDirector();
    private final List<BotBehavior> liveBehaviors;
    private final BotTacticalDirector.BrainHooks tacticalHooks = new BotTacticalDirector.BrainHooks() {
        @Override
        public void setState(final State s) {
            BotBrain.this.state = s;
        }

        @Override
        public void navigateToward(
                final BotPosition goal,
                final NavMesh navMesh,
                final boolean stealth,
                final ArenaBotSnapshot arena
        ) {
            BotBrain.this.navigateToward(goal, navMesh, stealth, arena);
        }

        @Override
        public void aimAtOpenWatchAngle(final ArenaBotSnapshot arena, final NavMesh navMesh) {
            BotBrain.this.aimAtOpenWatchAngle(arena, navMesh);
        }

        @Override
        public void clearCurrentPath() {
            BotBrain.this.currentPath = List.of();
        }
    };
    private final Random random;
    private BotDifficulty difficulty;
    private final BotPersonality personality;
    private final float individualAimFactor;
    private State state = State.IDLE;

    private int lastBoughtRound = -1;
    private int lastRoundNumber = -1;
    private int prepareTicks;
    private int liveTicks;
    private int buyRetryCooldown;
    private final RecentTrail trail = new RecentTrail();
    private boolean trackingClue;
    private int clueExpiry;
    private float watchYaw;
    private float watchPitch;
    private int nextWatchSwitchTick;
    private Float preAimYaw;
    private int nextPreAimScanTick;
    private int tickCounter;
    private List<FunnelSmoother.SmoothWaypoint> currentPath = List.of();
    private int pathIndex;
    private BotPosition currentGoal;
    private final Map<Integer, Double> localAreaPenalties = new HashMap<>();
    private int ladderTarget = -1;
    private double ladderRemaining;
    private int ladderProgressTick;
    private int pathReplanCooldown;
    private int conservativeNavTicks;
    private int stuckEscapeTicks;
    private int consecutiveGoalStucks;
    private float stuckEscapeStrafe = 1.0f;
    private BotPosition stuckEscapeTarget;

    private final double strafeOffset;
    public record BrainlinkWaypoint(BotPosition pos, int mustPassAreaId) {
    }

    private boolean brainlinkStopWar;
    private final java.util.ArrayDeque<BrainlinkWaypoint> brainlinkWaypoints = new java.util.ArrayDeque<>();
    private boolean brainlinkHoldAtDestination;

    public boolean isBrainlinkStopWar() {
        return this.brainlinkStopWar;
    }

    public void setBrainlinkStopWar(final boolean stopWar) {
        this.brainlinkStopWar = stopWar;
        if (stopWar) {
            this.clearCombatTarget();
            this.weapons.setAiming(this.bot, false);
        }
    }

    public void setBrainlinkGotoOrder(final List<BrainlinkWaypoint> waypoints) {
        this.brainlinkWaypoints.clear();
        if (waypoints != null && !waypoints.isEmpty()) {
            this.brainlinkWaypoints.addAll(waypoints);
        }
        this.brainlinkHoldAtDestination = false;
        this.currentPath = List.of();
        this.pathIndex = 0;
        this.pathReplanCooldown = 0;
        this.clearCombatTarget();
    }

    public void clearBrainlinkOrders() {
        this.brainlinkWaypoints.clear();
        this.brainlinkHoldAtDestination = false;
        this.currentPath = List.of();
        this.pathIndex = 0;
        this.pathReplanCooldown = 0;
    }

    public void clearBrainlinkOverrides() {
        this.brainlinkStopWar = false;
        this.clearBrainlinkOrders();
    }

    public void onTeleportedByDebug(final float yaw, final float pitch) {
        this.aim.snap(yaw, pitch);
        this.bot.input().yaw = yaw;
        this.bot.input().pitch = pitch;
        this.currentPath = List.of();
        this.pathIndex = 0;
        this.pathReplanCooldown = 0;
        this.clearCombatTarget();
    }

    public void resetAiStateForDebug() {
        this.combat.clearCombatTarget();
        this.utility.cancelActiveThrow(this.bot);
        this.clearBrainlinkOrders();
        this.tactics.resetForDebug(this.bot);
        this.perception.clearLastHeardCue();
        this.state = State.IDLE;
        this.bot.abortMining();
        this.bot.stopUsingMainHandItem();
        this.bot.input().resetMovement();
    }

    /**
     * BrainLink debug helper: ensures the bot has the requested throwable in hotbar slots 3..6
     * (spawning a matching LRTactical throwable stack if missing) and immediately begins a
     * solved throw toward {@code target}.
     */
    public String orderBrainlinkThrow(
            final String kindRaw,
            final BotPosition target,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        return this.utility.orderBrainlinkThrow(
                this.bot, this.weapons, this.difficulty, this.random,
                kindRaw, target, arena, self);
    }

    public BotBrain(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty
    ) {
        this(bot, weapons, difficulty, null);
    }

    public BotBrain(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty,
            final BotPersonality assignedPersonality
    ) {
        this.bot = bot;
        this.weapons = weapons;
        this.difficulty = difficulty;
        this.aim = new AimController(bot.getYRot(), bot.getXRot());
        this.random = new Random(bot.getUUID().getLeastSignificantBits() ^ System.nanoTime());
        this.personality = assignedPersonality != null ? assignedPersonality : BotPersonality.random(this.random);
        this.individualAimFactor = 0.92f + this.random.nextFloat() * 0.16f;
        this.strafeOffset = (this.random.nextDouble() - 0.5d) * 0.7d;
        this.liveBehaviors = List.of(
                this::behaviorFlashTurnAway,
                this::behaviorCombatEngage,
                this::behaviorClearCombatHold,
                this::behaviorFlashedRetreat,
                this::behaviorEvacuateHeThreat,
                this::behaviorEvacuateFireHazard,
                this::behaviorSmokeSprayDefuser,
                this::behaviorTacticalUtility,
                this::behaviorCoverHumanObjective,
                this::behaviorObjective,
                this::behaviorDefaultNavigate
        );
    }

    public BotDifficulty difficulty() {
        return this.difficulty;
    }

    public BotPersonality personality() {
        return this.personality;
    }

    public void rebindPlayer(final CsBotPlayer freshBot) {
        if (freshBot != null) {
            this.bot = freshBot;
        }
    }

    public void setDifficulty(final BotDifficulty difficulty) {
        if (difficulty != null) {
            this.difficulty = difficulty;
        }
    }

    public State state() {
        return this.state;
    }

    public BotPosition currentGoal() {
        return this.currentGoal;
    }

    public List<FunnelSmoother.SmoothWaypoint> currentPath() {
        return this.currentPath;
    }

    public int pathIndex() {
        return this.pathIndex;
    }

    public BotPosition stuckEscapeTarget() {
        return this.stuckEscapeTarget;
    }

    public String reservedSpotKey() {
        return this.tactics.reservedSpotKey();
    }

    public boolean isTradeSwinging() {
        return this.tactics.isTradeSwinging(this.tickCounter);
    }

    public boolean isFollowingBuddy() {
        return this.tactics.isFollowingBuddy();
    }

    public AudioCueSnapshot recentAudioCueSnapshot() {
        return this.perception.recentAudioCueSnapshot(this.tickCounter);
    }

    public static Map<Integer, Long> teamClearedAreasSnapshot(final String arenaName, final String team) {
        return TeamBlackboard.clearedAreasSnapshot(arenaName, team);
    }

    public static TeamIntelSnapshot teamIntelSnapshot(final String arenaName, final String team) {
        return TeamBlackboard.intelSnapshot(arenaName, team);
    }

    public ThrowDebugSnapshot throwDebugSnapshot() {
        return this.utility.throwDebugSnapshot(this.bot, this.aim, this.tickCounter);
    }

    public String debugSummary() {
        final ItemStack held = this.bot.getMainHandItem();
        final int ammo = this.weapons.currentMagazineAmmo(held);
        final boolean reloading = this.weapons.isReloading(this.bot);
        return "state=" + this.state
                + " diff=" + this.difficulty
                + " role=" + this.personality.displayName()
                + " slot=" + this.bot.getInventory().selected
                + " ammo=" + ammo
                + " reloading=" + reloading
                + " path=" + this.pathIndex + "/" + this.currentPath.size()
                + " target=" + (this.combat.targetEnemyId() == null ? "none" : this.combat.targetEnemyId().toString().substring(0, 8))
                + " stuck=" + this.bot.stuckTicks();
    }

    public void tick(
            final BotHostBridge bridge,
            final ArenaBotSnapshot arena,
            final NavMesh navMesh
    ) {
        this.tickCounter++;
        this.utility.tickTrackedThrowProjectile(this.bot);
        if (arena == null || !("LIVE".equals(arena.phase()) || "CHECK".equals(arena.phase()))) {
            this.ledge.reset();
        }
        final BotInputState input = this.bot.input();

        if (arena == null) {
            this.state = State.IDLE;
            this.bot.setFrozen(false);
            input.resetMovement();
            return;
        }

        final BotPlayerSnapshot self = findPlayer(arena, this.bot.getUUID());
        if (self == null || !self.alive() || self.spectator()) {
            if (this.state != State.DEAD && self != null && !"NONE".equals(self.team())) {
                final BotPosition deathCallout = this.combat.lastKnownEnemyPos() != null
                        ? this.combat.lastKnownEnemyPos()
                        : (this.bot.lastHurtSourcePos() != null
                        ? new BotPosition(this.bot.lastHurtSourcePos().x,
                        this.bot.lastHurtSourcePos().y, this.bot.lastHurtSourcePos().z)
                        : self.position());
                reportTeamIntel(arena, self.team(), deathCallout, self.uuid(), true);
                reportTradeCall(arena, self.team(), self.uuid(), deathCallout, self.position(), true);
            }
            this.ledge.reset();
            this.state = State.DEAD;
            this.releaseReservedSpot();
            TeamBlackboard.removeActiveDefuser(arena.arenaName(), this.bot.getUUID());
            this.bot.abortMining();
            this.bot.stopUsingMainHandItem();
            this.weapons.setAiming(this.bot, false);
            this.bot.setFrozen(true);
            this.clearCombatTarget();
            return;
        }

        // Guarantee living arena bots are strictly in ADVENTURE mode (never CREATIVE/invulnerable).
        if (this.bot.gameMode.getGameModeForPlayer() != net.minecraft.world.level.GameType.ADVENTURE) {
            this.bot.setGameMode(net.minecraft.world.level.GameType.ADVENTURE);
            this.bot.getAbilities().invulnerable = false;
            this.bot.getAbilities().instabuild = false;
            this.bot.getAbilities().mayfly = false;
            this.bot.getAbilities().flying = false;
        }

        final String phase = arena.phase();
        if ("LOBBY".equals(phase) || "FINAL".equals(phase)) {
            this.state = State.IDLE;
            this.bot.setFrozen(false);
            this.bot.abortMining();
            this.weapons.setAiming(this.bot, false);
            input.resetMovement();
            this.clearCombatTarget();
            return;
        }

        if ("PREPARE".equals(phase)) {
            this.state = State.BUYING;
            this.bot.setFrozen(true);
            this.bot.abortMining();
            this.bot.stopUsingMainHandItem();
            this.weapons.setAiming(this.bot, false);
            this.clearCombatTarget();
            this.currentPath = List.of();
            this.currentGoal = null;
            if (this.lastRoundNumber != arena.roundNumber()) {
                this.lastRoundNumber = arena.roundNumber();
                TeamBlackboard.removeActiveDefuser(arena.arenaName(), this.bot.getUUID());
                if (self != null && !"NONE".equals(self.team())) {
                    TeamBlackboard.clearTeamForNewRound(arena.arenaName(), self.team());
                }
                this.perception.resetForNewRound();
                this.motor.resetForNewRound();
                this.tactics.resetForNewRound(this.bot, this.random);
                this.prepareTicks = 0;
                this.liveTicks = 0;
                this.buyRetryCooldown = 0;
                this.localAreaPenalties.clear();
                this.ladderTarget = -1;
                this.stuckEscapeTicks = 0;
                this.consecutiveGoalStucks = 0;
                this.stuckEscapeTarget = null;
                this.conservativeNavTicks = 0;
                this.preAimYaw = null;
                this.nextPreAimScanTick = 0;
                this.trail.clear();
                this.nextWatchSwitchTick = 0;
                this.combat.resetForNewRound();
                this.utility.resetForNewRound(this.bot);
            }
            this.prepareTicks++;
            if (this.buyRetryCooldown > 0) {
                this.buyRetryCooldown--;
            }
            // Wait 10 ticks into PREPARE so respawn/teleport into team spawn zone has settled,
            // and retry if any purchase failed due to transient spawn-zone timing.
            if (this.lastBoughtRound != arena.roundNumber()
                    && this.prepareTicks >= 10
                    && this.buyRetryCooldown == 0) {
                if (this.executeRoundBuy(bridge, self)) {
                    this.lastBoughtRound = arena.roundNumber();
                    this.combat.onRoundBuySucceeded();
                    this.equipBestWeapon();
                    this.weapons.onEquipSlot(this.bot, this.bot.getInventory().selected);
                } else {
                    this.buyRetryCooldown = 10;
                }
            } else {
                this.equipBestWeapon();
            }
            // Face an open/corridor direction instead of staring at the spawn wall.
            this.aimAtOpenWatchAngle(arena, navMesh);
            // Reload empty magazines during PREPARE so bots enter LIVE ready to shoot.
            this.tryReloadIfEmpty();
            return;
        }

        // LIVE or CHECK phase
        this.bot.setFrozen(false);
        this.liveTicks++;
        this.trail.record(this.bot.getX(), this.bot.getY(), this.bot.getZ(), this.tickCounter);
        this.tactics.beginTick(navMesh, this.tickCounter);
        if ("CT".equals(self.team())) {
            TeamBlackboard.defenders(arena.arenaName()).update(self.uuid(), this.bot.serverLevel().getGameTime(),
                    false, this.tactics.rotationSite());
        }
        this.utility.decrementCooldown();
        this.refreshFireHazards();
        final long nowMs = System.currentTimeMillis();
        final boolean flashed = bridge.remainingFlashMs(this.bot.getUUID()) > 0L
                || this.hasBlindedMobEffect();
        final List<ActiveSmokeSnapshot> activeSmokes = this.collectActiveSmokes(bridge, arena, nowMs);

        // Record visible NavAreas into shared team visibility memory for systematic angle clearing.
        if (!flashed && navMesh != null) {
            this.recordVisibleClearedAreas(arena, self, navMesh, activeSmokes, nowMs);
        }

        // Local auditory perception (gunshots, close footsteps, reloads, local plant/defuse, grenades).
        if (this.combat.targetEnemyId() == null && this.tickCounter >= clueExpiry) {
            this.combat.setLastKnownEnemyPos(null);
        }
        this.scanAuditoryCues(arena, self);

        // Movement may be committed, but sighting memory and team callouts still run.
        boolean manualMovement = this.brainlinkStopWar || this.brainlinkHoldAtDestination
                || !this.brainlinkWaypoints.isEmpty();
        final BotPlayerSnapshot visibleEnemy = manualMovement ? null : this.scanVisualAndTrackEnemy(
                arena, self, activeSmokes, nowMs, flashed);

        // A committed crossing owns movement until landing. Tactical replans, stealth,
        // combat strafing and obstacle jumps cannot cancel it halfway across the lip.
        if (this.ledge.committed() && this.continueCrossing(navMesh, input)) {
            return;
        }

        if (this.tryTickActiveThrow(arena, self, visibleEnemy != null) || this.tryTickBrainlinkOverrides(arena, navMesh, input)) {
            return;
        }

        final boolean mustStickDefuse = "CT".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().remainingSeconds() <= 6
                && this.bot.isMiningBlock();

        // Execute explicit priority behavior pipeline.
        final BotTickContext ctx = new BotTickContext(
                bridge, arena, self, navMesh, this.bot,
                phase, nowMs, flashed, mustStickDefuse, activeSmokes, visibleEnemy);
        for (final BotBehavior behavior : this.liveBehaviors) {
            if (behavior.tryExecute(ctx)) {
                return;
            }
        }
    }

    private boolean tryTickActiveThrow(final ArenaBotSnapshot arena, final BotPlayerSnapshot self, boolean enemyVisible) {
        if (!this.utility.hasActiveThrow()) {
            return false;
        }
        return this.utility.tickActiveThrow(
                this.bot, this.aim, this.weapons, this.difficulty, this.random,
                this.tickCounter, arena, self, enemyVisible, this::equipBestWeapon);
    }

    private boolean tryTickBrainlinkOverrides(
            final ArenaBotSnapshot arena,
            final NavMesh navMesh,
            final BotInputState input
    ) {
        if (!this.brainlinkWaypoints.isEmpty() || this.brainlinkHoldAtDestination) {
            this.state = State.NAVIGATE;
            this.bot.abortMining();
            this.bot.stopUsingMainHandItem();
            this.weapons.setAiming(this.bot, false);
            if (!this.brainlinkWaypoints.isEmpty()) {
                final BrainlinkWaypoint wp = this.brainlinkWaypoints.peekFirst();
                final boolean reached;
                if (wp.mustPassAreaId() > 0 && navMesh != null) {
                    final org.cubedstrike.bot.nav.NavArea mustArea = navMesh.area(wp.mustPassAreaId());
                    reached = (mustArea != null && mustArea.contains(this.bot.getX(), this.bot.getY(), this.bot.getZ()))
                            || horizontalDistSq(this.bot.getX(), this.bot.getZ(), wp.pos().x(), wp.pos().z()) <= 1.25d * 1.25d;
                } else {
                    reached = horizontalDistSq(this.bot.getX(), this.bot.getZ(), wp.pos().x(), wp.pos().z()) <= 0.75d * 0.75d
                            && Math.abs(this.bot.getY() - wp.pos().y()) <= 1.5d;
                }
                if (reached) {
                    this.brainlinkWaypoints.pollFirst();
                    this.currentPath = List.of();
                    this.pathIndex = 0;
                    this.pathReplanCooldown = 0;
                    if (this.brainlinkWaypoints.isEmpty()) {
                        this.brainlinkHoldAtDestination = true;
                        input.resetMovement();
                        return true;
                    }
                }
                final BrainlinkWaypoint next = this.brainlinkWaypoints.peekFirst();
                if (next != null) {
                    this.navigateToward(next.pos(), navMesh, false, arena);
                    return true;
                }
            }
            input.resetMovement();
            return true;
        }
        if (this.brainlinkStopWar) {
            this.clearCombatTarget();
            this.weapons.setAiming(this.bot, false);
            this.state = State.IDLE;
            input.resetMovement();
            return true;
        }
        return false;
    }

    private BotPlayerSnapshot scanVisualAndTrackEnemy(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final List<ActiveSmokeSnapshot> activeSmokes,
            final long nowMs,
            final boolean flashed
    ) {
        final int hurtAge = this.bot.tickCount - this.bot.lastHurtTick();
        final boolean recentlyHurt = hurtAge >= this.difficulty.hurtReactionTicks()
                && hurtAge <= this.difficulty.hurtTurnWindowTicks();
        if (recentlyHurt && this.bot.lastHurtSourcePos() != null && this.combat.targetEnemyId() == null) {
            final Vec3 hurtPos = this.bot.lastHurtSourcePos();
            clueExpiry = this.tickCounter + 45;
            this.combat.setLastKnownEnemyPos(new BotPosition(hurtPos.x, hurtPos.y, hurtPos.z));
            this.watchYaw = AimController.computeYaw(
                    hurtPos.x - this.bot.getX(),
                    hurtPos.z - this.bot.getZ());
        }
        BotPlayerSnapshot visibleEnemy = null;
        if (!flashed && (this.difficulty == BotDifficulty.GOD
                || this.difficulty == BotDifficulty.PROFESSIONAL
                || this.tickCounter % 2 == 0
                || !this.perception.activeFireHazards().isEmpty()
                || this.bot.isOnFire()
                || this.combat.targetEnemyId() != null
                || recentlyHurt)) {
            visibleEnemy = this.findVisibleEnemy(arena, self, activeSmokes, nowMs);
        }

        if (visibleEnemy != null) {
            final boolean newTarget = this.combat.recordEnemySighting(
                    this.bot, this.perception, this.difficulty, visibleEnemy, nowMs, this.tickCounter);
            this.tactics.recordEnemyContact(this.tickCounter, self.position());
            reportTeamIntel(arena, self.team(), visibleEnemy.position(), self.uuid(), false);
            if (this.tickCounter % 10 == 0 || newTarget) {
                reportTradeCall(arena, self.team(), self.uuid(), visibleEnemy.position(), self.position(), false);
            }
        } else if (this.combat.targetEnemyId() != null && (nowMs - this.combat.targetLastSeenMs()) > 3_500L) {
            this.combat.clearCombatTarget();
        }
        return visibleEnemy;
    }

    private boolean behaviorFlashTurnAway(final BotTickContext ctx) {
        return !ctx.flashed && !ctx.mustStickDefuse
                && this.tryTurnAwayFromIncomingFlash(ctx.activeSmokes, ctx.nowMs);
    }

    private boolean behaviorCombatEngage(final BotTickContext ctx) {
        if (ctx.visibleEnemy == null || ctx.mustStickDefuse) {
            return false;
        }
        this.state = State.ENGAGE;
        this.bot.abortMining();
        this.bot.stopUsingMainHandItem();
        this.tickEngage(ctx.arena, ctx.self, ctx.visibleEnemy, ctx.navMesh, ctx.nowMs);
        return true;
    }

    private boolean behaviorClearCombatHold(final BotTickContext ctx) {
        this.combat.clearReloadCover();
        this.weapons.setAiming(this.bot, false);
        return false;
    }

    private boolean behaviorFlashedRetreat(final BotTickContext ctx) {
        if (!ctx.flashed) {
            return false;
        }
        this.bot.abortMining();
        ctx.input.forwardImpulse = -0.5f;
        ctx.input.strafeImpulse = (float) this.strafeOffset;
        ctx.input.sprinting = false;
        ctx.input.jumping = false;
        return true;
    }

    private boolean behaviorEvacuateHeThreat(final BotTickContext ctx) {
        if (ctx.mustStickDefuse) {
            return false;
        }
        final BotPosition heThreat = this.findIncomingHeThreat();
        if (heThreat == null) {
            return false;
        }
        this.bot.abortMining();
        this.bot.stopUsingMainHandItem();
        this.state = State.NAVIGATE;
        this.evacuateHeThreat(heThreat, ctx.navMesh);
        return true;
    }

    private boolean behaviorEvacuateFireHazard(final BotTickContext ctx) {
        if (ctx.mustStickDefuse
                || !this.isPositionInFire(this.bot.getX(), this.bot.getY(), this.bot.getZ(), 0.25d)) {
            return false;
        }
        this.bot.abortMining();
        this.bot.stopUsingMainHandItem();
        this.state = State.NAVIGATE;
        this.evacuateFireHazard(ctx.arena, ctx.navMesh);
        return true;
    }

    private boolean behaviorSmokeSprayDefuser(final BotTickContext ctx) {
        return "LIVE".equals(ctx.phase)
                && "T".equals(ctx.self.team())
                && this.difficulty.isHighTier()
                && this.trySmokeSprayDefuser(ctx.arena, ctx.self, ctx.activeSmokes, ctx.nowMs);
    }

    private boolean behaviorTacticalUtility(final BotTickContext ctx) {
        return "LIVE".equals(ctx.phase)
                && !ctx.mustStickDefuse
                && this.utility.tryStartTacticalThrow(
                        this.bot, this.weapons, this.perception, this.difficulty, this.random,
                        ctx.arena, ctx.self, ctx.navMesh, ctx.activeSmokes, ctx.nowMs,
                        this.tickCounter, this.liveTicks,
                        this.combat.lastKnownEnemyPos(), this.combat.targetLastSeenMs(),
                        this.tactics.roundPlantSite(),
                        this.currentPath, this.pathIndex, this.currentGoal,
                        this.tactics.roundAssignedGoal());
    }

    private boolean behaviorCoverHumanObjective(final BotTickContext ctx) {
        if (!"LIVE".equals(ctx.phase)) {
            return false;
        }
        return this.tactics.tryCoverHumanObjective(
                this.bot, ctx.arena, ctx.self, ctx.navMesh, this.tacticalHooks);
    }

    private boolean behaviorObjective(final BotTickContext ctx) {
        return "LIVE".equals(ctx.phase) && this.tryObjective(ctx.arena, ctx.self, ctx.navMesh);
    }

    private boolean behaviorDefaultNavigate(final BotTickContext ctx) {
        this.state = State.NAVIGATE;
        this.bot.abortMining();
        this.bot.stopUsingMainHandItem();
        this.equipBestWeapon();
        this.tryReloadIfEmpty();

        final BotPosition desiredGoal = this.chooseNavigationGoal(ctx.arena, ctx.self, ctx.navMesh);
        if (desiredGoal != null) {
            final boolean stealthWalk = !this.isTradeSwinging() && this.shouldStealthDefault(ctx.arena, ctx.self);
            this.navigateToward(desiredGoal, ctx.navMesh, stealthWalk, ctx.arena);
        } else {
            ctx.input.resetMovement();
            this.aimAtOpenWatchAngle(ctx.arena, ctx.navMesh);
        }
        return true;
    }

    private boolean executeRoundBuy(final BotHostBridge bridge, final BotPlayerSnapshot self) {
        final boolean hasPrimary = !this.bot.getInventory().getItem(0).isEmpty();
        final ItemStack chest = this.bot.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST);
        final ItemStack head = this.bot.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD);
        final boolean hasChestplate = !chest.isEmpty()
                && (!chest.isDamageableItem() || chest.getDamageValue() < chest.getMaxDamage() * 0.85f);
        final boolean hasHelmet = !head.isEmpty()
                && (!head.isDamageableItem() || head.getDamageValue() < head.getMaxDamage() * 0.85f);
        final ItemStack slot7 = this.bot.getInventory().getItem(7);
        // CT spawns with a basic non-enchanted defuser in slot 7; only treat slot 7 as already
        // owning the advanced defuser kit if it is enchanted (Efficiency II) or named "高级".
        final boolean hasDefuser = "CT".equals(self.team())
                && !slot7.isEmpty()
                && (slot7.isEnchanted() || slot7.getHoverName().getString().contains("高级"));
        final List<String> toBuy = BuyStrategy.planPurchases(
                self.money(),
                self.team(),
                this.difficulty,
                this.personality,
                hasPrimary,
                hasChestplate,
                hasHelmet,
                hasDefuser,
                bridge.availableShopItems(this.bot.getUUID()),
                this.random
        );
        if (toBuy.isEmpty()) {
            return true;
        }
        boolean anySucceeded = false;
        boolean spawnZoneBlocked = false;
        for (final String itemId : toBuy) {
            final org.cubedstrike.api.bot.BotActionResult res =
                    bridge.purchaseItem(this.bot.getUUID(), itemId);
            if (res.success()) {
                anySucceeded = true;
            } else if (res.message() != null && res.message().contains("购买区")) {
                spawnZoneBlocked = true;
            }
        }
        // Retry later if blocked only by transient spawn-zone teleport timing.
        return anySucceeded || !spawnZoneBlocked;
    }

    private void tickEngage(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BotPlayerSnapshot enemy,
            final NavMesh navMesh,
            final long nowMs
    ) {
        this.combat.tickEngage(
                this.bot, this.aim, this.weapons, this.perception, this.motor,
                this.difficulty, this.personality, this.individualAimFactor, this.strafeOffset,
                this.random, this.tickCounter, arena, self, enemy, navMesh, nowMs,
                this.isHoldingStaticCampSpot(navMesh), this::navigateToward);
    }

    private boolean trySmokeSprayDefuser(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        final boolean sprayed = this.combat.trySmokeSprayDefuser(
                this.bot, this.aim, this.weapons, this.perception, this.difficulty,
                this.random, this.tickCounter, arena, self, smokes, nowMs);
        if (sprayed) {
            this.state = State.ENGAGE;
        }
        return sprayed;
    }

    private boolean tryObjective(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh
    ) {
        return this.tactics.tryObjective(
                this.bot, this.aim, this.difficulty, this.personality, this.random,
                this.tickCounter, arena, self, navMesh, this.tacticalHooks);
    }

    private BotPosition chooseNavigationGoal(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh
    ) {
        return this.tactics.chooseNavigationGoal(
                this.bot, this.weapons, this.difficulty, this.personality, this.random,
                this.tickCounter, this.liveTicks, this.combat.lastKnownEnemyPos(),
                arena, self, navMesh, this.tacticalHooks);
    }

    private static void reportTradeCall(
            final ArenaBotSnapshot arena,
            final String team,
            final UUID allyId,
            final BotPosition enemyPos,
            final BotPosition allyPos,
            final boolean allyDied
    ) {
        if (arena == null || team == null || allyId == null || enemyPos == null || allyPos == null
                || "NONE".equals(team)) {
            return;
        }
        TeamBlackboard.reportTradeCall(arena.arenaName(), team, allyId, enemyPos, allyPos, allyDied);
    }

    private boolean shouldStealthDefault(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        return this.tactics.shouldStealthDefault(
                this.bot, this.difficulty, this.personality, this.liveTicks, self);
    }

    private void releaseReservedSpot() {
        this.tactics.releaseReservedSpot(this.bot);
    }

    private static void reportTeamIntel(
            final ArenaBotSnapshot arena,
            final String team,
            final BotPosition pos,
            final UUID reporterId,
            final boolean teammateDied
    ) {
        if (arena == null || team == null || pos == null || reporterId == null || "NONE".equals(team)) {
            return;
        }
        TeamBlackboard.reportIntel(arena.arenaName(), team, pos, reporterId, teammateDied);
    }

    private boolean isHoldingStaticCampSpot(final NavMesh navMesh) {
        return this.tactics.isHoldingStaticCampSpot(this.bot, navMesh);
    }

    private boolean continueCrossing(final NavMesh mesh, final BotInputState input) {
        if (mesh == null || this.pathIndex >= this.currentPath.size()) {
            this.ledge.reset();
            return false;
        }
        final var step = this.currentPath.get(this.pathIndex);
        final var area = mesh.area(step.targetAreaId());
        if (area == null || (step.linkType() != NavLinkType.JUMP && step.linkType() != NavLinkType.DROP)) {
            this.ledge.reset();
            return false;
        }
        final boolean landed = LedgeTraversal.landed(area, this.bot.getX(), this.bot.getY(),
                this.bot.getZ(), this.bot.onGround());
        final var phase = this.ledge.advance(this.tickCounter, this.bot.onGround(), landed);
        input.resetMovement();
        if (phase == LedgeTraversal.Phase.LANDED) {
            this.pathIndex++;
            this.bot.resetStuckTicks();
            this.ledge.reset();
            return false;
        }
        if (phase == LedgeTraversal.Phase.FAILED) {
            if (this.currentGoal != null && ++this.consecutiveGoalStucks >= 3) {
                this.tactics.rejectGoal(this.bot, this.currentGoal);
                this.consecutiveGoalStucks = 0;
            }
            this.localAreaPenalties.merge(area.id(), 110.0d, Double::sum);
            this.currentPath = List.of();
            this.pathIndex = 0;
            this.conservativeNavTicks = 120;
            this.stuckEscapeTarget = this.pickSafeEscapeTarget(mesh, area.id());
            this.stuckEscapeTicks = 10;
            this.bot.resetStuckTicks();
            this.ledge.reset();
            return true;
        }
        final Vec3 velocity = this.bot.getDeltaMovement();
        final double x = this.ledge.correctionX(this.bot.getX(), velocity.x);
        final double z = this.ledge.correctionZ(this.bot.getZ(), velocity.z);
        this.applyWorldMoveInput(x, z, input, (float) Math.min(1.0d, Math.hypot(x, z) * 12.0d));
        if (step.linkType() == NavLinkType.DROP && this.bot.onGround() && this.bot.horizontalCollision) {
            this.handleDynamicObstacleAhead(step.x() - this.bot.getX(), step.z() - this.bot.getZ(), input);
            if (input.jumping) this.ledge.reset();
        }
        return true;
    }

    private void navigateToward(
            final BotPosition goal,
            final NavMesh navMesh,
            final boolean sneak,
            final ArenaBotSnapshot arena
    ) {
        final BotInputState input = this.bot.input();
        if (this.pathReplanCooldown > 0) {
            this.pathReplanCooldown--;
        }
        if (this.conservativeNavTicks > 0) {
            this.conservativeNavTicks--;
        }

        // Escape from a wall corner or wall recess by steering directly toward the nearest safe NavArea center.
        if (this.stuckEscapeTicks > 0) {
            this.stuckEscapeTicks--;
            if (this.stuckEscapeTarget != null) {
                final double edx = this.stuckEscapeTarget.x() - this.bot.getX();
                final double edz = this.stuckEscapeTarget.z() - this.bot.getZ();
                final double ed2 = edx * edx + edz * edz;
                if (ed2 < 0.20d) {
                    this.stuckEscapeTicks = 0;
                    this.stuckEscapeTarget = null;
                } else {
                    final double elen = Math.sqrt(ed2);
                    this.applyWorldMoveInput(edx / elen, edz / elen, input, 0.9f);
                    input.sprinting = false;
                    input.sneaking = false;
                    input.jumping = (this.stuckEscapeTicks % 4 == 0);
                    return;
                }
            } else {
                input.forwardImpulse = -0.6f;
                input.strafeImpulse = this.stuckEscapeStrafe * 0.8f;
                input.sprinting = false;
                input.sneaking = false;
                input.jumping = (this.stuckEscapeTicks % 4 == 0);
                return;
            }
        }

        if (this.tactics.unavailable(goal)) {
            input.resetMovement();
            if (goal.equals(this.tactics.roundAssignedGoal())) {
                this.tactics.releaseReservedSpot(this.bot);
                this.tactics.clearRoundAssignedGoal();
            }
            this.aimAtOpenWatchAngle(arena, navMesh);
            return;
        }
        final boolean goalChanged = this.currentGoal == null
                || this.currentGoal.distanceSquared(goal) > 4.0d;
        if (goalChanged) {
            this.consecutiveGoalStucks = 0;
        }
        final boolean stuckReplan = this.bot.stuckTicks() >= 14;

        if (stuckReplan && !this.currentPath.isEmpty() && this.pathIndex < this.currentPath.size()) {
            final int stuckAreaId = this.currentPath.get(this.pathIndex).targetAreaId();
            this.localAreaPenalties.merge(stuckAreaId, 110.0d, Double::sum);
            this.consecutiveGoalStucks++;
            this.stuckEscapeTicks = 14;
            this.conservativeNavTicks = 120;
            this.stuckEscapeStrafe = this.random.nextBoolean() ? 1.0f : -1.0f;
            this.stuckEscapeTarget = this.pickSafeEscapeTarget(navMesh, stuckAreaId);
            this.bot.resetStuckTicks();
            this.currentPath = List.of();
            // If stuck 3 times trying to reach the same tactical goal, abandon it cleanly
            // instead of looping forever against an obstructed spot.
            if (this.consecutiveGoalStucks >= 3) {
                this.consecutiveGoalStucks = 0;
                this.tactics.rejectGoal(this.bot, goal);
                this.combat.setLastKnownEnemyPos(null);
            }
            return;
        }

        final NavLinkType activeStepType = (!this.currentPath.isEmpty() && this.pathIndex < this.currentPath.size())
                ? this.currentPath.get(this.pathIndex).linkType()
                : null;
        final boolean onActiveLadderStep = activeStepType == NavLinkType.LADDER;
        if (!onActiveLadderStep) ladderTarget = -1;
        final boolean onActiveDropStep = activeStepType == NavLinkType.DROP;

        // Trigger immediate replan if knocked significantly off the vertical plane of the current step,
        // or if an active molotov/fire pool just appeared along our upcoming waypoints.
        // Note: on a high DROP link, bot.getY() is intentionally 4..16 blocks ABOVE step.y() until landing.
        final boolean offPath;
        if (onActiveLadderStep || this.bot.onClimbable()
                || this.currentPath.isEmpty() || this.pathIndex >= this.currentPath.size()) {
            offPath = false;
        } else if (onActiveDropStep) {
            final double stepY = this.currentPath.get(this.pathIndex).y();
            offPath = this.bot.getY() < stepY - 2.0d || this.bot.getY() > stepY + 18.0d;
        } else {
            offPath = Math.abs(this.bot.getY() - this.currentPath.get(this.pathIndex).y()) > 4.5d;
        }
        final boolean pathHitFire = !onActiveLadderStep && this.isUpcomingPathBlockedByFire();

        if (navMesh != null && (goalChanged || this.currentPath.isEmpty() || offPath || pathHitFire
                || (this.pathReplanCooldown == 0 && !onActiveLadderStep && !onActiveDropStep && !this.bot.onClimbable()))) {
            this.currentGoal = goal;
            final Map<Integer, Double> combinedPenalties = this.buildCombinedAreaPenalties(navMesh);
            final List<NavMeshPathfinder.PathStep> rawCorridor = NavMeshPathfinder.findPath(
                    navMesh,
                    this.bot.getX(), this.bot.getY(), this.bot.getZ(),
                    goal.x(), goal.y(), goal.z(),
                    combinedPenalties,
                    this.tactics.roundRouteSeed()
            );
            this.currentPath = this.buildSmoothedPath(navMesh, rawCorridor, goal);
            this.pathIndex = 0;
            this.pathReplanCooldown = this.conservativeNavTicks > 0 ? 120 : 80;
            if (this.currentPath.isEmpty()) {
                // Unreachable goal in NavMesh: never walk blindly into an intervening wall.
                this.tactics.rejectGoal(this.bot, goal);
                this.currentGoal = null;
                input.resetMovement();
                return;
            }
        }

        double waypointX = goal.x();
        double waypointY = goal.y();
        double waypointZ = goal.z();
        NavLinkType linkType = NavLinkType.WALK;
        boolean isFinalStep = true;

        if (!this.currentPath.isEmpty() && this.pathIndex < this.currentPath.size()) {
            FunnelSmoother.SmoothWaypoint step = this.currentPath.get(this.pathIndex);
            while (this.pathIndex < this.currentPath.size() - 1) {
                final boolean reached;
                if (step.linkType() == NavLinkType.LADDER) {
                    final org.cubedstrike.bot.nav.NavArea stepArea =
                            navMesh == null ? null : navMesh.area(step.targetAreaId());
                    reached = stepArea != null && Math.abs(this.bot.getY() - stepArea.y()) < 0.4
                            && stepArea.contains(this.bot.getX(), this.bot.getY(), this.bot.getZ());
                } else if (step.linkType() == NavLinkType.DROP || step.linkType() == NavLinkType.JUMP) {
                    final org.cubedstrike.bot.nav.NavArea stepArea =
                            navMesh == null ? null : navMesh.area(step.targetAreaId());
                    if (stepArea != null) {
                        reached = LedgeTraversal.landed(stepArea, this.bot.getX(), this.bot.getY(),
                                this.bot.getZ(), this.bot.onGround());
                    } else {
                        reached = horizontalDistSq(this.bot.getX(), this.bot.getZ(), step.x(), step.z()) < 0.36d
                                && Math.abs(this.bot.getY() - step.y()) < 1.0d;
                    }
                } else {
                    // Tighten reach radius on sharp turns (> ~41 deg) so bots clear the corner
                    // completely before pivoting into the next segment.
                    double reachSq = 0.36d;
                    final FunnelSmoother.SmoothWaypoint nextStep = this.currentPath.get(this.pathIndex + 1);
                    final double v1x = step.x() - this.bot.getX();
                    final double v1z = step.z() - this.bot.getZ();
                    final double v2x = nextStep.x() - step.x();
                    final double v2z = nextStep.z() - step.z();
                    final double l1 = Math.sqrt(v1x * v1x + v1z * v1z);
                    final double l2 = Math.sqrt(v2x * v2x + v2z * v2z);
                    if (l1 > 0.05d && l2 > 0.05d) {
                        final double cosTurn = (v1x * v2x + v1z * v2z) / (l1 * l2);
                        if (cosTurn < 0.75d) {
                            reachSq = 0.18d;
                        }
                    }
                    reached = horizontalDistSq(this.bot.getX(), this.bot.getZ(), step.x(), step.z()) < reachSq
                            && Math.abs(this.bot.getY() - step.y()) < 1.2d;
                }
                if (!reached) {
                    break;
                }
                this.pathIndex++;
                step = this.currentPath.get(this.pathIndex);
            }
            isFinalStep = (this.pathIndex >= this.currentPath.size() - 1);
            linkType = step.linkType();
            final org.cubedstrike.bot.nav.NavArea targetArea =
                    navMesh == null ? null : navMesh.area(step.targetAreaId());
            if (linkType == NavLinkType.LADDER) {
                // Only penalize a stalled link. Long continuous descents are not re-entries.
                double remaining = Math.abs(step.y() - this.bot.getY());
                if (ladderTarget != step.targetAreaId() || remaining < ladderRemaining - 0.2
                        || !this.bot.onClimbable()) {
                    ladderTarget = step.targetAreaId();
                    ladderRemaining = remaining;
                    ladderProgressTick = this.tickCounter;
                } else if (this.tickCounter - ladderProgressTick > 45) {
                    if (++this.consecutiveGoalStucks >= 3) {
                        this.tactics.rejectGoal(this.bot, goal);
                        this.consecutiveGoalStucks = 0;
                    }
                    this.localAreaPenalties.merge(ladderTarget, 150.0d, Double::sum);
                    this.currentPath = List.of();
                    ladderTarget = -1;
                    input.resetMovement();
                    return;
                }
                // Dedicated ladder traversal: steer to ladder column center while climbing,
                // then step onto the CLOSEST point of targetArea (not distant center) so we
                // never step sideways off a narrow ledge and fall back down.
                final boolean climbingUp = step.y() > this.bot.getY() + 0.25d;
                final boolean climbingDown = step.y() < this.bot.getY() - 0.35d;
                if (climbingUp || climbingDown) {
                    waypointX = step.x();
                    waypointY = step.y();
                    waypointZ = step.z();
                } else if (targetArea != null) {
                    waypointX = Mth.clamp(step.x(), targetArea.minX() + 0.45d, targetArea.maxX() + 0.55d);
                    waypointY = targetArea.y();
                    waypointZ = Mth.clamp(step.z(), targetArea.minZ() + 0.45d, targetArea.maxZ() + 0.55d);
                } else {
                    waypointX = step.x();
                    waypointY = step.y();
                    waypointZ = step.z();
                }
            } else if ((linkType == NavLinkType.DROP || linkType == NavLinkType.JUMP) && targetArea != null) {
                // Pull DROP/JUMP waypoints well inside targetArea so the bot's trailing foot
                // (0.30 half-width) clears the upper ledge cleanly instead of snagging on the rim.
                final double inset = (linkType == NavLinkType.DROP && this.bot.getY() > targetArea.y() + 0.85d)
                        ? 0.85d : 0.5d;
                final double innerMinX = Math.min(targetArea.centerX(), targetArea.minX() + inset);
                final double innerMaxX = Math.max(targetArea.centerX(), targetArea.maxX() + 1.0d - inset);
                final double innerMinZ = Math.min(targetArea.centerZ(), targetArea.minZ() + inset);
                final double innerMaxZ = Math.max(targetArea.centerZ(), targetArea.maxZ() + 1.0d - inset);
                waypointX = Mth.clamp(step.x(), innerMinX, innerMaxX);
                waypointY = targetArea.y();
                waypointZ = Mth.clamp(step.z(), innerMinZ, innerMaxZ);
            } else {
                waypointX = step.x();
                waypointY = step.y();
                waypointZ = step.z();
            }
        }

        final double dx = waypointX - this.bot.getX();
        final double dz = waypointZ - this.bot.getZ();
        final double horizDistSq = dx * dx + dz * dz;
        final boolean crossing = linkType == NavLinkType.JUMP || linkType == NavLinkType.DROP;
        if (linkType == NavLinkType.WALK && this.bot.onGround()
                && horizDistSq < 0.16 && Math.abs(this.bot.getY() - waypointY) > 1.2) {
            // No horizontal input is produced directly below a stale floor, so stuckTicks cannot help.
            this.tactics.rejectGoal(this.bot, goal);
            this.currentPath = List.of();
            this.currentGoal = null;
            input.resetMovement();
            return;
        }
        if (!crossing && linkType != NavLinkType.LADDER && isFinalStep && horizDistSq < 0.45d && Math.abs(this.bot.getY() - waypointY) <= 1.2d) {
            input.resetMovement();
            // Auto-crouch when holding a hand-authored RAT_SPOT (off-angle camp spot).
            if (navMesh != null) {
                final org.cubedstrike.bot.nav.NavArea cur = navMesh.findNearestArea(
                        this.bot.getX(), this.bot.getY(), this.bot.getZ());
                if (cur != null && cur.flags().contains("RAT_SPOT")) {
                    input.sneaking = true;
                }
            }
            this.aimAtOpenWatchAngle(arena, navMesh);
            return;
        }

        if (linkType == NavLinkType.LADDER && waypointY < this.bot.getY() - 0.35d) {
            // Vanilla converts horizontal collisions on a ladder into upward velocity.
            input.resetMovement();
            if (!this.bot.onClimbable() || this.bot.onGround()) {
                this.applyWorldMoveInput(dx, dz, input, 0.65f);
            } else {
                Vec3 v = this.bot.getDeltaMovement();
                this.bot.setDeltaMovement(0, Math.min(0, v.y), 0);
            }
            return;
        }
        final float moveYaw = AimController.computeYaw(dx, dz);
        float desiredLookYaw = moveYaw;
        final int navHurtAge = this.bot.tickCount - this.bot.lastHurtTick();
        final boolean navRecentlyHurt = navHurtAge >= this.difficulty.hurtReactionTicks()
                && navHurtAge <= this.difficulty.hurtTurnWindowTicks()
                && this.bot.lastHurtSourcePos() != null;
        if (crossing) {
            desiredLookYaw = moveYaw;
        } else if (navRecentlyHurt) {
            final Vec3 hurtPos = this.bot.lastHurtSourcePos();
            final double hdx = hurtPos.x - this.bot.getX();
            final double hdz = hurtPos.z - this.bot.getZ();
            if (hdx * hdx + hdz * hdz > 0.25d) {
                desiredLookYaw = AimController.computeYaw(hdx, hdz);
            }
        } else if (this.isTradeSwinging() && this.tactics.tradeTargetPos() != null) {
            final BotPosition tradePos = this.tactics.tradeTargetPos();
            final double tdx = tradePos.x() - this.bot.getX();
            final double tdz = tradePos.z() - this.bot.getZ();
            if (tdx * tdx + tdz * tdz > 1.0d) {
                desiredLookYaw = AimController.computeYaw(tdx, tdz);
            }
        } else if (linkType == NavLinkType.WALK
                && this.difficulty != BotDifficulty.SIMPLE
                && navMesh != null
                && horizDistSq > 2.25d) {
            final Float angleCheckYaw = this.resolveExpertPreAimYaw(arena, navMesh, moveYaw);
            if (angleCheckYaw != null) {
                desiredLookYaw = angleCheckYaw;
            }
        }
        this.aim.stepToward(desiredLookYaw, 0.0f, this.difficulty.maxTurnSpeedDegPerSec() * 0.8f, 0.0f, null);
        input.yaw = this.aim.yaw();
        input.pitch = this.aim.pitch();

        final double horizDist = Math.sqrt(horizDistSq);
        double steerX = horizDist > 1e-4d ? (dx / horizDist) : 0.0d;
        double steerZ = horizDist > 1e-4d ? (dz / horizDist) : 0.0d;
        if (linkType == NavLinkType.WALK && horizDist > 0.15d) {
            // Shoulder feeler wall-slide: automatically slide away from grazing wall corners
            // or wall recesses instead of grinding into them.
            final double wallSlide = this.computeWallSlideSteering(steerX, steerZ);
            final double mateAvoid = this.computeTeammateAvoidStrafe(arena, dx, dz);
            final double lateral = Mth.clamp(wallSlide + mateAvoid, -0.95d, 0.95d);
            if (Math.abs(lateral) > 0.01d) {
                // Left-perpendicular vector of (steerX, steerZ) in Minecraft XZ plane: (steerZ, -steerX)
                // Wait: verify left perpendicular: for +Z (0, 1), left is +X (1, 0) = (steerZ, -steerX).
                final double lx = steerZ;
                final double lz = -steerX;
                steerX += lx * lateral;
                steerZ += lz * lateral;
                final double slen = Math.sqrt(steerX * steerX + steerZ * steerZ);
                if (slen > 1e-4d) {
                    steerX /= slen;
                    steerZ /= slen;
                }
            }
        }
        // Project desired world movement vector onto current body yaw so turn-speed lag
        // never overshoots into corners or wall recesses.
        // If a molotov/fire pool completely blocks our sole corridor ahead, hold at a safe margin
        // (and back up gently if the expanding fire edge creeps too close) instead of walking in.
        if (!this.perception.activeFireHazards().isEmpty()
                && !this.isPositionInFire(this.bot.getX(), this.bot.getY(), this.bot.getZ(), 0.0d)) {
            if (this.isPositionInFire(this.bot.getX(), this.bot.getY(), this.bot.getZ(), 0.75d)) {
                final double[] away = this.perception.computeAwayFromFireVector(this.bot);
                this.applyWorldMoveInput(away[0], away[1], input, 0.75f);
                input.sprinting = false;
                input.sneaking = false;
                input.jumping = false;
                this.aimAtOpenWatchAngle(arena, navMesh);
                return;
            }
            if (this.isPositionInFire(this.bot.getX() + steerX * 0.85d, this.bot.getY(),
                    this.bot.getZ() + steerZ * 0.85d, 0.25d)
                    || this.isPositionInFire(this.bot.getX() + steerX * 1.45d, this.bot.getY(),
                    this.bot.getZ() + steerZ * 1.45d, 0.15d)) {
                input.resetMovement();
                this.aimAtOpenWatchAngle(arena, navMesh);
                return;
            }
        }
        // Detect gap/parkour JUMP links (e.g. balcony/platform gaps) vs adjacent 1-block climb jumps.
        // If a wall corner blocks the straight jump line, swing outward around the open side first;
        // once past the corner, the straight line clears and air-strafe pulls back onto the landing.
        final ServerLevel moveLevel = this.bot.serverLevel();
        final double[] cornerBypass = (linkType == NavLinkType.JUMP && horizDistSq > 1.0d)
                ? this.computeCornerJumpBypassVector(moveLevel, waypointX, waypointY, waypointZ)
                : null;
        if (cornerBypass != null) {
            steerX = cornerBypass[0];
            steerZ = cornerBypass[1];
        }
        // Velocity-adaptive edge probe: jump on the LAST ground tick before the player's
        // trailing foot (0.30 half-width behind center) would step off the ledge next tick.
        if (crossing) {
            final boolean gap = BotNavigationMotor.isLedgeGapAhead(this.bot, moveLevel, steerX, steerZ);
            final double rise = waypointY - this.bot.getY();
            if (linkType == NavLinkType.DROP && this.bot.onGround() && !gap) {
                input.resetMovement();
                this.applyWorldMoveInput(steerX, steerZ, input, 1.0f);
                this.handleDynamicObstacleAhead(dx, dz, input);
                if (input.jumping) return;
            }
            final var phase = this.ledge.begin(linkType, this.tickCounter, this.bot.onGround(),
                    gap, rise, horizDist, waypointX, waypointZ);
            input.resetMovement();
            this.applyWorldMoveInput(steerX, steerZ, input, 1.0f);
            input.jumping = phase == LedgeTraversal.Phase.TAKEOFF;
            input.sprinting = linkType == NavLinkType.JUMP && input.forwardImpulse > 0.8f
                    && (gap || horizDist > 1.5d);
            this.motor.tickDoorInteraction(this.bot, dx, dz);
            return;
        }
        final double[] airMove = BotNavigationMotor.applyAirStrafeCorrection(this.bot, steerX, steerZ);
        this.applyWorldMoveInput(airMove[0], airMove[1], input, 1.0f);
        if (this.bot.stuckTicks() > 8 && Math.abs(input.strafeImpulse) < 0.3f) {
            input.strafeImpulse = (float) Math.signum(this.strafeOffset) * 0.7f;
        }
        input.sneaking = sneak || linkType == NavLinkType.CROUCH;
        input.sprinting = !input.sneaking && horizDistSq > 9.0d && input.forwardImpulse > 0.70f;
        // High-difficulty sprint-jumping (MC bhop) on long open straightaways with clear headroom ahead.
        final boolean sprintJump;
        final boolean approachingLedge = this.pathIndex + 1 < this.currentPath.size()
                && (this.currentPath.get(this.pathIndex + 1).linkType() == NavLinkType.JUMP
                || this.currentPath.get(this.pathIndex + 1).linkType() == NavLinkType.DROP);
        if (input.sprinting
                && linkType == NavLinkType.WALK
                && !approachingLedge
                && horizDistSq > 20.0d
                && this.bot.onGround()
                && !this.bot.onClimbable()
                && this.difficulty.isHighTier()) {
            final double dist = Math.sqrt(horizDistSq);
            final BlockPos curHead = this.bot.blockPosition().above(2);
            final BlockPos aheadHead = BlockPos.containing(
                    this.bot.getX() + (dx / dist) * 1.3d,
                    this.bot.getY() + 2.1d,
                    this.bot.getZ() + (dz / dist) * 1.3d);
            sprintJump = moveLevel.getBlockState(curHead).getCollisionShape(moveLevel, curHead).isEmpty()
                    && moveLevel.getBlockState(aheadHead).getCollisionShape(moveLevel, aheadHead).isEmpty();
        } else {
            sprintJump = false;
        }
        input.jumping = sprintJump || this.bot.isInWater()
                || (linkType != NavLinkType.WALK && waypointY - this.bot.getY() > 0.65d);

        // Dedicated ladder traversal physics:
        // - Climbing up: hold jumping while on ladder (never sneak), step onto ledge at top.
        // - Climbing down: release jumping and sneaking so gravity slides smoothly down the ladder.
        // - Accidental ladder touch when not on a LADDER link: sidestep off immediately.
        if (linkType == NavLinkType.LADDER) {
            input.sneaking = false;
            input.sprinting = false;
            if (waypointY > this.bot.getY() + 0.2d) {
                input.jumping = true;
                input.forwardImpulse = horizDistSq > 0.04d ? 0.85f : 0.35f;
            } else {
                input.jumping = false;
                this.applyWorldMoveInput(dx, dz, input, 1.0f);
            }
            return;
        } else if (this.bot.onClimbable()) {
            if (waypointY > this.bot.getY() + 0.4d) {
                input.jumping = true;
                input.forwardImpulse = 1.0f;
            } else {
                input.jumping = false;
                input.strafeImpulse = this.strafeOffset >= 0.0d ? 0.9f : -0.9f;
            }
        }

        // Dynamic obstacle handling (e.g. mid-round planted C4 obsidian not in static NavMesh):
        // jump immediately over 1-block-tall obstacles ahead, or sidestep if ceiling is blocked.
        this.handleDynamicObstacleAhead(dx, dz, input);

        // Pure-geometry door / fence-gate interaction.
        this.motor.tickDoorInteraction(this.bot, dx, dz);
    }

    private List<FunnelSmoother.SmoothWaypoint> buildSmoothedPath(
            final NavMesh navMesh,
            final List<NavMeshPathfinder.PathStep> corridor,
            final BotPosition goal
    ) {
        if (corridor == null || corridor.isEmpty()) {
            return List.of();
        }
        final int goalAreaId = corridor.get(corridor.size() - 1).areaId();
        if (corridor.size() == 1) {
            final NavMeshPathfinder.PathStep only = corridor.get(0);
            return List.of(new FunnelSmoother.SmoothWaypoint(
                    only.x(), only.y(), only.z(), only.linkType(), only.areaId()));
        }

        final List<FunnelSmoother.Portal> portals = new java.util.ArrayList<>(corridor.size() - 1);
        org.cubedstrike.bot.nav.NavArea prevArea = navMesh.findNearestArea(
                this.bot.getX(), this.bot.getY(), this.bot.getZ());

        // Steps 0 .. corridor.size()-2 represent transitions into the next area;
        // the final step is the exact goal position inside goalAreaId.
        for (int i = 0; i < corridor.size() - 1; i++) {
            final NavMeshPathfinder.PathStep step = corridor.get(i);
            final org.cubedstrike.bot.nav.NavArea nextArea = navMesh.area(step.areaId());
            if (prevArea == null || nextArea == null || prevArea.id() == nextArea.id()) {
                prevArea = nextArea != null ? nextArea : prevArea;
                continue;
            }
            if (step.linkType() == NavLinkType.WALK) {
                portals.add(this.extractWalkPortal(prevArea, nextArea, step));
            } else {
                // Non-WALK transitions (LADDER / JUMP / DROP / CROUCH) remain exact anchor points.
                portals.add(new FunnelSmoother.Portal(
                        step.x(), step.z(), step.x(), step.z(),
                        step.y(), step.linkType(), nextArea.id(),
                        prevArea.centerX(), prevArea.centerZ(),
                        nextArea.centerX(), nextArea.centerZ()));
            }
            prevArea = nextArea;
        }

        final NavMeshPathfinder.PathStep finalStep = corridor.get(corridor.size() - 1);
        final BotPosition clampedGoal = new BotPosition(finalStep.x(), finalStep.y(), finalStep.z());
        final List<FunnelSmoother.SmoothWaypoint> smoothed = FunnelSmoother.smooth(
                this.bot.getX(), this.bot.getY(), this.bot.getZ(),
                portals,
                clampedGoal.x(), clampedGoal.y(), clampedGoal.z(),
                goalAreaId
        );
        if (this.conservativeNavTicks > 0) {
            return this.shortcutWalkPath(this.unclipWalkPath(this.buildSafeCorridorPath(corridor, clampedGoal)));
        }
        return this.shortcutWalkPath(this.verifyOrFallbackSmoothedPath(corridor, clampedGoal, smoothed));
    }

    /**
     * Validates every WALK segment of a Funnel-smoothed path against live voxel clearance
     * (player half-width 0.32). If string-pulling clipped a diagonal corner or solid block,
     * inserts an orthogonal corner bend or falls back to the portal-only corridor polyline
     * (never detouring through distant large-area centers).
     */
    private List<FunnelSmoother.SmoothWaypoint> verifyOrFallbackSmoothedPath(
            final List<NavMeshPathfinder.PathStep> corridor,
            final BotPosition goal,
            final List<FunnelSmoother.SmoothWaypoint> smoothed
    ) {
        final List<FunnelSmoother.SmoothWaypoint> out = new java.util.ArrayList<>(smoothed.size() + 4);
        double prevX = this.bot.getX();
        double prevY = this.bot.getY();
        double prevZ = this.bot.getZ();

        for (final FunnelSmoother.SmoothWaypoint wp : smoothed) {
            if (wp.linkType() == NavLinkType.WALK
                    && !this.isWalkSegmentClear(prevX, prevY, prevZ, wp.x(), wp.y(), wp.z(), false)) {
                final FunnelSmoother.SmoothWaypoint ortho = this.findClearOrthogonalBend(
                        prevX, prevY, prevZ, wp.x(), wp.y(), wp.z(), wp.targetAreaId());
                if (ortho != null) {
                    out.add(ortho);
                } else {
                    // Multi-corner clip: fall back to portal-only corridor waypoints and unclip each hop.
                    return this.unclipWalkPath(this.buildSafeCorridorPath(corridor, goal));
                }
            }
            out.add(wp);
            prevX = wp.x();
            prevY = wp.y();
            prevZ = wp.z();
        }
        return out;
    }

    /**
     * Portal-only fallback polyline (strictly avoids pulling bots into distant merged Area centers
     * at T-junctions).
     */
    private List<FunnelSmoother.SmoothWaypoint> buildSafeCorridorPath(
            final List<NavMeshPathfinder.PathStep> corridor,
            final BotPosition goal
    ) {
        final List<FunnelSmoother.SmoothWaypoint> safe = new java.util.ArrayList<>(corridor.size());
        for (final NavMeshPathfinder.PathStep step : corridor) {
            safe.add(new FunnelSmoother.SmoothWaypoint(
                    step.x(), step.y(), step.z(), step.linkType(), step.areaId()));
        }
        if (safe.isEmpty()) {
            safe.add(new FunnelSmoother.SmoothWaypoint(goal.x(), goal.y(), goal.z(),
                    NavLinkType.WALK, corridor.get(corridor.size() - 1).areaId()));
        }
        return safe;
    }

    private List<FunnelSmoother.SmoothWaypoint> unclipWalkPath(
            final List<FunnelSmoother.SmoothWaypoint> path
    ) {
        final List<FunnelSmoother.SmoothWaypoint> out = new java.util.ArrayList<>(path.size() + 4);
        double prevX = this.bot.getX();
        double prevY = this.bot.getY();
        double prevZ = this.bot.getZ();
        for (final FunnelSmoother.SmoothWaypoint wp : path) {
            if (wp.linkType() == NavLinkType.WALK
                    && !this.isWalkSegmentClear(prevX, prevY, prevZ, wp.x(), wp.y(), wp.z(), false)) {
                final FunnelSmoother.SmoothWaypoint ortho = this.findClearOrthogonalBend(
                        prevX, prevY, prevZ, wp.x(), wp.y(), wp.z(), wp.targetAreaId());
                if (ortho != null) {
                    out.add(ortho);
                }
            }
            out.add(wp);
            prevX = wp.x();
            prevY = wp.y();
            prevZ = wp.z();
        }
        return out;
    }

    /**
     * Greedy voxel line-of-sight string-pulling: collapses any redundant intermediate WALK
     * waypoints on the same elevation plane whenever the direct player-width corridor has
     * both clear walls and solid floor support.
     */
    private List<FunnelSmoother.SmoothWaypoint> shortcutWalkPath(
            final List<FunnelSmoother.SmoothWaypoint> path
    ) {
        if (path.size() <= 1) {
            return path;
        }
        final List<FunnelSmoother.SmoothWaypoint> out = new java.util.ArrayList<>(path.size());
        double curX = this.bot.getX();
        double curY = this.bot.getY();
        double curZ = this.bot.getZ();
        int i = 0;

        while (i < path.size()) {
            final FunnelSmoother.SmoothWaypoint first = path.get(i);
            if (first.linkType() != NavLinkType.WALK) {
                out.add(first);
                curX = first.x();
                curY = first.y();
                curZ = first.z();
                i++;
                continue;
            }
            // Find the end of the contiguous same-plane WALK run starting at i.
            int runEnd = i;
            while (runEnd + 1 < path.size()) {
                final FunnelSmoother.SmoothWaypoint next = path.get(runEnd + 1);
                if (next.linkType() != NavLinkType.WALK
                        || Math.abs(next.y() - curY) > 0.55d) {
                    break;
                }
                runEnd++;
            }
            // Greedily pick the farthest point j in [i..runEnd] reachable in a clean straight line.
            int chosen = i;
            if (Math.abs(first.y() - curY) <= 0.55d) {
                for (int j = runEnd; j > i; j--) {
                    final FunnelSmoother.SmoothWaypoint cand = path.get(j);
                    if (this.isWalkSegmentClear(curX, curY, curZ, cand.x(), cand.y(), cand.z(), true)) {
                        chosen = j;
                        break;
                    }
                }
            }
            final FunnelSmoother.SmoothWaypoint nextWp = path.get(chosen);
            out.add(nextWp);
            curX = nextWp.x();
            curY = nextWp.y();
            curZ = nextWp.z();
            i = chosen + 1;
        }
        return out;
    }

    private FunnelSmoother.SmoothWaypoint findClearOrthogonalBend(
            final double x1, final double y1, final double z1,
            final double x2, final double y2, final double z2,
            final int areaId
    ) {
        final double midY = Math.max(y1, y2);
        // Option A: move along X first, then Z.
        if (this.isWalkSegmentClear(x1, y1, z1, x2, midY, z1, true)
                && this.isWalkSegmentClear(x2, midY, z1, x2, y2, z2, true)) {
            return new FunnelSmoother.SmoothWaypoint(x2, midY, z1, NavLinkType.WALK, areaId);
        }
        // Option B: move along Z first, then X.
        if (this.isWalkSegmentClear(x1, y1, z1, x1, midY, z2, true)
                && this.isWalkSegmentClear(x1, midY, z2, x2, y2, z2, true)) {
            return new FunnelSmoother.SmoothWaypoint(x1, midY, z2, NavLinkType.WALK, areaId);
        }
        return null;
    }

    /**
     * Sweeps a player-width corridor (half-width 0.32) along a horizontal WALK segment and
     * returns false if center or either shoulder intersects a solid non-door wall block
     * (or lacks floor support when {@code requireFloor} is true).
     */
    private boolean isWalkSegmentClear(
            final double x1, final double y1, final double z1,
            final double x2, final double y2, final double z2,
            final boolean requireFloor
    ) {
        final double dx = x2 - x1;
        final double dz = z2 - z1;
        final double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 0.25d) {
            return true;
        }
        final ServerLevel level = this.bot.serverLevel();
        final double ux = dx / dist;
        final double uz = dz / dist;
        final double lx = uz;
        final double lz = -ux;
        final double shoulder = 0.32d;
        final double stepSize = 0.30d;
        final int steps = Math.max(1, (int) Math.ceil(dist / stepSize));
        for (int i = 1; i < steps; i++) {
            final double t = (double) i / steps;
            final double px = x1 + dx * t;
            final double py = y1 + (y2 - y1) * t;
            final double pz = z1 + dz * t;
            if (this.isSolidWallAt(level, px, py, pz)
                    || this.isSolidWallAt(level, px + lx * shoulder, py, pz + lz * shoulder)
                    || this.isSolidWallAt(level, px - lx * shoulder, py, pz - lz * shoulder)) {
                return false;
            }
            if (requireFloor && !this.hasSolidFloorUnder(level, px, py, pz)) {
                return false;
            }
            if (!this.perception.activeFireHazards().isEmpty() && this.isPositionInFire(px, py, pz, 0.0d)) {
                return false;
            }
        }
        return true;
    }

    private boolean hasSolidFloorUnder(
            final ServerLevel level,
            final double x,
            final double surfaceY,
            final double z
    ) {
        return BotNavigationMotor.hasSolidFloorUnder(level, x, surfaceY, z);
    }

    /**
     * Expands outward from the baked unobstructed portal coordinate along the shared rectangle
     * edge of {@code prevArea} and {@code nextArea} using live block collision checks, then
     * insets both ends by 0.42 blocks for player-radius corner clearance.
     */
    private FunnelSmoother.Portal extractWalkPortal(
            final org.cubedstrike.bot.nav.NavArea prev,
            final org.cubedstrike.bot.nav.NavArea next,
            final NavMeshPathfinder.PathStep step
    ) {
        final double clearance = 0.48d;
        final double surfaceY = Math.max(prev.y(), next.y());

        // Case 1: Areas share a vertical X border (prev.maxX + 1 == next.minX or vice versa).
        final boolean shareEast = prev.maxX() + 1 == next.minX();
        final boolean shareWest = next.maxX() + 1 == prev.minX();
        if (shareEast || shareWest) {
            final int fromX = shareEast ? prev.maxX() : prev.minX();
            final int toX = shareEast ? next.minX() : next.maxX();
            final double sharedX = shareEast ? (prev.maxX() + 1.0d) : prev.minX();
            final int minZ = Math.max(prev.minZ(), next.minZ());
            final int maxZ = Math.min(prev.maxZ(), next.maxZ());
            if (minZ <= maxZ) {
                final int seedZ = Mth.clamp((int) Math.floor(step.z()), minZ, maxZ);
                int openMinZ = seedZ;
                while (openMinZ > minZ && this.canCrossStraight(
                        fromX + 0.5d, openMinZ - 0.5d, toX + 0.5d, openMinZ - 0.5d, surfaceY)) {
                    openMinZ--;
                }
                int openMaxZ = seedZ;
                while (openMaxZ < maxZ && this.canCrossStraight(
                        fromX + 0.5d, openMaxZ + 1.5d, toX + 0.5d, openMaxZ + 1.5d, surfaceY)) {
                    openMaxZ++;
                }
                final double z0 = openMinZ + clearance;
                final double z1 = (openMaxZ + 1.0d) - clearance;
                final double az = z0 <= z1 ? z0 : (openMinZ + openMaxZ + 1.0d) * 0.5d;
                final double bz = z0 <= z1 ? z1 : az;
                return new FunnelSmoother.Portal(
                        sharedX, az, sharedX, bz,
                        next.y(), NavLinkType.WALK, next.id(),
                        prev.centerX(), prev.centerZ(),
                        next.centerX(), next.centerZ());
            }
        }

        // Case 2: Areas share a horizontal Z border (prev.maxZ + 1 == next.minZ or vice versa).
        final boolean shareSouth = prev.maxZ() + 1 == next.minZ();
        final boolean shareNorth = next.maxZ() + 1 == prev.minZ();
        if (shareSouth || shareNorth) {
            final int fromZ = shareSouth ? prev.maxZ() : prev.minZ();
            final int toZ = shareSouth ? next.minZ() : next.maxZ();
            final double sharedZ = shareSouth ? (prev.maxZ() + 1.0d) : prev.minZ();
            final int minX = Math.max(prev.minX(), next.minX());
            final int maxX = Math.min(prev.maxX(), next.maxX());
            if (minX <= maxX) {
                final int seedX = Mth.clamp((int) Math.floor(step.x()), minX, maxX);
                int openMinX = seedX;
                while (openMinX > minX && this.canCrossStraight(
                        openMinX - 0.5d, fromZ + 0.5d, openMinX - 0.5d, toZ + 0.5d, surfaceY)) {
                    openMinX--;
                }
                int openMaxX = seedX;
                while (openMaxX < maxX && this.canCrossStraight(
                        openMaxX + 1.5d, fromZ + 0.5d, openMaxX + 1.5d, toZ + 0.5d, surfaceY)) {
                    openMaxX++;
                }
                final double x0 = openMinX + clearance;
                final double x1 = (openMaxX + 1.0d) - clearance;
                final double ax = x0 <= x1 ? x0 : (openMinX + openMaxX + 1.0d) * 0.5d;
                final double bx = x0 <= x1 ? x1 : ax;
                return new FunnelSmoother.Portal(
                        ax, sharedZ, bx, sharedZ,
                        next.y(), NavLinkType.WALK, next.id(),
                        prev.centerX(), prev.centerZ(),
                        next.centerX(), next.centerZ());
            }
        }

        // Fallback: degenerate portal at the baked portal point.
        return new FunnelSmoother.Portal(
                step.x(), step.z(), step.x(), step.z(),
                next.y(), NavLinkType.WALK, next.id(),
                prev.centerX(), prev.centerZ(),
                next.centerX(), next.centerZ());
    }

    /**
     * Smoothly faces an open sightline, doorway portal, or planted C4 while holding a position
     * or waiting in PREPARE so bots never stand staring blankly into a wall.
     */
    private boolean recentlyWalked(float yaw) {
        return this.trail.behind(this.bot.getX(), this.bot.getY(), this.bot.getZ(), yaw);
    }

    private void aimAtOpenWatchAngle(
            final ArenaBotSnapshot arena,
            final NavMesh navMesh
    ) {
        if (this.tickCounter >= this.nextWatchSwitchTick) {
            this.nextWatchSwitchTick = this.tickCounter + 23 + this.random.nextInt(15);
            Float chosenYaw = null;

            // 0. If we have a recent enemy visual/audio clue, lock watch angle on it.
            final BotPosition knownEnemy = this.combat.lastKnownEnemyPos();
            if (knownEnemy != null && System.currentTimeMillis() - this.combat.targetLastSeenMs() <= 2500) {
                final double dx = knownEnemy.x() - this.bot.getX();
                final double dz = knownEnemy.z() - this.bot.getZ();
                if (dx * dx + dz * dz > 1.0d) {
                    chosenYaw = AimController.computeYaw(dx, dz);
                }
            }
            final BotPerception.SoundCue watchCue = this.perception.lastHeardCue();
            if (chosenYaw == null && watchCue != null
                    && (this.tickCounter - watchCue.tick()) <= 65) {
                final double dx = watchCue.pos().x() - this.bot.getX();
                final double dz = watchCue.pos().z() - this.bot.getZ();
                if (dx * dx + dz * dz > 1.0d) {
                    chosenYaw = AimController.computeYaw(dx, dz);
                }
            }

            this.trackingClue = chosenYaw != null;
            // Periodically check the objective without ignoring the approaches.
            if (chosenYaw == null && this.tickCounter / 30 % 3 == 0 && arena != null && arena.c4() != null
                    && arena.c4().state() == C4BotSnapshot.State.PLANTED
                    && arena.c4().position() != null) {
                final BotPosition c4 = arena.c4().position();
                final double dx = c4.x() - this.bot.getX();
                final double dz = c4.z() - this.bot.getZ();
                if (dx * dx + dz * dz > 1.0d) {
                    chosenYaw = AimController.computeYaw(dx, dz);
                }
            }

            this.watchPitch = 0;
            if (chosenYaw == null && navMesh != null && this.currentGoal != null
                    && this.tickCounter / 30 % 3 != 2) {
                var point = this.tactics.watchPoint(navMesh, this.currentGoal);
                if (point != null && horizontalDistSq(point.x(), point.z(), this.bot.getX(), this.bot.getZ()) < 2
                        && Math.abs(this.bot.getY() - point.y()) < 0.5) {
                    chosenYaw = point.yaw();
                    this.watchPitch = point.pitch();
                }
            }

            // 2. Pre-aim visible tactical spot clusters (1:1 equal weight per logical cluster).
            //    HARD/PROFESSIONAL map experts also know and actively clear RAT_SPOT and SNIPER_SPOT angles.
            if (chosenYaw == null && navMesh != null) {
                final ServerLevel level = this.bot.serverLevel();
                final Vec3 eye = this.bot.getEyePosition();
                final List<Float> candidateYaws = new java.util.ArrayList<>();
                final List<Double> candidateWeights = new java.util.ArrayList<>();
                this.collectVisibleFlagYawCandidates(level, eye, navMesh, "CHOKE_POINT",
                        1.0d, 16.0d, 36.0d * 36.0d, null, candidateYaws, candidateWeights);
                if (this.difficulty.isHighTier()) {
                    final double ratWeight = this.difficulty == BotDifficulty.GOD
                            ? 1.8d : (this.difficulty == BotDifficulty.PROFESSIONAL ? 1.4d : 0.9d);
                    final double sniperWeight = this.difficulty == BotDifficulty.GOD
                            ? 1.6d : (this.difficulty == BotDifficulty.PROFESSIONAL ? 1.2d : 0.8d);
                    this.collectVisibleFlagYawCandidates(level, eye, navMesh, "RAT_SPOT",
                            ratWeight, 9.0d, 32.0d * 32.0d, null, candidateYaws, candidateWeights);
                    this.collectVisibleFlagYawCandidates(level, eye, navMesh, "SNIPER_SPOT",
                            sniperWeight, 16.0d, 42.0d * 42.0d, null, candidateYaws, candidateWeights);
                    this.collectVisibleFlagYawCandidates(level, eye, navMesh, "POST_PLANT",
                            ratWeight, 9.0d, 32.0d * 32.0d, null, candidateYaws, candidateWeights);
                }
                if (!candidateYaws.isEmpty()) {
                    chosenYaw = this.pickWeightedYaw(candidateYaws, candidateWeights);
                } else if (this.difficulty.areaClearMemoryTicks() > 0L) {
                    chosenYaw = this.findUnclearAngleYaw(arena, navMesh, null);
                }
            }

            // 3. Otherwise pick the direction with the longest unobstructed sightline among
            //    connected NavArea portals and 8 compass directions.
            if (chosenYaw == null) {
                final ServerLevel level = this.bot.serverLevel();
                final Vec3 eye = this.bot.getEyePosition();
                final List<Float> candidateYaws = new java.util.ArrayList<>();
                if (navMesh != null) {
                    final org.cubedstrike.bot.nav.NavArea cur = navMesh.findNearestArea(
                            this.bot.getX(), this.bot.getY(), this.bot.getZ());
                    if (cur != null) {
                        for (final org.cubedstrike.bot.nav.NavConnection conn : cur.connections()) {
                            final double dx = conn.portalX() - this.bot.getX();
                            final double dz = conn.portalZ() - this.bot.getZ();
                            if (dx * dx + dz * dz > 1.0d) {
                                candidateYaws.add(AimController.computeYaw(dx, dz));
                            }
                        }
                    }
                }
                for (int i = 0; i < 8; i++) {
                    candidateYaws.add(i * 45.0f - 180.0f);
                }
                // Bias watch angle toward the enemy spawn hemisphere so defenders face incoming
                // lanes instead of randomly turning their back to look at their own spawn.
                BotPosition enemyOrigin = null;
                if (arena != null) {
                    final BotPlayerSnapshot selfSnap = findPlayer(arena, this.bot.getUUID());
                    if (selfSnap != null) {
                        final List<BotPosition> oppSpawns = "CT".equals(selfSnap.team())
                                ? arena.tSpawns() : arena.ctSpawns();
                        if (!oppSpawns.isEmpty()) {
                            enemyOrigin = BotTacticalDirector.computeMidPoint(oppSpawns);
                        }
                    }
                }
                final double enemyDirX;
                final double enemyDirZ;
                if (enemyOrigin != null) {
                    final double edx = enemyOrigin.x() - this.bot.getX();
                    final double edz = enemyOrigin.z() - this.bot.getZ();
                    final double elen = Math.sqrt(edx * edx + edz * edz);
                    enemyDirX = elen > 1.0d ? edx / elen : 0.0d;
                    enemyDirZ = elen > 1.0d ? edz / elen : 0.0d;
                } else {
                    enemyDirX = 0.0d;
                    enemyDirZ = 0.0d;
                }

                float bestYaw = this.bot.getYRot();
                double bestDistSq = -1.0d;
                for (final float yaw : candidateYaws) {
                    final double rad = Math.toRadians(yaw);
                    final double dirX = -Math.sin(rad);
                    final double dirZ = Math.cos(rad);
                    final Vec3 end = eye.add(dirX * 18.0d, 0.0d, dirZ * 18.0d);
                    final HitResult hit = level.clip(new ClipContext(
                            eye, end, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, this.bot));
                    final double d2 = hit.getLocation().distanceToSqr(eye);
                    final double forwardBias = (enemyDirX != 0.0d || enemyDirZ != 0.0d)
                            ? (1.0d + 0.35d * (dirX * enemyDirX + dirZ * enemyDirZ))
                            : 1.0d;
                    final double score = d2 * forwardBias * (recentlyWalked(yaw) ? 0.3 : 1) * (0.85d + this.random.nextDouble() * 0.3d);
                    if (score > bestDistSq) {
                        bestDistSq = score;
                        bestYaw = yaw;
                    }
                }
                chosenYaw = bestYaw;
            }
            this.watchYaw = chosenYaw;
        }

        this.aim.stepToward(
                this.watchYaw + (this.trackingClue ? 0 : (float) Math.sin(this.tickCounter * 0.13) * 10),
                this.watchPitch,
                this.difficulty.maxTurnSpeedDegPerSec() * 0.55f, 0.0f, null);
        this.bot.input().yaw = this.aim.yaw();
        this.bot.input().pitch = this.aim.pitch();
    }

    /**
     * Allows NORMAL+ bots to systematically clear uncleared NavAreas using shared team
     * visibility memory, while HARD/PROFESSIONAL/GOD bots also pre-aim RAT_SPOT / SNIPER_SPOT /
     * CHOKE_POINT clusters within a forward +/-65 degree cone while moving cleanly along their path.
     */
    private Float resolveExpertPreAimYaw(
            final ArenaBotSnapshot arena,
            final NavMesh navMesh,
            final float moveYaw
    ) {
        if (this.tickCounter >= this.nextPreAimScanTick) {
            this.nextPreAimScanTick = this.tickCounter + (this.difficulty == BotDifficulty.GOD ? 6 : 12);
            final ServerLevel level = this.bot.serverLevel();
            final Vec3 eye = this.bot.getEyePosition();
            final List<Float> yaws = new java.util.ArrayList<>();
            final List<Double> weights = new java.util.ArrayList<>();
            if (this.difficulty.isHighTier()) {
                final double ratW = this.difficulty == BotDifficulty.GOD
                        ? 1.8d : (this.difficulty == BotDifficulty.PROFESSIONAL ? 1.5d : 1.0d);
                final double sniperW = this.difficulty == BotDifficulty.GOD
                        ? 1.6d : (this.difficulty == BotDifficulty.PROFESSIONAL ? 1.2d : 0.8d);
                this.collectVisibleFlagYawCandidates(level, eye, navMesh, "RAT_SPOT",
                        ratW, 12.0d, 22.0d * 22.0d, moveYaw, yaws, weights);
                this.collectVisibleFlagYawCandidates(level, eye, navMesh, "SNIPER_SPOT",
                        sniperW, 16.0d, 28.0d * 28.0d, moveYaw, yaws, weights);
                this.collectVisibleFlagYawCandidates(level, eye, navMesh, "CHOKE_POINT",
                        0.75d, 16.0d, 22.0d * 22.0d, moveYaw, yaws, weights);
                this.collectVisibleFlagYawCandidates(level, eye, navMesh, "ENCOUNTER",
                        1.1d, 16.0d, 28.0d * 28.0d, moveYaw, yaws, weights);
            }
            // Add uncleared nearby angle/corner from shared team visibility memory.
            final Float unclearYaw = this.findUnclearAngleYaw(arena, navMesh, moveYaw);
            if (unclearYaw != null) {
                yaws.add(unclearYaw);
                weights.add(this.difficulty.isHighTier() ? 1.15d : 1.0d);
            }
            this.preAimYaw = yaws.isEmpty() ? null : this.pickWeightedYaw(yaws, weights);
        }
        if (this.preAimYaw != null && (Math.abs(Mth.wrapDegrees(this.preAimYaw - moveYaw)) > 75.0f)) {
            this.preAimYaw = null;
        }
        return this.preAimYaw;
    }

    private void collectVisibleFlagYawCandidates(
            final ServerLevel level,
            final Vec3 eye,
            final NavMesh navMesh,
            final String flag,
            final double weight,
            final double minDistSq,
            final double maxDistSq,
            final Float forwardConeYaw,
            final List<Float> outYaws,
            final List<Double> outWeights
    ) {
        for (final NavMesh.FlagCluster cluster : navMesh.findFlagClusters(flag)) {
            final double dx = cluster.centerX() - eye.x;
            final double dz = cluster.centerZ() - eye.z;
            final double d2 = dx * dx + dz * dz;
            if (d2 < minDistSq || d2 > maxDistSq) {
                continue;
            }
            final float yaw = AimController.computeYaw(dx, dz);
            if (forwardConeYaw != null && Math.abs(Mth.wrapDegrees(yaw - forwardConeYaw)) > 65.0f) {
                continue;
            }
            final Vec3 target = new Vec3(cluster.centerX(), cluster.centerY() + 1.3d, cluster.centerZ());
            if (this.hasLineOfSight(level, eye, target)) {
                outYaws.add(yaw);
                outWeights.add(recentlyWalked(yaw) ? weight * 0.25 : weight);
            }
        }
    }

    private float pickWeightedYaw(final List<Float> yaws, final List<Double> weights) {
        double total = 0.0d;
        for (final double w : weights) {
            total += w;
        }
        double roll = this.random.nextDouble() * total;
        for (int i = 0; i < yaws.size(); i++) {
            roll -= weights.get(i);
            if (roll <= 0.0d) {
                return yaws.get(i);
            }
        }
        return yaws.get(yaws.size() - 1);
    }

    /**
     * Gentle lateral separation when a living teammate is directly ahead within 1.5 blocks
     * in a narrow corridor or doorway so 5v5 bots smoothly flow past each other.
     */
    private float computeTeammateAvoidStrafe(
            final ArenaBotSnapshot arena,
            final double dx,
            final double dz
    ) {
        return BotNavigationMotor.computeTeammateAvoidStrafe(this.bot, arena, dx, dz);
    }

    private boolean canCrossStraight(
            final double fromX,
            final double fromZ,
            final double toX,
            final double toZ,
            final double surfaceY
    ) {
        return BotNavigationMotor.canCrossStraight(this.bot, fromX, fromZ, toX, toZ, surfaceY);
    }

    private void handleDynamicObstacleAhead(
            final double dx,
            final double dz,
            final BotInputState input
    ) {
        BotNavigationMotor.handleDynamicObstacleAhead(this.bot, dx, dz, input, this.strafeOffset);
    }

    private double[] computeCornerJumpBypassVector(
            final ServerLevel level,
            final double targetX,
            final double targetY,
            final double targetZ
    ) {
        return BotNavigationMotor.computeCornerJumpBypassVector(this.bot, level, targetX, targetY, targetZ);
    }

    private void applyWorldMoveInput(
            final double ux,
            final double uz,
            final BotInputState input,
            final float scale
    ) {
        BotNavigationMotor.applyWorldMoveInput(ux, uz, input, scale);
    }

    private double computeWallSlideSteering(final double ux, final double uz) {
        return BotNavigationMotor.computeWallSlideSteering(this.bot, ux, uz);
    }

    private boolean isSolidWallAt(
            final ServerLevel level,
            final double x,
            final double baseY,
            final double z
    ) {
        return BotNavigationMotor.isSolidWallAt(level, x, baseY, z);
    }

    private BotPosition pickSafeEscapeTarget(final NavMesh navMesh, final int fallbackAreaId) {
        if (navMesh == null) {
            return null;
        }
        final org.cubedstrike.bot.nav.NavArea nearest = navMesh.findNearestArea(
                this.bot.getX(), this.bot.getY(), this.bot.getZ());
        if (nearest != null) {
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(), nearest.centerX(), nearest.centerZ());
            if (d2 > 0.30d) {
                return new BotPosition(nearest.centerX(), nearest.y(), nearest.centerZ());
            }
            // Already near center of current area: pull toward an unobstructed WALK neighbor
            // other than the area we just got stuck trying to enter.
            for (final org.cubedstrike.bot.nav.NavConnection conn : nearest.connections()) {
                if (conn.type() != NavLinkType.WALK || conn.targetAreaId() == fallbackAreaId) {
                    continue;
                }
                final org.cubedstrike.bot.nav.NavArea neighbor = navMesh.area(conn.targetAreaId());
                if (neighbor != null && this.isWalkSegmentClear(
                        this.bot.getX(), this.bot.getY(), this.bot.getZ(),
                        neighbor.centerX(), neighbor.y(), neighbor.centerZ(), true)) {
                    return new BotPosition(neighbor.centerX(), neighbor.y(), neighbor.centerZ());
                }
            }
        }
        final org.cubedstrike.bot.nav.NavArea target = navMesh.area(fallbackAreaId);
        if (target != null) {
            return new BotPosition(target.centerX(), target.y(), target.centerZ());
        }
        return null;
    }

    private BotPlayerSnapshot findVisibleEnemy(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        return this.perception.findVisibleEnemy(
                this.bot, arena, self, smokes, nowMs, this.difficulty, this.combat.targetEnemyId());
    }

    private boolean hasLineOfSight(
            final ServerLevel level,
            final Vec3 from,
            final Vec3 to
    ) {
        return BotPerception.hasLineOfSight(this.bot, level, from, to);
    }

    private static boolean isOccludedBySmoke(
            final Vec3 from,
            final Vec3 to,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        return BotPerception.isOccludedBySmoke(from, to, smokes, nowMs);
    }

    private void tryReloadIfEmpty() {
        this.combat.tryReloadIfEmpty(this.bot, this.weapons);
    }

    private void equipBestWeapon() {
        this.combat.equipBestWeapon(this.bot, this.weapons);
    }

    private static boolean isAlreadySmoked(
            final List<ActiveSmokeSnapshot> smokes,
            final BotPosition pos,
            final long nowMs
    ) {
        return BotPerception.isAlreadySmoked(smokes, pos, nowMs);
    }

    private boolean isAlreadyOnFire(final BotPosition pos) {
        return this.perception.isAlreadyOnFire(this.bot, pos);
    }

    private void scanAuditoryCues(final ArenaBotSnapshot arena, final BotPlayerSnapshot self) {
        final BotPerception.SoundCue bestCue = this.perception.scanAuditoryCues(
                this.bot, this.weapons, arena, self, this.tickCounter, this.difficulty);
        if (bestCue == null) {
            return;
        }
        if (bestCue.kind() == BotPerception.SoundKind.PLANT_OR_DEFUSE) {
            clueExpiry = this.tickCounter + 55;
            this.combat.setLastKnownEnemyPos(bestCue.pos());
            this.releaseReservedSpot();
            reportTeamIntel(arena, self.team(), bestCue.pos(), self.uuid(), false);
        } else if (bestCue.kind() == BotPerception.SoundKind.RELOAD && this.difficulty.isHighTier()) {
            final ItemStack held = this.bot.getMainHandItem();
            final int ammo = this.weapons.isGun(held) ? this.weapons.currentMagazineAmmo(held) : 0;
            if (ammo > 0 && this.bot.getHealth() >= 10.0f) {
                clueExpiry = this.tickCounter + 55;
                this.combat.setLastKnownEnemyPos(bestCue.pos());
                this.releaseReservedSpot();
            }
        } else if (bestCue.kind() == BotPerception.SoundKind.GUNSHOT) {
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(), bestCue.pos().x(), bestCue.pos().z());
            if (d2 <= 22.0d * 22.0d && this.combat.lastKnownEnemyPos() == null) {
                clueExpiry = this.tickCounter + 55;
                this.combat.setLastKnownEnemyPos(bestCue.pos());
            }
            reportTeamIntel(arena, self.team(), bestCue.pos(), self.uuid(), false);
        } else if (bestCue.kind() == BotPerception.SoundKind.FOOTSTEP && this.combat.lastKnownEnemyPos() == null
                && !this.isHoldingStaticCampSpot(null)) {
            this.watchYaw = AimController.computeYaw(
                    bestCue.pos().x() - this.bot.getX(),
                    bestCue.pos().z() - this.bot.getZ());
        }
    }

    private boolean tryTurnAwayFromIncomingFlash(
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        return this.perception.tryTurnAwayFromIncomingFlash(
                this.bot, this.aim, this.weapons, smokes, nowMs, this.difficulty, this.random);
    }

    private BotPosition findIncomingHeThreat() {
        return this.perception.findIncomingHeThreat(this.bot, this.difficulty, this.random);
    }

    private void evacuateHeThreat(final BotPosition hePos, final NavMesh navMesh) {
        this.combat.evacuateHeThreat(
                this.bot, this.aim, this.perception, this.motor, this.difficulty, this.strafeOffset, hePos, navMesh);
    }

    /**
     * Marks NavAreas currently inside this bot's unobstructed forward vision cone as cleared
     * in shared team visibility memory so teammates coordinate angle clearing.
     */
    private void recordVisibleClearedAreas(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        this.perception.recordVisibleClearedAreas(
                this.bot, arena, self, navMesh, smokes, nowMs, this.tickCounter, this.difficulty);
    }

    /**
     * Picks the highest-priority uncleared NavArea (corner / pocket / unseen lane) within
     * line of sight so the bot systematically checks angles instead of walking blindly forward.
     */
    private Float findUnclearAngleYaw(
            final ArenaBotSnapshot arena,
            final NavMesh navMesh,
            final Float forwardConeYaw
    ) {
        final long staleTicks = this.difficulty.areaClearMemoryTicks();
        if (staleTicks <= 0L || arena == null || navMesh == null) {
            return null;
        }
        final BotPlayerSnapshot self = findPlayer(arena, this.bot.getUUID());
        if (self == null || "NONE".equals(self.team())) {
            return null;
        }
        final ServerLevel level = this.bot.serverLevel();
        final long gameTick = level.getGameTime();
        final Map<Integer, Long> clearedMap = TeamBlackboard.clearedAreas(arena.arenaName(), self.team());
        final Vec3 eye = this.bot.getEyePosition();
        final double maxDist = this.difficulty.isHighTier() ? 22.0d : 16.0d;
        final double maxDistSq = maxDist * maxDist;

        Float bestYaw = null;
        double bestPriority = -1.0d;
        int rayBudget = 12;

        for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
            if (rayBudget <= 0) {
                break;
            }
            if (area.flags().contains("AVOID") || Math.abs(area.y() - this.bot.getY()) > 3.0d) {
                continue;
            }
            final double dx = area.centerX() - eye.x;
            final double dz = area.centerZ() - eye.z;
            final double d2 = dx * dx + dz * dz;
            if (d2 < 16.0d || d2 > maxDistSq) {
                continue;
            }
            final float yaw = AimController.computeYaw(dx, dz);
            if (forwardConeYaw != null && !AimController.isWithinYawCone(forwardConeYaw, yaw, 70.0f)) {
                continue;
            }
            final Long lastCleared = clearedMap == null ? null : clearedMap.get(area.id());
            final long age = lastCleared == null ? staleTicks * 2L : (gameTick - lastCleared);
            if (age < staleTicks) {
                continue;
            }
            // Prefer corner/pocket areas (fewer connections) and closer unseen threats.
            final double cornerBonus = area.connections().size() <= 2 ? 1.45d : 1.0d;
            final double priority = (Math.min(age, staleTicks * 3L) / (double) staleTicks)
                    * cornerBonus * (recentlyWalked(yaw) ? 0.25 : 1) / Math.sqrt(d2);
            if (priority <= bestPriority) {
                continue;
            }
            rayBudget--;
            final Vec3 target = new Vec3(area.centerX(), area.y() + 1.3d, area.centerZ());
            if (this.hasLineOfSight(level, eye, target)) {
                bestPriority = priority;
                bestYaw = yaw;
            }
        }
        return bestYaw;
    }

    private boolean hasBlindedMobEffect() {
        return BotPerception.hasBlindedMobEffect(this.bot);
    }

    private List<ActiveSmokeSnapshot> collectActiveSmokes(
            final BotHostBridge bridge,
            final ArenaBotSnapshot arena,
            final long nowMs
    ) {
        return this.perception.collectActiveSmokes(this.bot, bridge, arena, this.tickCounter, nowMs);
    }

    private void refreshFireHazards() {
        this.perception.refreshFireHazards(this.bot, this.tickCounter, this.difficulty);
    }

    private boolean isPositionInFire(
            final double x,
            final double y,
            final double z,
            final double extraMargin
    ) {
        return this.perception.isPositionInFire(this.bot, x, y, z, extraMargin);
    }

    private boolean isUpcomingPathBlockedByFire() {
        if (this.perception.activeFireHazards().isEmpty() || this.currentPath.isEmpty()) {
            return false;
        }
        final int end = Math.min(this.currentPath.size(), this.pathIndex + 4);
        for (int i = this.pathIndex; i < end; i++) {
            final FunnelSmoother.SmoothWaypoint wp = this.currentPath.get(i);
            if (this.isPositionInFire(wp.x(), wp.y(), wp.z(), 0.0d)) {
                return true;
            }
        }
        return false;
    }

    private Map<Integer, Double> buildCombinedAreaPenalties(final NavMesh navMesh) {
        final List<BotPerception.FireHazard> fires = this.perception.activeFireHazards();
        if (this.localAreaPenalties.isEmpty() && fires.isEmpty()) {
            return null;
        }
        if (fires.isEmpty()) {
            return this.localAreaPenalties;
        }
        final Map<Integer, Double> combined = new HashMap<>(this.localAreaPenalties);
        for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
            for (final BotPerception.FireHazard fire : fires) {
                if (NavMeshPathfinder.areaIntersectsCircle(
                        area, fire.x(), fire.y(), fire.z(), fire.radius(), 2.6d)) {
                    combined.merge(area.id(), 280.0d, Double::sum);
                    break;
                }
            }
        }
        return combined;
    }

    private void evacuateFireHazard(final ArenaBotSnapshot arena, final NavMesh navMesh) {
        final BotPosition assigned = this.tactics.roundAssignedGoal();
        if (assigned != null
                && this.isPositionInFire(assigned.x(), assigned.y(), assigned.z(), 0.5d)) {
            this.tactics.releaseReservedSpot(this.bot);
            this.tactics.clearRoundAssignedGoal();
        }
        this.combat.evacuateFireHazard(
                this.bot, this.aim, this.perception, this.motor, this.difficulty, this.strafeOffset, navMesh,
                this.tickCounter);
    }

    private void clearCombatTarget() {
        this.combat.clearCombatTarget();
    }

    private static double resolvePlayerHeadY(
            final ServerLevel level,
            final BotPlayerSnapshot target
    ) {
        return BotPerception.resolvePlayerHeadY(level, target);
    }

    private static double resolvePlayerChestY(
            final ServerLevel level,
            final BotPlayerSnapshot target
    ) {
        return BotPerception.resolvePlayerChestY(level, target);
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
        BotPosition best = points.getFirst();
        double bestDistSq = Double.MAX_VALUE;
        for (final BotPosition p : points) {
            final double dx = p.x() - x;
            final double dy = p.y() - y;
            final double dz = p.z() - z;
            final double d = dx * dx + dy * dy + dz * dz;
            if (d < bestDistSq) {
                bestDistSq = d;
                best = p;
            }
        }
        return best;
    }

    private static double horizontalDistSq(
            final double x1, final double z1,
            final double x2, final double z2
    ) {
        final double dx = x1 - x2;
        final double dz = z1 - z2;
        return dx * dx + dz * dz;
    }
}
