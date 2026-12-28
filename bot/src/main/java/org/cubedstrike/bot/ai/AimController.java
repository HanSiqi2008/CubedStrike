// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.Random;

/**
 * Spring-damped angular controller for human-like yaw/pitch tracking without instant snapping.
 */
public final class AimController {
    private static final float DT = 0.05f; // 1 server tick = 50 ms
    private static final float STIFFNESS = 42.0f;
    private static final float DAMPING = 11.5f;

    private float currentYaw;
    private float currentPitch;
    private float yawVelocity;
    private float pitchVelocity;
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
        this.yawVelocity = 0.0f;
        this.pitchVelocity = 0.0f;
    }

    /**
     * Advances the spring-damped aim toward {@code (targetYaw, targetPitch)} for one tick.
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

        final float yawError = wrapDegrees((targetYaw + this.noiseYaw) - this.currentYaw);
        final float pitchError = clamp(targetPitch + this.noisePitch, -89.0f, 89.0f) - this.currentPitch;

        final float yawAccel = yawError * STIFFNESS - this.yawVelocity * DAMPING;
        final float pitchAccel = pitchError * STIFFNESS - this.pitchVelocity * DAMPING;

        this.yawVelocity = clamp(this.yawVelocity + yawAccel * DT,
                -maxTurnSpeedDegPerSec, maxTurnSpeedDegPerSec);
        this.pitchVelocity = clamp(this.pitchVelocity + pitchAccel * DT,
                -maxTurnSpeedDegPerSec, maxTurnSpeedDegPerSec);

        this.currentYaw = wrapDegrees(this.currentYaw + this.yawVelocity * DT);
        this.currentPitch = clamp(this.currentPitch + this.pitchVelocity * DT, -89.0f, 89.0f);
    }

    public boolean isAligned(
            final float targetYaw,
            final float targetPitch,
            final float toleranceDegrees
    ) {
        final float yawDiff = Math.abs(wrapDegrees(targetYaw - this.currentYaw));
        final float pitchDiff = Math.abs(targetPitch - this.currentPitch);
        return yawDiff <= toleranceDegrees && pitchDiff <= toleranceDegrees;
    }

    public static float computeYaw(final double dx, final double dz) {
        return wrapDegrees((float) (Math.toDegrees(Math.atan2(-dx, dz))));
    }

    public static float computePitch(final double dx, final double dy, final double dz) {
        final double horizontal = Math.sqrt(dx * dx + dz * dz);
        return clamp((float) (-Math.toDegrees(Math.atan2(dy, horizontal))), -89.0f, 89.0f);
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
