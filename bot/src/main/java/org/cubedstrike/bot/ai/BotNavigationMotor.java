// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavConnection;
import org.cubedstrike.bot.nav.NavLinkType;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshManager;
import org.cubedstrike.bot.player.BotInputState;
import org.cubedstrike.bot.player.CsBotPlayer;

import java.util.UUID;

/**
 * Low-level locomotion & obstacle-handling motor for a {@link CsBotPlayer}:
 * projects world-space steering vectors onto local WASD inputs, executes corner-bypass
 * parkour jumps, velocity-adaptive ledge takeoff, air-strafe velocity correction,
 * shoulder wall-sliding, teammate separation, dynamic 1-block obstacle jumps, and
 * pure-geometry door / fence-gate interaction.
 */
public final class BotNavigationMotor {
    private int doorInteractCooldownTicks;

    public void resetForNewRound() {
        this.doorInteractCooldownTicks = 0;
    }

    public void tickDoorInteraction(final CsBotPlayer bot, final double dx, final double dz) {
        if (this.doorInteractCooldownTicks > 0) {
            this.doorInteractCooldownTicks--;
        } else {
            this.tryToggleBlockingDoorAhead(bot, dx, dz);
        }
    }

    /**
     * Projects a desired world-space horizontal vector {@code (ux, uz)} onto the bot's
     * current {@code input.yaw} local axes ({@code forwardImpulse}, {@code strafeImpulse}).
     */
    public static void applyWorldMoveInput(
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
     * Computes the airborne air-strafe steering vector {@code desiredVel - currentVel} so
     * turning jumps naturally apply A/D air control to curve onto the landing platform.
     */
    public static double[] applyAirStrafeCorrection(
            final CsBotPlayer bot,
            final double steerX,
            final double steerZ
    ) {
        if (!bot.onGround() && !bot.onClimbable() && !bot.isInWater()) {
            final Vec3 vel = bot.getDeltaMovement();
            final double corrX = steerX * 0.28d - vel.x;
            final double corrZ = steerZ * 0.28d - vel.z;
            if (corrX * corrX + corrZ * corrZ > 1e-4d) {
                return new double[]{corrX, corrZ};
            }
        }
        return new double[]{steerX, steerZ};
    }

    /**
     * Velocity-adaptive ledge edge probe: returns {@code true} on the last ground tick before
     * the player's trailing foot (0.30 half-width) would step off the ledge next tick.
     */
    public static boolean isLedgeGapAhead(
            final CsBotPlayer bot,
            final ServerLevel level,
            final double steerX,
            final double steerZ
    ) {
        final Vec3 curVel = bot.getDeltaMovement();
        final double horizSpeed = Math.hypot(curVel.x, curVel.z);
        final double edgeProbeDist = Mth.clamp(horizSpeed - 0.16d, 0.04d, 0.16d);
        return !hasSolidFloorUnder(
                level,
                bot.getX() + steerX * edgeProbeDist,
                bot.getY(),
                bot.getZ() + steerZ * edgeProbeDist);
    }

    public static boolean hasSolidFloorUnder(
            final ServerLevel level,
            final double x,
            final double surfaceY,
            final double z
    ) {
        final double minFloorY = surfaceY - 0.35d;
        for (final double yOff : new double[]{-0.05d, -0.35d}) {
            final BlockPos pos = BlockPos.containing(x, surfaceY + yOff, z);
            final VoxelShape shape = level.getBlockState(pos).getCollisionShape(level, pos);
            if (!shape.isEmpty() && (pos.getY() + shape.max(Direction.Axis.Y)) >= minFloorY) {
                return true;
            }
        }
        return false;
    }

    /**
     * Detects whether a wall corner/pillar obstructs the straight jump path from {@code bot} to
     * {@code (targetX, targetY, targetZ)}. If blocked, returns a unit steering vector aimed
     * around the clear exterior side of the corner; once the direct line clears, returns {@code null}.
     */
    public static double[] computeCornerJumpBypassVector(
            final CsBotPlayer bot,
            final ServerLevel level,
            final double targetX,
            final double targetY,
            final double targetZ
    ) {
        final double bx = bot.getX();
        final double bz = bot.getZ();
        final double dx = targetX - bx;
        final double dz = targetZ - bz;
        final double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 1.0d) {
            return null;
        }
        final double dirX = dx / dist;
        final double dirZ = dz / dist;
        final double lx = dirZ;
        final double lz = -dirX;
        final double baseY = Math.max(bot.getY(), targetY);
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        boolean straightBlocked = false;
        final double[] sampleTs = {0.25d, 0.45d, 0.65d};
        final double[] lateralOffsets = {0.0d, 0.28d, -0.28d};
        for (final double t : sampleTs) {
            final double px = bx + dx * t;
            final double pz = bz + dz * t;
            for (final double lat : lateralOffsets) {
                if (isCornerBodyBlocked(level, cursor, px + lx * lat, baseY, pz + lz * lat)) {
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

        int leftClear = 0;
        int rightClear = 0;
        final double[] probeTs = {0.30d, 0.50d, 0.70d};
        final double[] probeOffsets = {0.95d, 1.35d};
        for (final double t : probeTs) {
            final double px = bx + dx * t;
            final double pz = bz + dz * t;
            for (final double off : probeOffsets) {
                if (!isCornerBodyBlocked(level, cursor, px + lx * off, baseY, pz + lz * off)) {
                    leftClear++;
                }
                if (!isCornerBodyBlocked(level, cursor, px - lx * off, baseY, pz - lz * off)) {
                    rightClear++;
                }
            }
        }
        if (leftClear == 0 && rightClear == 0) {
            return null;
        }
        final double clearSign = leftClear >= rightClear ? 1.0d : -1.0d;
        final double swingX = bx + dx * 0.45d + lx * clearSign * 1.15d;
        final double swingZ = bz + dz * 0.45d + lz * clearSign * 1.15d;
        final double sx = swingX - bx;
        final double sz = swingZ - bz;
        final double slen = Math.sqrt(sx * sx + sz * sz);
        return slen > 1e-4d ? new double[]{sx / slen, sz / slen} : null;
    }

    private static boolean isCornerBodyBlocked(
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

    public static float computeTeammateAvoidStrafe(
            final CsBotPlayer bot,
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
        final UUID myId = bot.getUUID();
        final BotPlayerSnapshot self = BotPerception.findPlayer(arena, myId);
        if (self == null) {
            return 0.0f;
        }
        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || other.uuid().equals(myId)
                    || !other.team().equals(self.team())) {
                continue;
            }
            if (Math.abs(other.y() - bot.getY()) > 1.5d) {
                continue;
            }
            final double ox = other.x() - bot.getX();
            final double oz = other.z() - bot.getZ();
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

    public static boolean canCrossStraight(
            final CsBotPlayer bot,
            final double fromX,
            final double fromZ,
            final double toX,
            final double toZ,
            final double surfaceY
    ) {
        final ServerLevel level = bot.serverLevel();
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        final int y = (int) Math.floor(surfaceY + 0.05d);
        final int sx = (int) Math.floor(fromX);
        final int sz = (int) Math.floor(fromZ);
        final int tx = (int) Math.floor(toX);
        final int tz = (int) Math.floor(toZ);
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

    public static void handleDynamicObstacleAhead(
            final CsBotPlayer bot,
            final double dx,
            final double dz,
            final BotInputState input,
            final double strafeOffset
    ) {
        final double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.2d) {
            return;
        }
        final double ux = dx / len;
        final double uz = dz / len;
        final ServerLevel level = bot.serverLevel();
        final double probeY = bot.getY() + 0.65d;

        BlockPos blockingFoot = null;
        for (final double dist : new double[]{0.48d, 0.82d}) {
            final double px = bot.getX() + ux * dist;
            final double pz = bot.getZ() + uz * dist;
            final BlockPos candidate = BlockPos.containing(px, probeY, pz);
            if (candidate.equals(bot.blockPosition())) {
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
        final boolean headClear2 = above2.isEmpty() || above2.min(Direction.Axis.Y) >= 0.85d;
        if (headClear1 && headClear2) {
            input.jumping = true;
            input.sneaking = false;
        } else {
            final double lx = uz;
            final double lz = -ux;
            final boolean leftBlocked = isSolidWallAt(level,
                    bot.getX() + lx * 0.65d, bot.getY(), bot.getZ() + lz * 0.65d);
            final boolean rightBlocked = isSolidWallAt(level,
                    bot.getX() - lx * 0.65d, bot.getY(), bot.getZ() - lz * 0.65d);
            final double escapeSide;
            if (leftBlocked && !rightBlocked) {
                escapeSide = -0.85d;
            } else if (rightBlocked && !leftBlocked) {
                escapeSide = 0.85d;
            } else {
                escapeSide = strafeOffset >= 0.0d ? 0.85d : -0.85d;
            }
            applyWorldMoveInput(lx * escapeSide, lz * escapeSide, input, 0.9f);
        }
    }

    public static double computeWallSlideSteering(
            final CsBotPlayer bot,
            final double ux,
            final double uz
    ) {
        final ServerLevel level = bot.serverLevel();
        final double lx = uz;
        final double lz = -ux;
        final double bx = bot.getX();
        final double by = bot.getY();
        final double bz = bot.getZ();

        final boolean leftNear = isSolidWallAt(level,
                bx + ux * 0.55d + lx * 0.35d, by, bz + uz * 0.55d + lz * 0.35d);
        final boolean rightNear = isSolidWallAt(level,
                bx + ux * 0.55d - lx * 0.35d, by, bz + uz * 0.55d - lz * 0.35d);
        if (leftNear && !rightNear) {
            return -0.75d;
        }
        if (rightNear && !leftNear) {
            return 0.75d;
        }
        final boolean leftFar = isSolidWallAt(level,
                bx + ux * 0.90d + lx * 0.38d, by, bz + uz * 0.90d + lz * 0.38d);
        final boolean rightFar = isSolidWallAt(level,
                bx + ux * 0.90d - lx * 0.38d, by, bz + uz * 0.90d - lz * 0.38d);
        if (leftFar && !rightFar) {
            return -0.45d;
        }
        if (rightFar && !leftFar) {
            return 0.45d;
        }
        return 0.0d;
    }

    public static boolean isSolidWallAt(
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

    public static boolean isPointInsideShape(
            final VoxelShape shape,
            final BlockPos pos,
            final double worldX,
            final double worldY,
            final double worldZ
    ) {
        final double rx = worldX - pos.getX();
        final double ry = worldY - pos.getY();
        final double rz = worldZ - pos.getZ();
        for (final AABB box : shape.toAabbs()) {
            if (rx >= box.minX - 0.02d && rx <= box.maxX + 0.02d
                    && ry >= box.minY - 0.02d && ry <= box.maxY + 0.02d
                    && rz >= box.minZ - 0.02d && rz <= box.maxZ + 0.02d) {
                return true;
            }
        }
        return false;
    }

    private void tryToggleBlockingDoorAhead(final CsBotPlayer bot, final double dx, final double dz) {
        final double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 1e-4d) {
            return;
        }
        final int stepX = Math.abs(dx) >= Math.abs(dz) ? (dx > 0 ? 1 : -1) : 0;
        final int stepZ = Math.abs(dz) > Math.abs(dx) ? (dz > 0 ? 1 : -1) : 0;
        final ServerLevel level = bot.serverLevel();
        final BlockPos cur = bot.blockPosition();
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
                            || (state.getBlock() instanceof FenceGateBlock
                                    && !NavMeshManager.hasHorizontalClearance(shape))
            );
            if (blocked) {
                final BlockHitResult hit = new BlockHitResult(
                        Vec3.atCenterOf(candidate), Direction.UP, candidate, false);
                bot.gameMode.useItemOn(
                        bot, level, bot.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
                if (level.getBlockState(candidate).equals(state)) {
                    state.useWithoutItem(level, bot, hit);
                }
                this.doorInteractCooldownTicks = 15;
                return;
            }
        }
    }
}
