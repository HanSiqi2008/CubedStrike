// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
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

    private final CsBotPlayer bot;
    private final WeaponAdapter weapons;
    private final AimController aim;
    private final Random random;
    private BotDifficulty difficulty;
    private State state = State.IDLE;

    private int lastBoughtRound = -1;
    private int lastRoundNumber = -1;
    private int tickCounter;
    private List<NavMeshPathfinder.PathStep> currentPath = List.of();
    private int pathIndex;
    private BotPosition currentGoal;
    private BotPosition roundAssignedGoal;
    private final Map<Integer, Double> localAreaPenalties = new HashMap<>();
    private int pathReplanCooldown;
    private int stuckEscapeTicks;
    private float stuckEscapeStrafe = 1.0f;

    private UUID targetEnemyId;
    private BotPosition lastKnownEnemyPos;
    private long targetFirstSeenMs;
    private long targetLastSeenMs;
    private int fireCooldownTicks;
    private int reloadCooldownTicks;
    private int doorInteractCooldownTicks;
    private final double strafeOffset;

    public BotBrain(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final BotDifficulty difficulty
    ) {
        this.bot = bot;
        this.weapons = weapons;
        this.difficulty = difficulty;
        this.aim = new AimController(bot.getYRot(), bot.getXRot());
        this.random = new Random(bot.getUUID().getLeastSignificantBits() ^ System.nanoTime());
        this.strafeOffset = (this.random.nextDouble() - 0.5d) * 0.7d;
    }

    public BotDifficulty difficulty() {
        return this.difficulty;
    }

    public void setDifficulty(final BotDifficulty difficulty) {
        if (difficulty != null) {
            this.difficulty = difficulty;
        }
    }

    public State state() {
        return this.state;
    }

    public String debugSummary() {
        final ItemStack held = this.bot.getMainHandItem();
        final int ammo = this.weapons.currentMagazineAmmo(held);
        final boolean reloading = this.weapons.isReloading(this.bot);
        return "state=" + this.state
                + " diff=" + this.difficulty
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
        final BotInputState input = this.bot.input();

        if (arena == null) {
            this.state = State.IDLE;
            this.bot.setFrozen(false);
            input.resetMovement();
            return;
        }

        final BotPlayerSnapshot self = findPlayer(arena, this.bot.getUUID());
        if (self == null || !self.alive() || self.spectator()) {
            this.state = State.DEAD;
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
                this.roundAssignedGoal = null;
                this.localAreaPenalties.clear();
                this.stuckEscapeTicks = 0;
            }
            if (this.lastBoughtRound != arena.roundNumber()) {
                this.lastBoughtRound = arena.roundNumber();
                this.executeRoundBuy(bridge, self);
            }
            this.equipBestWeapon();
            return;
        }

        // LIVE or CHECK phase
        this.bot.setFrozen(false);
        final long nowMs = System.currentTimeMillis();
        final boolean flashed = bridge.remainingFlashMs(this.bot.getUUID()) > 0L;

        // 1. Server-assisted perception with fairness filters (every 2 ticks).
        BotPlayerSnapshot visibleEnemy = null;
        if (!flashed && (this.tickCounter % 2 == 0 || this.targetEnemyId != null)) {
            final List<ActiveSmokeSnapshot> smokes = bridge.activeSmokes(arena.arenaName());
            visibleEnemy = this.findVisibleEnemy(arena, self, smokes, nowMs);
        }

        if (visibleEnemy != null) {
            if (!visibleEnemy.uuid().equals(this.targetEnemyId)) {
                this.targetEnemyId = visibleEnemy.uuid();
                this.targetFirstSeenMs = nowMs;
            }
            this.targetLastSeenMs = nowMs;
            this.lastKnownEnemyPos = visibleEnemy.position();
        } else if (this.targetEnemyId != null && (nowMs - this.targetLastSeenMs) > 3_500L) {
            this.clearCombatTarget();
        }

        // 2. Combat engagement takes priority (unless CT must stick a last-second defuse).
        final boolean mustStickDefuse = "CT".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().remainingSeconds() <= 6
                && this.bot.isMiningBlock();

        if (visibleEnemy != null && !mustStickDefuse) {
            this.state = State.ENGAGE;
            this.bot.abortMining();
            this.bot.stopUsingMainHandItem();
            this.tickEngage(visibleEnemy, nowMs);
            return;
        }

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

        // 4. Objective handling: T plant C4, CT defuse planted C4.
        if ("LIVE".equals(phase)) {
            if (this.tryObjective(arena, self, navMesh)) {
                return;
            }
        }

        // 5. Default navigation: hunt last known enemy, bomb site, or enemy spawn.
        this.state = State.NAVIGATE;
        this.bot.abortMining();
        this.bot.stopUsingMainHandItem();
        this.equipBestWeapon();
        this.tryReloadIfEmpty();

        final BotPosition desiredGoal = this.chooseNavigationGoal(arena, self);
        if (desiredGoal != null) {
            this.navigateToward(desiredGoal, navMesh, false);
        } else {
            input.resetMovement();
        }
    }

    private void executeRoundBuy(final BotHostBridge bridge, final BotPlayerSnapshot self) {
        final boolean hasPrimary = !this.bot.getInventory().getItem(0).isEmpty();
        final List<String> toBuy = BuyStrategy.planPurchases(
                self.money(),
                self.team(),
                this.difficulty,
                hasPrimary,
                bridge.availableShopItems(this.bot.getUUID())
        );
        for (final String itemId : toBuy) {
            bridge.purchaseItem(this.bot.getUUID(), itemId);
        }
    }

    private void tickEngage(final BotPlayerSnapshot enemy, final long nowMs) {
        this.equipBestWeapon();
        final BotInputState input = this.bot.input();

        final double dx = enemy.x() - this.bot.getX();
        final double dz = enemy.z() - this.bot.getZ();
        final double targetYOffset = this.random.nextFloat() < this.difficulty.headshotBias()
                ? (enemy.sneaking() ? 1.25d : 1.55d)
                : (enemy.sneaking() ? 0.90d : 1.15d);
        final double dy = (enemy.y() + targetYOffset) - this.bot.getEyeY();
        final double dist = Math.sqrt(dx * dx + dz * dz);

        final float targetYaw = AimController.computeYaw(dx, dz);
        final float targetPitch = AimController.computePitch(dx, dy, dz);

        this.aim.stepToward(
                targetYaw,
                targetPitch,
                this.difficulty.maxTurnSpeedDegPerSec(),
                this.difficulty.aimNoiseDegrees(),
                this.random
        );
        input.yaw = this.aim.yaw();
        input.pitch = this.aim.pitch();

        // Movement during combat: stop moving at mid-long range so TaCZ uses STAND/AIM accuracy
        // instead of MOVE hip-fire spread.
        if (this.difficulty.counterStrafe() && dist > 4.5d) {
            input.forwardImpulse = 0.0f;
            input.strafeImpulse = 0.0f;
            input.sprinting = false;
            input.sneaking = dist > 18.0d;
        } else {
            input.forwardImpulse = dist > 12.0d ? 0.4f : (dist < 3.5d ? -0.4f : 0.0f);
            input.strafeImpulse = ((this.tickCounter / 12) % 2 == 0) ? 0.55f : -0.55f;
            input.sprinting = false;
            input.sneaking = false;
        }
        input.jumping = false;

        final ItemStack held = this.bot.getMainHandItem();
        if (this.weapons.isGun(held)) {
            final int ammo = this.weapons.currentMagazineAmmo(held);
            if (ammo == 0 || this.weapons.isReloading(this.bot)) {
                this.weapons.setAiming(this.bot, false);
                this.tryReloadIfEmpty();
                return;
            }
            if (this.reloadCooldownTicks > 0) {
                this.reloadCooldownTicks--;
            }

            if (this.difficulty.useAds() && dist > 8.0d) {
                this.weapons.setAiming(this.bot, true);
            } else {
                this.weapons.setAiming(this.bot, false);
            }

            final boolean reacted = (nowMs - this.targetFirstSeenMs) >= this.difficulty.reactionTimeMs();
            final float alignTol = Math.max(2.5f, this.difficulty.aimNoiseDegrees() * 2.0f);
            if (reacted && this.aim.isAligned(targetYaw, targetPitch, alignTol)) {
                if (this.fireCooldownTicks <= 0) {
                    this.weapons.shoot(this.bot, input.pitch, input.yaw);
                    this.fireCooldownTicks = this.difficulty == BotDifficulty.EXPERT ? 2 : 3;
                } else {
                    this.fireCooldownTicks--;
                }
            }
        } else if (dist <= 3.2d && this.fireCooldownTicks <= 0) {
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

    private boolean tryObjective(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh
    ) {
        final C4BotSnapshot c4 = arena.c4();

        // T carrying C4: move to nearest bomb site and eat golden apple to plant.
        if ("T".equals(self.team())
                && c4.state() == C4BotSnapshot.State.CARRIED
                && this.bot.getUUID().equals(c4.carrierId())
                && !arena.c4PlantZones().isEmpty()) {
            final BotPosition site = nearestPoint(arena.c4PlantZones(),
                    this.bot.getX(), this.bot.getY(), this.bot.getZ());
            final double distSq = horizontalDistSq(this.bot.getX(), this.bot.getZ(), site.x(), site.z());
            final double plantRange = Math.max(1.5d, arena.c4PlantRadius() - 0.5d);
            if (distSq <= plantRange * plantRange) {
                this.state = State.PLANT_C4;
                this.bot.input().resetMovement();
                this.bot.selectHotbarSlot(5); // InventoryType.SPECIAL
                this.bot.useMainHandItem();
                return true;
            }
            this.state = State.NAVIGATE;
            this.navigateToward(site, navMesh, false);
            return true;
        }

        // CT when C4 is planted: move to C4 obsidian and mine it to defuse.
        if ("CT".equals(self.team())
                && c4.state() == C4BotSnapshot.State.PLANTED
                && c4.position() != null) {
            final BotPosition c4Pos = c4.position();
            final double dx = c4Pos.x() - this.bot.getX();
            final double dy = c4Pos.y() - this.bot.getY();
            final double dz = c4Pos.z() - this.bot.getZ();
            final double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq <= 10.5d) {
                this.state = State.DEFUSE_C4;
                this.bot.input().resetMovement();
                this.bot.selectHotbarSlot(5); // InventoryType.SPECIAL (defuser)
                final float yaw = AimController.computeYaw(dx, dz);
                final float pitch = AimController.computePitch(dx, (c4Pos.y() + 0.5d) - this.bot.getEyeY(), dz);
                this.aim.stepToward(yaw, pitch, this.difficulty.maxTurnSpeedDegPerSec(), 0.0f, null);
                this.bot.input().yaw = this.aim.yaw();
                this.bot.input().pitch = this.aim.pitch();
                this.bot.tickMineBlock(BlockPos.containing(c4Pos.x(), c4Pos.y(), c4Pos.z()));
                return true;
            }
            this.bot.abortMining();
            this.state = State.NAVIGATE;
            this.navigateToward(c4Pos, navMesh, false);
            return true;
        }

        return false;
    }

    private BotPosition chooseNavigationGoal(
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        if (this.lastKnownEnemyPos != null) {
            return this.lastKnownEnemyPos;
        }
        if ("T".equals(self.team())
                && arena.c4().state() == C4BotSnapshot.State.PLANTED
                && arena.c4().position() != null) {
            return arena.c4().position();
        }
        // Pick a fresh random objective per round, and rotate to another site/spawn once reached.
        if (this.roundAssignedGoal != null
                && horizontalDistSq(this.bot.getX(), this.bot.getZ(),
                this.roundAssignedGoal.x(), this.roundAssignedGoal.z()) < 6.25d) {
            this.roundAssignedGoal = null;
        }
        if (this.roundAssignedGoal == null) {
            final List<BotPosition> candidates = new java.util.ArrayList<>();
            candidates.addAll(arena.c4PlantZones());
            if ("T".equals(self.team())) {
                candidates.addAll(arena.ctSpawns());
            } else if ("CT".equals(self.team())) {
                candidates.addAll(arena.tSpawns());
            }
            if (!candidates.isEmpty()) {
                this.roundAssignedGoal = candidates.get(this.random.nextInt(candidates.size()));
            }
        }
        return this.roundAssignedGoal;
    }

    private void navigateToward(
            final BotPosition goal,
            final NavMesh navMesh,
            final boolean sneak
    ) {
        final BotInputState input = this.bot.input();
        if (this.pathReplanCooldown > 0) {
            this.pathReplanCooldown--;
        }

        // Brief back-up + strafe escape if stuck against a corner.
        if (this.stuckEscapeTicks > 0) {
            this.stuckEscapeTicks--;
            input.forwardImpulse = -0.6f;
            input.strafeImpulse = this.stuckEscapeStrafe * 0.8f;
            input.sprinting = false;
            input.sneaking = false;
            input.jumping = (this.stuckEscapeTicks % 4 == 0);
            return;
        }

        final boolean goalChanged = this.currentGoal == null
                || this.currentGoal.distanceSquared(goal) > 4.0d;
        final boolean stuckReplan = this.bot.stuckTicks() >= 25;

        if (stuckReplan && !this.currentPath.isEmpty() && this.pathIndex < this.currentPath.size()) {
            final int stuckAreaId = this.currentPath.get(this.pathIndex).areaId();
            this.localAreaPenalties.merge(stuckAreaId, 45.0d, Double::sum);
            this.stuckEscapeTicks = 8;
            this.stuckEscapeStrafe = this.random.nextBoolean() ? 1.0f : -1.0f;
            this.bot.resetStuckTicks();
            this.currentPath = List.of();
            return;
        }

        if (navMesh != null && (goalChanged || this.currentPath.isEmpty()
                || this.pathReplanCooldown == 0)) {
            this.currentGoal = goal;
            this.currentPath = NavMeshPathfinder.findPath(
                    navMesh,
                    this.bot.getX(), this.bot.getY(), this.bot.getZ(),
                    goal.x(), goal.y(), goal.z(),
                    this.localAreaPenalties.isEmpty() ? null : this.localAreaPenalties
            );
            this.pathIndex = 0;
            this.pathReplanCooldown = 25;
        }

        double waypointX = goal.x();
        double waypointY = goal.y();
        double waypointZ = goal.z();
        NavLinkType linkType = NavLinkType.WALK;

        if (!this.currentPath.isEmpty() && this.pathIndex < this.currentPath.size()) {
            NavMeshPathfinder.PathStep step = this.currentPath.get(this.pathIndex);
            // Advance immediately if we are already inside step's NavArea (prevents circling
            // back to touch a wide edge's fixed portal midpoint!) or within 1.2 blocks.
            while (this.pathIndex < this.currentPath.size() - 1) {
                final org.cubedstrike.bot.nav.NavArea stepArea =
                        navMesh == null ? null : navMesh.area(step.areaId());
                final boolean insideArea = stepArea != null
                        && stepArea.contains(this.bot.getX(), this.bot.getY(), this.bot.getZ());
                final boolean nearPortal = horizontalDistSq(
                        this.bot.getX(), this.bot.getZ(), step.x(), step.z()) < 1.5d;
                if (!insideArea && !nearPortal) {
                    break;
                }
                this.pathIndex++;
                step = this.currentPath.get(this.pathIndex);
            }
            linkType = step.linkType();
            final org.cubedstrike.bot.nav.NavArea targetArea =
                    navMesh == null ? null : navMesh.area(step.areaId());
            if (targetArea != null && this.pathIndex < this.currentPath.size() - 1) {
                // Aim for the closest point inside targetArea (inset 0.5 blocks from walls)
                // instead of forcing a detour to a wide edge's midpoint.
                final double minX = targetArea.minX() + 0.5d;
                final double maxX = Math.max(minX, targetArea.maxX() + 0.5d);
                final double minZ = targetArea.minZ() + 0.5d;
                final double maxZ = Math.max(minZ, targetArea.maxZ() + 0.5d);
                waypointX = Mth.clamp(this.bot.getX(), minX, maxX);
                waypointZ = Mth.clamp(this.bot.getZ(), minZ, maxZ);
                waypointY = targetArea.y();
            } else {
                waypointX = step.x();
                waypointY = step.y();
                waypointZ = step.z();
            }
        }

        final double dx = waypointX - this.bot.getX();
        final double dz = waypointZ - this.bot.getZ();
        final double horizDistSq = dx * dx + dz * dz;
        if (horizDistSq < 0.8d) {
            input.resetMovement();
            return;
        }

        final float moveYaw = AimController.computeYaw(dx, dz);
        this.aim.stepToward(moveYaw, 0.0f, this.difficulty.maxTurnSpeedDegPerSec() * 0.8f, 0.0f, null);
        input.yaw = this.aim.yaw();
        input.pitch = this.aim.pitch();
        input.forwardImpulse = 1.0f;
        input.strafeImpulse = this.bot.stuckTicks() > 10 ? (float) Math.signum(this.strafeOffset) : 0.0f;
        input.sneaking = sneak || linkType == NavLinkType.CROUCH;
        input.sprinting = !input.sneaking && horizDistSq > 9.0d;
        input.jumping = linkType == NavLinkType.JUMP
                || (linkType != NavLinkType.WALK && (waypointY - this.bot.getY()) > 0.65d)
                || this.bot.stuckTicks() > 10;

        // Pure-geometry door interaction: only toggle a hand-openable door if its CURRENT
        // collision box physically blocks our forward movement edge (never reads DoorBlock.OPEN).
        if (this.doorInteractCooldownTicks > 0) {
            this.doorInteractCooldownTicks--;
        } else {
            this.tryToggleBlockingDoorAhead(dx, dz);
        }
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
            if (!shape.isEmpty() && NavMeshManager.isEdgeBlocked(shape, dirX, dirZ)) {
                final BlockHitResult hit = new BlockHitResult(
                        Vec3.atCenterOf(candidate), Direction.UP, candidate, false);
                this.bot.gameMode.useItemOn(
                        this.bot, level, this.bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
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
        double bestDistSq = Double.MAX_VALUE;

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
            if (distSq > 64.0d * 64.0d || distSq >= bestDistSq) {
                continue;
            }

            // FOV check (also allow close-range hearing awareness for non-sneaking enemies).
            final float yawToEnemy = AimController.computeYaw(dx, dz);
            final float yawDiff = Math.abs(Mth.wrapDegrees(yawToEnemy - this.bot.getYRot()));
            final boolean heardClose = this.difficulty.hearingEnabled()
                    && !other.sneaking() && distSq <= 14.0d * 14.0d;
            if (yawDiff > halfFov && !heardClose) {
                continue;
            }

            final Vec3 targetHead = new Vec3(other.x(), other.y() + (other.sneaking() ? 1.25d : 1.55d), other.z());
            final Vec3 targetChest = new Vec3(other.x(), other.y() + 1.0d, other.z());

            if (isOccludedBySmoke(eyePos, targetChest, smokes, nowMs)) {
                continue;
            }
            if (hasLineOfSight(level, eyePos, targetHead) || hasLineOfSight(level, eyePos, targetChest)) {
                bestDistSq = distSq;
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
            return;
        }
        if (this.weapons.isReloading(this.bot)) {
            return;
        }
        if (this.reloadCooldownTicks <= 0) {
            // Ensure TaCZ currentGunItem is bound to the active slot before calling reload(),
            // and retry every 5 ticks so post-shot shootCoolDown() never swallows the reload.
            this.weapons.reload(this.bot);
            this.reloadCooldownTicks = 5;
        } else {
            this.reloadCooldownTicks--;
        }
    }

    private void equipBestWeapon() {
        // CubedStrike fixed slots: 0 = MAIN, 1 = SUB
        final ItemStack main = this.bot.getInventory().getItem(0);
        if (!main.isEmpty()) {
            if (this.bot.getInventory().selected != 0) {
                this.bot.selectHotbarSlot(0);
                this.weapons.onEquipSlot(this.bot, 0);
            }
            return;
        }
        final ItemStack sub = this.bot.getInventory().getItem(1);
        if (!sub.isEmpty() && this.bot.getInventory().selected != 1) {
            this.bot.selectHotbarSlot(1);
            this.weapons.onEquipSlot(this.bot, 1);
        }
    }

    private void clearCombatTarget() {
        this.targetEnemyId = null;
        this.lastKnownEnemyPos = null;
        this.targetFirstSeenMs = 0L;
        this.targetLastSeenMs = 0L;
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
