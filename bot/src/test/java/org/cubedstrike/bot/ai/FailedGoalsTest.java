// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FailedGoalsTest {
    @Test void rejectsResampledDestinationButAllowsDifferentFloorAndRetry() {
        var mesh = new NavMesh("test", List.of(new NavArea(1,0,5,0,1,0,""),
                new NavArea(2,0,5,0,1,5,"")));
        var failed = new FailedGoals();
        var goal = new BotPosition(0.5,0,0.5);
        failed.advance(mesh, 10);
        failed.reject(goal);
        assertTrue(failed.excludes(new BotPosition(4,0,0.5)));
        assertFalse(failed.excludes(new BotPosition(0.5,5,0.5)));
        failed.advance(mesh,90);
        assertFalse(failed.excludes(goal));
        failed.reject(goal);
        failed.advance(null,91);
        assertFalse(failed.excludes(goal));
    }
}
