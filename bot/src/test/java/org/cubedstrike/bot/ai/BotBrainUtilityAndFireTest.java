// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavConnection;
import org.cubedstrike.bot.nav.NavLinkType;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshPathfinder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class BotBrainUtilityAndFireTest {

    @Test
    void areaIntersectsFireChecksHorizontalFootprintAndVerticalTolerance() {
        final NavArea area = new NavArea(1, 10, 14, 10, 14, 64.0d, "");

        assertTrue(NavMeshPathfinder.areaIntersectsCircle(area, 12.0d, 64.0d, 12.0d, 3.0d, 2.6d));
        assertTrue(NavMeshPathfinder.areaIntersectsCircle(area, 17.5d, 64.5d, 12.0d, 3.0d, 2.6d));
        assertFalse(NavMeshPathfinder.areaIntersectsCircle(area, 20.0d, 64.0d, 12.0d, 3.0d, 2.6d));
        // Different floor (> 2.6 blocks vertical separation) should not be treated as burning.
        assertFalse(NavMeshPathfinder.areaIntersectsCircle(area, 12.0d, 69.0d, 12.0d, 4.0d, 2.6d));
    }

    @Test
    void pathfinderDetoursAroundMolotovPenalizedCorridor() {
        // Two routes from area 1 -> area 4:
        // Direct short corridor through area 2 (burning), or detour through area 3 (safe).
        final NavArea a1 = new NavArea(1, 0, 2, 0, 2, 64.0d, "");
        a1.putConnection(new NavConnection(2, NavLinkType.WALK, 3.0d, 64.0d, 1.5d));
        a1.putConnection(new NavConnection(3, NavLinkType.WALK, 1.5d, 64.0d, 3.0d));

        final NavArea a2 = new NavArea(2, 3, 6, 0, 2, 64.0d, "");
        a2.putConnection(new NavConnection(1, NavLinkType.WALK, 3.0d, 64.0d, 1.5d));
        a2.putConnection(new NavConnection(4, NavLinkType.WALK, 7.0d, 64.0d, 1.5d));

        final NavArea a3 = new NavArea(3, 0, 6, 3, 6, 64.0d, "");
        a3.putConnection(new NavConnection(1, NavLinkType.WALK, 1.5d, 64.0d, 3.0d));
        a3.putConnection(new NavConnection(4, NavLinkType.WALK, 7.0d, 64.0d, 4.0d));

        final NavArea a4 = new NavArea(4, 7, 9, 0, 6, 64.0d, "");
        a4.putConnection(new NavConnection(2, NavLinkType.WALK, 7.0d, 64.0d, 1.5d));
        a4.putConnection(new NavConnection(3, NavLinkType.WALK, 7.0d, 64.0d, 4.0d));

        final NavMesh mesh = new NavMesh("test", List.of(a1, a2, a3, a4));

        // Without fire, shortest route goes through area 2.
        final List<NavMeshPathfinder.PathStep> normalPath = NavMeshPathfinder.findPath(
                mesh, 1.5d, 64.0d, 1.5d, 8.5d, 64.0d, 1.5d, null);
        assertTrue(normalPath.stream().anyMatch(s -> s.areaId() == 2));

        // With molotov penalty on area 2, route detours cleanly through safe area 3.
        final List<NavMeshPathfinder.PathStep> fireSafePath = NavMeshPathfinder.findPath(
                mesh, 1.5d, 64.0d, 1.5d, 8.5d, 64.0d, 1.5d, Map.of(2, 280.0d));
        assertFalse(fireSafePath.isEmpty());
        assertFalse(fireSafePath.stream().anyMatch(s -> s.areaId() == 2));
        assertTrue(fireSafePath.stream().anyMatch(s -> s.areaId() == 3));
        assertEquals(4, fireSafePath.getLast().areaId());
    }

    @Test
    void facingFlashHandlesWrapAroundAngles() {
        assertTrue(AimController.isWithinYawCone(170.0f, -175.0f, 100.0f));
        assertTrue(AimController.isWithinYawCone(-170.0f, 175.0f, 100.0f));
        assertTrue(AimController.isWithinYawCone(0.0f, 95.0f, 100.0f));
        // Looking completely away from the flash detonation point is safe.
        assertFalse(AimController.isWithinYawCone(0.0f, 150.0f, 100.0f));
        assertFalse(AimController.isWithinYawCone(-170.0f, 10.0f, 100.0f));
    }

    @Test
    void difficultyTiersAreMonotonicAndGodIsMaxedOut() {
        assertEquals(BotDifficulty.GOD, BotDifficulty.parseOrDefault("god", null));
        assertEquals(BotDifficulty.GOD, BotDifficulty.parseOrDefault("MAX", null));
        assertEquals(0L, BotDifficulty.GOD.reactionTimeMs());
        assertEquals(8, BotDifficulty.SIMPLE.reactionTicks());
        assertEquals(6, BotDifficulty.NORMAL.reactionTicks());
        assertEquals(5, BotDifficulty.HARD.reactionTicks());
        assertEquals(3, BotDifficulty.PROFESSIONAL.reactionTicks());
        assertEquals(0, BotDifficulty.GOD.reactionTicks());
        assertEquals(0.0f, BotDifficulty.GOD.aimNoiseDegrees());
        assertEquals(1.0f, BotDifficulty.GOD.headshotBias());
        assertEquals(1, BotDifficulty.GOD.fireCooldownTicks());
        assertEquals(1, BotDifficulty.GOD.fireScanIntervalTicks());
        assertTrue(BotDifficulty.GOD.isHighTier());

        final BotDifficulty[] order = {
                BotDifficulty.SIMPLE, BotDifficulty.NORMAL,
                BotDifficulty.HARD, BotDifficulty.PROFESSIONAL, BotDifficulty.GOD
        };
        for (int i = 1; i < order.length; i++) {
            final BotDifficulty prev = order[i - 1];
            final BotDifficulty cur = order[i];
            assertTrue(cur.reactionTimeMs() < prev.reactionTimeMs());
            assertTrue(cur.fovDegrees() > prev.fovDegrees());
            assertTrue(cur.maxTurnSpeedDegPerSec() > prev.maxTurnSpeedDegPerSec());
            assertTrue(cur.aimNoiseDegrees() < prev.aimNoiseDegrees());
            assertTrue(cur.headshotBias() > prev.headshotBias());
            assertTrue(cur.fireCooldownTicks() < prev.fireCooldownTicks());
            assertTrue(cur.throwCooldownTicks() < prev.throwCooldownTicks());
            assertTrue(cur.tacticalUtilityChance() > prev.tacticalUtilityChance());
            assertTrue(cur.reloadCoverChance() > prev.reloadCoverChance());
            assertTrue(cur.fireScanIntervalTicks() < prev.fireScanIntervalTicks());
            assertTrue(cur.hearingRange() > prev.hearingRange());
            assertTrue(cur.hurtTurnWindowTicks() > prev.hurtTurnWindowTicks());
            assertTrue(cur.hurtReactionTicks() < prev.hurtReactionTicks());
            assertEquals(0, cur.lowLightReactionPenaltyTicks(10));
            assertTrue(cur.lowLightReactionPenaltyTicks(5) < prev.lowLightReactionPenaltyTicks(5));
            assertTrue(cur.lowLightReactionPenaltyTicks(2) < prev.lowLightReactionPenaltyTicks(2));
            assertTrue(cur.ambushDisciplineChance() > prev.ambushDisciplineChance());
            assertTrue(cur.gunshotHearingRange() > prev.gunshotHearingRange());
            assertTrue(cur.reloadHearingRange() > prev.reloadHearingRange());
            assertTrue(cur.objectiveHearingRange() > prev.objectiveHearingRange());
            assertTrue(cur.flashDodgeChance() > prev.flashDodgeChance());
            assertTrue(cur.flashDodgeMinAgeTicks() < prev.flashDodgeMinAgeTicks());
            assertTrue(cur.heDodgeChance() > prev.heDodgeChance());
            assertTrue(cur.tradeChance() > prev.tradeChance());
        }
        assertEquals(0L, BotDifficulty.SIMPLE.areaClearMemoryTicks());
        assertTrue(BotDifficulty.NORMAL.areaClearMemoryTicks() > BotDifficulty.HARD.areaClearMemoryTicks());
        assertTrue(BotDifficulty.HARD.areaClearMemoryTicks() > BotDifficulty.PROFESSIONAL.areaClearMemoryTicks());
        assertTrue(BotDifficulty.PROFESSIONAL.areaClearMemoryTicks() > BotDifficulty.GOD.areaClearMemoryTicks());
    }

    @Test
    void ballisticSolverFindsLateralWallBankShotAroundBlockedCorner() {
        // Enclosed L-shaped corridor (floor y=0, low ceiling y=4):
        // Bot stands at (0, 1.62, 0), target is around a corner at (10, 0.25, 10).
        // Direct line is blocked by a thick pillar/wall covering x in [2..8], z in [2..8],
        // while a solid side wall at x = -4 (or z = 12) lets a bank shot bounce cleanly around the corner.
        final BallisticSolver.RaycastCollider cornerCollider = (x1, y1, z1, x2, y2, z2) -> {
            // Check floor y <= 0
            if (y2 <= 0.0d && y1 > 0.0d) {
                final double t = (0.0d - y1) / (y2 - y1);
                return new BallisticSolver.HitInfo(
                        x1 + (x2 - x1) * t, 0.0d, z1 + (z2 - z1) * t, 0.0d, 1.0d, 0.0d);
            }
            // Low ceiling at y >= 4 blocks any over-the-wall lob.
            if (y2 >= 4.0d && y1 < 4.0d) {
                final double t = (4.0d - y1) / (y2 - y1);
                return new BallisticSolver.HitInfo(
                        x1 + (x2 - x1) * t, 4.0d, z1 + (z2 - z1) * t, 0.0d, -1.0d, 0.0d);
            }
            // Far side wall along z = 12.0 (facing -Z) allows banking right toward (10, 0.25, 10).
            if (z2 >= 12.0d && z1 < 12.0d) {
                final double t = (12.0d - z1) / (z2 - z1);
                return new BallisticSolver.HitInfo(
                        x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, 12.0d, 0.0d, 0.0d, -1.0d);
            }
            // Inner corner divider blocking direct line from (0,0) to (10,10): x in [3..12], z in [3..8].
            if (x2 >= 3.0d && x2 <= 12.0d && z2 >= 3.0d && z2 <= 8.0d) {
                return new BallisticSolver.HitInfo(x2, y2, z2, 0.0d, 0.0d, -1.0d);
            }
            return null;
        };

        // Without bank-shot search (bankShotLevel = 0), direct/lob fails due to inner wall + ceiling.
        final var noBank = BallisticSolver.solveBounceThrow(
                0.0d, 1.62d, 0.0d,
                10.0d, 0.25d, 10.0d,
                BallisticSolver.DEFAULT_INITIAL_SPEED,
                BallisticSolver.DEFAULT_GRAVITY,
                BallisticSolver.DEFAULT_DRAG,
                false, 0.70d, 72,
                -80.0f, 2.0f,
                0,
                cornerCollider);
        assertTrue(noBank.isEmpty(), "Direct vertical plane should be blocked by wall and ceiling");

        // With bank-shot search enabled (bankShotLevel = 3), solver finds a lateral bounce off z=12.
        final var bank = BallisticSolver.solveBounceThrow(
                0.0d, 1.62d, 0.0d,
                10.0d, 0.25d, 10.0d,
                BallisticSolver.DEFAULT_INITIAL_SPEED,
                BallisticSolver.DEFAULT_GRAVITY,
                BallisticSolver.DEFAULT_DRAG,
                false, 0.70d, 72,
                -80.0f, 2.0f,
                3,
                cornerCollider);
        assertTrue(bank.isPresent(), "Bank-shot search should bounce off the z=12 wall into the corner");
        assertTrue(bank.get().flightTicks() > 0, "Solution should record positive flightTicks for cooking");
        final float directYaw = AimController.computeYaw(10.0d, 10.0d);
        assertTrue(Math.abs(AimController.wrapDegrees(bank.get().yaw() - directYaw)) >= 8.0f,
                "Bank-shot yaw should aim away from the direct line toward the reflection wall");
    }
}
