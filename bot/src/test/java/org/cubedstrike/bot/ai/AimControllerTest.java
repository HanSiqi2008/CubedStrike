// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class AimControllerTest {

    @Test
    void convergesSmoothlyAcrossWrapBoundary() {
        final AimController aim = new AimController(175.0f, 0.0f);
        for (int i = 0; i < 40; i++) {
            aim.stepToward(-175.0f, -10.0f, 360.0f, 0.0f, null);
        }
        assertTrue(aim.isAligned(-175.0f, -10.0f, 1.5f),
                "Expected aim to converge across +-180 wrap, got yaw=" + aim.yaw() + " pitch=" + aim.pitch());
    }
}
