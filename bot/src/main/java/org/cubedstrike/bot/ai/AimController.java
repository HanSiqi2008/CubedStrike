// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.Random;

/**
 * Critically-damped angular controller for responsive, human-like yaw/pitch tracking
 * without overshoot or sluggish tail-settling.
 */
public final class AimController {
    private static final float DT = 0.05f; // 1 server tick = 50 ms
    private static final float GAIN = 0.72f;

    private float currentYaw;
    private float currentPitch;
    private float noiseYaw;
    private float noisePitch;
    private int noiseRefreshCooldown;

    public AimController(final float initialYaw, final float initialPitch) {
        this.currentYaw = wrapDegrees(initialYaw);
        this.currentPitch = clamp(initialPitch, -89.0f, 89.0f);
    }

    public float yaw() {
        return this.currentYaw;
    }

    public float pitch() {
        return this.currentPitch;
    }

    public void snap(final float yaw, final float pitch) {
        this.currentYaw = wrapDegrees(yaw);
        this.currentPitch = clamp(pitch, -89.0f, 89.0f);
    }

    /**
     * Advances the aim toward {@code (targetYaw, targetPitch)} for one tick without overshoot.
     */
    public void stepToward(
            final float targetYaw,
            final float targetPitch,
            final float maxTurnSpeedDegPerSec,
            final float noiseDeg,
            final Random random
    ) {
        if (noiseDeg > 0.0f && random != null) {
            if (this.noiseRefreshCooldown <= 0) {
                this.noiseYaw = (float) (random.nextGaussian() * noiseDeg * 0.5d);
                this.noisePitch = (float) (random.nextGaussian() * noiseDeg * 0.35d);
                this.noiseRefreshCooldown = 4;
            } else {
                this.noiseRefreshCooldown--;
            }
        } else {
            this.noiseYaw = 0.0f;
            this.noisePitch = 0.0f;
        }

        final float maxStep = Math.max(1.0f, maxTurnSpeedDegPerSec * DT);
        final float desiredYaw = wrapDegrees(targetYaw + this.noiseYaw);
        final float desiredPitch = clamp(targetPitch + this.noisePitch, -89.0f, 89.0f);

        final float yawError = wrapDegrees(desiredYaw - this.currentYaw);
        final float pitchError = desiredPitch - this.currentPitch;

        final float yawStep = Math.abs(yawError) <= maxStep * 0.5f
                ? yawError
                : clamp(yawError * GAIN, -maxStep, maxStep);
        final float pitchStep = Math.abs(pitchError) <= maxStep * 0.5f
                ? pitchError
                : clamp(pitchError * GAIN, -maxStep, maxStep);

        this.currentYaw = wrapDegrees(this.currentYaw + yawStep);
        this.currentPitch = clamp(this.currentPitch + pitchStep, -89.0f, 89.0f);
    }

    public boolean isAligned(
            final float targetYaw,
            final float targetPitch,
            final float toleranceDegrees
    ) {
        // Compare against the active noisy aim point so aim noise degrades accuracy
        // rather than stalling the trigger indefinitely.
        final float desiredYaw = wrapDegrees(targetYaw + this.noiseYaw);
        final float desiredPitch = clamp(targetPitch + this.noisePitch, -89.0f, 89.0f);
        final float yawDiff = Math.abs(wrapDegrees(desiredYaw - this.currentYaw));
        final float pitchDiff = Math.abs(desiredPitch - this.currentPitch);
        return yawDiff <= toleranceDegrees && pitchDiff <= toleranceDegrees;
    }

    public static float computeYaw(final double dx, final double dz) {
        return wrapDegrees((float) (Math.toDegrees(Math.atan2(-dx, dz))));
    }

    public static float computePitch(final double dx, final double dy, final double dz) {
        final double horizontal = Math.sqrt(dx * dx + dz * dz);
        return clamp((float) (-Math.toDegrees(Math.atan2(dy, horizontal))), -89.0f, 89.0f);
    }

    public static boolean isWithinYawCone(
            final float viewerYawDeg,
            final float targetYawDeg,
            final float maxHalfConeDeg
    ) {
        return Math.abs(wrapDegrees(targetYawDeg - viewerYawDeg)) <= maxHalfConeDeg;
    }

    public static float wrapDegrees(float value) {
        value = value % 360.0f;
        if (value >= 180.0f) {
            value -= 360.0f;
        }
        if (value < -180.0f) {
            value += 360.0f;
        }
        return value;
    }

    private static float clamp(final float v, final float min, final float max) {
        return Math.max(min, Math.min(max, v));
    }
}
