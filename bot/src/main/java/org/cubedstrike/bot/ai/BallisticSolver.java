// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.Optional;

/**
 * Discrete ballistic trajectory solver for Minecraft / LRTactical throwables.
 *
 * <p>Sweeps candidate launch pitch angles using Minecraft's per-tick projectile integration
 * (velocity + drag + gravity) with optional world block collision checks so bots can lob
 * grenades, flashes, smokes, and molotovs accurately over walls while avoiding throwing
 * into nearby doorframes or low ceilings.</p>
 */
public final class BallisticSolver {
    public static final double DEFAULT_INITIAL_SPEED = 1.1d;
    public static final double DEFAULT_GRAVITY = 0.07d;
    public static final double DEFAULT_DRAG = 0.99d;
    private static final int MAX_SIM_TICKS = 55;
    private static final double MIN_SAFE_HIT_DIST_SQ = 3.5d * 3.5d;
    private static final double MAX_ACCEPTABLE_MISS_DIST_SQ = 3.5d * 3.5d;

    @FunctionalInterface
    public interface SegmentCollision {
        boolean isBlocked(double x1, double y1, double z1, double x2, double y2, double z2);
    }

    public record HitInfo(double x, double y, double z, double nx, double ny, double nz) {
    }

    @FunctionalInterface
    public interface RaycastCollider {
        HitInfo raycast(double x1, double y1, double z1, double x2, double y2, double z2);
    }

    public record Solution(float yaw, float pitch, double missDistanceSq) {
    }

    private BallisticSolver() {
    }

    /**
     * Bounce-aware ballistic solver matching LRTactical's exact {@code ThrowableItemEntity} physics:
     * launch from {@code eyeY - 0.1}, per-tick raycast bounce ({@code bounceFactor}), air drag
     * ({@code 0.99}), gravity ({@code 0.07}), and landing/detonation evaluation (never counts a
     * mid-air fly-by that rolls far past the target).
     */
    public static Optional<Solution> solveBounceThrow(
            final double eyeX,
            final double eyeY,
            final double eyeZ,
            final double targetX,
            final double targetY,
            final double targetZ,
            final double initialSpeed,
            final double gravity,
            final double drag,
            final boolean brokeOnGround,
            final double bounceFactor,
            final int fuseTicks,
            final float minLobPitch,
            final float pitchStep,
            final RaycastCollider collider
    ) {
        final double dx = targetX - eyeX;
        final double dz = targetZ - eyeZ;
        if (dx * dx + dz * dz < 1.0d) {
            return Optional.empty();
        }
        final float yaw = AimController.computeYaw(dx, dz);
        final double yawRad = Math.toRadians(yaw);
        final double sinYaw = Math.sin(yawRad);
        final double cosYaw = Math.cos(yawRad);
        final float step = Math.max(1.0f, pitchStep);
        final int maxTicks = Math.max(20, Math.min(85, fuseTicks));

        float bestPitch = Float.NaN;
        double bestMissSq = 2.6d * 2.6d;

        for (float pitch = 15.0f; pitch >= minLobPitch; pitch -= step) {
            final double pitchRad = Math.toRadians(pitch);
            final double cosPitch = Math.cos(pitchRad);
            final double sinPitch = Math.sin(pitchRad);

            double vx = -sinYaw * cosPitch * initialSpeed;
            double vy = -sinPitch * initialSpeed;
            double vz = cosYaw * cosPitch * initialSpeed;

            double x = eyeX;
            double y = eyeY - 0.1d;
            double z = eyeZ;

            boolean unsafeEarlyHit = false;
            boolean landedOrHit = false;
            int bounces = 0;

            for (int tick = 0; tick < maxTicks; tick++) {
                final double nx = x + vx;
                final double ny = y + vy;
                final double nz = z + vz;

                final HitInfo hit = collider == null ? null : collider.raycast(x, y, z, nx, ny, nz);
                if (hit != null) {
                    if (bounces == 0
                            && distSq(eyeX, eyeY - 0.1d, eyeZ, hit.x(), hit.y(), hit.z()) < 2.5d * 2.5d
                            && distSq(targetX, targetY, targetZ, hit.x(), hit.y(), hit.z()) > 3.5d * 3.5d) {
                        unsafeEarlyHit = true;
                        break;
                    }
                    x = hit.x() + hit.nx() * 0.02d;
                    y = hit.y() + hit.ny() * 0.02d;
                    z = hit.z() + hit.nz() * 0.02d;
                    landedOrHit = true;
                    if (brokeOnGround && hit.ny() > 0.5d) {
                        break;
                    }
                    final double dot = vx * hit.nx() + vy * hit.ny() + vz * hit.nz();
                    vx = (vx - 2.0d * dot * hit.nx()) * bounceFactor;
                    vy = (vy - 2.0d * dot * hit.ny()) * bounceFactor;
                    vz = (vz - 2.0d * dot * hit.nz()) * bounceFactor;
                    bounces++;
                    if (vx * vx + vy * vy + vz * vz < 0.015d || bounces >= 8) {
                        break;
                    }
                } else {
                    x = nx;
                    y = ny;
                    z = nz;
                }

                vx *= drag;
                vy = vy * drag - gravity;
                vz *= drag;
            }

            if (unsafeEarlyHit) {
                continue;
            }
            if (!landedOrHit && fuseTicks > maxTicks) {
                continue;
            }
            final double finalMissSq = distSq(targetX, targetY, targetZ, x, y, z);
            if (finalMissSq < bestMissSq) {
                bestMissSq = finalMissSq;
                bestPitch = pitch;
            }
        }

        if (Float.isNaN(bestPitch)) {
            return Optional.empty();
        }
        return Optional.of(new Solution(yaw, bestPitch, bestMissSq));
    }

