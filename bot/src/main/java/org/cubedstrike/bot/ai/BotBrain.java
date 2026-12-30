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

    private static final long SESSION_TACTIC_SALT = System.nanoTime();
    private static final java.util.concurrent.ConcurrentHashMap<String, UUID> RESERVED_SPOTS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, TeamIntel> TEAM_INTEL =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, UUID> ACTIVE_DEFUSERS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<Integer, Long>>
            TEAM_CLEARED_AREAS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, Long>>
            TEAM_SPOT_THROWN_TICK = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, TradeCall> TEAM_TRADE_CALLS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> TEAM_INTEL_THROWN_MS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private record TradeCall(
            UUID allyId,
            BotPosition enemyPos,
            BotPosition allyPos,
            long timestampMs,
            boolean allyDied
    ) {
    }

    private enum SoundKind {
        FOOTSTEP,
        GRENADE,
        GUNSHOT,
        RELOAD,
        PLANT_OR_DEFUSE
    }

    private record SoundCue(BotPosition pos, SoundKind kind, int tick, UUID sourcePlayerId) {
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

    private record TeamIntel(BotPosition pos, long timestampMs, UUID reporterId, boolean teammateDied) {
    }

    private record FireHazard(double x, double y, double z, double radius) {
        boolean containsPoint(final double px, final double py, final double pz, final double extraMargin) {
            if (Math.abs(py - this.y) > 2.6d) {
                return false;
            }
            final double r = this.radius + extraMargin;
            final double dx = px - this.x;
            final double dz = pz - this.z;
            return dx * dx + dz * dz <= r * r;
        }
    }
    private CsBotPlayer bot;
    private final WeaponAdapter weapons;
    private final AimController aim;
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
    private float watchYaw;
    private int nextWatchSwitchTick;
    private Float preAimYaw;
    private int nextPreAimScanTick;
    private int tickCounter;
    private List<FunnelSmoother.SmoothWaypoint> currentPath = List.of();
    private int pathIndex;
    private BotPosition currentGoal;
    private BotPosition roundAssignedGoal;
    private BotPosition roundPlantSite;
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
    private final java.util.Set<String> visitedSpotKeys = new java.util.HashSet<>();
    private int lastContactTick = -1000;
    private boolean hadContactAtCurrentSpot;
    private long lastRotatedIntelMs;
    private long roundRouteSeed;
    private boolean retakeRoutePicked;
    private BotPosition retakeStagingPos;
    private int retakeStageArriveTick = -1;
    private boolean retakeStagingDone;
    private int patrolHoldUntilTick;
    private final Map<Integer, Double> localAreaPenalties = new HashMap<>();
    private final Map<Integer, Integer> ladderVisitTick = new HashMap<>();
    private int pathReplanCooldown;
    private int conservativeNavTicks;
    private int stuckEscapeTicks;
    private int consecutiveGoalStucks;
    private float stuckEscapeStrafe = 1.0f;
    private BotPosition stuckEscapeTarget;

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
    private int reloadCooldownTicks;
    private int emptyReloadAttempts;
    private boolean primaryDepleted;
    private boolean secondaryDepleted;
    private int doorInteractCooldownTicks;
    private BotPosition reloadCoverPos;
    private Boolean reloadCoverDecision;
    private Boolean ambushDisciplineDecision;
    private int activeThrowSlot = -1;
    private BotPosition throwTargetPos;
    private String throwIntent = "";
    private String throwItemName = "";
    private BotPosition throwPredictedLanding;
    private List<double[]> throwTrajectory = List.of();
    private ThrowDebugSnapshot lastReleasedThrowDebug;
    private int lastReleasedThrowExpireTick;
    private UUID trackedThrownEntityId;
    private final List<double[]> actualThrowTrail = new java.util.ArrayList<>();
    private int trackedThrownTicks;
    private float solvedThrowYaw;
    private float solvedThrowPitch;
    private int throwHoldTicks;
    private int throwReleaseUsingTicks = 17;
    private int throwCooldownTicks;
    private final java.util.Set<Integer> thrownSpotAreaIds = new java.util.HashSet<>();
    private final double strafeOffset;
    private List<FireHazard> activeFireHazards = List.of();
    private int lastFireScanTick = -100;
    private List<ActiveSmokeSnapshot> worldSmokeSnapshots = List.of();
    private int lastSmokeScanTick = -100;
    private SoundCue lastHeardCue;
    private int lastAudioScanTick = -100;
    private int lastAreaClearUpdateTick = -100;
    private final Map<UUID, double[]> lastObservedEnemyPos = new HashMap<>();
    private final Map<UUID, Integer> lastObservedEnemyAmmo = new HashMap<>();
    private final Map<UUID, Boolean> flashDodgeDecisions = new HashMap<>();
    private final Map<UUID, Boolean> heDodgeDecisions = new HashMap<>();
    public record BrainlinkWaypoint(BotPosition pos, int mustPassAreaId) {
    }

    private BotPosition tradeTargetPos;
    private int tradeSwingUntilTick;
    private long lastHandledTradeCallMs;
    private UUID followingBuddyId;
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
        this.clearCombatTarget();
        this.cancelActiveThrow();
        this.clearBrainlinkOrders();
        this.releaseReservedSpot();
        this.lastKnownEnemyPos = null;
        this.lastHeardCue = null;
        this.tradeTargetPos = null;
        this.tradeSwingUntilTick = 0;
        this.followingBuddyId = null;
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
        if (target == null || arena == null || self == null) {
            return "目标或竞技场快照无效。";
        }
        final String k = kindRaw == null ? "" : kindRaw.trim().toLowerCase(java.util.Locale.ROOT);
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

        int slot = this.findThrowableSlot(keyword);
        if (slot < 0) {
            final net.minecraft.world.item.Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .get(net.minecraft.resources.ResourceLocation.parse("lrtactical:throwable"));
            if (item == net.minecraft.world.item.Items.AIR) {
                return "服务端未注册 lrtactical:throwable，且 Bot 背包中无 " + keyword + "。";
            }
            slot = 6;
            for (int s = 3; s <= 6; s++) {
                if (this.bot.getInventory().getItem(s).isEmpty()) {
                    slot = s;
                    break;
                }
            }
            final ItemStack stack = new ItemStack(item, 1);
            final net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            tag.putString("ThrowableId", lrtId);
            stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                    net.minecraft.world.item.component.CustomData.of(tag));
            this.bot.getInventory().setItem(slot, stack);
        }

        this.cancelActiveThrow();
        this.bot.abortMining();
        this.bot.input().resetMovement();
        final boolean ok = this.tryBeginSolvedThrow(
                slot, target, "BRAINLINK:" + keyword.toUpperCase(java.util.Locale.ROOT), arena, self);
        if (!ok) {
            return "弹道解算器无法从当前位置投向目标点（可能距离过远或被完全遮挡）。";
        }
        return null;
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
        return this.reservedSpotKey;
    }

    public boolean isTradeSwinging() {
        return this.tradeTargetPos != null && this.tickCounter <= this.tradeSwingUntilTick;
    }

    public boolean isFollowingBuddy() {
        return this.followingBuddyId != null;
    }

    public AudioCueSnapshot recentAudioCueSnapshot() {
        if (this.lastHeardCue == null) {
            return null;
        }
        final int age = this.tickCounter - this.lastHeardCue.tick();
        if (age < 0 || age > 80) {
            return null;
        }
        return new AudioCueSnapshot(this.lastHeardCue.pos(), this.lastHeardCue.kind().name(), age);
    }

    public static Map<Integer, Long> teamClearedAreasSnapshot(final String arenaName, final String team) {
        if (arenaName == null || team == null) {
            return Map.of();
        }
        final java.util.concurrent.ConcurrentHashMap<Integer, Long> map =
                TEAM_CLEARED_AREAS.get(arenaName + "|" + team);
        return map == null || map.isEmpty() ? Map.of() : Map.copyOf(map);
    }

    public static TeamIntelSnapshot teamIntelSnapshot(final String arenaName, final String team) {
        if (arenaName == null || team == null) {
            return null;
        }
        final TeamIntel intel = TEAM_INTEL.get(arenaName + "|" + team);
        if (intel == null) {
            return null;
        }
        final long ageMs = Math.max(0L, System.currentTimeMillis() - intel.timestampMs());
        if (ageMs > 12_000L) {
            return null;
        }
        return new TeamIntelSnapshot(intel.pos(), ageMs, intel.teammateDied());
    }

    public ThrowDebugSnapshot throwDebugSnapshot() {
        if (this.activeThrowSlot >= 0 && this.throwTargetPos != null) {
            return new ThrowDebugSnapshot(
                    this.throwItemName,
                    this.throwIntent,
                    this.throwTargetPos,
                    this.throwPredictedLanding,
                    this.throwTrajectory,
                    List.of(),
                    this.throwHoldTicks,
                    this.bot.getTicksUsingItem(),
                    this.throwReleaseUsingTicks,
                    this.solvedThrowYaw,
                    this.solvedThrowPitch,
                    this.aim.isAligned(this.solvedThrowYaw, this.solvedThrowPitch, 0.5f),
                    false
            );
        }
        if (this.lastReleasedThrowDebug != null && this.tickCounter <= this.lastReleasedThrowExpireTick) {
            return this.lastReleasedThrowDebug;
        }
        return null;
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
                + " target=" + (this.targetEnemyId == null ? "none" : this.targetEnemyId.toString().substring(0, 8))
                + " stuck=" + this.bot.stuckTicks();
    }

    public void tick(
            final BotHostBridge bridge,
            final ArenaBotSnapshot arena,
            final NavMesh navMesh
    ) {
        this.tickCounter++;
        this.tickTrackedThrowProjectile();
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
                final BotPosition deathCallout = this.lastKnownEnemyPos != null
                        ? this.lastKnownEnemyPos
                        : (this.bot.lastHurtSourcePos() != null
                        ? new BotPosition(this.bot.lastHurtSourcePos().x,
                        this.bot.lastHurtSourcePos().y, this.bot.lastHurtSourcePos().z)
                        : self.position());
                reportTeamIntel(arena, self.team(), deathCallout, self.uuid(), true);
                reportTradeCall(arena, self.team(), self.uuid(), deathCallout, self.position(), true);
            }
            this.state = State.DEAD;
            this.releaseReservedSpot();
            ACTIVE_DEFUSERS.remove(arena.arenaName(), this.bot.getUUID());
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
                this.releaseReservedSpot();
                ACTIVE_DEFUSERS.remove(arena.arenaName(), this.bot.getUUID());
                this.visitedSpotKeys.clear();
                this.lastContactTick = -1000;
                this.hadContactAtCurrentSpot = false;
                this.lastRotatedIntelMs = 0L;
                this.c4EscapePos = null;
                this.c4SaveForTeammateDecision = null;
                this.c4SaveForNoTimeDecision = null;
                this.c4SaveForTBlastDecision = null;
                if (self != null && !"NONE".equals(self.team())) {
                    TEAM_INTEL.remove(arena.arenaName() + "|" + self.team());
                    TEAM_CLEARED_AREAS.remove(arena.arenaName() + "|" + self.team());
                    TEAM_SPOT_THROWN_TICK.remove(arena.arenaName() + "|" + self.team());
                    TEAM_TRADE_CALLS.remove(arena.arenaName() + "|" + self.team());
                    TEAM_INTEL_THROWN_MS.remove(arena.arenaName() + "|" + self.team());
                }
                this.lastHeardCue = null;
                this.lastObservedEnemyPos.clear();
                this.lastObservedEnemyAmmo.clear();
                this.flashDodgeDecisions.clear();
                this.heDodgeDecisions.clear();
                this.tradeTargetPos = null;
                this.tradeSwingUntilTick = 0;
                this.lastHandledTradeCallMs = 0L;
                this.followingBuddyId = null;
                this.prepareTicks = 0;
                this.liveTicks = 0;
                this.buyRetryCooldown = 0;
                this.roundAssignedGoal = null;
                this.roundPlantSite = null;
                this.plantAttemptTicks = 0;
                this.plantJitterTicks = 0;
                this.roundGuardPos = null;
                this.roundRouteSeed = this.random.nextLong();
                if (this.roundRouteSeed == 0L) {
                    this.roundRouteSeed = 1L;
                }
                this.retakeRoutePicked = false;
                this.retakeStagingPos = null;
                this.retakeStageArriveTick = -1;
                this.retakeStagingDone = false;
                this.patrolHoldUntilTick = 0;
                this.localAreaPenalties.clear();
                this.ladderVisitTick.clear();
                this.stuckEscapeTicks = 0;
                this.consecutiveGoalStucks = 0;
                this.stuckEscapeTarget = null;
                this.conservativeNavTicks = 0;
                this.preAimYaw = null;
                this.nextPreAimScanTick = 0;
                this.reloadCoverPos = null;
                this.cancelActiveThrow();
                this.lastReleasedThrowDebug = null;
                this.lastReleasedThrowExpireTick = 0;
                this.throwCooldownTicks = 40;
                this.thrownSpotAreaIds.clear();
                this.emptyReloadAttempts = 0;
                this.primaryDepleted = false;
                this.secondaryDepleted = false;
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
                    this.primaryDepleted = false;
                    this.secondaryDepleted = false;
                    this.emptyReloadAttempts = 0;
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
        if (this.throwCooldownTicks > 0) {
            this.throwCooldownTicks--;
        }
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
        this.scanAuditoryCues(arena, self);

        // Continue an in-progress grenade throw to completion so we never drop the pin mid-throw.
        if (this.activeThrowSlot >= 0) {
            if (this.tickActiveThrow(arena, self)) {
                return;
            }
        }

        // BrainLink debug override: ordered waypoint navigation (with optional must-pass areas)
        // takes priority over normal tactical decision-making.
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
                        return;
                    }
                }
                final BrainlinkWaypoint next = this.brainlinkWaypoints.peekFirst();
                if (next != null) {
                    this.navigateToward(next.pos(), navMesh, false, arena);
                    return;
                }
            }
            input.resetMovement();
            return;
        }

        // BrainLink stopwar mode: hold fire and suppress combat/utility aggression.
        if (this.brainlinkStopWar) {
            this.clearCombatTarget();
            this.weapons.setAiming(this.bot, false);
            this.state = State.IDLE;
            input.resetMovement();
            return;
        }

        // 1. Server-assisted perception with fairness filters (GOD scans every tick; others every 2 ticks or when hit).
        final int hurtAge = this.bot.tickCount - this.bot.lastHurtTick();
        final boolean recentlyHurt = hurtAge >= this.difficulty.hurtReactionTicks()
                && hurtAge <= this.difficulty.hurtTurnWindowTicks();
        if (recentlyHurt && this.bot.lastHurtSourcePos() != null && this.targetEnemyId == null) {
            final Vec3 hurtPos = this.bot.lastHurtSourcePos();
            this.lastKnownEnemyPos = new BotPosition(hurtPos.x, hurtPos.y, hurtPos.z);
            this.watchYaw = AimController.computeYaw(
                    hurtPos.x - this.bot.getX(),
                    hurtPos.z - this.bot.getZ());
        }
        BotPlayerSnapshot visibleEnemy = null;
        if (!flashed && (this.difficulty == BotDifficulty.GOD
                || this.tickCounter % 2 == 0
                || this.targetEnemyId != null
                || recentlyHurt)) {
            visibleEnemy = this.findVisibleEnemy(arena, self, activeSmokes, nowMs);
        }

        if (visibleEnemy != null) {
            final boolean newTarget = !visibleEnemy.uuid().equals(this.targetEnemyId);
            final boolean reacquiredAfterBreak = (this.tickCounter - this.targetLastSeenTick) > 6;
            if (newTarget || reacquiredAfterBreak) {
                this.targetEnemyId = visibleEnemy.uuid();
                this.targetFirstSeenMs = nowMs;
                this.targetFirstSeenTick = this.tickCounter;
                this.targetLightPenaltyTicks = this.computeTargetLightPenaltyTicks(visibleEnemy);
                if (newTarget) {
                    this.engageAimSwitchTick = 0;
                    this.fireCooldownTicks = 0;
                }
            }
            this.targetLastSeenMs = nowMs;
            this.targetLastSeenTick = this.tickCounter;
            this.lastKnownEnemyPos = visibleEnemy.position();
            this.lastContactTick = this.tickCounter;
            if (this.reservedSpotKey != null) {
                this.hadContactAtCurrentSpot = true;
            }
            reportTeamIntel(arena, self.team(), visibleEnemy.position(), self.uuid(), false);
            if (this.tickCounter % 10 == 0 || newTarget) {
                reportTradeCall(arena, self.team(), self.uuid(), visibleEnemy.position(), self.position(), false);
            }
        } else if (this.targetEnemyId != null && (nowMs - this.targetLastSeenMs) > 3_500L) {
            this.clearCombatTarget();
        }

        // 2. Combat engagement takes priority (unless CT must stick a last-second defuse).
        final boolean mustStickDefuse = "CT".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().remainingSeconds() <= 6
                && this.bot.isMiningBlock();

        // 1.5. Incoming flashbang turn-away: snap look away (+180 deg) right before detonation
        //      to avoid LRTactical's 85-degree blind cone (even mid-combat on higher tiers).
        if (!flashed && !mustStickDefuse && this.tryTurnAwayFromIncomingFlash(activeSmokes, nowMs)) {
            return;
        }

        if (visibleEnemy != null && !mustStickDefuse) {
            this.state = State.ENGAGE;
            this.bot.abortMining();
            this.bot.stopUsingMainHandItem();
            this.tickEngage(arena, self, visibleEnemy, navMesh, nowMs);
            return;
        }

        this.reloadCoverPos = null;
        this.reloadCoverDecision = null;
        this.weapons.setAiming(this.bot, false);

        // 3. Flashed behavior: back away / hold fire until flash wears off.
        if (flashed) {
            this.bot.abortMining();
            input.forwardImpulse = -0.5f;
            input.strafeImpulse = (float) this.strafeOffset;
            input.sprinting = false;
            input.jumping = false;
            return;
        }

        // 3.1. Incoming live HE grenade dodge: sprint away from imminent blast radius.
        if (!mustStickDefuse) {
            final BotPosition heThreat = this.findIncomingHeThreat();
            if (heThreat != null) {
                this.bot.abortMining();
                this.bot.stopUsingMainHandItem();
                this.state = State.NAVIGATE;
                this.evacuateHeThreat(heThreat, navMesh);
                return;
            }
        }

        // 3.2. Fire hazard emergency evacuation: never stand in an active molotov/fire pool
        // unless sticking a last-second C4 defuse.
        if (!mustStickDefuse && this.isPositionInFire(this.bot.getX(), this.bot.getY(), this.bot.getZ(), 0.25d)) {
            this.bot.abortMining();
            this.bot.stopUsingMainHandItem();
            this.state = State.NAVIGATE;
            this.evacuateFireHazard(arena, navMesh);
            return;
        }

        // 3.4. Smoke-spray contest on heard defuse: when a high-tier T hears a CT defusing
        //      inside smoke with no solid wall blocking the line of fire, spray blindly toward
        //      the C4 through the smoke instead of letting the CT stick a ninja defuse!
        if ("LIVE".equals(phase) && "T".equals(self.team())
                && this.difficulty.isHighTier()
                && this.trySmokeSprayDefuser(arena, self, activeSmokes, nowMs)) {
            return;
        }

        // 3.5. Tactical utility throw (flash/HE/molotov/smoke with friendly-flash safety & self-cover semantics).
        if ("LIVE".equals(phase) && !mustStickDefuse
                && this.tryStartTacticalThrow(bridge, arena, self, navMesh, nowMs)) {
            return;
        }

        // 4. Objective handling: T plant C4, CT defuse planted C4.
        if ("LIVE".equals(phase)) {
            if (this.tryObjective(arena, self, navMesh)) {
                return;
            }
        }

        // 5. Default navigation: hunt last known enemy, bomb site, or role-assigned position.
        this.state = State.NAVIGATE;
        this.bot.abortMining();
        this.bot.stopUsingMainHandItem();
        this.equipBestWeapon();
        this.tryReloadIfEmpty();

        final BotPosition desiredGoal = this.chooseNavigationGoal(arena, self, navMesh);
        if (desiredGoal != null) {
            final boolean stealthWalk = !this.isTradeSwinging() && this.shouldStealthDefault(arena, self);
            this.navigateToward(desiredGoal, navMesh, stealthWalk, arena);
        } else {
            input.resetMovement();
            this.aimAtOpenWatchAngle(arena, navMesh);
        }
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
        final double dx = enemy.x() - this.bot.getX();
        final double dz = enemy.z() - this.bot.getZ();
        final double dyFlat = Math.abs(enemy.y() - this.bot.getY());
        final double dist = Math.sqrt(dx * dx + dz * dz);

        final boolean bothGunsDepleted = this.primaryDepleted && this.secondaryDepleted;
        if (bothGunsDepleted) {
            // Strict melee condition: both primary & secondary are completely out of ammo AND
            // enemy is close / easily reachable (<= 9 blocks and same floor).
            final ItemStack knife = this.bot.getInventory().getItem(2);
            if (!knife.isEmpty() && dist <= 9.0d && dyFlat <= 2.0d) {
                if (this.bot.getInventory().selected != 2) {
                    this.bot.selectHotbarSlot(2);
                }
            } else {
                // Too far or unreachable for melee with both guns dry: fall back to cover.
                this.weapons.setAiming(this.bot, false);
                this.retreatToCoverWhileReloading(arena, enemy, navMesh);
                return;
            }
        } else {
            this.equipBestWeapon();
        }

        final BotInputState input = this.bot.input();
        final ItemStack held = this.bot.getMainHandItem();
        if (this.weapons.isGun(held)) {
            final int ammo = this.weapons.currentMagazineAmmo(held);
            if (ammo == 0 || this.weapons.isReloading(this.bot)) {
                this.weapons.setAiming(this.bot, false);
                this.tryReloadIfEmpty();
                this.retreatToCoverWhileReloading(arena, enemy, navMesh);
                return;
            }
            this.emptyReloadAttempts = 0;
        }
        this.reloadCoverPos = null;
        this.reloadCoverDecision = null;

        final boolean isGod = this.difficulty == BotDifficulty.GOD;
        final float effectiveHeadBias = isGod
                ? 1.0f
                : Mth.clamp(this.difficulty.headshotBias() + this.personality.headshotBiasDelta(), 0.05f, 0.95f);
        final float effectiveAimNoise = isGod
                ? 0.0f
                : this.difficulty.aimNoiseDegrees()
                * this.personality.aimNoiseMultiplier() * this.individualAimFactor;
        if (this.tickCounter >= this.engageAimSwitchTick) {
            this.engageAimHead = this.random.nextFloat() < effectiveHeadBias;
            this.engageAimSwitchTick = this.tickCounter + 12;
        }
        final ServerLevel engageLevel = this.bot.serverLevel();
        final double targetAimY = this.engageAimHead
                ? resolvePlayerHeadY(engageLevel, enemy)
                : resolvePlayerChestY(engageLevel, enemy);
        final double dy = targetAimY - this.bot.getEyeY();

        final float targetYaw = AimController.computeYaw(dx, dz);
        final float targetPitch = AimController.computePitch(dx, dy, dz);

        final int engageTicks = Math.max(0, this.tickCounter - this.targetFirstSeenTick);
        final int requiredReactionTicks = this.difficulty.reactionTicks() + this.targetLightPenaltyTicks;
        final int aimStartDelayTicks = isGod ? 0 : Math.max(1, requiredReactionTicks / 2);
        if (engageTicks >= aimStartDelayTicks) {
            this.aim.stepToward(
                    targetYaw,
                    targetPitch,
                    this.difficulty.maxTurnSpeedDegPerSec(),
                    effectiveAimNoise,
                    this.random
            );
        }
        input.yaw = this.aim.yaw();
        input.pitch = this.aim.pitch();

        // Friendly-fire safety: check if a living teammate is directly in our line of fire.
        // If so, hold fire and strafe sideways to clear the lane instead of shooting teammates.
        final float clearStrafeDir = this.teammateBlockingFireStrafe(
                arena, self, enemy.x(), targetAimY, enemy.z());
        final boolean teammateBlocking = clearStrafeDir != 0.0f;

        // Movement during combat driven by difficulty + personality archetype.
        // Bots patiently ambushing from a RAT_SPOT / SNIPER_SPOT stay crouched in position
        // instead of jump-peeking or charging out the instant they hear/spot an enemy.
        final boolean holdingCamp = this.isHoldingStaticCampSpot(navMesh);
        final long engageAgeMs = Math.max(0L, nowMs - this.targetFirstSeenMs);
        final boolean highDiff = this.difficulty.isHighTier();
        final boolean jumpPeekWindow = highDiff
                && !holdingCamp
                && this.personality != BotPersonality.SNIPER
                && dist >= 6.0d && dist <= 22.0d
                && engageAgeMs < 320L
                && this.bot.onGround();

        if (this.isPositionInFire(this.bot.getX(), this.bot.getY(), this.bot.getZ(), 0.2d)) {
            // Standing in an active molotov while fighting: keep shooting while strafing/backing out of fire.
            final double[] away = this.computeAwayFromFireVector();
            this.applyWorldMoveInput(away[0], away[1], input, 1.0f);
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = false;
        } else if (teammateBlocking) {
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = clearStrafeDir * 0.85f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = false;
        } else if (bothGunsDepleted && !this.weapons.isGun(held)) {
            // Closing in for melee when both guns are dry and target is within easy reach.
            input.forwardImpulse = 1.0f;
            input.strafeImpulse = 0.0f;
            input.sprinting = dist > 3.5d;
            input.sneaking = false;
            input.jumping = false;
        } else if (holdingCamp) {
            // Calm ambush hold from RAT_SPOT / SNIPER_SPOT: stay crouched and steady.
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = 0.0f;
            input.sprinting = false;
            input.sneaking = true;
            input.jumping = false;
        } else if (jumpPeekWindow && this.personality.aggression() >= 0.50f) {
            // High-difficulty jump-peek / wide-swing on initial contact, then settle into crouch-aim.
            input.forwardImpulse = 0.25f;
            input.strafeImpulse = this.strafeOffset >= 0.0d ? 0.95f : -0.95f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = true;
        } else if (this.personality == BotPersonality.BREACHER && dist > 6.5d) {
            // Breachers close distance aggressively while strafing.
            input.forwardImpulse = 0.85f;
            input.strafeImpulse = ((this.tickCounter / 10) % 2 == 0) ? 0.65f : -0.65f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = highDiff && (this.tickCounter % 28 == 0) && this.bot.onGround();
        } else if (highDiff && dist > 6.0d) {
            // High-difficulty crouch-aim (TaCZ sneak accuracy bonus) with periodic brief re-peek strafe.
            final boolean briefReposition = this.personality != BotPersonality.SNIPER
                    && (this.tickCounter % 32) < 5;
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = briefReposition
                    ? (((this.tickCounter / 32) % 2 == 0) ? 0.85f : -0.85f)
                    : 0.0f;
            input.sprinting = false;
            input.sneaking = !briefReposition;
            input.jumping = false;
        } else if ((this.difficulty.counterStrafe() || this.personality == BotPersonality.SNIPER)
                && dist > (this.personality.aggression() > 0.75f ? 8.0d : 4.5d)) {
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = 0.0f;
            input.sprinting = false;
            input.sneaking = dist > 22.0d || this.personality == BotPersonality.SNIPER;
            input.jumping = false;
        } else {
            input.forwardImpulse = dist > 12.0d ? 0.45f : (dist < 3.5d ? -0.4f : 0.0f);
            input.strafeImpulse = ((this.tickCounter / 12) % 2 == 0) ? 0.55f : -0.55f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = false;
        }

        final ItemStack heldCheck = this.bot.getMainHandItem();
        if (this.weapons.isGun(heldCheck)) {
            if (this.reloadCooldownTicks > 0) {
                this.reloadCooldownTicks--;
            }

            if (this.shouldUseAdsForGun(heldCheck, dist)) {
                this.weapons.setAiming(this.bot, true);
            } else {
                this.weapons.setAiming(this.bot, false);
            }

            final boolean reacted = (this.tickCounter - this.targetFirstSeenTick) >= requiredReactionTicks;
            final float distTol = dist < 6.0d ? 7.5f : (dist < 14.0d ? 4.5f : 3.0f);
            final float alignTol = isGod ? 2.5f : Math.max(distTol, effectiveAimNoise * 2.2f);
            if (!teammateBlocking && reacted && this.aim.isAligned(targetYaw, targetPitch, alignTol)) {
                if (this.fireCooldownTicks <= 0) {
                    this.weapons.shoot(this.bot, input.pitch, input.yaw);
                    this.fireCooldownTicks = this.difficulty.fireCooldownTicks();
                } else {
                    this.fireCooldownTicks--;
                }
            }
        } else if (!teammateBlocking && dist <= 3.2d && this.fireCooldownTicks <= 0) {
            // Vanilla melee fallback when TaCZ is not installed or bot holds melee.
            this.bot.swing(InteractionHand.MAIN_HAND);
            final net.minecraft.world.entity.Entity targetEntity =
                    this.bot.serverLevel().getEntity(enemy.uuid());
            if (targetEntity != null) {
                this.bot.attack(targetEntity);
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
    private boolean trySmokeSprayDefuser(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        if (this.lastHeardCue == null
                || this.lastHeardCue.kind() != SoundKind.PLANT_OR_DEFUSE
                || (this.tickCounter - this.lastHeardCue.tick()) > 35
                || arena.c4().state() != C4BotSnapshot.State.PLANTED
                || arena.c4().position() == null) {
            return false;
        }
        final ItemStack held = this.bot.getMainHandItem();
        if (!this.weapons.isGun(held) || this.weapons.currentMagazineAmmo(held) <= 0
                || this.weapons.isReloading(this.bot)) {
            return false;
        }
        final BotPosition c4Pos = arena.c4().position();
        final Vec3 eye = this.bot.getEyePosition();
        final Vec3 aimPoint = new Vec3(c4Pos.x(), c4Pos.y() + 0.95d, c4Pos.z());
        final double distSq = eye.distanceToSqr(aimPoint);
        if (distSq > 16.0d * 16.0d || distSq < 2.4d * 2.4d) {
            return false;
        }
        final ServerLevel level = this.bot.serverLevel();
        if (!isOccludedBySmoke(eye, aimPoint, smokes, nowMs) || !this.hasLineOfSight(level, eye, aimPoint)) {
            return false;
        }
        final double dx = aimPoint.x - eye.x;
        final double dy = aimPoint.y - eye.y;
        final double dz = aimPoint.z - eye.z;
        final float targetYaw = AimController.computeYaw(dx, dz);
        final float targetPitch = AimController.computePitch(dx, dy, dz);
        // Add realistic blind-through-smoke spread (3.5 deg) so it feels like a real spam, not wallhacks.
        this.aim.stepToward(targetYaw, targetPitch, this.difficulty.maxTurnSpeedDegPerSec(), 3.5f, this.random);
        final BotInputState input = this.bot.input();
        input.resetMovement();
        input.yaw = this.aim.yaw();
        input.pitch = this.aim.pitch();
        input.sneaking = true;
        this.state = State.ENGAGE;
        if (this.teammateBlockingFireStrafe(arena, self, aimPoint.x, aimPoint.y, aimPoint.z) == 0.0f
                && this.aim.isAligned(targetYaw, targetPitch, 8.0f)) {
            if (this.fireCooldownTicks <= 0) {
                this.weapons.shoot(this.bot, input.pitch, input.yaw);
                this.fireCooldownTicks = Math.max(3, this.difficulty.fireCooldownTicks() + 1);
            } else {
                this.fireCooldownTicks--;
            }
        }
        return true;
    }

    private boolean tryObjective(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh
    ) {
        final C4BotSnapshot c4 = arena.c4();

        // T when C4 is dropped on the ground: send the closest living T (or closest 2 if nearby)
        // to retrieve the bomb instead of leaving it behind.
        if ("T".equals(self.team())
                && c4.state() == C4BotSnapshot.State.DROPPED
                && c4.position() != null) {
            final BotPosition dropped = c4.position();
            if (this.isClosestTeammateTo(arena, self, dropped, 1)) {
                this.state = State.NAVIGATE;
                this.navigateToward(dropped, navMesh, false, arena);
                return true;
            }
        }

        // T carrying C4: move well inside this round's chosen BOMB_SITE and only stop to plant
        // once CubedStrike has switched slot 7 from quartz to GOLDEN_APPLE (authoritative inPlantZone).
        if ("T".equals(self.team())
                && c4.state() == C4BotSnapshot.State.CARRIED
                && this.bot.getUUID().equals(c4.carrierId())
                && !arena.c4PlantZones().isEmpty()) {
            if (this.roundPlantSite == null) {
                this.roundPlantSite = this.pickPlantTarget(arena, navMesh);
            }
            final BotPosition site = this.roundPlantSite;
            final boolean c4ReadyToPlant = this.bot.getInventory().getItem(7)
                    .is(net.minecraft.world.item.Items.GOLDEN_APPLE);
            final double distToTargetSq = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(), site.x(), site.z());

            // If a previous plant attempt failed (e.g. standing on a slab/edge where C4 obsidian
            // cannot be placed), jitter 1-2 blocks toward the true site center before retrying.
            if (this.plantJitterTicks > 0) {
                this.plantJitterTicks--;
                this.state = State.NAVIGATE;
                this.bot.stopUsingMainHandItem();
                this.applyWorldMoveInput(this.plantJitterDx, this.plantJitterDz, this.bot.input(), 0.9f);
                this.bot.input().sprinting = false;
                this.bot.input().sneaking = false;
                this.bot.input().jumping = false;
                return true;
            }

            if (c4ReadyToPlant && distToTargetSq <= 9.0d) {
                this.plantAttemptTicks++;
                // Golden apple C4 fuse takes ~32 ticks; >45 ticks still carrying C4 means the plant
                // was rejected at this exact foot block -> step aside slightly and retry.
                if (this.plantAttemptTicks > 45) {
                    this.plantAttemptTicks = 0;
                    this.bot.stopUsingMainHandItem();
                    final BotPosition trueCenter = nearestPoint(
                            arena.c4PlantZones(), this.bot.getX(), this.bot.getY(), this.bot.getZ());
                    double jx = trueCenter != null ? (trueCenter.x() - this.bot.getX()) : 0.0d;
                    double jz = trueCenter != null ? (trueCenter.z() - this.bot.getZ()) : 0.0d;
                    final double jlen = Math.sqrt(jx * jx + jz * jz);
                    final double baseAngle = jlen > 0.3d
                            ? Math.atan2(jz, jx)
                            : (this.random.nextDouble() * Math.PI * 2.0d);
                    final double angle = baseAngle + (this.random.nextDouble() - 0.5d) * 1.4d;
                    this.plantJitterDx = Math.cos(angle);
                    this.plantJitterDz = Math.sin(angle);
                    this.plantJitterTicks = 16;
                    return true;
                }
                this.state = State.PLANT_C4;
                this.bot.input().resetMovement();
                this.bot.selectHotbarSlot(7); // InventoryType.SPECIAL (C4)
                this.bot.useMainHandItem();
                return true;
            }
            this.plantAttemptTicks = 0;
            // If we reached the chosen point but slot 7 is still not GOLDEN_APPLE, pull straight
            // toward the nearest configured site center so we never stall on an inaccurate BOMB_SITE rim.
            final BotPosition navGoal = (!c4ReadyToPlant && distToTargetSq <= 2.5d * 2.5d)
                    ? nearestPoint(arena.c4PlantZones(), this.bot.getX(), this.bot.getY(), this.bot.getZ())
                    : site;
            this.state = State.NAVIGATE;
            this.navigateToward(navGoal, navMesh, false, arena);
            return true;
        }

        // T when C4 is planted and about to explode: save equipment outside lethal blast range (16m)
        // based on difficulty probability.
        if ("T".equals(self.team())
                && c4.state() == C4BotSnapshot.State.PLANTED
                && c4.position() != null
                && c4.remainingSeconds() <= 11) {
            if (this.c4SaveForTBlastDecision == null) {
                final double saveProb = switch (this.difficulty) {
                    case SIMPLE -> 0.30d;
                    case NORMAL -> 0.65d;
                    case HARD -> 0.85d;
                    case PROFESSIONAL -> 0.95d;
                    case GOD -> 1.00d;
                };
                this.c4SaveForTBlastDecision = this.random.nextDouble() < saveProb;
            }
            if (Boolean.TRUE.equals(this.c4SaveForTBlastDecision)) {
                return this.executeC4SaveRetreat(arena, c4.position(), navMesh);
            }
        }

        // CT when C4 is planted: decide whether to defuse or save equipment outside lethal C4 blast range.
        if ("CT".equals(self.team())
                && c4.state() == C4BotSnapshot.State.PLANTED
                && c4.position() != null) {
            final BotPosition c4Pos = c4.position();
            final double dx = c4Pos.x() - this.bot.getX();
            final double dy = c4Pos.y() - this.bot.getY();
            final double dz = c4Pos.z() - this.bot.getZ();
            final double distSq = dx * dx + dy * dy + dz * dz;
            final double dist = Math.sqrt(distSq);

            // Check if another living CT teammate is already actively defusing and all Ts are dead.
            final UUID activeDefuserId = ACTIVE_DEFUSERS.get(arena.arenaName());
            boolean anotherTeammateDefusing = false;
            if (activeDefuserId != null && !activeDefuserId.equals(self.uuid())) {
                final BotPlayerSnapshot defuserSnap = findPlayer(arena, activeDefuserId);
                if (defuserSnap != null && defuserSnap.alive() && !defuserSnap.spectator()
                        && "CT".equals(defuserSnap.team())) {
                    anotherTeammateDefusing = true;
                } else {
                    ACTIVE_DEFUSERS.remove(arena.arenaName(), activeDefuserId);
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
                    final double prob = switch (this.difficulty) {
                        case SIMPLE -> 0.20d;
                        case NORMAL -> 0.55d;
                        case HARD -> 0.80d;
                        case PROFESSIONAL -> 0.95d;
                        case GOD -> 1.00d;
                    };
                    this.c4SaveForTeammateDecision = this.random.nextDouble() < prob;
                }
                if (Boolean.TRUE.equals(this.c4SaveForTeammateDecision)) {
                    ACTIVE_DEFUSERS.remove(arena.arenaName(), this.bot.getUUID());
                    this.bot.abortMining();
                    return this.executeC4SaveRetreat(arena, c4Pos, navMesh);
                }
            }

            // Save case 2: remaining C4 time - (travel time + remaining defuse time) < 0 -> impossible to defuse, save!
            final double totalDefuseSec = this.estimateDefuseSeconds(c4Pos);
            final double remainingDefuseSec = this.bot.isMiningBlock()
                    ? totalDefuseSec * Math.max(0.0d, 1.0d - this.bot.miningProgress())
                    : totalDefuseSec;
            final double travelSec = dist <= 3.2d ? 0.0d : (dist - 2.8d) / 4.8d;
            final boolean noTimeToDefuse = (c4.remainingSeconds() - (travelSec + remainingDefuseSec)) < 0.0d;
            if (noTimeToDefuse && !anotherTeammateDefusing) {
                if (this.c4SaveForNoTimeDecision == null) {
                    final double prob = switch (this.difficulty) {
                        case SIMPLE -> 0.25d;
                        case NORMAL -> 0.60d;
                        case HARD -> 0.85d;
                        case PROFESSIONAL -> 0.95d;
                        case GOD -> 1.00d;
                    };
                    this.c4SaveForNoTimeDecision = this.random.nextDouble() < prob;
                }
                if (Boolean.TRUE.equals(this.c4SaveForNoTimeDecision)) {
                    ACTIVE_DEFUSERS.remove(arena.arenaName(), this.bot.getUUID());
                    this.bot.abortMining();
                    return this.executeC4SaveRetreat(arena, c4Pos, navMesh);
                }
            }

            if (!this.retakeRoutePicked) {
                this.retakeRoutePicked = true;
                // Pick a fresh macro-sector retake route (e.g. B-doors vs B-tunnels vs Mid).
                this.roundRouteSeed = this.random.nextLong();
                if (this.roundRouteSeed == 0L) {
                    this.roundRouteSeed = 1L;
                }
                this.currentPath = List.of();
            }
            if (distSq <= 10.5d) {
                this.state = State.DEFUSE_C4;
                ACTIVE_DEFUSERS.put(arena.arenaName(), this.bot.getUUID());
                this.bot.input().resetMovement();
                this.bot.selectHotbarSlot(7); // InventoryType.SPECIAL (defuser)
                final float yaw = AimController.computeYaw(dx, dz);
                final float pitch = AimController.computePitch(dx, (c4Pos.y() + 0.5d) - this.bot.getEyeY(), dz);
                this.aim.stepToward(yaw, pitch, this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
                this.bot.input().yaw = this.aim.yaw();
                this.bot.input().pitch = this.aim.pitch();
                this.bot.tickMineBlock(BlockPos.containing(c4Pos.x(), c4Pos.y(), c4Pos.z()));
                return true;
            }
            ACTIVE_DEFUSERS.remove(arena.arenaName(), this.bot.getUUID());
            this.bot.abortMining();

            // Coordinated CT retake staging at authored RETAKE_ENTRY spots when >= 2 CTs are alive
            // and C4 still has plenty of time (>= 18s), preventing staggered 1vX feeding.
            if (!this.retakeStagingDone && navMesh != null && c4.remainingSeconds() >= 18 && dist > 10.0d) {
                int aliveCts = 0;
                boolean mateNearSite = false;
                for (final BotPlayerSnapshot p : arena.players()) {
                    if ("CT".equals(p.team()) && p.alive() && !p.spectator()) {
                        aliveCts++;
                        if (!p.uuid().equals(self.uuid())
                                && horizontalDistSq(p.x(), p.z(), c4Pos.x(), c4Pos.z()) <= 14.0d * 14.0d) {
                            mateNearSite = true;
                        }
                    }
                }
                if (aliveCts >= 2 && !mateNearSite) {
                    if (this.retakeStagingPos == null) {
                        this.retakeStagingPos = this.pickRetakeEntrySpot(c4Pos, navMesh);
                    }
                    if (this.retakeStagingPos != null) {
                        final double dStageSq = horizontalDistSq(
                                this.bot.getX(), this.bot.getZ(),
                                this.retakeStagingPos.x(), this.retakeStagingPos.z());
                        if (dStageSq > 2.25d * 2.25d) {
                            this.state = State.NAVIGATE;
                            this.navigateToward(this.retakeStagingPos, navMesh, false, arena);
                            return true;
                        }
                        if (this.retakeStageArriveTick < 0) {
                            this.retakeStageArriveTick = this.tickCounter;
                        }
                        boolean mateAtStage = false;
                        for (final BotPlayerSnapshot p : arena.players()) {
                            if ("CT".equals(p.team()) && p.alive() && !p.spectator()
                                    && !p.uuid().equals(self.uuid())
                                    && horizontalDistSq(p.x(), p.z(),
                                            this.retakeStagingPos.x(), this.retakeStagingPos.z()) <= 7.5d * 7.5d) {
                                mateAtStage = true;
                                break;
                            }
                        }
                        final boolean waitedEnough = (this.tickCounter - this.retakeStageArriveTick) >= 80;
                        final boolean hurtRecently = (this.bot.tickCount - this.bot.lastHurtTick()) <= 20;
                        if (mateAtStage || waitedEnough || hurtRecently) {
                            this.retakeStagingDone = true;
                        } else {
                            this.state = State.NAVIGATE;
                            this.bot.input().resetMovement();
                            this.aimAtOpenWatchAngle(arena, navMesh);
                            return true;
                        }
                    } else {
                        this.retakeStagingDone = true;
                    }
                } else {
                    this.retakeStagingDone = true;
                }
            }

            this.state = State.NAVIGATE;
            // Only LURKER/SUPPORT quietly walk in when approaching planted C4 with plenty of time.
            final boolean stealthApproach = c4.remainingSeconds() > 22
                    && distSq > 36.0d && distSq < 196.0d
                    && (this.personality == BotPersonality.LURKER
                    || this.personality == BotPersonality.SUPPORT);
            this.navigateToward(c4Pos, navMesh, stealthApproach, arena);
            return true;
        }

        ACTIVE_DEFUSERS.remove(arena.arenaName(), this.bot.getUUID());
        return false;
    }

    /**
     * Estimates how many seconds this bot needs to mine the planted C4 obsidian using its
     * slot-7 defuser (advanced Efficiency II diamond pickaxe ~4.8s vs basic ~9.4s).
     */
    private double estimateDefuseSeconds(final BotPosition c4Pos) {
        final ItemStack defuser = this.bot.getInventory().getItem(7);
        if (!defuser.isEmpty() && (defuser.isEnchanted() || defuser.getHoverName().getString().contains("高级"))) {
            return 5.0d;
        }
        return 9.5d;
    }

    /**
     * Retreats beyond C4's full damage falloff radius (default 32m; target >= 35.5m safe zone,
     * stopping once >= 34.5m away) so saving bots reliably survive the explosion.
     */
    private boolean executeC4SaveRetreat(
            final ArenaBotSnapshot arena,
            final BotPosition c4Pos,
            final NavMesh navMesh
    ) {
        final double curDistSq = horizontalDistSq(
                this.bot.getX(), this.bot.getZ(), c4Pos.x(), c4Pos.z());
        if (curDistSq >= 34.5d * 34.5d) {
            this.state = State.NAVIGATE;
            this.bot.input().resetMovement();
            this.aimAtOpenWatchAngle(arena, navMesh);
            return true;
        }
        if (this.c4EscapePos == null) {
            this.c4EscapePos = this.pickC4EscapePosition(c4Pos, navMesh);
        }
        this.state = State.NAVIGATE;
        if (this.c4EscapePos != null) {
            this.navigateToward(this.c4EscapePos, navMesh, false, arena);
        } else {
            // Fallback without NavMesh: sprint straight away from C4.
            final double fx = this.bot.getX() - c4Pos.x();
            final double fz = this.bot.getZ() - c4Pos.z();
            final double flen = Math.sqrt(fx * fx + fz * fz);
            final double ux = flen > 0.01d ? fx / flen : 1.0d;
            final double uz = flen > 0.01d ? fz / flen : 0.0d;
            final float yaw = AimController.computeYaw(ux, uz);
            this.aim.stepToward(yaw, 0.0f, this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
            this.bot.input().yaw = this.aim.yaw();
            this.bot.input().pitch = 0.0f;
            this.applyWorldMoveInput(ux, uz, this.bot.input(), 1.0f);
            this.bot.input().sprinting = true;
            this.bot.input().sneaking = false;
        }
        return true;
    }

    private BotPosition pickRetakeEntrySpot(final BotPosition c4Pos, final NavMesh navMesh) {
        if (navMesh == null || navMesh.areaCount() == 0) {
            return null;
        }
        BotPosition best = null;
        double bestScore = Double.MAX_VALUE;
        for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areasWithFlag("RETAKE_ENTRY")) {
            if (area.flags().contains("AVOID")) {
                continue;
            }
            final double c4DistSq = horizontalDistSq(area.centerX(), area.centerZ(), c4Pos.x(), c4Pos.z());
            if (c4DistSq < 64.0d || c4DistSq > 784.0d) { // 8m .. 28m from planted C4
                continue;
            }
            final double myDistSq = horizontalDistSq(area.centerX(), area.centerZ(), this.bot.getX(), this.bot.getZ());
            final double score = myDistSq + c4DistSq * 0.25d;
            if (score < bestScore) {
                bestScore = score;
                best = new BotPosition(area.centerX(), area.y(), area.centerZ());
            }
        }
        return best;
    }

    private BotPosition pickC4EscapePosition(final BotPosition c4Pos, final NavMesh navMesh) {
        if (navMesh == null || navMesh.areaCount() == 0) {
            return null;
        }
        BotPosition bestSafe = null;
        double bestSafeMyDistSq = Double.MAX_VALUE;
        BotPosition farthestAny = null;
        double farthestC4DistSq = -1.0d;

        for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
            if (area.flags().contains("AVOID")) {
                continue;
            }
            final double c4DistSq = horizontalDistSq(
                    area.centerX(), area.centerZ(), c4Pos.x(), c4Pos.z());
            if (c4DistSq > farthestC4DistSq) {
                farthestC4DistSq = c4DistSq;
                farthestAny = new BotPosition(area.centerX(), area.y(), area.centerZ());
            }
            // Prefer the closest area to the bot that is safely >= 35.5 blocks from C4
            // (strictly outside default c4DamageFalloffRange = 32m, where 31m still deals lethal damage).
            if (c4DistSq >= 35.5d * 35.5d) {
                final double myDistSq = horizontalDistSq(
                        area.centerX(), area.centerZ(), this.bot.getX(), this.bot.getZ());
                if (myDistSq < bestSafeMyDistSq) {
                    bestSafeMyDistSq = myDistSq;
                    bestSafe = new BotPosition(area.centerX(), area.y(), area.centerZ());
                }
            }
        }
        return bestSafe != null ? bestSafe : farthestAny;
    }

    private BotPosition chooseNavigationGoal(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh
    ) {
        this.followingBuddyId = null;

        // 0. Active or newly triggered Trade-Kill Swing: immediately swing out to trade a nearby
        //    teammate who just engaged or died within 15m.
        final BotPosition tradeGoal = this.resolveTradeSwingGoal(arena, self);
        if (tradeGoal != null) {
            return tradeGoal;
        }

        final boolean holdingCampSpot = this.reservedSpotKey != null
                && (this.reservedSpotKey.contains("|SNIPER_SPOT|")
                || this.reservedSpotKey.contains("|RAT_SPOT|"));
        // Calm ambush discipline scaled by difficulty: higher-difficulty bots holding a
        // RAT_SPOT/SNIPER_SPOT stay crouched and hold the angle instead of impulsively chasing footsteps.
        if (this.lastKnownEnemyPos != null) {
            if (holdingCampSpot && this.roundAssignedGoal != null
                    && horizontalDistSq(this.bot.getX(), this.bot.getZ(),
                    this.roundAssignedGoal.x(), this.roundAssignedGoal.z()) < 4.0d) {
                if (this.ambushDisciplineDecision == null) {
                    this.ambushDisciplineDecision =
                            this.random.nextDouble() < this.difficulty.ambushDisciplineChance();
                }
                if (Boolean.TRUE.equals(this.ambushDisciplineDecision)) {
                    return this.roundAssignedGoal;
                }
            }
            return this.lastKnownEnemyPos;
        }
        this.ambushDisciplineDecision = null;
        // T after C4 is planted: prefer authored POST_PLANT spots within 28m of C4;
        // fall back to a nearby guard spot 4-8 blocks away from the C4 obsidian.
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().position() != null) {
            if (this.roundGuardPos == null) {
                BotPosition postPlant = null;
                if (navMesh != null) {
                    final BotPosition candidate = this.pickTaggedAreaPoint(
                            arena, self, navMesh, "POST_PLANT", arena.c4().position(), true);
                    if (candidate != null
                            && horizontalDistSq(candidate.x(), candidate.z(),
                                    arena.c4().position().x(), arena.c4().position().z()) <= 28.0d * 28.0d) {
                        postPlant = candidate;
                    }
                }
                this.roundGuardPos = postPlant != null
                        ? postPlant
                        : this.pickGuardPositionAround(arena.c4().position(), navMesh);
            }
            return this.roundGuardPos;
        }
        // Difficulty-scaled team-callout rotation for ALL CT defenders (and camp-spot bots):
        // when a teammate spots enemies or dies across the map and our angle has been quiet,
        // higher-difficulty bots rotate promptly to reinforce instead of waiting for C4 plant.
        final int ticksSinceContact = this.tickCounter - this.lastContactTick;
        if ("CT".equals(self.team()) || holdingCampSpot) {
            final int quietThresholdTicks = switch (this.difficulty) {
                case SIMPLE -> 220;
                case NORMAL -> 140;
                case HARD -> 100;
                case PROFESSIONAL -> 70;
                case GOD -> 40;
            };
            if (ticksSinceContact >= quietThresholdTicks) {
                final TeamIntel intel = TEAM_INTEL.get(arena.arenaName() + "|" + self.team());
                if (intel != null
                        && intel.timestampMs() != this.lastRotatedIntelMs
                        && !intel.reporterId().equals(self.uuid())
                        && (System.currentTimeMillis() - intel.timestampMs()) <= 12_000L
                        && horizontalDistSq(this.bot.getX(), this.bot.getZ(),
                        intel.pos().x(), intel.pos().z()) > 14.0d * 14.0d) {
                    // Only the closest 1-2 idle teammates respond to a callout so the opposite
                    // bombsite is never completely abandoned on a single pick or fake.
                    final int maxResponders = intel.teammateDied() ? 2 : 1;
                    this.lastRotatedIntelMs = intel.timestampMs();
                    if (this.isClosestTeammateTo(arena, self, intel.pos(), maxResponders)) {
                        final double rotateChance = switch (this.difficulty) {
                            case SIMPLE -> intel.teammateDied() ? 0.25d : 0.15d;
                            case NORMAL -> intel.teammateDied() ? 0.55d : 0.35d;
                            case HARD -> intel.teammateDied() ? 0.75d : 0.55d;
                            case PROFESSIONAL -> intel.teammateDied() ? 0.85d : 0.70d;
                            case GOD -> intel.teammateDied() ? 0.95d : 0.85d;
                        };
                        if (this.random.nextDouble() < rotateChance) {
                            if (this.reservedSpotKey != null) {
                                this.visitedSpotKeys.add(this.reservedSpotKey);
                            }
                            this.releaseReservedSpot();
                            this.patrolHoldUntilTick = 0;
                            // Hold an outer support angle around the callout instead of blindly rushing the body.
                            final double radius = this.personality == BotPersonality.SNIPER ? 11.0d : 7.5d;
                            this.roundAssignedGoal = this.jitterTarget(intel.pos(), radius, navMesh);
                            return this.roundAssignedGoal;
                        }
                    }
                }
            }
        }

        // Additional proactive initiative for static camp/sniper spots (SNIPER_SPOT / RAT_SPOT):
        if (holdingCampSpot) {
            // 1. Relocate after firing/contact at this spot once the enemy breaks LOS for 3s.
            if (this.hadContactAtCurrentSpot && ticksSinceContact >= 60) {
                this.hadContactAtCurrentSpot = false;
                if (this.random.nextDouble() < 0.65d) {
                    this.visitedSpotKeys.add(this.reservedSpotKey);
                    this.releaseReservedSpot();
                    this.roundAssignedGoal = null;
                    this.patrolHoldUntilTick = 0;
                }
            }
            // 2. T-side snipers/lurkers abandon early-pick spots after 18s if C4 isn't planted yet.
            if ("T".equals(self.team())
                    && this.liveTicks > 360
                    && arena.c4().state() != C4BotSnapshot.State.PLANTED
                    && ticksSinceContact >= 80) {
                this.visitedSpotKeys.add(this.reservedSpotKey);
                this.releaseReservedSpot();
                this.roundAssignedGoal = null;
                this.patrolHoldUntilTick = 0;
            }
        }

        // Hold current site/spot for a randomized duration before rotating to another angle/site.
        if (this.roundAssignedGoal != null
                && horizontalDistSq(this.bot.getX(), this.bot.getZ(),
                this.roundAssignedGoal.x(), this.roundAssignedGoal.z()) < 6.25d) {
            if (this.patrolHoldUntilTick == 0) {
                if (holdingCampSpot) {
                    // Shorter, snappier dry-hold window (7-12s) for sniper/rat spots so bots
                    // stay proactive when nobody peeks their angle.
                    this.patrolHoldUntilTick = this.tickCounter + 140 + this.random.nextInt(100);
                } else {
                    final int baseHold = 150 + this.random.nextInt(170);
                    this.patrolHoldUntilTick = this.tickCounter
                            + (int) Math.round(baseHold * this.personality.holdTimeMultiplier());
                }
            }
            if (this.tickCounter >= this.patrolHoldUntilTick) {
                if (this.reservedSpotKey != null) {
                    this.visitedSpotKeys.add(this.reservedSpotKey);
                }
                this.releaseReservedSpot();
                this.roundAssignedGoal = null;
                this.patrolHoldUntilTick = 0;
            }
        }
        if (this.roundAssignedGoal == null) {
            this.roundAssignedGoal = this.pickRoleGoal(arena, self, navMesh);
        }
        // Buddy Follow: RIFLER/SUPPORT trail 3.5..5.5m behind an advancing point teammate
        // heading toward the same sector so they stay in instant Trade-Kill range.
        if (this.roundAssignedGoal != null && !holdingCampSpot) {
            final BotPosition buddyPos = this.pickBuddyFollowPosition(arena, self, this.roundAssignedGoal, navMesh);
            if (buddyPos != null) {
                return buddyPos;
            }
        }
        return this.roundAssignedGoal;
    }

    private BotPosition resolveTradeSwingGoal(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        if (this.tradeTargetPos != null && this.tickCounter <= this.tradeSwingUntilTick) {
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(),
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

        final double tradeChance = this.difficulty.tradeChance();
        if (tradeChance <= 0.0d || arena == null || self == null || "NONE".equals(self.team())) {
            return null;
        }
        // C4 carrier prioritizes planting unless no teammates are alive.
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.CARRIED
                && self.uuid().equals(arena.c4().carrierId())) {
            return null;
        }
        final TradeCall call = TEAM_TRADE_CALLS.get(arena.arenaName() + "|" + self.team());
        if (call == null || call.allyId().equals(self.uuid())
                || call.timestampMs() == this.lastHandledTradeCallMs) {
            return null;
        }
        final long ageMs = System.currentTimeMillis() - call.timestampMs();
        if (ageMs > 3_500L) {
            return null;
        }
        final double distToAllySq = horizontalDistSq(
                this.bot.getX(), this.bot.getZ(), call.allyPos().x(), call.allyPos().z());
        if (distToAllySq > 15.0d * 15.0d || Math.abs(call.allyPos().y() - this.bot.getY()) > 3.5d) {
            return null;
        }
        final ItemStack held = this.bot.getMainHandItem();
        final int ammo = this.weapons.isGun(held) ? this.weapons.currentMagazineAmmo(held) : 0;
        if (ammo <= 0 || this.bot.getHealth() < 8.0f) {
            return null;
        }
        this.lastHandledTradeCallMs = call.timestampMs();
        // Teammate death is the strongest trade trigger; live firefight uses slightly lower probability.
        final double effectiveChance = call.allyDied() ? tradeChance : tradeChance * 0.70d;
        if (this.random.nextDouble() >= effectiveChance) {
            return null;
        }
        this.releaseReservedSpot();
        this.tradeTargetPos = call.enemyPos();
        this.tradeSwingUntilTick = this.tickCounter + 70; // 3.5s aggressive trade swing window
        this.currentPath = List.of();
        return this.tradeTargetPos;
    }

    private BotPosition pickBuddyFollowPosition(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BotPosition myGoal,
            final NavMesh navMesh
    ) {
        if (this.difficulty.tradeChance() <= 0.0d || arena == null || self == null) {
            return null;
        }
        // Only RIFLER / SUPPORT play 2nd-man trade buddy behind a point teammate.
        if (this.personality != BotPersonality.RIFLER && this.personality != BotPersonality.SUPPORT) {
            return null;
        }
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.CARRIED
                && self.uuid().equals(arena.c4().carrierId())) {
            return null;
        }
        final double myGoalDistSq = horizontalDistSq(
                this.bot.getX(), this.bot.getZ(), myGoal.x(), myGoal.z());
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
            if (Math.abs(mate.y() - this.bot.getY()) > 2.5d) {
                continue;
            }
            final double mateToGoalSq = horizontalDistSq(mate.x(), mate.z(), myGoal.x(), myGoal.z());
            // Point teammate must be noticeably closer to our shared goal than we are.
            if (mateToGoalSq >= myGoalDistSq - 9.0d) {
                continue;
            }
            final double distToMateSq = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(), mate.x(), mate.z());
            if (distToMateSq >= 5.5d * 5.5d && distToMateSq <= 16.0d * 16.0d && distToMateSq < bestDistSq) {
                bestDistSq = distToMateSq;
                bestPoint = mate;
            }
        }
        if (bestPoint == null) {
            return null;
        }
        this.followingBuddyId = bestPoint.uuid();
        // Trail ~3.5m behind the point teammate so we never collide or block doorways.
        final double dx = this.bot.getX() - bestPoint.x();
        final double dz = this.bot.getZ() - bestPoint.z();
        final double len = Math.sqrt(dx * dx + dz * dz);
        final double trailX = bestPoint.x() + (len > 0.1d ? (dx / len) * 3.5d : 0.0d);
        final double trailZ = bestPoint.z() + (len > 0.1d ? (dz / len) * 3.5d : 0.0d);
        if (navMesh != null) {
            final org.cubedstrike.bot.nav.NavArea area = navMesh.findNearestArea(trailX, bestPoint.y(), trailZ);
            if (area != null && Math.abs(area.y() - bestPoint.y()) <= 2.0d) {
                return new BotPosition(
                        Mth.clamp(trailX, area.minX() + 0.45d, area.maxX() + 0.55d),
                        area.y(),
                        Mth.clamp(trailZ, area.minZ() + 0.45d, area.maxZ() + 0.55d));
            }
        }
        return new BotPosition(trailX, bestPoint.y(), trailZ);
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
        TEAM_TRADE_CALLS.put(arena.arenaName() + "|" + team,
                new TradeCall(allyId, enemyPos, allyPos, System.currentTimeMillis(), allyDied));
    }

    /**
     * Assigns distinct per-slot tactical roles so a 5v5 team spreads across sites, mid control,
     * flank/lurk lanes, and crossfire offsets instead of all running the exact same play.
     */
    private BotPosition pickRoleGoal(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh
    ) {
        final List<BotPosition> sites = arena.c4PlantZones();
        if (sites.isEmpty()) {
            final List<BotPosition> fallback = "CT".equals(self.team())
                    ? arena.ctSpawns() : arena.ctSpawns();
            return fallback.isEmpty() ? null : fallback.get(this.random.nextInt(fallback.size()));
        }

        final int[] slotInfo = teamSlotIndexAndCount(arena, self);
        final int slot = slotInfo[0];
        final int teamSize = Math.max(1, slotInfo[1]);
        final int siteCount = sites.size();

        // Personality-specific hand-authored tactical spots in NavMesh, scaled by round phase:
        // - Early-pick window (<16s): SNIPER / LURKER / BREACHER strongly contest SNIPER_SPOT / RAT_SPOT.
        // - Mid-round (16-28s): reduced camp probability (T side shifts toward active site push).
        // - Late-round (>28s or <=4 alive): abandon static early-pick spots and play active objectives/rotations.
        if (navMesh != null) {
            int aliveTotal = 0;
            for (final BotPlayerSnapshot p : arena.players()) {
                if (p.alive() && !p.spectator()) {
                    aliveTotal++;
                }
            }
            final boolean isCt = "CT".equals(self.team());
            final boolean lateOrClutch = this.liveTicks >= 560 || aliveTotal <= 4;
            if (!lateOrClutch) {
                final double sniperChance = this.liveTicks < 320
                        ? 0.80d : (isCt ? 0.40d : 0.15d);
                final double ratChance = this.liveTicks < 320
                        ? 0.70d : (isCt ? 0.35d : 0.20d);
                if (this.personality == BotPersonality.SNIPER && this.random.nextDouble() < sniperChance) {
                    final BotPosition sniperSpot = this.pickTaggedAreaPoint(
                            arena, self, navMesh, "SNIPER_SPOT", null, true);
                    if (sniperSpot != null) {
                        return sniperSpot;
                    }
                }
                if ((this.personality == BotPersonality.LURKER || this.personality == BotPersonality.BREACHER)
                        && this.random.nextDouble() < ratChance) {
                    final BotPosition ratSpot = this.pickTaggedAreaPoint(
                            arena, self, navMesh, "RAT_SPOT", null, true);
                    if (ratSpot != null) {
                        return ratSpot;
                    }
                }
            }
        }

        if ("CT".equals(self.team())) {
            // CT spread: divide defenders evenly across all sites; 5th player (or last slot when >=3)
            // plays Mid / Roamer around MID_CONTROL areas (or midpoint between bomb sites).
            if (teamSize >= 3 && slot == teamSize - 1 && siteCount >= 2) {
                if (navMesh != null) {
                    final BotPosition midSpot = this.pickTaggedAreaPoint(
                            arena, self, navMesh, "MID_CONTROL", null, true);
                    if (midSpot != null) {
                        return midSpot;
                    }
                }
                final BotPosition mid = computeMidPoint(sites);
                return this.jitterTarget(mid, 6.0d, navMesh);
            }
            final int siteIdx = (slot + arena.roundNumber()) % siteCount;
            final BotPosition assignedSite = sites.get(siteIdx);
            // Prefer hand-authored HOLD_A / HOLD_B tactical positions for the assigned site.
            if (navMesh != null) {
                final String holdFlag = "HOLD_" + (char) ('A' + (siteIdx % 26));
                final BotPosition holdSpot = this.pickTaggedAreaPoint(
                        arena, self, navMesh, holdFlag, assignedSite, true);
                if (holdSpot != null) {
                    return holdSpot;
                }
            }
            // Close-anchor personalities (BREACHER/ENTRY) hold tight on site; SNIPER/LURKER hold outer angles.
            final double radius = this.personality.preferCloseAnchor()
                    ? 3.0d
                    : (this.personality == BotPersonality.SNIPER ? 9.0d
                    : ((slot / siteCount) % 2 == 0 ? 3.5d : 7.5d));
            return this.jitterTarget(assignedSite, radius, navMesh);
        }

        // T team tactics: balanced CS-style playbook instead of 75% blind 4-man rush.
        // 0 = Primary execute (3 site + 1 mid + 1 lurk), 1 = Split (2 main + 2 mid + 1 fake),
        // 2 = Default slow map control (first 18s), 3 = Full-team fast rush (25%).
        final int teamCall = Math.floorMod(
                (int) (SESSION_TACTIC_SALT ^ (arena.roundNumber() * 31L) ^ arena.arenaName().hashCode()),
                4);
        final int primarySiteIdx = Math.floorMod(
                (int) ((SESSION_TACTIC_SALT >>> 8) + arena.roundNumber()), siteCount);
        final int altSiteIdx = (primarySiteIdx + 1) % siteCount;

        if (teamCall == 2 && this.liveTicks < 360) {
            // DEFAULT_SLOW: spread across A, B, and Mid for the first 18s before executing.
            if (slot == teamSize - 1 && siteCount >= 2) {
                return this.jitterTarget(computeMidPoint(sites), 5.5d, navMesh);
            }
            return this.jitterTarget(sites.get(slot % siteCount), 5.0d, navMesh);
        }
        if (teamCall == 1 && teamSize >= 3 && siteCount >= 2) {
            // SPLIT: 2 hit alt site, 2 contest mid, 1 fakes primary site.
            if (slot == teamSize - 1) {
                return this.jitterTarget(sites.get(primarySiteIdx), 6.0d, navMesh);
            }
            if (slot >= 2 && this.liveTicks < 260) {
                return this.jitterTarget(computeMidPoint(sites), 5.5d, navMesh);
            }
            return this.jitterTarget(sites.get(altSiteIdx), 4.5d, navMesh);
        }
        if (teamCall == 0 && teamSize >= 4 && siteCount >= 2) {
            // STANDARD EXECUTE: 3 hit primary site, 1 pressures mid, 1 lurks alt site.
            if (slot == teamSize - 1) {
                return this.jitterTarget(sites.get(altSiteIdx), 6.0d, navMesh);
            }
            if (slot == teamSize - 2 && this.liveTicks < 240) {
                return this.jitterTarget(computeMidPoint(sites), 5.5d, navMesh);
            }
            return this.jitterTarget(sites.get(primarySiteIdx), 4.5d, navMesh);
        }
        // Late-round anti-stalemate sweep: if > 24s into the round and C4 is not planted,
        // non-carrier T bots actively rotate across alternate sites / CT spawn instead of
        // camping the same primary site forever while the last CT anchors the other site.
        if (this.liveTicks >= 480 && arena.c4().state() != C4BotSnapshot.State.PLANTED) {
            final List<BotPosition> sweepTargets = new java.util.ArrayList<>(sites);
            if (!arena.ctSpawns().isEmpty()) {
                sweepTargets.add(computeMidPoint(arena.ctSpawns()));
            }
            if (sites.size() >= 2) {
                sweepTargets.add(computeMidPoint(sites));
            }
            final List<BotPosition> distant = new java.util.ArrayList<>();
            for (final BotPosition cand : sweepTargets) {
                if (horizontalDistSq(this.bot.getX(), this.bot.getZ(), cand.x(), cand.z()) >= 144.0d) {
                    distant.add(cand);
                }
            }
            final List<BotPosition> pool = distant.isEmpty() ? sweepTargets : distant;
            return this.jitterTarget(pool.get(this.random.nextInt(pool.size())), 4.5d, navMesh);
        }
        // teamCall == 3 (or late-round convergence): coordinated team hit on primary site.
        final BotPosition targetSite = sites.get(primarySiteIdx);
        return this.jitterTarget(targetSite, 4.5d, navMesh);
    }

    private boolean shouldStealthDefault(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        if (!"T".equals(self.team()) || !this.difficulty.counterStrafe()) {
            return false;
        }
        // Only LURKERs slow-walk, and only when closing in within 14 blocks of their target
        // so teams don't crawl across the whole map in sneak mode.
        if (this.personality != BotPersonality.LURKER || this.liveTicks <= 120) {
            return false;
        }
        return this.roundAssignedGoal != null
                && horizontalDistSq(this.bot.getX(), this.bot.getZ(),
                this.roundAssignedGoal.x(), this.roundAssignedGoal.z()) < 14.0d * 14.0d;
    }

    /**
     * Returns non-zero strafe direction (+1 or -1) if any living teammate stands directly
     * inside the firing corridor between this bot's eyes and the target point.
     */
    private float teammateBlockingFireStrafe(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final double targetX,
            final double targetY,
            final double targetZ
    ) {
        if (arena == null || self == null) {
            return 0.0f;
        }
        final Vec3 eye = this.bot.getEyePosition();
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
                // Choose strafe direction away from the teammate's lateral side.
                final double crossY = seg.x * toMate.z - seg.z * toMate.x;
                return crossY >= 0.0d ? 1.0f : -1.0f;
            }
        }
        return 0.0f;
    }

    private boolean isClosestTeammateTo(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BotPosition target,
            final int maxRank
    ) {
        final double myDistSq = horizontalDistSq(this.bot.getX(), this.bot.getZ(), target.x(), target.z());
        int closerCount = 0;
        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || !other.connected()
                    || !other.team().equals(self.team()) || other.uuid().equals(self.uuid())) {
                continue;
            }
            final double otherDistSq = horizontalDistSq(other.x(), other.z(), target.x(), target.z());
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
        final List<UUID> teamIds = new java.util.ArrayList<>();
        for (final BotPlayerSnapshot p : arena.players()) {
            if (p.team().equals(self.team())) {
                teamIds.add(p.uuid());
            }
        }
        teamIds.sort(UUID::compareTo);
        final int idx = Math.max(0, teamIds.indexOf(self.uuid()));
        return new int[]{idx, teamIds.size()};
    }

    private static BotPosition computeMidPoint(final List<BotPosition> points) {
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

    private BotPosition pickTaggedAreaPoint(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final String flag,
            final BotPosition biasNear,
            final boolean exclusivePerTeam
    ) {
        final List<NavMesh.FlagCluster> clusters = new java.util.ArrayList<>();
        for (final NavMesh.FlagCluster cluster : navMesh.findFlagClusters(flag)) {
            if (biasNear != null && horizontalDistSq(cluster.centerX(), cluster.centerZ(),
                    biasNear.x(), biasNear.z()) > 28.0d * 28.0d) {
                continue;
            }
            if (exclusivePerTeam && this.isSpotReservedByLivingTeammate(arena, self, flag, cluster.colorId())) {
                continue;
            }
            if (exclusivePerTeam && this.visitedSpotKeys.contains(spotKey(arena, self, flag, cluster.colorId()))) {
                continue;
            }
            clusters.add(cluster);
        }
        if (clusters.isEmpty()) {
            return null;
        }
        // Stage 1: uniform random choice across available connected logical spot clusters (1:1 equal weight).
        final NavMesh.FlagCluster chosenCluster = clusters.get(this.random.nextInt(clusters.size()));
        if (exclusivePerTeam) {
            this.claimSpot(arena, self, flag, chosenCluster.colorId());
        }
        // Stage 2: area-weighted random pick inside the chosen cluster.
        final List<org.cubedstrike.bot.nav.NavArea> areas = chosenCluster.areas();
        double totalArea = 0.0d;
        for (final org.cubedstrike.bot.nav.NavArea a : areas) {
            totalArea += Math.max(1.0d, (a.maxX() - a.minX() + 1.0d) * (a.maxZ() - a.minZ() + 1.0d));
        }
        double roll = this.random.nextDouble() * totalArea;
        org.cubedstrike.bot.nav.NavArea chosen = areas.get(areas.size() - 1);
        for (final org.cubedstrike.bot.nav.NavArea a : areas) {
            roll -= Math.max(1.0d, (a.maxX() - a.minX() + 1.0d) * (a.maxZ() - a.minZ() + 1.0d));
            if (roll <= 0.0d) {
                chosen = a;
                break;
            }
        }
        final double x = chosen.minX() + 0.5d
                + (chosen.maxX() > chosen.minX() ? this.random.nextDouble() * (chosen.maxX() - chosen.minX()) : 0.0d);
        final double z = chosen.minZ() + 0.5d
                + (chosen.maxZ() > chosen.minZ() ? this.random.nextDouble() * (chosen.maxZ() - chosen.minZ()) : 0.0d);
        return new BotPosition(x, chosen.y(), z);
    }

    private boolean isSpotReservedByLivingTeammate(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String flag,
            final int clusterColorId
    ) {
        final String key = spotKey(arena, self, flag, clusterColorId);
        final UUID owner = RESERVED_SPOTS.get(key);
        if (owner == null || owner.equals(self.uuid())) {
            return false;
        }
        final BotPlayerSnapshot ownerSnap = findPlayer(arena, owner);
        if (ownerSnap == null || !ownerSnap.alive() || ownerSnap.spectator()
                || !ownerSnap.team().equals(self.team())) {
            RESERVED_SPOTS.remove(key, owner);
            return false;
        }
        return true;
    }

    private void claimSpot(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String flag,
            final int clusterColorId
    ) {
        this.releaseReservedSpot();
        final String key = spotKey(arena, self, flag, clusterColorId);
        RESERVED_SPOTS.put(key, self.uuid());
        this.reservedSpotKey = key;
    }

    private void releaseReservedSpot() {
        if (this.reservedSpotKey != null) {
            RESERVED_SPOTS.remove(this.reservedSpotKey, this.bot.getUUID());
            this.reservedSpotKey = null;
            this.hadContactAtCurrentSpot = false;
        }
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
        TEAM_INTEL.put(arena.arenaName() + "|" + team,
                new TeamIntel(pos, System.currentTimeMillis(), reporterId, teammateDied));
    }

    private static String spotKey(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String flag,
            final int clusterColorId
    ) {
        return arena.arenaName() + "|" + self.team() + "|" + flag + "|" + clusterColorId;
    }

    private BotPosition pickPlantTarget(
            final ArenaBotSnapshot arena,
            final NavMesh navMesh
    ) {
        if (navMesh != null) {
            final Map<String, List<org.cubedstrike.bot.nav.NavArea>> bySite = new java.util.LinkedHashMap<>();
            for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
                if (!area.flags().contains("BOMB_SITE")) {
                    continue;
                }
                final String key = area.placeName().isEmpty() ? "SITE" : area.placeName();
                bySite.computeIfAbsent(key, ignored -> new java.util.ArrayList<>()).add(area);
            }
            if (!bySite.isEmpty()) {
                final List<String> siteNames = new java.util.ArrayList<>(bySite.keySet());
                final List<org.cubedstrike.bot.nav.NavArea> siteAreas =
                        bySite.get(siteNames.get(this.random.nextInt(siteNames.size())));
                final double safeRadius = Math.max(0.5d, arena.c4PlantRadius() - 0.8d);
                final double safeRadiusSq = safeRadius * safeRadius;
                for (int attempt = 0; attempt < 8; attempt++) {
                    final org.cubedstrike.bot.nav.NavArea chosen =
                            siteAreas.get(this.random.nextInt(siteAreas.size()));
                    final double x = chosen.minX() + 0.4d
                            + this.random.nextDouble() * Math.max(0.2d, (chosen.maxX() - chosen.minX()) + 0.2d);
                    final double z = chosen.minZ() + 0.4d
                            + this.random.nextDouble() * Math.max(0.2d, (chosen.maxZ() - chosen.minZ()) + 0.2d);
                    for (final BotPosition zone : arena.c4PlantZones()) {
                        if (horizontalDistSq(x, z, zone.x(), zone.z()) <= safeRadiusSq) {
                            return new BotPosition(x, chosen.y(), z);
                        }
                    }
                }
            }
        }
        final BotPosition baseSite = arena.c4PlantZones()
                .get(this.random.nextInt(arena.c4PlantZones().size()));
        return this.jitterTarget(baseSite, Math.max(0.5d, arena.c4PlantRadius() - 1.2d), navMesh);
    }

    private BotPosition jitterTarget(
            final BotPosition base,
            final double maxRadius,
            final NavMesh navMesh
    ) {
        if (maxRadius <= 0.25d) {
            return base;
        }
        for (int attempt = 0; attempt < 6; attempt++) {
            final double angle = this.random.nextDouble() * Math.PI * 2.0d;
            final double radius = this.random.nextDouble() * maxRadius;
            final double x = base.x() + Math.cos(angle) * radius;
            final double z = base.z() + Math.sin(angle) * radius;
            if (navMesh == null) {
                return new BotPosition(x, base.y(), z);
            }
            final org.cubedstrike.bot.nav.NavArea area = navMesh.findNearestArea(x, base.y(), z);
            if (area != null && area.contains(x, area.y(), z)
                    && Math.abs(area.y() - base.y()) <= 2.5d) {
                return new BotPosition(x, area.y(), z);
            }
        }
        if (navMesh != null) {
            final org.cubedstrike.bot.nav.NavArea nearest = navMesh.findNearestArea(base.x(), base.y(), base.z());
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

    private boolean isHoldingStaticCampSpot(final NavMesh navMesh) {
        if (this.reservedSpotKey != null
                && (this.reservedSpotKey.contains("|SNIPER_SPOT|")
                || this.reservedSpotKey.contains("|RAT_SPOT|"))
                && this.roundAssignedGoal != null
                && horizontalDistSq(this.bot.getX(), this.bot.getZ(),
                this.roundAssignedGoal.x(), this.roundAssignedGoal.z()) < 4.0d) {
            return true;
        }
        if (navMesh != null) {
            final org.cubedstrike.bot.nav.NavArea cur = navMesh.findNearestArea(
                    this.bot.getX(), this.bot.getY(), this.bot.getZ());
            return cur != null
                    && cur.contains(this.bot.getX(), this.bot.getY(), this.bot.getZ())
                    && (cur.flags().contains("RAT_SPOT") || cur.flags().contains("SNIPER_SPOT"));
        }
        return false;
    }

    private BotPosition pickGuardPositionAround(
            final BotPosition center,
            final NavMesh navMesh
    ) {
        if (navMesh != null) {
            final List<BotPosition> ring = new java.util.ArrayList<>();
            for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
                if (Math.abs(area.y() - center.y()) > 2.5d) {
                    continue;
                }
                final double d2 = horizontalDistSq(area.centerX(), area.centerZ(), center.x(), center.z());
                if (d2 >= 12.0d && d2 <= 64.0d) {
                    ring.add(new BotPosition(area.centerX(), area.y(), area.centerZ()));
                }
            }
            if (!ring.isEmpty()) {
                return ring.get(this.random.nextInt(ring.size()));
            }
        }
        final double angle = this.random.nextDouble() * Math.PI * 2.0d;
        return new BotPosition(
                center.x() + Math.cos(angle) * 4.5d,
                center.y(),
                center.z() + Math.sin(angle) * 4.5d
        );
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
                this.releaseReservedSpot();
                this.roundAssignedGoal = null;
                this.tradeTargetPos = null;
                this.tradeSwingUntilTick = 0;
                this.lastKnownEnemyPos = null;
            }
            return;
        }

        final NavLinkType activeStepType = (!this.currentPath.isEmpty() && this.pathIndex < this.currentPath.size())
                ? this.currentPath.get(this.pathIndex).linkType()
                : null;
        final boolean onActiveLadderStep = activeStepType == NavLinkType.LADDER;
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
                    this.roundRouteSeed
            );
            this.currentPath = this.buildSmoothedPath(navMesh, rawCorridor, goal);
            this.pathIndex = 0;
            this.pathReplanCooldown = this.conservativeNavTicks > 0 ? 120 : 80;
            if (this.currentPath.isEmpty()) {
                // Unreachable goal in NavMesh: never walk blindly into an intervening wall.
                this.roundAssignedGoal = null;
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
                    reached = stepArea != null
                            && stepArea.contains(this.bot.getX(), this.bot.getY(), this.bot.getZ());
                } else if (step.linkType() == NavLinkType.DROP || step.linkType() == NavLinkType.JUMP) {
                    final org.cubedstrike.bot.nav.NavArea stepArea =
                            navMesh == null ? null : navMesh.area(step.targetAreaId());
                    if (stepArea != null) {
                        reached = stepArea.contains(this.bot.getX(), this.bot.getY(), this.bot.getZ())
                                && Math.abs(this.bot.getY() - stepArea.y()) <= 0.85d;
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
                // Detect ladder climb-and-fall loops: if we re-enter the same ladder step
                // within 25 seconds (500 ticks) after previously starting it, penalize this
                // ladder area heavily for the rest of the round so the bot takes stairs/ramps.
                final Integer prevTick = this.ladderVisitTick.get(step.targetAreaId());
                if (prevTick != null && (this.tickCounter - prevTick) > 30
                        && (this.tickCounter - prevTick) < 500
                        && Math.abs(this.bot.getY() - step.y()) > 1.0d) {
                    this.localAreaPenalties.merge(step.targetAreaId(), 150.0d, Double::sum);
                    this.currentPath = List.of();
                    this.ladderVisitTick.put(step.targetAreaId(), this.tickCounter);
                    input.resetMovement();
                    return;
                }
                if (prevTick == null || (this.tickCounter - prevTick) >= 500) {
                    this.ladderVisitTick.put(step.targetAreaId(), this.tickCounter);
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
        if (isFinalStep && horizDistSq < 0.45d && Math.abs(this.bot.getY() - waypointY) <= 1.2d) {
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

        final float moveYaw = AimController.computeYaw(dx, dz);
        float desiredLookYaw = moveYaw;
        final int navHurtAge = this.bot.tickCount - this.bot.lastHurtTick();
        final boolean navRecentlyHurt = navHurtAge >= this.difficulty.hurtReactionTicks()
                && navHurtAge <= this.difficulty.hurtTurnWindowTicks()
                && this.bot.lastHurtSourcePos() != null;
        if (navRecentlyHurt) {
            final Vec3 hurtPos = this.bot.lastHurtSourcePos();
            final double hdx = hurtPos.x - this.bot.getX();
            final double hdz = hurtPos.z - this.bot.getZ();
            if (hdx * hdx + hdz * hdz > 0.25d) {
                desiredLookYaw = AimController.computeYaw(hdx, hdz);
            }
        } else if (this.isTradeSwinging() && this.tradeTargetPos != null) {
            final double tdx = this.tradeTargetPos.x() - this.bot.getX();
            final double tdz = this.tradeTargetPos.z() - this.bot.getZ();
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
        if (!this.activeFireHazards.isEmpty()
                && !this.isPositionInFire(this.bot.getX(), this.bot.getY(), this.bot.getZ(), 0.0d)) {
            if (this.isPositionInFire(this.bot.getX(), this.bot.getY(), this.bot.getZ(), 0.75d)) {
                final double[] away = this.computeAwayFromFireVector();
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
        // At full sprint (~0.28 b/t) this probes ~0.10..0.13 blocks ahead, maximizing long-jump
        // reach without ever missing the takeoff frame on shallow 1-block gaps.
        final Vec3 curVel = this.bot.getDeltaMovement();
        final double horizSpeed = Math.hypot(curVel.x, curVel.z);
        final double edgeProbeDist = Mth.clamp(horizSpeed - 0.16d, 0.04d, 0.16d);
        final boolean gapAhead = !this.hasSolidFloorUnder(
                moveLevel,
                this.bot.getX() + steerX * edgeProbeDist,
                this.bot.getY(),
                this.bot.getZ() + steerZ * edgeProbeDist);
        final boolean isGapJump = linkType == NavLinkType.JUMP
                && (horizDistSq > 1.35d * 1.35d || gapAhead || cornerBypass != null);

        double moveX = steerX;
        double moveZ = steerZ;
        // Air-strafe velocity correction: while airborne during a turn jump, counter lateral
        // inertia (desiredVel - currentVel) so the bot naturally applies A/D air-strafing to
        // curve cleanly into the landing platform instead of overshooting along its takeoff vector.
        if (!this.bot.onGround() && !this.bot.onClimbable() && !this.bot.isInWater()) {
            final Vec3 vel = this.bot.getDeltaMovement();
            final double corrX = steerX * 0.28d - vel.x;
            final double corrZ = steerZ * 0.28d - vel.z;
            if (corrX * corrX + corrZ * corrZ > 1e-4d) {
                moveX = corrX;
                moveZ = corrZ;
            }
        }
        this.applyWorldMoveInput(moveX, moveZ, input,
                (linkType == NavLinkType.JUMP && !isGapJump) ? 0.75f : 1.0f);
        if (this.bot.stuckTicks() > 8 && Math.abs(input.strafeImpulse) < 0.3f) {
            input.strafeImpulse = (float) Math.signum(this.strafeOffset) * 0.7f;
        }
        // Never sneak on DROP/JUMP links (vanilla sneak edge-clamp prevents stepping off ledges).
        input.sneaking = (sneak && linkType != NavLinkType.DROP && linkType != NavLinkType.JUMP)
                || linkType == NavLinkType.CROUCH;
        input.sprinting = !input.sneaking
                && (isGapJump || (linkType != NavLinkType.JUMP && horizDistSq > 9.0d))
                && input.forwardImpulse > 0.70f;
        // High-difficulty sprint-jumping (MC bhop) on long open straightaways with clear headroom ahead.
        final boolean sprintJump;
        if (input.sprinting
                && linkType == NavLinkType.WALK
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
        // For Gap Jumps, sprint on solid ground and jump right at the ledge edge (gapAhead)
        // instead of jumping prematurely mid-runway and falling short.
        final boolean jumpForLink = isGapJump
                ? (this.bot.onGround() && (gapAhead || (waypointY > this.bot.getY() + 0.35d && horizDistSq <= 2.25d)))
                : (linkType == NavLinkType.JUMP);
        final boolean dropRimUnstick = linkType == NavLinkType.DROP
                && this.bot.onGround()
                && this.bot.getY() > waypointY + 0.85d
                && this.bot.stuckTicks() >= 4;
        input.jumping = jumpForLink
                || dropRimUnstick
                || sprintJump
                || this.bot.isInWater()
                || (linkType != NavLinkType.WALK && linkType != NavLinkType.JUMP
                && (waypointY - this.bot.getY()) > 0.65d);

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
            } else if (waypointY < this.bot.getY() - 0.35d) {
                input.jumping = false;
                input.forwardImpulse = horizDistSq > 0.04d ? 0.65f : 0.0f;
            } else {
                input.jumping = this.bot.onClimbable();
                input.forwardImpulse = 1.0f;
            }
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

        // Pure-geometry door interaction: only toggle a hand-openable door if its CURRENT
        // collision box physically blocks our forward movement edge (never reads DoorBlock.OPEN).
        if (this.doorInteractCooldownTicks > 0) {
            this.doorInteractCooldownTicks--;
        } else {
            this.tryToggleBlockingDoorAhead(dx, dz);
        }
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
            if (!this.activeFireHazards.isEmpty() && this.isPositionInFire(px, py, pz, 0.0d)) {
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
        final double minFloorY = surfaceY - 0.35d;
        for (final double yOff : new double[]{-0.05d, -0.35d}) {
            final BlockPos pos = BlockPos.containing(x, surfaceY + yOff, z);
            final net.minecraft.world.phys.shapes.VoxelShape shape =
                    level.getBlockState(pos).getCollisionShape(level, pos);
            if (!shape.isEmpty() && (pos.getY() + shape.max(net.minecraft.core.Direction.Axis.Y)) >= minFloorY) {
                return true;
            }
        }
        return false;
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
    private void aimAtOpenWatchAngle(
            final ArenaBotSnapshot arena,
            final NavMesh navMesh
    ) {
        if (this.tickCounter >= this.nextWatchSwitchTick) {
            this.nextWatchSwitchTick = this.tickCounter + 50 + this.random.nextInt(50);
            Float chosenYaw = null;

            // 0. If we have a recent enemy visual/audio clue, lock watch angle on it.
            if (this.lastKnownEnemyPos != null) {
                final double dx = this.lastKnownEnemyPos.x() - this.bot.getX();
                final double dz = this.lastKnownEnemyPos.z() - this.bot.getZ();
                if (dx * dx + dz * dz > 1.0d) {
                    chosenYaw = AimController.computeYaw(dx, dz);
                }
            }
            if (chosenYaw == null && this.lastHeardCue != null
                    && (this.tickCounter - this.lastHeardCue.tick()) <= 65) {
                final double dx = this.lastHeardCue.pos().x() - this.bot.getX();
                final double dz = this.lastHeardCue.pos().z() - this.bot.getZ();
                if (dx * dx + dz * dz > 1.0d) {
                    chosenYaw = AimController.computeYaw(dx, dz);
                }
            }

            // 1. If C4 is planted, watch the C4 position.
            if (chosenYaw == null && arena != null && arena.c4() != null
                    && arena.c4().state() == C4BotSnapshot.State.PLANTED
                    && arena.c4().position() != null) {
                final BotPosition c4 = arena.c4().position();
                final double dx = c4.x() - this.bot.getX();
                final double dz = c4.z() - this.bot.getZ();
                if (dx * dx + dz * dz > 1.0d) {
                    chosenYaw = AimController.computeYaw(dx, dz);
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
                            enemyOrigin = computeMidPoint(oppSpawns);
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
                    final double score = d2 * forwardBias * (0.85d + this.random.nextDouble() * 0.3d);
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
                this.watchYaw, 0.0f,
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
            }
            // Add uncleared nearby angle/corner from shared team visibility memory.
            final Float unclearYaw = this.findUnclearAngleYaw(arena, navMesh, moveYaw);
            if (unclearYaw != null) {
                yaws.add(unclearYaw);
                weights.add(this.difficulty.isHighTier() ? 1.15d : 1.0d);
            }
            this.preAimYaw = yaws.isEmpty() ? null : this.pickWeightedYaw(yaws, weights);
        }
        if (this.preAimYaw != null && Math.abs(Mth.wrapDegrees(this.preAimYaw - moveYaw)) > 75.0f) {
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
                outWeights.add(weight);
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
        if (arena == null) {
            return 0.0f;
        }
        final double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.2d) {
            return 0.0f;
        }
        final double fx = dx / len;
        final double fz = dz / len;
        final UUID myId = this.bot.getUUID();
        final BotPlayerSnapshot self = findPlayer(arena, myId);
        if (self == null) {
            return 0.0f;
        }
        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || other.uuid().equals(myId)
                    || !other.team().equals(self.team())) {
                continue;
            }
            if (Math.abs(other.y() - this.bot.getY()) > 1.5d) {
                continue;
            }
            final double ox = other.x() - this.bot.getX();
            final double oz = other.z() - this.bot.getZ();
            final double d2 = ox * ox + oz * oz;
            if (d2 > 2.25d || d2 < 1e-4d) {
                continue;
            }
            final double forwardDot = (ox * fx + oz * fz) / Math.sqrt(d2);
            if (forwardDot > 0.35d) {
                final double crossY = fx * oz - fz * ox;
                return crossY >= 0.0d ? 0.65f : -0.65f;
            }
        }
        return 0.0f;
    }

    private boolean canCrossStraight(
            final double fromX,
            final double fromZ,
            final double toX,
            final double toZ,
            final double surfaceY
    ) {
        final ServerLevel level = this.bot.serverLevel();
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        final int y = (int) Math.floor(surfaceY + 0.05d);
        final int sx = (int) Math.floor(fromX);
        final int sz = (int) Math.floor(fromZ);
        final int tx = (int) Math.floor(toX);
        final int tz = (int) Math.floor(toZ);
        // Require the two blocks across the border to be directly adjacent and passable at foot+head.
        if (Math.abs(tx - sx) + Math.abs(tz - sz) != 1) {
            return false;
        }
        return NavMeshManager.isBlockPassable(level, cursor, sx, y, sz)
                && NavMeshManager.isBlockPassable(level, cursor, sx, y + 1, sz)
                && NavMeshManager.isBlockPassable(level, cursor, tx, y, tz)
                && NavMeshManager.isBlockPassable(level, cursor, tx, y + 1, tz)
                && NavMeshManager.canCrossBlockEdge(level, cursor, sx, y, sz, tx, tz)
                && NavMeshManager.canCrossBlockEdge(level, cursor, sx, y + 1, sz, tx, tz);
    }

    private void handleDynamicObstacleAhead(
            final double dx,
            final double dz,
            final BotInputState input
    ) {
        final double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.2d) {
            return;
        }
        final double ux = dx / len;
        final double uz = dz / len;
        final ServerLevel level = this.bot.serverLevel();
        final double probeY = this.bot.getY() + 0.65d;

        // Probe both close (0.48) and slightly ahead (0.82) so bots standing right against a
        // 1-block-tall stair back/side face or obstacle jump cleanly instead of missing it.
        BlockPos blockingFoot = null;
        for (final double dist : new double[]{0.48d, 0.82d}) {
            final double px = this.bot.getX() + ux * dist;
            final double pz = this.bot.getZ() + uz * dist;
            final BlockPos candidate = BlockPos.containing(px, probeY, pz);
            if (candidate.equals(this.bot.blockPosition())) {
                continue;
            }
            final BlockState state = level.getBlockState(candidate);
            if (state.isAir() || NavMeshManager.isHandOpenableDoor(state)) {
                continue;
            }
            final VoxelShape shape = state.getCollisionShape(level, candidate);
            if (shape.isEmpty()) {
                continue;
            }
            // Exact sub-AABB check at y + 0.65:
            // - Front (0.5-tall) side of a stair is empty at y + 0.65 -> walks up smoothly without jumping.
            // - Back/side (1.0-tall) face of a stair is solid at y + 0.65 -> triggers jump cleanly.
            if (isPointInsideShape(shape, candidate, px, probeY, pz)) {
                blockingFoot = candidate;
                break;
            }
        }
        if (blockingFoot == null) {
            return;
        }

        final VoxelShape above1 = level.getBlockState(blockingFoot.above())
                .getCollisionShape(level, blockingFoot.above());
        final VoxelShape above2 = level.getBlockState(blockingFoot.above(2))
                .getCollisionShape(level, blockingFoot.above(2));
        final boolean headClear1 = above1.isEmpty();
        // Player height is 1.8 blocks; allow jumping if the 2nd block above is empty or leaves >= 0.85 clearance.
        final boolean headClear2 = above2.isEmpty() || above2.min(Direction.Axis.Y) >= 0.85d;
        if (headClear1 && headClear2) {
            input.jumping = true;
            input.sneaking = false;
        } else {
            // Check left vs right clearance instead of blindly pushing into a wall recess.
            final double lx = uz;
            final double lz = -ux;
            final boolean leftBlocked = this.isSolidWallAt(level,
                    this.bot.getX() + lx * 0.65d, this.bot.getY(), this.bot.getZ() + lz * 0.65d);
            final boolean rightBlocked = this.isSolidWallAt(level,
                    this.bot.getX() - lx * 0.65d, this.bot.getY(), this.bot.getZ() - lz * 0.65d);
            final double escapeSide;
            if (leftBlocked && !rightBlocked) {
                escapeSide = -0.85d;
            } else if (rightBlocked && !leftBlocked) {
                escapeSide = 0.85d;
            } else {
                escapeSide = this.strafeOffset >= 0.0d ? 0.85d : -0.85d;
            }
            this.applyWorldMoveInput(lx * escapeSide, lz * escapeSide, input, 0.9f);
        }
    }

    /**
     * Projects a desired world-space horizontal unit direction {@code (ux, uz)} onto the bot's
     * current {@code input.yaw} local axes ({@code forwardImpulse}, {@code strafeImpulse}).
     */
    /**
     * Detects whether a wall corner/pillar obstructs the straight jump path from the bot to
     * {@code (targetX, targetY, targetZ)}. If blocked, probes left and right lateral offsets
     * and returns a unit steering vector aimed around the clear exterior side of the corner.
     * Once the bot swings past the corner so the direct line clears, returns {@code null} so
     * air-strafe velocity correction curves the bot cleanly back onto the landing platform.
     */
    private double[] computeCornerJumpBypassVector(
            final ServerLevel level,
            final double targetX,
            final double targetY,
            final double targetZ
    ) {
        final double bx = this.bot.getX();
        final double bz = this.bot.getZ();
        final double dx = targetX - bx;
        final double dz = targetZ - bz;
        final double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 1.0d) {
            return null;
        }
        final double dirX = dx / dist;
        final double dirZ = dz / dist;
        // Left-perpendicular unit vector in Minecraft XZ plane.
        final double lx = dirZ;
        final double lz = -dirX;
        final double baseY = Math.max(this.bot.getY(), targetY);
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        // Check if straight line (with player half-width 0.28 clearance) is obstructed mid-jump.
        boolean straightBlocked = false;
        final double[] sampleTs = {0.25d, 0.45d, 0.65d};
        final double[] lateralOffsets = {0.0d, 0.28d, -0.28d};
        for (final double t : sampleTs) {
            final double px = bx + dx * t;
            final double pz = bz + dz * t;
            for (final double lat : lateralOffsets) {
                if (this.isCornerBodyBlocked(level, cursor, px + lx * lat, baseY, pz + lz * lat)) {
                    straightBlocked = true;
                    break;
                }
            }
            if (straightBlocked) {
                break;
            }
        }
        if (!straightBlocked) {
            return null;
        }

        // Score left (+1) vs right (-1) exterior bypass lanes at 0.95 and 1.35 blocks out.
        int leftClear = 0;
        int rightClear = 0;
        final double[] probeTs = {0.30d, 0.50d, 0.70d};
        final double[] probeOffsets = {0.95d, 1.35d};
        for (final double t : probeTs) {
            final double px = bx + dx * t;
            final double pz = bz + dz * t;
            for (final double off : probeOffsets) {
                if (!this.isCornerBodyBlocked(level, cursor, px + lx * off, baseY, pz + lz * off)) {
                    leftClear++;
                }
                if (!this.isCornerBodyBlocked(level, cursor, px - lx * off, baseY, pz - lz * off)) {
                    rightClear++;
                }
            }
        }
        if (leftClear == 0 && rightClear == 0) {
            return null;
        }
        final double clearSign = leftClear >= rightClear ? 1.0d : -1.0d;
        // Aim toward an exterior swing point at t=0.45 offset 1.15 blocks out to clear the corner.
        final double swingX = bx + dx * 0.45d + lx * clearSign * 1.15d;
        final double swingZ = bz + dz * 0.45d + lz * clearSign * 1.15d;
        final double sx = swingX - bx;
        final double sz = swingZ - bz;
        final double slen = Math.sqrt(sx * sx + sz * sz);
        return slen > 1e-4d ? new double[]{sx / slen, sz / slen} : null;
    }

    private boolean isCornerBodyBlocked(
            final ServerLevel level,
            final BlockPos.MutableBlockPos cursor,
            final double wx,
            final double baseY,
            final double wz
    ) {
        final int x = (int) Math.floor(wx);
        final int z = (int) Math.floor(wz);
        final int yLow = (int) Math.floor(baseY + 0.35d);
        final int yHigh = (int) Math.floor(baseY + 1.35d);
        return !NavMeshManager.isBlockPassable(level, cursor, x, yLow, z)
                || !NavMeshManager.isBlockPassable(level, cursor, x, yHigh, z);
    }

    private void applyWorldMoveInput(
            final double ux,
            final double uz,
            final BotInputState input,
            final float scale
    ) {
        final double len = Math.sqrt(ux * ux + uz * uz);
        if (len < 1e-4d) {
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = 0.0f;
            return;
        }
        final double nx = ux / len;
        final double nz = uz / len;
        final double yawRad = Math.toRadians(input.yaw);
        final double sin = Math.sin(yawRad);
        final double cos = Math.cos(yawRad);
        final double forward = nx * (-sin) + nz * cos;
        final double strafe = nx * cos + nz * sin;
        input.forwardImpulse = Mth.clamp((float) (forward * scale), -1.0f, 1.0f);
        input.strafeImpulse = Mth.clamp((float) (strafe * scale), -1.0f, 1.0f);
    }

    /**
     * Probes left and right shoulder corridors ahead of the bot along {@code (ux, uz)}.
     * Returns positive value to steer left, negative to steer right, or 0 if symmetric/clear.
     */
    private double computeWallSlideSteering(final double ux, final double uz) {
        final ServerLevel level = this.bot.serverLevel();
        // Left-perpendicular of (ux, uz) in MC XZ: (uz, -ux)
        final double lx = uz;
        final double lz = -ux;
        final double bx = this.bot.getX();
        final double by = this.bot.getY();
        final double bz = this.bot.getZ();

        final boolean leftNear = this.isSolidWallAt(level,
                bx + ux * 0.55d + lx * 0.35d, by, bz + uz * 0.55d + lz * 0.35d);
        final boolean rightNear = this.isSolidWallAt(level,
                bx + ux * 0.55d - lx * 0.35d, by, bz + uz * 0.55d - lz * 0.35d);
        if (leftNear && !rightNear) {
            return -0.75d;
        }
        if (rightNear && !leftNear) {
            return 0.75d;
        }
        final boolean leftFar = this.isSolidWallAt(level,
                bx + ux * 0.90d + lx * 0.38d, by, bz + uz * 0.90d + lz * 0.38d);
        final boolean rightFar = this.isSolidWallAt(level,
                bx + ux * 0.90d - lx * 0.38d, by, bz + uz * 0.90d - lz * 0.38d);
        if (leftFar && !rightFar) {
            return -0.45d;
        }
        if (rightFar && !leftFar) {
            return 0.45d;
        }
        return 0.0d;
    }

    private boolean isSolidWallAt(
            final ServerLevel level,
            final double x,
            final double baseY,
            final double z
    ) {
        for (final double yOff : new double[]{0.65d, 1.45d}) {
            final double py = baseY + yOff;
            final BlockPos pos = BlockPos.containing(x, py, z);
            final BlockState state = level.getBlockState(pos);
            if (state.isAir() || NavMeshManager.isHandOpenableDoor(state)) {
                continue;
            }
            final VoxelShape shape = state.getCollisionShape(level, pos);
            if (shape.isEmpty()) {
                continue;
            }
            if (isPointInsideShape(shape, pos, x, py, z)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPointInsideShape(
            final VoxelShape shape,
            final BlockPos pos,
            final double worldX,
            final double worldY,
            final double worldZ
    ) {
        final double rx = worldX - pos.getX();
        final double ry = worldY - pos.getY();
        final double rz = worldZ - pos.getZ();
        for (final net.minecraft.world.phys.AABB box : shape.toAabbs()) {
            if (rx >= box.minX - 0.02d && rx <= box.maxX + 0.02d
                    && ry >= box.minY - 0.02d && ry <= box.maxY + 0.02d
                    && rz >= box.minZ - 0.02d && rz <= box.maxZ + 0.02d) {
                return true;
            }
        }
        return false;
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

    private void tryToggleBlockingDoorAhead(final double dx, final double dz) {
        final double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 1e-4d) {
            return;
        }
        final int stepX = Math.abs(dx) >= Math.abs(dz) ? (dx > 0 ? 1 : -1) : 0;
        final int stepZ = Math.abs(dz) > Math.abs(dx) ? (dz > 0 ? 1 : -1) : 0;
        final ServerLevel level = this.bot.serverLevel();
        final BlockPos cur = this.bot.blockPosition();
        final BlockPos ahead = cur.offset(stepX, 0, stepZ);

        for (final BlockPos candidate : new BlockPos[]{cur, ahead}) {
            final BlockState state = level.getBlockState(candidate);
            if (!NavMeshManager.isHandOpenableDoor(state)) {
                continue;
            }
            final VoxelShape shape = state.getCollisionShape(level, candidate);
            final int dirX = candidate.equals(cur) ? stepX : -stepX;
            final int dirZ = candidate.equals(cur) ? stepZ : -stepZ;
            final boolean blocked = !shape.isEmpty() && (
                    NavMeshManager.isEdgeBlocked(shape, dirX, dirZ)
                            || (state.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock
                                    && !NavMeshManager.hasHorizontalClearance(shape))
            );
            if (blocked) {
                final BlockHitResult hit = new BlockHitResult(
                        Vec3.atCenterOf(candidate), Direction.UP, candidate, false);
                this.bot.gameMode.useItemOn(
                        this.bot, level, this.bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
                // Fallback when sneaking while holding a weapon (vanilla useItemOn skips block
                // interaction when secondary-use is active with a non-empty item).
                if (level.getBlockState(candidate).equals(state)) {
                    state.useWithoutItem(level, this.bot, hit);
                }
                this.doorInteractCooldownTicks = 15;
                return;
            }
        }
    }

    private BotPlayerSnapshot findVisibleEnemy(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        final ServerLevel level = this.bot.serverLevel();
        final Vec3 eyePos = this.bot.getEyePosition();
        final float halfFov = this.difficulty.fovDegrees() * 0.5f;

        BotPlayerSnapshot best = null;
        double bestScore = Double.MAX_VALUE;

        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || !other.connected()) {
                continue;
            }
            if (other.uuid().equals(self.uuid()) || other.team().equals(self.team())
                    || "NONE".equals(other.team())) {
                continue;
            }

            final double dx = other.x() - eyePos.x;
            final double dy = (other.y() + 1.4d) - eyePos.y;
            final double dz = other.z() - eyePos.z;
            final double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > 64.0d * 64.0d) {
                continue;
            }

            // Difficulty-scaled focus-fire weighting: higher difficulties aggressively finish
            // current targets and wounded enemies instead of splitting damage.
            double priorityMult = 1.0d;
            if (other.uuid().equals(this.targetEnemyId)) {
                priorityMult *= switch (this.difficulty) {
                    case SIMPLE -> 0.85d;
                    case NORMAL -> 0.70d;
                    case HARD -> 0.55d;
                    case PROFESSIONAL -> 0.45d;
                    case GOD -> 0.30d;
                };
            }
            if (this.difficulty != BotDifficulty.SIMPLE) {
                final net.minecraft.world.entity.Entity entity = level.getEntity(other.uuid());
                if (entity instanceof net.minecraft.world.entity.LivingEntity living && living.getHealth() < 12.0f) {
                    priorityMult *= switch (this.difficulty) {
                        case SIMPLE -> 1.00d;
                        case NORMAL -> 0.88d;
                        case HARD -> 0.78d;
                        case PROFESSIONAL -> 0.70d;
                        case GOD -> 0.55d;
                    };
                }
            }
            final double score = distSq * priorityMult;
            if (score >= bestScore) {
                continue;
            }

            // FOV check: non-GOD tiers must actually turn to bring behind-the-back enemies
            // into their field of view (via hurt/audio look-around) instead of 360-degree locking.
            final float yawToEnemy = AimController.computeYaw(dx, dz);
            final float yawDiff = Math.abs(Mth.wrapDegrees(yawToEnemy - this.bot.getYRot()));
            final int hurtAge = this.bot.tickCount - this.bot.lastHurtTick();
            final boolean godInstantHurtLock = this.difficulty == BotDifficulty.GOD
                    && hurtAge <= this.difficulty.hurtTurnWindowTicks()
                    && other.uuid().equals(this.bot.lastHurtAttackerId());
            if (yawDiff > halfFov && !godInstantHurtLock) {
                continue;
            }

            final Vec3 targetHead = new Vec3(other.x(), resolvePlayerHeadY(level, other), other.z());
            final Vec3 targetChest = new Vec3(other.x(), resolvePlayerChestY(level, other), other.z());

            // Point-blank contact (<= 2.4m): players standing right next to each other inside
            // smoke can still see silhouettes and engage instead of blindly ignoring each other.
            final boolean pointBlank = distSq <= 2.4d * 2.4d;
            final boolean headVisible = (pointBlank || !isOccludedBySmoke(eyePos, targetHead, smokes, nowMs))
                    && hasLineOfSight(level, eyePos, targetHead);
            final boolean chestVisible = (pointBlank || !isOccludedBySmoke(eyePos, targetChest, smokes, nowMs))
                    && hasLineOfSight(level, eyePos, targetChest);
            if (headVisible || chestVisible) {
                bestScore = score;
                best = other;
            }
        }
        return best;
    }

    private boolean hasLineOfSight(
            final ServerLevel level,
            final Vec3 from,
            final Vec3 to
    ) {
        final HitResult hit = level.clip(new ClipContext(
                from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, this.bot));
        return hit.getType() == HitResult.Type.MISS;
    }

    private static boolean isOccludedBySmoke(
            final Vec3 from,
            final Vec3 to,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        if (smokes == null || smokes.isEmpty()) {
            return false;
        }
        final Vec3 seg = to.subtract(from);
        final double segLenSq = seg.lengthSqr();
        if (segLenSq < 1e-6d) {
            return false;
        }
        for (final ActiveSmokeSnapshot smoke : smokes) {
            if (!smoke.isActiveAt(nowMs) || smoke.radius() <= 0.0d) {
                continue;
            }
            final Vec3 center = new Vec3(smoke.x(), smoke.y(), smoke.z());
            final double t = Mth.clamp(center.subtract(from).dot(seg) / segLenSq, 0.0d, 1.0d);
            final Vec3 closest = from.add(seg.scale(t));
            if (closest.distanceToSqr(center) <= smoke.radius() * smoke.radius()) {
                return true;
            }
        }
        return false;
    }

    private void tryReloadIfEmpty() {
        final ItemStack held = this.bot.getMainHandItem();
        if (!this.weapons.isGun(held)) {
            return;
        }
        if (this.weapons.currentMagazineAmmo(held) != 0) {
            this.emptyReloadAttempts = 0;
            return;
        }
        if (this.weapons.isReloading(this.bot)) {
            this.emptyReloadAttempts = 0;
            return;
        }
        if (this.reloadCooldownTicks <= 0) {
            // If repeated reload attempts never start a reload, this gun has no reserve ammo left.
            if (this.emptyReloadAttempts >= 3) {
                final int slot = this.bot.getInventory().selected;
                if (slot == 0) {
                    this.primaryDepleted = true;
                } else if (slot == 1) {
                    this.secondaryDepleted = true;
                }
                this.emptyReloadAttempts = 0;
                this.equipBestWeapon();
                return;
            }
            // Ensure TaCZ currentGunItem is bound to the active slot before calling reload(),
            // and retry every 5 ticks so post-shot shootCoolDown() never swallows the reload.
            this.weapons.reload(this.bot);
            this.emptyReloadAttempts++;
            this.reloadCooldownTicks = 5;
        } else {
            this.reloadCooldownTicks--;
        }
    }

    private void equipBestWeapon() {
        // CubedStrike fixed slots: 0 = MAIN, 1 = SUB
        final ItemStack main = this.bot.getInventory().getItem(0);
        if (!main.isEmpty() && (!this.primaryDepleted || this.weapons.currentMagazineAmmo(main) > 0)) {
            if (this.weapons.currentMagazineAmmo(main) > 0) {
                this.primaryDepleted = false;
            }
            if (this.bot.getInventory().selected != 0) {
                this.bot.selectHotbarSlot(0);
                this.weapons.onEquipSlot(this.bot, 0);
                this.emptyReloadAttempts = 0;
            }
            return;
        }
        final ItemStack sub = this.bot.getInventory().getItem(1);
        if (!sub.isEmpty() && (!this.secondaryDepleted || this.weapons.currentMagazineAmmo(sub) > 0)) {
            if (this.weapons.currentMagazineAmmo(sub) > 0) {
                this.secondaryDepleted = false;
            }
            if (this.bot.getInventory().selected != 1) {
                this.bot.selectHotbarSlot(1);
                this.weapons.onEquipSlot(this.bot, 1);
                this.emptyReloadAttempts = 0;
            }
        }
    }

    /**
     * Seeks nearby NavArea cover that breaks line of sight to the enemy while reloading;
     * falls back to evasive backward-strafe retreat if no cover is immediately available.
     */
    private void retreatToCoverWhileReloading(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot enemy,
            final NavMesh navMesh
    ) {
        final BotInputState input = this.bot.input();
        if (this.reloadCoverDecision == null) {
            this.reloadCoverDecision = this.random.nextDouble() < this.difficulty.reloadCoverChance();
        }
        if (Boolean.TRUE.equals(this.reloadCoverDecision) && navMesh != null && this.reloadCoverPos == null) {
            this.reloadCoverPos = this.findCoverFromEnemy(navMesh, enemy);
        }
        if (this.reloadCoverPos != null) {
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(),
                    this.reloadCoverPos.x(), this.reloadCoverPos.z());
            if (d2 > 0.6d) {
                this.navigateToward(this.reloadCoverPos, navMesh, false, arena);
                return;
            }
            // Reached cover: crouch safely behind it until reload completes.
            input.resetMovement();
            input.sneaking = true;
            return;
        }
        // Fallback: back away and strafe while keeping eyes on enemy direction.
        final double dx = enemy.x() - this.bot.getX();
        final double dz = enemy.z() - this.bot.getZ();
        final float yaw = AimController.computeYaw(dx, dz);
        this.aim.stepToward(yaw, 0.0f, this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
        input.yaw = this.aim.yaw();
        input.pitch = 0.0f;
        input.forwardImpulse = -0.95f;
        input.strafeImpulse = this.strafeOffset >= 0.0d ? 0.85f : -0.85f;
        input.sprinting = false;
        input.sneaking = false;
        input.jumping = false;
    }

    private BotPosition findCoverFromEnemy(
            final NavMesh navMesh,
            final BotPlayerSnapshot enemy
    ) {
        final ServerLevel level = this.bot.serverLevel();
        final Vec3 enemyEye = new Vec3(enemy.x(), resolvePlayerHeadY(this.bot.serverLevel(), enemy), enemy.z());
        BotPosition best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
            if (area.flags().contains("AVOID") || Math.abs(area.y() - this.bot.getY()) > 2.5d) {
                continue;
            }
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(), area.centerX(), area.centerZ());
            if (d2 < 2.25d || d2 > 144.0d || d2 >= bestDistSq) {
                continue;
            }
            final Vec3 candidateEye = new Vec3(area.centerX(), area.y() + 1.45d, area.centerZ());
            if (!this.hasLineOfSight(level, candidateEye, enemyEye)) {
                bestDistSq = d2;
                best = new BotPosition(area.centerX(), area.y(), area.centerZ());
            }
        }
        return best;
    }

    /**
     * Initiates a tactical utility throw (flash / HE / molotov / smoke) from hotbar slots 3..6,
     * using {@link BallisticSolver} to compute obstacle-free parabolic trajectories over walls
     * up to 34 blocks away.
     *
     * <p>Tactical semantics:
     * <ul>
     *   <li><b>FLASH / FLASH_SPOT</b>: thrown early toward areas the bot is actively about to
     *       enter along its planned path (or confirmed cover), strictly vetted so the landing
     *       point never blinds self or teammates.</li>
     *   <li><b>SMOKE / SMOKE_SPOT</b>: defensive self-cover (C4 defuse/plant cover, low-HP /
     *       under-fire disengage smoke, or smoking a {@code SMOKE_SPOT} along the bot's own
     *       upcoming route).</li>
     *   <li><b>HE / MOLOTOV</b>: offensive area denial against enemy cover, team intel, or
     *       authored {@code HE_SPOT}/{@code MOLOTOV_SPOT} clusters (skipping already-burning areas).</li>
     * </ul>
     */
    private boolean tryStartTacticalThrow(
            final BotHostBridge bridge,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final long nowMs
    ) {
        if (this.throwCooldownTicks > 0 || this.bot.isMiningBlock()) {
            return false;
        }
        // Never waste utility when no living enemies remain.
        if (!hasLivingEnemy(arena, self)) {
            return false;
        }
        // Never pause to pull a pin when an enemy is actively planting/defusing right next to us.
        if (this.lastHeardCue != null
                && this.lastHeardCue.kind() == SoundKind.PLANT_OR_DEFUSE
                && (this.tickCounter - this.lastHeardCue.tick()) <= 45) {
            return false;
        }
        // Difficulty-scaled utility willingness: lower difficulties hesitate to deploy utility
        // and re-check after a short delay instead of throwing grenades immediately every window.
        if (this.difficulty.tacticalUtilityChance() < 1.0d
                && this.random.nextDouble() >= this.difficulty.tacticalUtilityChance()) {
            this.throwCooldownTicks = 25;
            return false;
        }
        final List<ActiveSmokeSnapshot> smokes = this.collectActiveSmokes(bridge, arena, nowMs);

        // If CT is rushing a planted C4 with tight time (<= 14s), only allow a defuse cover smoke
        // (and only if >= 9s remain), never stop to throw unrelated offensive utility.
        final boolean ctUrgentDefuse = "CT".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().remainingSeconds() <= 14;
        if (ctUrgentDefuse) {
            if (arena.c4().remainingSeconds() >= 9) {
                return this.tryThrowSelfCoverSmoke(arena, self, navMesh, smokes, nowMs);
            }
            return false;
        }

        // 1. Self-cover smoke (C4 defuse/plant cover, under-fire disengage, or contested SMOKE_SPOT on our route).
        if (this.tryThrowSelfCoverSmoke(arena, self, navMesh, smokes, nowMs)) {
            return true;
        }

        // 2. Intent-driven early FLASH_SPOT: only when heading there during early contest,
        //    near active threat intel, or into an uncleared area (never blindly flashing cleared empty lanes).
        if (navMesh != null && this.liveTicks >= 40
                && this.tryThrowIntentFlashSpot(arena, self, navMesh, nowMs)) {
            return true;
        }

        // 3. Offensive utility toward a FRESH last-known enemy behind cover (7..22 blocks away).
        final boolean freshEnemyPos = this.lastKnownEnemyPos != null
                && ((nowMs - this.targetLastSeenMs) <= 4_500L
                || (this.lastHeardCue != null && (this.tickCounter - this.lastHeardCue.tick()) <= 50));
        if (freshEnemyPos) {
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(),
                    this.lastKnownEnemyPos.x(), this.lastKnownEnemyPos.z());
            if (d2 >= 49.0d && d2 <= 484.0d) {
                final int heSlot = this.findThrowableSlot("m67");
                if (heSlot >= 0 && this.tryBeginSolvedThrow(heSlot, this.lastKnownEnemyPos, "ENEMY_COVER", arena, self)) {
                    return true;
                }
                if (!this.isAlreadyOnFire(this.lastKnownEnemyPos)) {
                    final int mollySlot = this.findThrowableSlot("molotov");
                    if (mollySlot >= 0
                            && this.tryBeginSolvedThrow(mollySlot, this.lastKnownEnemyPos, "ENEMY_COVER", arena, self)) {
                        return true;
                    }
                }
                final int flashSlot = this.findThrowableSlot("flash");
                if (flashSlot >= 0
                        && this.tryBeginSolvedThrow(flashSlot, this.lastKnownEnemyPos, "ENEMY_COVER", arena, self)) {
                    return true;
                }
            }
        }

        // 4. Hand-authored offensive utility spots (HE_SPOT / MOLOTOV_SPOT):
        //    only throw when contested along our own early route OR supported by recent enemy intel.
        if (navMesh != null && this.liveTicks >= 60) {
            if (this.tryThrowAtFlaggedSpot(arena, self, navMesh, "HE_SPOT", "m67", false, nowMs)) {
                return true;
            }
            if (this.tryThrowAtFlaggedSpot(arena, self, navMesh, "MOLOTOV_SPOT", "molotov", true, nowMs)) {
                return true;
            }
        }

        // 5. Proactive offensive utility toward a fresh team callout:
        //    - GOD retains cross-map (8..28m) pinpoint precision-guided strikes.
        //    - Other difficulties use realistic close-range (8..16m) single-responder support
        //      with natural callout estimation offset.
        if (this.difficulty.useUtility() && this.liveTicks >= 60) {
            final String teamKey = arena.arenaName() + "|" + self.team();
            final TeamIntel intel = TEAM_INTEL.get(teamKey);
            final boolean isGod = this.difficulty == BotDifficulty.GOD;
            final Long lastIntelThrow = TEAM_INTEL_THROWN_MS.get(teamKey);
            final boolean allowedByTeam = isGod
                    || ((lastIntelThrow == null || lastIntelThrow != intel.timestampMs())
                    && this.isClosestTeammateTo(arena, self, intel.pos(), 1));
            final long maxAgeMs = isGod ? 7_000L : 4_500L;
            if (intel != null && (nowMs - intel.timestampMs()) <= maxAgeMs && allowedByTeam) {
                final double d2 = horizontalDistSq(
                        this.bot.getX(), this.bot.getZ(), intel.pos().x(), intel.pos().z());
                final double maxRangeSq = isGod ? (28.0d * 28.0d) : (16.0d * 16.0d);
                if (d2 >= 64.0d && d2 <= maxRangeSq && (isGod || this.random.nextDouble() < 0.35d)) {
                    final BotPosition targetPos;
                    if (isGod) {
                        targetPos = intel.pos();
                    } else {
                        final double ang = this.random.nextDouble() * Math.PI * 2.0d;
                        final double rad = 1.2d + this.random.nextDouble() * 1.5d;
                        targetPos = new BotPosition(
                                intel.pos().x() + Math.cos(ang) * rad,
                                intel.pos().y(),
                                intel.pos().z() + Math.sin(ang) * rad);
                    }
                    final int heSlot = this.findThrowableSlot("m67");
                    if (heSlot >= 0 && this.tryBeginSolvedThrow(heSlot, targetPos, "TEAM_INTEL", arena, self)) {
                        if (!isGod) {
                            TEAM_INTEL_THROWN_MS.put(teamKey, intel.timestampMs());
                        }
                        return true;
                    }
                    if (!this.isAlreadyOnFire(targetPos)) {
                        final int mollySlot = this.findThrowableSlot("molotov");
                        if (mollySlot >= 0
                                && this.tryBeginSolvedThrow(mollySlot, targetPos, "TEAM_INTEL", arena, self)) {
                            if (!isGod) {
                                TEAM_INTEL_THROWN_MS.put(teamKey, intel.timestampMs());
                            }
                            return true;
                        }
                    }
                    final int flashSlot = this.findThrowableSlot("flash");
                    if (flashSlot >= 0
                            && this.tryBeginSolvedThrow(flashSlot, targetPos, "TEAM_INTEL", arena, self)) {
                        if (!isGod) {
                            TEAM_INTEL_THROWN_MS.put(teamKey, intel.timestampMs());
                        }
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Throws a smoke grenade strictly to cover the bot's own actions:
     * (1) CT covering a planted C4 before defusing,
     * (2) T carrier covering the target bombsite before planting,
     * (3) Low-HP or recently damaged bot throwing a screening smoke between itself and the threat,
     * (4) Smoking a {@code SMOKE_SPOT} that lies along the bot's upcoming path.
     */
    private boolean tryThrowSelfCoverSmoke(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        final int slot = this.findThrowableSlot("smoke");
        if (slot < 0) {
            return false;
        }
        // (1) CT defuse cover smoke on planted C4.
        if ("CT".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().position() != null) {
            final BotPosition c4Pos = arena.c4().position();
            final double d2 = horizontalDistSq(this.bot.getX(), this.bot.getZ(), c4Pos.x(), c4Pos.z());
            if (d2 >= 30.25d && d2 <= 676.0d && !isAlreadySmoked(smokes, c4Pos, nowMs)) {
                if (this.tryBeginSolvedThrow(slot, c4Pos, "C4_DEFUSE_SMOKE", arena, self)) {
                    return true;
                }
            }
        }
        // (2) T C4 carrier plant cover smoke on the target bombsite.
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.CARRIED
                && self.uuid().equals(arena.c4().carrierId())
                && this.roundPlantSite != null) {
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(),
                    this.roundPlantSite.x(), this.roundPlantSite.z());
            if (d2 >= 42.25d && d2 <= 484.0d && !isAlreadySmoked(smokes, this.roundPlantSite, nowMs)) {
                if (this.tryBeginSolvedThrow(slot, this.roundPlantSite, "C4_PLANT_SMOKE", arena, self)) {
                    return true;
                }
            }
        }
        // (3) Self-preservation screening smoke when hurt or low HP with a known threat direction.
        final boolean recentlyHurt = (this.bot.tickCount - this.bot.lastHurtTick()) <= 80;
        if (this.lastKnownEnemyPos != null && (recentlyHurt || this.bot.getHealth() < 13.0f)) {
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(),
                    this.lastKnownEnemyPos.x(), this.lastKnownEnemyPos.z());
            if (d2 >= 81.0d && d2 <= 900.0d) {
                // Place smoke 45% of the way toward the threat so it screens our movement/crossing.
                final double sx = this.bot.getX() + (this.lastKnownEnemyPos.x() - this.bot.getX()) * 0.45d;
                final double sy = Math.min(this.bot.getY(), this.lastKnownEnemyPos.y());
                final double sz = this.bot.getZ() + (this.lastKnownEnemyPos.z() - this.bot.getZ()) * 0.45d;
                final BotPosition screenPos = new BotPosition(sx, sy, sz);
                if (!isAlreadySmoked(smokes, screenPos, nowMs)
                        && this.tryBeginSolvedThrow(slot, screenPos, "SELF_COVER_SMOKE", arena, self)) {
                    return true;
                }
            }
        }
        // (4) Authored SMOKE_SPOT that covers our own upcoming path/goal during an active threat/contest.
        final boolean earlyContest = this.liveTicks >= 40 && this.liveTicks <= 280;
        final boolean c4Active = arena.c4().state() == C4BotSnapshot.State.PLANTED
                || (arena.c4().state() == C4BotSnapshot.State.CARRIED
                && self.uuid().equals(arena.c4().carrierId()));
        if (navMesh != null && this.liveTicks >= 40) {
            final List<NavMesh.FlagCluster> clusters = navMesh.findFlagClusters("SMOKE_SPOT");
            for (final NavMesh.FlagCluster cluster : clusters) {
                if (this.isSpotOnTeamCooldown(arena, self, "SMOKE_SPOT", cluster)) {
                    continue;
                }
                final double d2 = horizontalDistSq(
                        this.bot.getX(), this.bot.getZ(), cluster.centerX(), cluster.centerZ());
                if (d2 < 49.0d || d2 > 900.0d) {
                    continue;
                }
                if (!this.isPathApproachingCluster(cluster, 8.5d)) {
                    continue;
                }
                if (!earlyContest && !c4Active && !recentlyHurt
                        && !this.hasThreatNearPoint(arena, self, cluster.centerX(), cluster.centerZ(), 20.0d, nowMs)) {
                    continue;
                }
                final BotPosition target = new BotPosition(
                        cluster.centerX(), cluster.centerY(), cluster.centerZ());
                if (isAlreadySmoked(smokes, target, nowMs)) {
                    continue;
                }
                if (this.tryBeginSolvedThrow(slot, target, "SPOT:SMOKE_SPOT", arena, self)) {
                    this.markSpotThrownByTeam(arena, self, "SMOKE_SPOT", cluster);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Treats {@code FLASH_SPOT} as a hint: "if the bot intends to go there next, throw a flash
     * as early as possible before entering" — only when the area is genuinely contested or
     * uncleared (never wasting flashes on empty lanes already cleared by teammates).
     */
    private boolean tryThrowIntentFlashSpot(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final long nowMs
    ) {
        final int slot = this.findThrowableSlot("flash");
        if (slot < 0) {
            return false;
        }
        final List<NavMesh.FlagCluster> clusters = navMesh.findFlagClusters("FLASH_SPOT");
        if (clusters.isEmpty()) {
            return false;
        }
        final boolean earlyContest = this.liveTicks <= 300;
        final List<NavMesh.FlagCluster> candidates = new java.util.ArrayList<>();
        for (final NavMesh.FlagCluster cluster : clusters) {
            if (this.isSpotOnTeamCooldown(arena, self, "FLASH_SPOT", cluster)) {
                continue;
            }
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(), cluster.centerX(), cluster.centerZ());
            if (d2 < 90.25d || d2 > 1156.0d) { // 9.5m .. 34m
                continue;
            }
            if (!this.isPathApproachingCluster(cluster, 6.5d)) {
                continue;
            }
            final boolean hasLocalThreat = this.hasThreatNearPoint(
                    arena, self, cluster.centerX(), cluster.centerZ(), 16.0d, nowMs);
            final boolean clusterUnclear = this.isClusterUncleared(arena, self, cluster, 200L);
            if (!earlyContest && !hasLocalThreat && !clusterUnclear) {
                continue;
            }
            candidates.add(cluster);
        }
        if (candidates.isEmpty()) {
            return false;
        }
        // Sort farthest-first so we flash early on approach rather than waiting until point-blank.
        candidates.sort((a, b) -> Double.compare(
                horizontalDistSq(this.bot.getX(), this.bot.getZ(), b.centerX(), b.centerZ()),
                horizontalDistSq(this.bot.getX(), this.bot.getZ(), a.centerX(), a.centerZ())));
        for (final NavMesh.FlagCluster cluster : candidates) {
            final BotPosition target = new BotPosition(
                    cluster.centerX(), cluster.centerY(), cluster.centerZ());
            if (this.tryBeginSolvedThrow(slot, target, "SPOT:FLASH_SPOT", arena, self)) {
                this.markSpotThrownByTeam(arena, self, "FLASH_SPOT", cluster);
                return true;
            }
        }
        return false;
    }

    private boolean isPathApproachingCluster(final NavMesh.FlagCluster cluster, final double radius) {
        final double radiusSq = radius * radius;
        if (!this.currentPath.isEmpty() && this.pathIndex < this.currentPath.size()) {
            for (int i = this.pathIndex; i < this.currentPath.size(); i++) {
                final FunnelSmoother.SmoothWaypoint wp = this.currentPath.get(i);
                if (Math.abs(wp.y() - cluster.centerY()) <= 3.0d
                        && horizontalDistSq(wp.x(), wp.z(), cluster.centerX(), cluster.centerZ()) <= radiusSq) {
                    return true;
                }
            }
        }
        if (this.currentGoal != null
                && Math.abs(this.currentGoal.y() - cluster.centerY()) <= 3.0d
                && horizontalDistSq(this.currentGoal.x(), this.currentGoal.z(),
                cluster.centerX(), cluster.centerZ()) <= radiusSq) {
            return true;
        }
        return this.roundAssignedGoal != null
                && Math.abs(this.roundAssignedGoal.y() - cluster.centerY()) <= 3.0d
                && horizontalDistSq(this.roundAssignedGoal.x(), this.roundAssignedGoal.z(),
                cluster.centerX(), cluster.centerZ()) <= radiusSq;
    }

    private boolean isClusterAlreadyThrown(final NavMesh.FlagCluster cluster) {
        for (final org.cubedstrike.bot.nav.NavArea a : cluster.areas()) {
            if (this.thrownSpotAreaIds.contains(a.id())) {
                return true;
            }
        }
        return false;
    }

    private void markClusterThrown(final NavMesh.FlagCluster cluster) {
        for (final org.cubedstrike.bot.nav.NavArea a : cluster.areas()) {
            this.thrownSpotAreaIds.add(a.id());
        }
    }

    private boolean tryThrowAtFlaggedSpot(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final String spotFlag,
            final String throwableKeyword,
            final boolean skipIfBurning,
            final long nowMs
    ) {
        final int slot = this.findThrowableSlot(throwableKeyword);
        if (slot < 0) {
            return false;
        }
        final List<NavMesh.FlagCluster> clusters = navMesh.findFlagClusters(spotFlag);
        if (clusters.isEmpty()) {
            return false;
        }
        final boolean earlyContest = this.liveTicks >= 60 && this.liveTicks <= 280;
        final int startIdx = this.random.nextInt(clusters.size());
        for (int i = 0; i < clusters.size(); i++) {
            final NavMesh.FlagCluster cluster = clusters.get((startIdx + i) % clusters.size());
            if (this.isSpotOnTeamCooldown(arena, self, spotFlag, cluster)) {
                continue;
            }
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(), cluster.centerX(), cluster.centerZ());
            if (d2 < 49.0d || d2 > 1156.0d) {
                continue;
            }
            // Only throw HE_SPOT / MOLOTOV_SPOT if there is actual enemy intel near the spot,
            // OR during the opening contest window along this bot's own push/hold lane.
            final boolean supportedByIntel = this.hasThreatNearPoint(
                    arena, self, cluster.centerX(), cluster.centerZ(), 12.0d, nowMs);
            final boolean earlyOnOwnLane = earlyContest && this.isPathApproachingCluster(cluster, 10.0d);
            if (!supportedByIntel && !earlyOnOwnLane) {
                continue;
            }
            final BotPosition target = new BotPosition(
                    cluster.centerX(), cluster.centerY(), cluster.centerZ());
            if (skipIfBurning && this.isAlreadyOnFire(target)) {
                continue;
            }
            if (this.tryBeginSolvedThrow(slot, target, "SPOT:" + spotFlag, arena, self)) {
                this.markSpotThrownByTeam(arena, self, spotFlag, cluster);
                return true;
            }
        }
        return false;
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

    private boolean hasThreatNearPoint(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final double x,
            final double z,
            final double radius,
            final long nowMs
    ) {
        final double rSq = radius * radius;
        if (this.lastKnownEnemyPos != null
                && (nowMs - this.targetLastSeenMs) <= 8_000L
                && horizontalDistSq(this.lastKnownEnemyPos.x(), this.lastKnownEnemyPos.z(), x, z) <= rSq) {
            return true;
        }
        if (this.lastHeardCue != null
                && (this.tickCounter - this.lastHeardCue.tick()) <= 100
                && horizontalDistSq(this.lastHeardCue.pos().x(), this.lastHeardCue.pos().z(), x, z) <= rSq) {
            return true;
        }
        if (arena != null && self != null) {
            final TeamIntel intel = TEAM_INTEL.get(arena.arenaName() + "|" + self.team());
            if (intel != null && (nowMs - intel.timestampMs()) <= 8_000L
                    && horizontalDistSq(intel.pos().x(), intel.pos().z(), x, z) <= rSq) {
                return true;
            }
        }
        return false;
    }

    private boolean isClusterUncleared(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh.FlagCluster cluster,
            final long staleTicks
    ) {
        if (arena == null || self == null) {
            return true;
        }
        final java.util.concurrent.ConcurrentHashMap<Integer, Long> clearedMap =
                TEAM_CLEARED_AREAS.get(arena.arenaName() + "|" + self.team());
        if (clearedMap == null) {
            return true;
        }
        final long gameTick = this.bot.serverLevel().getGameTime();
        for (final org.cubedstrike.bot.nav.NavArea a : cluster.areas()) {
            final Long last = clearedMap.get(a.id());
            if (last == null || (gameTick - last) >= staleTicks) {
                return true;
            }
        }
        return false;
    }

    private boolean isSpotOnTeamCooldown(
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
        final java.util.concurrent.ConcurrentHashMap<String, Long> teamMap =
                TEAM_SPOT_THROWN_TICK.get(arena.arenaName() + "|" + self.team());
        if (teamMap == null) {
            return false;
        }
        final Long last = teamMap.get(spotFlag + "|" + cluster.colorId());
        return last != null && (this.bot.serverLevel().getGameTime() - last) < 400L;
    }

    private void markSpotThrownByTeam(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final String spotFlag,
            final NavMesh.FlagCluster cluster
    ) {
        this.markClusterThrown(cluster);
        if (arena == null || self == null) {
            return;
        }
        TEAM_SPOT_THROWN_TICK.computeIfAbsent(
                arena.arenaName() + "|" + self.team(),
                ignored -> new java.util.concurrent.ConcurrentHashMap<>())
                .put(spotFlag + "|" + cluster.colorId(), this.bot.serverLevel().getGameTime());
    }

    private boolean tryBeginSolvedThrow(
            final int slot,
            final BotPosition target,
            final String intent,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        final BallisticSolver.Solution sol = this.solveBallisticSolution(slot, target);
        if (sol == null) {
            return false;
        }
        final String rawId = throwableIdOf(this.bot.getInventory().getItem(slot));
        final BotPosition predictedLanding = new BotPosition(sol.landingX(), sol.landingY(), sol.landingZ());
        if (rawId != null && rawId.contains("flash")
                && !this.isFlashThrowSafe(arena, self, predictedLanding)) {
            return false;
        }
        final float throwJitterDeg = this.throwJitterForDifficulty();
        this.activeThrowSlot = slot;
        this.throwTargetPos = target;
        this.throwIntent = intent == null ? "UTILITY" : intent;
        this.throwItemName = rawId == null ? "throwable" : rawId.replace("lrtactical:", "");
        this.throwPredictedLanding = predictedLanding;
        this.throwTrajectory = sol.trajectory();
        this.solvedThrowYaw = sol.yaw() + (float) (this.random.nextGaussian() * throwJitterDeg);
        this.solvedThrowPitch = Mth.clamp(
                sol.pitch() + (float) (this.random.nextGaussian() * throwJitterDeg),
                -82.0f, 30.0f);
        this.throwHoldTicks = 0;
        this.throwReleaseUsingTicks = this.computeReleaseUsingTicks(rawId, sol.flightTicks());
        this.weapons.setAiming(this.bot, false);
        this.bot.selectHotbarSlot(slot);
        return true;
    }

    /**
     * Computes how many ticks to hold a cookable grenade (flash / m67) before release so
     * high-tier bots throw timed airburst pop-flashes and instant-detonate HE grenades
     * without ever cooking past safe fuse margin.
     */
    private int computeReleaseUsingTicks(final String rawThrowableId, final int flightTicks) {
        if (rawThrowableId == null || !this.difficulty.isHighTier()) {
            return 17;
        }
        final boolean isFlash = rawThrowableId.contains("flash");
        final boolean isM67 = rawThrowableId.contains("m67");
        if (!isFlash && !isM67) {
            return 17;
        }
        final double cookProb = switch (this.difficulty) {
            case HARD -> 0.50d;
            case PROFESSIONAL -> 0.85d;
            case GOD -> 1.00d;
            default -> 0.0d;
        };
        if (cookProb <= 0.0d || (cookProb < 1.0d && this.random.nextDouble() >= cookProb)) {
            return 17;
        }
        final int lifeTime = isFlash ? 60 : 75;
        // Real LRTactical trajectories fly slightly higher/longer than discrete Euler predictions.
        final int effectiveFlight = flightTicks + Math.max(3, flightTicks / 5);
        final int postArrivalMargin = isM67
                ? switch (this.difficulty) {
                    case HARD -> 9 + this.random.nextInt(3);
                    case PROFESSIONAL -> 6 + this.random.nextInt(3);
                    case GOD -> 5;
                    default -> 12;
                }
                : switch (this.difficulty) {
                    case HARD -> 5 + this.random.nextInt(3);
                    case PROFESSIONAL -> 3 + this.random.nextInt(2);
                    case GOD -> 2;
                    default -> 8;
                };
        final int timingError = switch (this.difficulty) {
            case HARD -> this.random.nextInt(5) - 2;
            case PROFESSIONAL -> this.random.nextInt(3) - 1;
            default -> 0;
        };
        final int desiredCook = lifeTime - (effectiveFlight + postArrivalMargin) + timingError;
        // Never cook so long that < 14 ticks of fuse remain on release (strict anti-self-blast).
        final int maxSafeCook = Math.max(0, lifeTime - 14);
        final int cookTicks = Mth.clamp(desiredCook, 0, maxSafeCook);
        return 17 + cookTicks;
    }

    private int maxUsingTicksForFlight(final String rawThrowableId, final int flightTicks) {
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

    private boolean shouldUseAdsForGun(final ItemStack held, final double dist) {
        if (!this.difficulty.useAds() && this.personality != BotPersonality.SNIPER) {
            return false;
        }
        final net.minecraft.world.item.component.CustomData custom =
                held.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        if (custom != null) {
            final String gunId = custom.copyTag().getString("GunId").toLowerCase(java.util.Locale.ROOT);
            // MCS2 CS rifles/pistols (cs_ak, cs_m4a1s, cs_glock, cs_usp) have 0.0 hipfire spread
            // and 4.5 ADS spread; never ADS with them. Always ADS with scoped weapons (AWP/AUG).
            if (gunId.contains("awp") || gunId.contains("aug") || gunId.contains("scout") || gunId.contains("sg55")) {
                return dist > 5.0d;
            }
            if (gunId.startsWith("mcs2:")) {
                return false;
            }
        }
        return (this.difficulty.useAds() && dist > 8.0d)
                || (this.personality == BotPersonality.SNIPER && dist > 5.0d);
    }

    /**
     * Prevents self-flashing and team-flashing by checking the predicted detonation point
     * against both this bot and every living teammate (distance, direct line of sight, and
     * teammate facing angle relative to LRTactical's 85-degree blind cone).
     */
    private boolean isFlashThrowSafe(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final BotPosition landing
    ) {
        final ServerLevel level = this.bot.serverLevel();
        final Vec3 flashPos = new Vec3(landing.x(), landing.y() + 1.0d, landing.z());
        final Vec3 selfEye = this.bot.getEyePosition();
        final double selfDist = selfEye.distanceTo(flashPos);
        if (selfDist < 9.0d) {
            return false;
        }
        if (selfDist < 16.0d && this.hasLineOfSight(level, selfEye, flashPos)) {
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
            final Vec3 mateEye = new Vec3(other.x(), resolvePlayerHeadY(level, other), other.z());
            final double mateDist = mateEye.distanceTo(flashPos);
            if (mateDist < 8.0d) {
                return false;
            }
            if (this.difficulty != BotDifficulty.SIMPLE
                    && mateDist < 24.0d && this.hasLineOfSight(level, mateEye, flashPos)) {
                final net.minecraft.world.entity.Entity mateEntity = level.getEntity(other.uuid());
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

    private static boolean isAlreadySmoked(
            final List<ActiveSmokeSnapshot> smokes,
            final BotPosition pos,
            final long nowMs
    ) {
        if (smokes == null || smokes.isEmpty() || pos == null) {
            return false;
        }
        for (final ActiveSmokeSnapshot smoke : smokes) {
            if (!smoke.isActiveAt(nowMs)) {
                continue;
            }
            final double r = Math.max(5.0d, smoke.radius() + 1.5d);
            if (Math.abs(smoke.y() - pos.y()) <= 3.5d
                    && horizontalDistSq(smoke.x(), smoke.z(), pos.x(), pos.z()) <= r * r) {
                return true;
            }
        }
        return false;
    }

    private boolean isAlreadyOnFire(final BotPosition pos) {
        if (pos == null || this.activeFireHazards.isEmpty()) {
            return false;
        }
        for (final FireHazard fire : this.activeFireHazards) {
            if (fire.containsPoint(pos.x(), pos.y(), pos.z(), 1.0d)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Local auditory perception (strictly range-bounded, never global):
     * detects nearby enemy gunshots (live bullet projectiles), reloads, local C4 plant/defuse
     * audio, footsteps, and nearby grenade throws/bounces.
     */
    private void scanAuditoryCues(final ArenaBotSnapshot arena, final BotPlayerSnapshot self) {
        final int scanInterval = this.difficulty == BotDifficulty.GOD ? 1 : 3;
        if (this.tickCounter - this.lastAudioScanTick < scanInterval) {
            return;
        }
        this.lastAudioScanTick = this.tickCounter;
        if (arena == null || self == null || "NONE".equals(self.team())) {
            return;
        }
        final ServerLevel level = this.bot.serverLevel();
        SoundCue bestCue = null;

        // 1. Local C4 plant / defuse audio (strictly local radius, never global).
        final double objRange = this.difficulty.objectiveHearingRange();
        final double objRangeSq = objRange * objRange;
        if (objRange > 0.0d) {
            for (final BotPlayerSnapshot other : arena.players()) {
                if (!other.alive() || other.spectator() || !other.connected()
                        || other.team().equals(self.team()) || "NONE".equals(other.team())) {
                    continue;
                }
                final double d2 = horizontalDistSq(this.bot.getX(), this.bot.getZ(), other.x(), other.z());
                if (d2 > objRangeSq || Math.abs(other.y() - this.bot.getY()) > 4.5d) {
                    continue;
                }
                final net.minecraft.world.entity.Entity e = level.getEntity(other.uuid());
                if (!(e instanceof net.minecraft.server.level.ServerPlayer enemyPlayer)) {
                    continue;
                }
                // CT hearing a nearby T actively planting C4 (consuming golden apple).
                final boolean planting = "T".equals(other.team())
                        && enemyPlayer.isUsingItem()
                        && enemyPlayer.getUseItem().is(net.minecraft.world.item.Items.GOLDEN_APPLE);
                // T hearing a nearby CT actively defusing planted C4 (holding pickaxe/defuser at C4).
                final boolean defusing = "CT".equals(other.team())
                        && arena.c4().state() == C4BotSnapshot.State.PLANTED
                        && arena.c4().position() != null
                        && horizontalDistSq(other.x(), other.z(),
                                arena.c4().position().x(), arena.c4().position().z()) <= 14.0d
                        && (enemyPlayer.getInventory().selected == 7
                                || enemyPlayer.swinging
                                || (enemyPlayer instanceof CsBotPlayer botEnemy && botEnemy.isMiningBlock()));
                if (planting || defusing) {
                    bestCue = new SoundCue(other.position(), SoundKind.PLANT_OR_DEFUSE,
                            this.tickCounter, other.uuid());
                    break;
                }
            }
        }

        // 2. Close-range enemy reload audio (high-tier bots push aggressively on reload sound).
        final double reloadRange = this.difficulty.reloadHearingRange();
        if (bestCue == null && reloadRange > 0.0d) {
            final double reloadRangeSq = reloadRange * reloadRange;
            for (final BotPlayerSnapshot other : arena.players()) {
                if (!other.alive() || other.spectator() || !other.connected()
                        || other.team().equals(self.team()) || "NONE".equals(other.team())) {
                    continue;
                }
                final double d2 = horizontalDistSq(this.bot.getX(), this.bot.getZ(), other.x(), other.z());
                if (d2 > reloadRangeSq || Math.abs(other.y() - this.bot.getY()) > 4.0d) {
                    continue;
                }
                final net.minecraft.world.entity.Entity e = level.getEntity(other.uuid());
                if (e instanceof net.minecraft.server.level.ServerPlayer enemyPlayer
                        && this.weapons.isReloading(enemyPlayer)) {
                    bestCue = new SoundCue(other.position(), SoundKind.RELOAD, this.tickCounter, other.uuid());
                    break;
                }
            }
        }

        // 3. Gunshot audio: detect both newly fired bullet projectiles AND magazine ammo drops
        //    (human players' high-velocity TaCZ bullets can hit & despawn within 1 tick).
        final double gunRange = this.difficulty.gunshotHearingRange();
        if (bestCue == null && gunRange > 0.0d) {
            final double gunRangeSq = gunRange * gunRange;
            double closestGunSq = gunRangeSq;
            for (final BotPlayerSnapshot other : arena.players()) {
                if (!other.alive() || other.spectator() || !other.connected()
                        || other.team().equals(self.team()) || "NONE".equals(other.team())) {
                    continue;
                }
                final net.minecraft.world.entity.Entity e = level.getEntity(other.uuid());
                if (e instanceof net.minecraft.server.level.ServerPlayer enemyPlayer) {
                    final ItemStack held = enemyPlayer.getMainHandItem();
                    final int ammo = this.weapons.isGun(held) ? this.weapons.currentMagazineAmmo(held) : -1;
                    final Integer prevAmmo = this.lastObservedEnemyAmmo.put(other.uuid(), ammo);
                    if (ammo >= 0 && prevAmmo != null && prevAmmo > ammo) {
                        final double d2 = horizontalDistSq(this.bot.getX(), this.bot.getZ(), other.x(), other.z());
                        if (d2 < closestGunSq) {
                            closestGunSq = d2;
                            bestCue = new SoundCue(other.position(), SoundKind.GUNSHOT,
                                    this.tickCounter, other.uuid());
                        }
                    }
                }
            }
            if (bestCue == null) {
                final List<Projectile> bullets = level.getEntitiesOfClass(
                        Projectile.class,
                        this.bot.getBoundingBox().inflate(gunRange),
                        p -> p.isAlive() && p.tickCount <= 6 && !isLrtThrowable(p));
                for (final Projectile bullet : bullets) {
                    final net.minecraft.world.entity.Entity owner = bullet.getOwner();
                    if (owner == null || owner.getUUID().equals(self.uuid())) {
                        continue;
                    }
                    final BotPlayerSnapshot shooter = findPlayer(arena, owner.getUUID());
                    if (shooter == null || !shooter.alive() || shooter.spectator()
                            || shooter.team().equals(self.team()) || "NONE".equals(shooter.team())) {
                        continue;
                    }
                    final double d2 = horizontalDistSq(this.bot.getX(), this.bot.getZ(), shooter.x(), shooter.z());
                    if (d2 < closestGunSq) {
                        closestGunSq = d2;
                        bestCue = new SoundCue(shooter.position(), SoundKind.GUNSHOT,
                                this.tickCounter, shooter.uuid());
                    }
                }
            }
        }

        // 4. Close-range enemy footsteps: track actual position displacement between scans
        //    (real ServerPlayer entities do not populate server-side deltaMovement while walking).
        final double footRange = this.difficulty.hearingEnabled() ? this.difficulty.hearingRange() : 0.0d;
        final double footRangeSq = footRange * footRange;
        double closestFootSq = footRangeSq;
        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || !other.connected()
                    || other.team().equals(self.team()) || "NONE".equals(other.team())) {
                continue;
            }
            final double[] prev = this.lastObservedEnemyPos.put(
                    other.uuid(), new double[]{other.x(), other.y(), other.z()});
            if (bestCue != null || footRange <= 0.0d || other.sneaking() || prev == null) {
                continue;
            }
            final double moveDx = other.x() - prev[0];
            final double moveDy = other.y() - prev[1];
            final double moveDz = other.z() - prev[2];
            final boolean moved = (moveDx * moveDx + moveDz * moveDz) > 0.02d || Math.abs(moveDy) > 0.25d;
            if (!moved) {
                continue;
            }
            final double d2 = horizontalDistSq(this.bot.getX(), this.bot.getZ(), other.x(), other.z());
            if (d2 < closestFootSq && Math.abs(other.y() - this.bot.getY()) <= 3.5d) {
                closestFootSq = d2;
                bestCue = new SoundCue(other.position(), SoundKind.FOOTSTEP,
                        this.tickCounter, other.uuid());
            }
        }

        if (bestCue == null) {
            return;
        }
        this.lastHeardCue = bestCue;

        // Tactical reaction to audio cues:
        // - PLANT_OR_DEFUSE: always interrupt passive camp and contest immediately!
        // - RELOAD: high-tier bots with ammo/HP push the reloading enemy!
        // - GUNSHOT: alert team intel and orient toward close firefights.
        if (bestCue.kind() == SoundKind.PLANT_OR_DEFUSE) {
            this.lastKnownEnemyPos = bestCue.pos();
            this.releaseReservedSpot();
            reportTeamIntel(arena, self.team(), bestCue.pos(), self.uuid(), false);
        } else if (bestCue.kind() == SoundKind.RELOAD && this.difficulty.isHighTier()) {
            final ItemStack held = this.bot.getMainHandItem();
            final int ammo = this.weapons.isGun(held) ? this.weapons.currentMagazineAmmo(held) : 0;
            if (ammo > 0 && this.bot.getHealth() >= 10.0f) {
                this.lastKnownEnemyPos = bestCue.pos();
                this.releaseReservedSpot();
            }
        } else if (bestCue.kind() == SoundKind.GUNSHOT) {
            final double d2 = horizontalDistSq(
                    this.bot.getX(), this.bot.getZ(), bestCue.pos().x(), bestCue.pos().z());
            if (d2 <= 22.0d * 22.0d && this.lastKnownEnemyPos == null) {
                this.lastKnownEnemyPos = bestCue.pos();
            }
            reportTeamIntel(arena, self.team(), bestCue.pos(), self.uuid(), false);
        } else if (bestCue.kind() == SoundKind.FOOTSTEP && this.lastKnownEnemyPos == null
                && !this.isHoldingStaticCampSpot(null)) {
            this.watchYaw = AimController.computeYaw(
                    bestCue.pos().x() - this.bot.getX(),
                    bestCue.pos().z() - this.bot.getZ());
        }
    }

    /**
     * Turns 180 degrees away from an incoming visible flashbang right before detonation to
     * escape LRTactical's 85-degree blind cone (scaled by difficulty reaction & probability).
     */
    private boolean tryTurnAwayFromIncomingFlash(
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        final double dodgeChance = this.difficulty.flashDodgeChance();
        if (dodgeChance <= 0.0d) {
            return false;
        }
        final int minAge = this.difficulty.flashDodgeMinAgeTicks();
        final ServerLevel level = this.bot.serverLevel();
        final Vec3 eye = this.bot.getEyePosition();
        final List<Projectile> flashes = level.getEntitiesOfClass(
                Projectile.class,
                this.bot.getBoundingBox().inflate(28.0d),
                p -> p.isAlive() && p.tickCount >= minAge && isFlashGrenadeEntity(p));
        if (flashes.isEmpty()) {
            return false;
        }
        for (final Projectile flash : flashes) {
            final boolean willDodge = this.flashDodgeDecisions.computeIfAbsent(
                    flash.getUUID(), ignored -> this.random.nextDouble() < dodgeChance);
            if (!willDodge) {
                continue;
            }
            final Vec3 flashPos = new Vec3(flash.getX(), flash.getY() + 1.0d, flash.getZ());
            if (eye.distanceToSqr(flashPos) > 28.0d * 28.0d) {
                continue;
            }
            if (isOccludedBySmoke(eye, flashPos, smokes, nowMs) || !this.hasLineOfSight(level, eye, flashPos)) {
                continue;
            }
            final float yawToFlash = AimController.computeYaw(
                    flashPos.x - eye.x, flashPos.z - eye.z);
            // Already turned safely away (> 110 deg from flash): hold look away until it pops.
            final float awayYaw = AimController.wrapDegrees(yawToFlash + 180.0f);
            this.aim.stepToward(
                    awayYaw, 15.0f,
                    this.difficulty.maxTurnSpeedDegPerSec() * 1.35f,
                    0.0f, null);
            this.bot.input().yaw = this.aim.yaw();
            this.bot.input().pitch = this.aim.pitch();
            this.weapons.setAiming(this.bot, false);
            return true;
        }
        return false;
    }

    /**
     * Detects a nearby armed HE/sticky grenade within blast danger radius (< 6.5m) so the bot
     * can sprint out of the blast zone before detonation.
     */
    private BotPosition findIncomingHeThreat() {
        final double dodgeChance = this.difficulty.heDodgeChance();
        if (dodgeChance <= 0.0d) {
            return null;
        }
        final ServerLevel level = this.bot.serverLevel();
        final List<Projectile> hes = level.getEntitiesOfClass(
                Projectile.class,
                this.bot.getBoundingBox().inflate(8.0d),
                p -> p.isAlive() && p.tickCount >= 8 && isExplosiveGrenadeEntity(p));
        if (hes.isEmpty()) {
            return null;
        }
        for (final Projectile he : hes) {
            if (Math.abs(he.getY() - this.bot.getY()) > 3.0d) {
                continue;
            }
            final double d2 = horizontalDistSq(this.bot.getX(), this.bot.getZ(), he.getX(), he.getZ());
            if (d2 > 6.5d * 6.5d) {
                continue;
            }
            final boolean willDodge = this.heDodgeDecisions.computeIfAbsent(
                    he.getUUID(), ignored -> this.random.nextDouble() < dodgeChance);
            if (willDodge) {
                return new BotPosition(he.getX(), he.getY(), he.getZ());
            }
        }
        return null;
    }

    private void evacuateHeThreat(final BotPosition hePos, final NavMesh navMesh) {
        final BotInputState input = this.bot.input();
        if (navMesh != null) {
            BotPosition bestSafe = null;
            double bestDistSq = Double.MAX_VALUE;
            for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
                if (area.flags().contains("AVOID") || Math.abs(area.y() - this.bot.getY()) > 2.0d) {
                    continue;
                }
                final double heDistSq = horizontalDistSq(
                        area.centerX(), area.centerZ(), hePos.x(), hePos.z());
                if (heDistSq < 7.5d * 7.5d) {
                    continue;
                }
                if (this.isPositionInFire(area.centerX(), area.y(), area.centerZ(), 0.5d)) {
                    continue;
                }
                final double myDistSq = horizontalDistSq(
                        this.bot.getX(), this.bot.getZ(), area.centerX(), area.centerZ());
                if (myDistSq < bestDistSq && myDistSq <= 144.0d) {
                    bestDistSq = myDistSq;
                    bestSafe = new BotPosition(area.centerX(), area.y(), area.centerZ());
                }
            }
            if (bestSafe != null) {
                final double dx = bestSafe.x() - this.bot.getX();
                final double dz = bestSafe.z() - this.bot.getZ();
                final float yaw = AimController.computeYaw(dx, dz);
                this.aim.stepToward(yaw, 0.0f, this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
                input.yaw = this.aim.yaw();
                input.pitch = 0.0f;
                this.applyWorldMoveInput(dx, dz, input, 1.0f);
                input.sprinting = true;
                input.sneaking = false;
                input.jumping = false;
                this.handleDynamicObstacleAhead(dx, dz, input);
                return;
            }
        }
        final double dx = this.bot.getX() - hePos.x();
        final double dz = this.bot.getZ() - hePos.z();
        final double len = Math.sqrt(dx * dx + dz * dz);
        final double ux = len > 0.05d ? dx / len : 1.0d;
        final double uz = len > 0.05d ? dz / len : 0.0d;
        final float yaw = AimController.computeYaw(ux, uz);
        this.aim.stepToward(yaw, 0.0f, this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
        input.yaw = this.aim.yaw();
        input.pitch = 0.0f;
        this.applyWorldMoveInput(ux, uz, input, 1.0f);
        input.sprinting = true;
        input.sneaking = false;
        input.jumping = false;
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
        if (this.difficulty.areaClearMemoryTicks() <= 0L || arena == null || self == null
                || "NONE".equals(self.team())) {
            return;
        }
        final int interval = this.difficulty == BotDifficulty.GOD ? 2 : 5;
        if (this.tickCounter - this.lastAreaClearUpdateTick < interval) {
            return;
        }
        this.lastAreaClearUpdateTick = this.tickCounter;
        final ServerLevel level = this.bot.serverLevel();
        final long gameTick = level.getGameTime();
        final java.util.concurrent.ConcurrentHashMap<Integer, Long> clearedMap =
                TEAM_CLEARED_AREAS.computeIfAbsent(
                        arena.arenaName() + "|" + self.team(),
                        ignored -> new java.util.concurrent.ConcurrentHashMap<>());
        final Vec3 eye = this.bot.getEyePosition();
        final float myYaw = this.bot.getYRot();
        int rayBudget = 10;
        for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
            if (rayBudget <= 0) {
                break;
            }
            if (Math.abs(area.y() - this.bot.getY()) > 3.0d) {
                continue;
            }
            final double dx = area.centerX() - eye.x;
            final double dz = area.centerZ() - eye.z;
            final double d2 = dx * dx + dz * dz;
            if (d2 > 22.0d * 22.0d) {
                continue;
            }
            if (d2 > 4.0d) {
                final float yawToArea = AimController.computeYaw(dx, dz);
                if (!AimController.isWithinYawCone(myYaw, yawToArea, 55.0f)) {
                    continue;
                }
            }
            // Skip areas already refreshed in the last 20 ticks to save raycasts.
            final Long prev = clearedMap.get(area.id());
            if (prev != null && (gameTick - prev) < 20L) {
                continue;
            }
            final Vec3 target = new Vec3(area.centerX(), area.y() + 1.3d, area.centerZ());
            rayBudget--;
            if (!isOccludedBySmoke(eye, target, smokes, nowMs) && this.hasLineOfSight(level, eye, target)) {
                clearedMap.put(area.id(), gameTick);
                // Propagate Safe clearance 1-depth to directly WALK-connected same-floor neighbors
                // so adjacent corridor strips do not remain falsely marked uncleared.
                final long propagatedTick = Math.max(0L, gameTick - 20L);
                for (final org.cubedstrike.bot.nav.NavConnection conn : area.connections()) {
                    if (conn.type() != NavLinkType.WALK) {
                        continue;
                    }
                    final org.cubedstrike.bot.nav.NavArea neighbor = navMesh.area(conn.targetAreaId());
                    if (neighbor != null && Math.abs(neighbor.y() - area.y()) <= 1.2d) {
                        clearedMap.merge(neighbor.id(), propagatedTick, Math::max);
                    }
                }
            }
        }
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
        final java.util.concurrent.ConcurrentHashMap<Integer, Long> clearedMap =
                TEAM_CLEARED_AREAS.get(arena.arenaName() + "|" + self.team());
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
                    * cornerBonus / Math.sqrt(d2);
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

    private static boolean isLrtThrowable(final Projectile projectile) {
        final String cls = projectile.getClass().getName();
        return cls.contains("lrtactical") || cls.contains("GrenadeEntity") || cls.contains("ThrowableItemEntity");
    }

    private static boolean isFlashGrenadeEntity(final Projectile projectile) {
        final String cls = projectile.getClass().getName();
        if (cls.contains("StunGrenadeEntity")) {
            return true;
        }
        final net.minecraft.resources.ResourceLocation id =
                BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType());
        return id != null && id.toString().contains("stun_grenade");
    }

    private static boolean isExplosiveGrenadeEntity(final Projectile projectile) {
        final String cls = projectile.getClass().getName();
        if (cls.contains("GrenadeEntity")
                && !cls.contains("SmokeGrenadeEntity")
                && !cls.contains("StunGrenadeEntity")
                && !cls.contains("EffectCloudGrenadeEntity")) {
            return true;
        }
        final net.minecraft.resources.ResourceLocation id =
                BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType());
        if (id == null) {
            return false;
        }
        final String key = id.toString();
        return key.contains("explode_grenade") || key.contains("sticky_grenade");
    }

    private boolean hasBlindedMobEffect() {
        for (final net.minecraft.world.effect.MobEffectInstance effect : this.bot.getActiveEffects()) {
            final String id = effect.getEffect().unwrapKey()
                    .map(key -> key.location().toString())
                    .orElse("");
            if ("lrtactical:blinded".equals(id) && effect.getDuration() > 10) {
                return true;
            }
        }
        return false;
    }

    private List<ActiveSmokeSnapshot> collectActiveSmokes(
            final BotHostBridge bridge,
            final ArenaBotSnapshot arena,
            final long nowMs
    ) {
        if (this.tickCounter - this.lastSmokeScanTick >= 2) {
            this.lastSmokeScanTick = this.tickCounter;
            final ServerLevel level = this.bot.serverLevel();
            final List<Projectile> smokeEntities = level.getEntitiesOfClass(
                    Projectile.class,
                    this.bot.getBoundingBox().inflate(64.0d),
                    p -> p.isAlive() && p.tickCount >= 40 && isSmokeGrenadeEntity(p));
            if (smokeEntities.isEmpty()) {
                this.worldSmokeSnapshots = List.of();
            } else {
                final List<ActiveSmokeSnapshot> live = new java.util.ArrayList<>(smokeEntities.size());
                for (final Projectile p : smokeEntities) {
                    // LRTactical SmokeGrenadeEntity emits particles in [-5.5..+5.5] XZ, [-4.5..+4.5] Y
                    // from tick 40 until despawn at tick 600. Raise center to eye/torso height (+1.4).
                    live.add(new ActiveSmokeSnapshot(
                            p.getX(), p.getY() + 1.4d, p.getZ(), 5.5d, nowMs + 2_000L));
                }
                this.worldSmokeSnapshots = live;
            }
        }
        final List<ActiveSmokeSnapshot> bridgeSmokes = bridge.activeSmokes(arena.arenaName());
        if (this.worldSmokeSnapshots.isEmpty()) {
            return bridgeSmokes;
        }
        if (bridgeSmokes.isEmpty()) {
            return this.worldSmokeSnapshots;
        }
        final List<ActiveSmokeSnapshot> merged = new java.util.ArrayList<>(
                this.worldSmokeSnapshots.size() + bridgeSmokes.size());
        merged.addAll(this.worldSmokeSnapshots);
        merged.addAll(bridgeSmokes);
        return merged;
    }

    private static boolean isSmokeGrenadeEntity(final Projectile projectile) {
        final String cls = projectile.getClass().getName();
        if (cls.contains("SmokeGrenadeEntity")) {
            return true;
        }
        final net.minecraft.resources.ResourceLocation id =
                BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType());
        return id != null && id.toString().contains("smoke_grenade");
    }

    private void refreshFireHazards() {
        if (this.tickCounter - this.lastFireScanTick < this.difficulty.fireScanIntervalTicks()) {
            return;
        }
        this.lastFireScanTick = this.tickCounter;
        final ServerLevel level = this.bot.serverLevel();
        final List<AreaEffectCloud> clouds = level.getEntitiesOfClass(
                AreaEffectCloud.class,
                this.bot.getBoundingBox().inflate(36.0d),
                cloud -> cloud.isAlive() && cloud.getRadius() > 0.25f && isFireEffectCloud(cloud));
        if (clouds.isEmpty()) {
            this.activeFireHazards = List.of();
            return;
        }
        final List<FireHazard> hazards = new java.util.ArrayList<>(clouds.size());
        for (final AreaEffectCloud cloud : clouds) {
            // SpEffectCloudEntity's bounding box & radius continuously expand (+0.01/tick up to ~6m);
            // use the larger of getRadius() and half BB width, plus +1.45m expansion & body margin.
            final double liveRadius = Math.max(cloud.getRadius(), cloud.getBoundingBox().getXsize() * 0.5d);
            hazards.add(new FireHazard(cloud.getX(), cloud.getY(), cloud.getZ(), liveRadius + 1.45d));
        }
        this.activeFireHazards = hazards;
    }

    private static boolean isFireEffectCloud(final AreaEffectCloud cloud) {
        if (cloud.getParticle().getType() == ParticleTypes.FLAME) {
            return true;
        }
        final String cls = cloud.getClass().getName();
        return cls.contains("SpEffectCloudEntity") || cls.contains("lrtactical");
    }

    private boolean isPositionInFire(
            final double x,
            final double y,
            final double z,
            final double extraMargin
    ) {
        for (final FireHazard fire : this.activeFireHazards) {
            if (fire.containsPoint(x, y, z, extraMargin)) {
                return true;
            }
        }
        final ServerLevel level = this.bot.serverLevel();
        final BlockPos feet = BlockPos.containing(x, y + 0.1d, z);
        final BlockState state = level.getBlockState(feet);
        return state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE);
    }

    private boolean isUpcomingPathBlockedByFire() {
        if (this.activeFireHazards.isEmpty() || this.currentPath.isEmpty()) {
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
        if (this.localAreaPenalties.isEmpty() && this.activeFireHazards.isEmpty()) {
            return null;
        }
        if (this.activeFireHazards.isEmpty()) {
            return this.localAreaPenalties;
        }
        final Map<Integer, Double> combined = new HashMap<>(this.localAreaPenalties);
        for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
            for (final FireHazard fire : this.activeFireHazards) {
                if (areaIntersectsFire(area, fire)) {
                    combined.merge(area.id(), 280.0d, Double::sum);
                    break;
                }
            }
        }
        return combined;
    }

    private static boolean areaIntersectsFire(
            final org.cubedstrike.bot.nav.NavArea area,
            final FireHazard fire
    ) {
        return NavMeshPathfinder.areaIntersectsCircle(
                area, fire.x(), fire.y(), fire.z(), fire.radius(), 2.6d);
    }

    private void evacuateFireHazard(final ArenaBotSnapshot arena, final NavMesh navMesh) {
        final BotInputState input = this.bot.input();
        // If our static camp spot is burning, release it so we don't immediately walk back into it.
        if (this.roundAssignedGoal != null
                && this.isPositionInFire(this.roundAssignedGoal.x(), this.roundAssignedGoal.y(),
                this.roundAssignedGoal.z(), 0.5d)) {
            this.releaseReservedSpot();
            this.roundAssignedGoal = null;
        }
        if (navMesh != null) {
            BotPosition bestSafe = null;
            double bestDistSq = Double.MAX_VALUE;
            for (final org.cubedstrike.bot.nav.NavArea area : navMesh.areas()) {
                if (area.flags().contains("AVOID") || Math.abs(area.y() - this.bot.getY()) > 2.0d) {
                    continue;
                }
                if (this.isPositionInFire(area.centerX(), area.y(), area.centerZ(), 1.6d)) {
                    continue;
                }
                final double d2 = horizontalDistSq(
                        this.bot.getX(), this.bot.getZ(), area.centerX(), area.centerZ());
                if (d2 < bestDistSq && d2 <= 144.0d) {
                    bestDistSq = d2;
                    bestSafe = new BotPosition(area.centerX(), area.y(), area.centerZ());
                }
            }
            if (bestSafe != null) {
                final double dx = bestSafe.x() - this.bot.getX();
                final double dz = bestSafe.z() - this.bot.getZ();
                final float yaw = AimController.computeYaw(dx, dz);
                this.aim.stepToward(yaw, 0.0f, this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
                input.yaw = this.aim.yaw();
                input.pitch = 0.0f;
                this.applyWorldMoveInput(dx, dz, input, 1.0f);
                input.sprinting = true;
                input.sneaking = false;
                input.jumping = false;
                this.handleDynamicObstacleAhead(dx, dz, input);
                return;
            }
        }
        final double[] away = this.computeAwayFromFireVector();
        final float yaw = AimController.computeYaw(away[0], away[1]);
        this.aim.stepToward(yaw, 0.0f, this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
        input.yaw = this.aim.yaw();
        input.pitch = 0.0f;
        this.applyWorldMoveInput(away[0], away[1], input, 1.0f);
        input.sprinting = true;
        input.sneaking = false;
        input.jumping = false;
    }

    private double[] computeAwayFromFireVector() {
        double ax = 0.0d;
        double az = 0.0d;
        for (final FireHazard fire : this.activeFireHazards) {
            if (fire.containsPoint(this.bot.getX(), this.bot.getY(), this.bot.getZ(), 1.5d)) {
                final double dx = this.bot.getX() - fire.x();
                final double dz = this.bot.getZ() - fire.z();
                final double len = Math.sqrt(dx * dx + dz * dz);
                if (len > 1e-3d) {
                    ax += dx / len;
                    az += dz / len;
                }
            }
        }
        final double len = Math.sqrt(ax * ax + az * az);
        if (len > 1e-3d) {
            return new double[]{ax / len, az / len};
        }
        final double yawRad = Math.toRadians(this.bot.getYRot());
        return new double[]{Math.sin(yawRad), -Math.cos(yawRad)};
    }

    private float throwJitterForDifficulty() {
        return switch (this.difficulty) {
            case SIMPLE -> 3.5f;
            case NORMAL -> 1.5f;
            case HARD -> 0.6f;
            case PROFESSIONAL -> 0.15f;
            case GOD -> 0.0f;
        };
    }

    private BallisticSolver.Solution solveBallisticSolution(final int slot, final BotPosition target) {
        final ServerLevel level = this.bot.serverLevel();
        final Vec3 eye = this.bot.getEyePosition();
        final float minLobPitch;
        final float pitchStep;
        switch (this.difficulty) {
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
        final String throwId = throwableIdOf(this.bot.getInventory().getItem(slot));
        final boolean isMolotov = throwId != null && throwId.contains("molotov");
        final boolean isFlash = throwId != null && throwId.contains("flash");
        final boolean isHe = throwId != null && throwId.contains("m67");
        final double bounceFactor = isMolotov ? 0.55d : 0.70d;
        final int fuseTicks = isFlash ? 58 : (isHe ? 72 : 85);

        final int bankShotLevel = switch (this.difficulty) {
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
                            this.bot));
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

    private int findThrowableSlot(final String... preferredKeywords) {
        for (final String kw : preferredKeywords) {
            for (int slot = 3; slot <= 6; slot++) {
                final String id = throwableIdOf(this.bot.getInventory().getItem(slot));
                if (id != null && id.contains(kw)) {
                    return slot;
                }
            }
        }
        return -1;
    }

    private static String throwableIdOf(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        final net.minecraft.world.item.component.CustomData custom =
                stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        if (custom == null) {
            return null;
        }
        final net.minecraft.nbt.CompoundTag tag = custom.copyTag();
        if (!tag.contains("ThrowableId")) {
            return null;
        }
        return tag.getString("ThrowableId").toLowerCase(java.util.Locale.ROOT);
    }

    private void beginThrow(final int slot, final BotPosition target) {
        this.activeThrowSlot = slot;
        this.throwTargetPos = target;
        this.throwHoldTicks = 0;
        this.weapons.setAiming(this.bot, false);
        this.bot.selectHotbarSlot(slot);
    }

    private boolean tickActiveThrow(final ArenaBotSnapshot arena, final BotPlayerSnapshot self) {
        if (this.activeThrowSlot < 0 || this.throwTargetPos == null) {
            this.cancelActiveThrow();
            return false;
        }
        final ItemStack stack = this.bot.getInventory().getItem(this.activeThrowSlot);
        final String throwId = throwableIdOf(stack);
        if (stack.isEmpty() || throwId == null) {
            this.finishThrow();
            return false;
        }
        this.bot.selectHotbarSlot(this.activeThrowSlot);
        final BotInputState input = this.bot.input();
        input.resetMovement();

        this.aim.stepToward(
                this.solvedThrowYaw, this.solvedThrowPitch,
                this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
        input.yaw = this.aim.yaw();
        input.pitch = this.aim.pitch();

        this.throwHoldTicks++;
        if (this.throwHoldTicks == 1 || !this.bot.isUsingItem()) {
            this.bot.useMainHandItem();
            return true;
        }
        // Re-solve from the settled stationary eye position at tick 12 so running slide/drift
        // during the pin-pull never shifts the landing spot, and re-verify friendly-flash safety.
        if (this.throwHoldTicks == 12) {
            final BallisticSolver.Solution refined = this.solveBallisticSolution(this.activeThrowSlot, this.throwTargetPos);
            if (refined == null) {
                this.cancelActiveThrow();
                return false;
            }
            final BotPosition refinedLanding = new BotPosition(
                    refined.landingX(), refined.landingY(), refined.landingZ());
            if (throwId.contains("flash") && !this.isFlashThrowSafe(arena, self, refinedLanding)) {
                this.cancelActiveThrow();
                return false;
            }
            final float jitter = this.throwJitterForDifficulty();
            this.throwPredictedLanding = refinedLanding;
            this.throwTrajectory = refined.trajectory();
            this.solvedThrowYaw = refined.yaw() + (float) (this.random.nextGaussian() * jitter);
            this.solvedThrowPitch = Mth.clamp(
                    refined.pitch() + (float) (this.random.nextGaussian() * jitter),
                    -82.0f, 30.0f);
            // Clamp cook target if the refined trajectory has a longer flight time so we never overcook.
            if (this.throwReleaseUsingTicks > 17) {
                this.throwReleaseUsingTicks = Math.min(
                        this.throwReleaseUsingTicks,
                        this.maxUsingTicksForFlight(throwId, refined.flightTicks()));
            }
        }
        // LRTactical throwables require getTicksUsingItem() >= prepare_time (16 ticks)
        // in ThrowableItem#releaseUsing before spawning the projectile entity.
        // High-tier bots may cook flash/m67 longer for airburst pop-flashes / instant HE,
        // but release immediately if taking fire after the pin is pulled.
        final int usingTicks = this.bot.getTicksUsingItem();
        final boolean pinPulled = usingTicks >= 17;
        final boolean isCooking = this.throwReleaseUsingTicks > 17;
        final boolean cookedReady = usingTicks >= this.throwReleaseUsingTicks;
        final boolean overcookGuard = isCooking && pinPulled && usingTicks >= this.throwReleaseUsingTicks + 2;
        final boolean hurtWhileCooking = pinPulled
                && isCooking
                && (this.bot.tickCount - this.bot.lastHurtTick()) <= 4;
        final boolean stationary = this.bot.onGround();
        final float alignTol = isCooking ? 2.5f : 0.5f;
        if ((cookedReady || hurtWhileCooking) && stationary
                && (overcookGuard || this.aim.isAligned(this.solvedThrowYaw, this.solvedThrowPitch, alignTol))) {
            // Zero any residual horizontal velocity so Projectile#shootFromRotation does not add drift.
            this.bot.setDeltaMovement(0.0d, 0.0d, 0.0d);
            this.bot.setYRot(Mth.wrapDegrees(input.yaw));
            this.bot.setXRot(Mth.clamp(input.pitch, -89.0f, 89.0f));
            this.bot.releaseMainHandItem();
            this.beginTrackReleasedProjectile();
            this.finishThrow();
            return false;
        }
        if ((this.throwHoldTicks >= Math.max(30, this.throwReleaseUsingTicks + 8) && pinPulled)
                || overcookGuard
                || hurtWhileCooking) {
            this.bot.setDeltaMovement(0.0d, this.bot.onGround() ? 0.0d : this.bot.getDeltaMovement().y, 0.0d);
            this.bot.setYRot(Mth.wrapDegrees(input.yaw));
            this.bot.setXRot(Mth.clamp(input.pitch, -89.0f, 89.0f));
            this.bot.releaseMainHandItem();
            this.beginTrackReleasedProjectile();
            this.finishThrow();
            return false;
        }
        if (this.throwHoldTicks >= Math.max(40, this.throwReleaseUsingTicks + 20)) {
            this.cancelActiveThrow();
            return false;
        }
        return true;
    }

    private void beginTrackReleasedProjectile() {
        this.trackedThrownEntityId = null;
        this.actualThrowTrail.clear();
        this.trackedThrownTicks = 0;
        final ServerLevel level = this.bot.serverLevel();
        final List<Projectile> found = level.getEntitiesOfClass(
                Projectile.class,
                this.bot.getBoundingBox().inflate(3.0d),
                p -> p.isAlive() && this.bot.equals(p.getOwner()));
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

    private void tickTrackedThrowProjectile() {
        if (this.trackedThrownEntityId == null) {
            return;
        }
        final net.minecraft.world.entity.Entity e = this.bot.serverLevel().getEntity(this.trackedThrownEntityId);
        if (e == null || !e.isAlive() || this.trackedThrownTicks >= 60) {
            this.trackedThrownEntityId = null;
            return;
        }
        this.trackedThrownTicks++;
        this.actualThrowTrail.add(new double[]{e.getX(), e.getY(), e.getZ()});
        if (this.lastReleasedThrowDebug != null) {
            final ThrowDebugSnapshot prev = this.lastReleasedThrowDebug;
            this.lastReleasedThrowDebug = new ThrowDebugSnapshot(
                    prev.throwableId(), prev.intent(), prev.targetPos(),
                    prev.predictedLanding(), prev.trajectory(),
                    List.copyOf(this.actualThrowTrail),
                    prev.holdTicks(), prev.usingTicks(), prev.prepareTicks(),
                    prev.solvedYaw(), prev.solvedPitch(), prev.aligned(), prev.released());
        }
    }

    private void finishThrow() {
        if (this.throwTargetPos != null) {
            this.lastReleasedThrowDebug = new ThrowDebugSnapshot(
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
            this.lastReleasedThrowExpireTick = this.tickCounter + 60;
        }
        this.activeThrowSlot = -1;
        this.throwTargetPos = null;
        this.throwPredictedLanding = null;
        this.throwTrajectory = List.of();
        this.throwHoldTicks = 0;
        this.throwReleaseUsingTicks = 17;
        this.throwCooldownTicks = this.difficulty.throwCooldownTicks();
        this.equipBestWeapon();
        this.weapons.onEquipSlot(this.bot, this.bot.getInventory().selected);
    }

    private void cancelActiveThrow() {
        if (this.activeThrowSlot >= 0) {
            this.bot.stopUsingMainHandItem();
        }
        this.activeThrowSlot = -1;
        this.throwTargetPos = null;
        this.throwHoldTicks = 0;
        this.throwReleaseUsingTicks = 17;
    }

    private int computeTargetLightPenaltyTicks(final BotPlayerSnapshot enemy) {
        if (enemy == null || this.difficulty == BotDifficulty.GOD) {
            return 0;
        }
        // Exempt point-blank silhouettes (<= 4m).
        final double d2 = horizontalDistSq(this.bot.getX(), this.bot.getZ(), enemy.x(), enemy.z());
        if (d2 <= 16.0d) {
            return 0;
        }
        // Exempt enemies who just revealed themselves with muzzle flash / gunshot audio.
        if (this.lastHeardCue != null
                && this.lastHeardCue.kind() == SoundKind.GUNSHOT
                && (this.tickCounter - this.lastHeardCue.tick()) <= 15
                && enemy.uuid().equals(this.lastHeardCue.sourcePlayerId())) {
            return 0;
        }
        final BlockPos samplePos = BlockPos.containing(enemy.x(), enemy.y() + 1.2d, enemy.z());
        final int light = this.bot.serverLevel().getMaxLocalRawBrightness(samplePos);
        return this.difficulty.lowLightReactionPenaltyTicks(light);
    }

    private void clearCombatTarget() {
        this.targetEnemyId = null;
        this.lastKnownEnemyPos = null;
        this.targetFirstSeenMs = 0L;
        this.targetLastSeenMs = 0L;
        this.targetFirstSeenTick = 0;
        this.targetLastSeenTick = -1000;
        this.targetLightPenaltyTicks = 0;
        this.engageAimSwitchTick = 0;
    }

    private static double resolvePlayerHeadY(
            final ServerLevel level,
            final BotPlayerSnapshot target
    ) {
        if (level != null && target != null) {
            final net.minecraft.world.entity.Entity e = level.getEntity(target.uuid());
            if (e instanceof net.minecraft.world.entity.LivingEntity living && living.isAlive()) {
                return living.getEyeY() - 0.05d * living.getScale();
            }
        }
        return target == null ? 0.0d : target.y() + (target.sneaking() ? 1.25d : 1.55d);
    }

    private static double resolvePlayerChestY(
            final ServerLevel level,
            final BotPlayerSnapshot target
    ) {
        if (level != null && target != null) {
            final net.minecraft.world.entity.Entity e = level.getEntity(target.uuid());
            if (e instanceof net.minecraft.world.entity.LivingEntity living && living.isAlive()) {
                return living.getBoundingBox().minY + living.getBbHeight() * 0.62d;
            }
        }
        return target == null ? 0.0d : target.y() + (target.sneaking() ? 0.90d : 1.15d);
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
