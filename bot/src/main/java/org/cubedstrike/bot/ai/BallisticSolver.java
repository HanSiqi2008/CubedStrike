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
    /**
     * Effective launch speed of LRTactical throwables (m67 / flash / smoke / molotov).
     * JSON configures {@code initial_speed = 1.1}, but LRTactical's {@code createEntity} passes
     * the grenade entity itself as the {@code shooter} argument to {@code shootFromRotation(e, ...)},
     * which adds {@code e.getKnownMovement()} (= its freshly set velocity) back onto itself,
     * doubling the actual launch speed to {@code 2.20} blocks/tick.
     */
    public static final double DEFAULT_INITIAL_SPEED = 2.2d;
    public static final double DEFAULT_GRAVITY = 0.07d;
    public static final double DEFAULT_DRAG = 0.99d;
    private static final int MAX_SIM_TICKS = 75;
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

    public record Solution(
            float yaw,
            float pitch,
            double missDistanceSq,
            double landingX,
            double landingY,
            double landingZ,
            java.util.List<double[]> trajectory,
            int flightTicks
    ) {
        public Solution(final float yaw, final float pitch, final double missDistanceSq) {
            this(yaw, pitch, missDistanceSq, 0.0d, 0.0d, 0.0d, java.util.List.of(), 0);
        }

        public Solution(
                final float yaw,
                final float pitch,
                final double missDistanceSq,
                final double landingX,
                final double landingY,
                final double landingZ,
                final java.util.List<double[]> trajectory
        ) {
            this(yaw, pitch, missDistanceSq, landingX, landingY, landingZ, trajectory, 0);
        }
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
        return solveBounceThrow(
                eyeX, eyeY, eyeZ,
                targetX, targetY, targetZ,
                initialSpeed, gravity, drag,
                brokeOnGround, bounceFactor, fuseTicks,
                minLobPitch, pitchStep,
                2,
                collider
        );
    }

    /**
     * Two-stage bounce-aware ballistic solver:
     * <ol>
     *   <li>Stage 1 sweeps launch pitch along the direct yaw toward the target (flat throws,
     *       back-wall rebounds, and high wall-clearing lobs).</li>
     *   <li>Stage 2 (when {@code bankShotLevel > 0} and Stage 1 found no strong direct/lob solution)
     *       sweeps lateral yaw offsets to discover wall-bounce bank shots around corners and through
     *       doorways, followed by a local (yaw, pitch) refinement pass.</li>
     * </ol>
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
            final int bankShotLevel,
            final RaycastCollider collider
    ) {
        final double dx = targetX - eyeX;
        final double dz = targetZ - eyeZ;
        if (dx * dx + dz * dz < 1.0d) {
            return Optional.empty();
        }
        final float baseYaw = AimController.computeYaw(dx, dz);
        final float step = Math.max(1.0f, pitchStep);
        final int maxTicks = Math.max(20, Math.min(85, fuseTicks));
        final double maxAcceptableMissSq = 2.6d * 2.6d;

        SimResult best = null;

        // Stage 1: direct vertical plane sweep (flat throws, back-wall bounces, high lobs).
        for (float pitch = 15.0f; pitch >= minLobPitch; pitch -= step) {
            final SimResult cand = simulateCandidate(
                    eyeX, eyeY, eyeZ,
                    targetX, targetY, targetZ,
                    baseYaw, pitch,
                    initialSpeed, gravity, drag,
                    brokeOnGround, bounceFactor, fuseTicks, maxTicks,
                    maxAcceptableMissSq, false, 0.0d, collider);
            if (cand != null && (best == null || cand.score < best.score)) {
                best = cand;
            }
        }

        // Stage 2: lateral bank-shot (corner wall-bounce) search when direct/lob failed or is poor.
        if (bankShotLevel > 0 && collider != null && (best == null || best.score > 2.25d)) {
            final float[] yawOffsets = switch (bankShotLevel) {
                case 1 -> new float[]{-18.0f, 18.0f, -34.0f, 34.0f};
                case 2 -> new float[]{-14.0f, 14.0f, -26.0f, 26.0f, -40.0f, 40.0f, -54.0f, 54.0f};
                default -> new float[]{-10.0f, 10.0f, -20.0f, 20.0f, -32.0f, 32.0f, -45.0f, 45.0f, -60.0f, 60.0f};
            };
            final float bankMinPitch = Math.max(minLobPitch, -38.0f);
            final float bankPitchStep = bankShotLevel >= 3 ? 4.0f : 6.0f;
            SimResult bestBank = null;

            for (final float yawOff : yawOffsets) {
                final float candYaw = AimController.wrapDegrees(baseYaw + yawOff);
                for (float pitch = 8.0f; pitch >= bankMinPitch; pitch -= bankPitchStep) {
                    final SimResult cand = simulateCandidate(
                            eyeX, eyeY, eyeZ,
                            targetX, targetY, targetZ,
                            candYaw, pitch,
                            initialSpeed, gravity, drag,
                            brokeOnGround, bounceFactor, fuseTicks, maxTicks,
                            maxAcceptableMissSq, true, 0.35d, collider);
                    if (cand != null && (bestBank == null || cand.score < bestBank.score)) {
                        bestBank = cand;
                    }
                }
            }

            // Local fine-tuning pass around the best coarse bank-shot angle.
            if (bestBank != null) {
                final float centerYaw = bestBank.yaw;
                final float centerPitch = bestBank.pitch;
                for (float dy = -4.0f; dy <= 4.0f; dy += 2.0f) {
                    final float refinedYaw = AimController.wrapDegrees(centerYaw + dy);
                    for (float dp = -4.0f; dp <= 4.0f; dp += 2.0f) {
                        final float refinedPitch = Math.max(minLobPitch, Math.min(15.0f, centerPitch + dp));
                        final SimResult refined = simulateCandidate(
                                eyeX, eyeY, eyeZ,
                                targetX, targetY, targetZ,
                                refinedYaw, refinedPitch,
                                initialSpeed, gravity, drag,
                                brokeOnGround, bounceFactor, fuseTicks, maxTicks,
                                maxAcceptableMissSq, true, 0.35d, collider);
                        if (refined != null && refined.score < bestBank.score) {
                            bestBank = refined;
                        }
                    }
                }
                if (best == null || bestBank.score < best.score) {
                    best = bestBank;
                }
            }
        }

        if (best == null) {
            return Optional.empty();
        }
        return Optional.of(new Solution(
                best.yaw, best.pitch, best.score,
                best.landX, best.landY, best.landZ, best.trail, best.flightTicks));
    }

    private record SimResult(
            float yaw,
            float pitch,
            double score,
            double landX,
            double landY,
            double landZ,
            java.util.List<double[]> trail,
            int flightTicks
    ) {
    }

    private static SimResult simulateCandidate(
            final double eyeX,
            final double eyeY,
            final double eyeZ,
            final double targetX,
            final double targetY,
            final double targetZ,
            final float yaw,
            final float pitch,
            final double initialSpeed,
            final double gravity,
            final double drag,
            final boolean brokeOnGround,
            final double bounceFactor,
            final int fuseTicks,
            final int maxTicks,
            final double maxAcceptableMissSq,
            final boolean requireBounce,
            final double extraPenalty,
            final RaycastCollider collider
    ) {
        final double yawRad = Math.toRadians(yaw);
        final double sinYaw = Math.sin(yawRad);
        final double cosYaw = Math.cos(yawRad);
        final double pitchRad = Math.toRadians(pitch);
        final double cosPitch = Math.cos(pitchRad);
        final double sinPitch = Math.sin(pitchRad);

        double vx = -sinYaw * cosPitch * initialSpeed;
        double vy = -sinPitch * initialSpeed;
        double vz = cosYaw * cosPitch * initialSpeed;

        double x = eyeX;
        double y = eyeY - 0.1d;
        double z = eyeZ;

        boolean landedOrHit = false;
        int bounces = 0;
        int simTicks = 0;
        final java.util.List<double[]> trail = new java.util.ArrayList<>(24);
        trail.add(new double[]{x, y, z});

        for (int tick = 0; tick < maxTicks; tick++) {
            simTicks = tick + 1;
            final double nx = x + vx;
            final double ny = y + vy;
            final double nz = z + vz;

            final HitInfo hit = collider == null ? null : collider.raycast(x, y, z, nx, ny, nz);
            if (hit != null) {
                if (bounces == 0
                        && distSq(eyeX, eyeY - 0.1d, eyeZ, hit.x(), hit.y(), hit.z()) < 2.2d * 2.2d
                        && distSq(targetX, targetY, targetZ, hit.x(), hit.y(), hit.z()) > 3.5d * 3.5d) {
                    return null;
                }
                // Match LRTactical's doMultiBounce pos.lerp(hitLoc, 0.8) backoff for closer post-bounce parity.
                x = x + (hit.x() - x) * 0.8d + hit.nx() * 0.01d;
                y = y + (hit.y() - y) * 0.8d + hit.ny() * 0.01d;
                z = z + (hit.z() - z) * 0.8d + hit.nz() * 0.01d;
                trail.add(new double[]{x, y, z});
                landedOrHit = true;
                if (brokeOnGround && hit.ny() > 0.5d) {
                    break;
                }
                // Exact match to LRTactical ThrowableItemEntity#bounce(Direction, Vec3):
                // - X/Z wall: normal *= -bounceFactor / 1.5, tangents *= bounceFactor
                // - Y floor/ceiling: vy *= -bounceFactor / 2.5 (clamped to 0 if < gravity),
                //   horizontal *= bounceFactor
                if (Math.abs(hit.nx()) > 0.5d) {
                    vx *= -bounceFactor / 1.5d;
                    vy *= bounceFactor;
                    vz *= bounceFactor;
                } else if (Math.abs(hit.ny()) > 0.5d) {
                    vx *= bounceFactor;
                    vy *= -bounceFactor / 2.5d;
                    vz *= bounceFactor;
                    if (vy < gravity) {
                        vy = 0.0d;
                    }
                } else {
                    vx *= bounceFactor;
                    vy *= bounceFactor;
                    vz *= -bounceFactor / 1.5d;
                }
                bounces++;
                if (vx * vx + vy * vy + vz * vz < 0.008d || bounces >= 10) {
                    break;
                }
            } else {
                x = nx;
                y = ny;
                z = nz;
                if ((tick & 1) == 1) {
                    trail.add(new double[]{x, y, z});
                }
            }

            vx *= drag;
            vy = vy * drag - gravity;
            vz *= drag;
        }

        if (requireBounce && bounces == 0) {
            return null;
        }
        if (!landedOrHit && fuseTicks > maxTicks) {
            return null;
        }
        final double finalMissSq = distSq(targetX, targetY, targetZ, x, y, z);
        if (finalMissSq >= maxAcceptableMissSq) {
            return null;
        }
        final double highLobPenalty = Math.max(0.0d, -pitch - 25.0d) * 0.05d;
        final double score = finalMissSq + highLobPenalty + extraPenalty;
        trail.add(new double[]{x, y, z});
        return new SimResult(yaw, pitch, score, x, y, z, trail, simTicks);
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
                -80.0f, 2.0f,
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
