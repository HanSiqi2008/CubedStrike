// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ExpertBurstTest {
    private List<Integer> schedule(double distance) {
        final ExpertBurst burst = new ExpertBurst();
        final List<Integer> ticks = new ArrayList<>();
        for (int tick = 0; tick <= 10; tick++) {
            if (burst.ready(tick)) {
                ticks.add(tick);
                burst.fired(tick, distance);
            }
        }
        return ticks;
    }

    @Test
    void distanceControlsBurstAndRecovery() {
        assertEquals(11, schedule(6).size());
        assertEquals(List.of(0, 2, 4, 6, 10), schedule(14));
        assertEquals(List.of(0, 2, 7, 9), schedule(22));
    }

    @Test
    void timeAwayFromTargetCountsAndRoundResetClearsDelay() {
        final ExpertBurst burst = new ExpertBurst();
        burst.fired(20, 30);
        assertFalse(burst.ready(21));
        assertTrue(burst.ready(30));
        burst.fired(30, 30);
        assertTrue(burst.ready(32));
        burst.reset();
        assertTrue(burst.ready(0));
    }

    @Test
    void expertRetainsReactionDelayAndAimError() {
        final BotDifficulty expert = BotDifficulty.parseOrDefault("expert", null);
        assertEquals(BotDifficulty.PROFESSIONAL, expert);
        assertEquals(3, expert.reactionTicks());
        assertTrue(expert.aimNoiseDegrees() > 0);
    }
}
