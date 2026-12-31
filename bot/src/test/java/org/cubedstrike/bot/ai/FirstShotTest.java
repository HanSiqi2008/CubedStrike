// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FirstShotTest {
    @Test void preaimCannotSkipConfirmationAndReacquisitionRestartsIt() {
        for (var difficulty : BotDifficulty.values()) {
            var gate = new FirstShot();
            gate.acquire(10, difficulty, 1);
            int trigger = 15 + difficulty.reactionTicks();
            for (int tick=10; tick<trigger; tick++) assertFalse(gate.ready(tick,true));
            assertTrue(gate.ready(trigger,true));
            gate.accepted();
            assertFalse(gate.ready(trigger+1,false));
            assertTrue(gate.ready(trigger+2,true));
            gate.acquire(trigger+4, difficulty, 0);
            assertFalse(gate.ready(trigger+4,true));
        }
    }

    @Test void lateAlignmentMustSettleWithoutFriendlyObstruction() {
        var gate = new FirstShot();
        gate.acquire(0, BotDifficulty.PROFESSIONAL, 0);
        assertFalse(gate.ready(8,true));
        assertFalse(gate.ready(9,false));
        assertFalse(gate.ready(10,true));
        assertFalse(gate.ready(11,true));
        assertTrue(gate.ready(12,true));
    }
}
