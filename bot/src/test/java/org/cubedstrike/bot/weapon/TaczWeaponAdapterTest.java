// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.weapon;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TaczWeaponAdapterTest {
    private enum Shot { SUCCESS, IS_SPRINTING, COOL_DOWN, IS_RELOADING, NOT_DRAW }

    @Test
    void rejectedTriggerDoesNotCountAsFired() {
        for (Shot result : Shot.values()) {
            assertEquals(result == Shot.SUCCESS, TaczWeaponAdapter.ShotResult.accepted(result));
        }
        assertFalse(TaczWeaponAdapter.ShotResult.accepted(null));
    }
}