    public static Optional<Solution> solveThrow(
            final double eyeX,
            final double eyeY,
            final double eyeZ,
            final double targetX,
            final double targetY,
            final double targetZ,
            final SegmentCollision collision
    ) {
        return solveThrow(
                eyeX, eyeY, eyeZ,
                targetX, targetY, targetZ,
                DEFAULT_INITIAL_SPEED, DEFAULT_GRAVITY, DEFAULT_DRAG,
                -60.0f, 2.5f,
                collision
        );
    }

    public static Optional<Solution> solveThrow(
            final double eyeX,
            final double eyeY,
            final double eyeZ,
            final double targetX,
            final double targetY,
            final double targetZ,
            final double initialSpeed,
            final double gravity,
            final double drag,
            final float minLobPitch,
            final float pitchStep,
            final SegmentCollision collision
    ) {
        final double dx = targetX - eyeX;
        final double dz = targetZ - eyeZ;
        if (dx * dx + dz * dz < 1.0d) {
            return Optional.empty();
        }
        final float yaw = AimController.computeYaw(dx, dz);
        final double yawRad = Math.toRadians(yaw);
        final double sinYaw = Math.sin(yawRad);
        final double cosYaw = Math.cos(yawRad);
        final float step = Math.max(1.0f, pitchStep);

        float bestPitch = Float.NaN;
        double bestMissSq = MAX_ACCEPTABLE_MISS_DIST_SQ;

        // Sweep from low flat throws (+10 deg) up to minLobPitch (e.g. -62 deg for PRO wall-clearing lobs).
        for (float pitch = 10.0f; pitch >= minLobPitch; pitch -= step) {
            final double pitchRad = Math.toRadians(pitch);
            final double cosPitch = Math.cos(pitchRad);
            final double sinPitch = Math.sin(pitchRad);

            double vx = -sinYaw * cosPitch * initialSpeed;
            double vy = -sinPitch * initialSpeed;
            double vz = cosYaw * cosPitch * initialSpeed;

            double x = eyeX;
            double y = eyeY;
            double z = eyeZ;

            double closestToTargetSq = Double.MAX_VALUE;
            boolean unsafeEarlyHit = false;

            for (int tick = 0; tick < MAX_SIM_TICKS; tick++) {
                final double nx = x + vx;
                final double ny = y + vy;
                final double nz = z + vz;

                if (collision != null && collision.isBlocked(x, y, z, nx, ny, nz)) {
                    final double hitFromEyeSq = distSq(eyeX, eyeY, eyeZ, x, y, z);
                    final double hitToTargetSq = distSq(targetX, targetY, targetZ, x, y, z);
                    if (hitFromEyeSq < MIN_SAFE_HIT_DIST_SQ && hitToTargetSq > 4.0d) {
                        unsafeEarlyHit = true;
                    } else if (hitToTargetSq < closestToTargetSq) {
                        closestToTargetSq = hitToTargetSq;
                    }
                    break;
                }

                x = nx;
                y = ny;
                z = nz;

                final double dSq = distSq(targetX, targetY, targetZ, x, y, z);
                if (dSq < closestToTargetSq) {
                    closestToTargetSq = dSq;
                }
                if (y < targetY - 6.0d && vy < 0.0d) {
                    break;
                }

                vx *= drag;
                vy = vy * drag - gravity;
                vz *= drag;
            }

            if (!unsafeEarlyHit && closestToTargetSq < bestMissSq) {
                bestMissSq = closestToTargetSq;
                bestPitch = pitch;
            }
        }

        if (Float.isNaN(bestPitch)) {
            return Optional.empty();
        }
        return Optional.of(new Solution(yaw, bestPitch, bestMissSq));
    }

    private static double distSq(
            final double x1, final double y1, final double z1,
            final double x2, final double y2, final double z2
    ) {
        final double dx = x1 - x2;
        final double dy = y1 - y2;
        final double dz = z1 - z2;
        return dx * dx + dy * dy + dz * dz;
    }
}
