// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.player;

/**
 * Per-tick virtual keyboard/mouse input state written by the AI layer and consumed by
 * {@link CsBotPlayer} during server-side physics stepping.
 */
public final class BotInputState {
    public float forwardImpulse;
    public float strafeImpulse;
    public boolean jumping;
    public boolean sneaking;
    public boolean sprinting;
    public float yaw;
    public float pitch;

    public void resetMovement() {
        this.forwardImpulse = 0.0f;
        this.strafeImpulse = 0.0f;
        this.jumping = false;
        this.sneaking = false;
        this.sprinting = false;
    }
}
