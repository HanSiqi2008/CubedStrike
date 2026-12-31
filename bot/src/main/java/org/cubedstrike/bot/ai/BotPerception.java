// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.cubedstrike.api.bot.ActiveSmokeSnapshot;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotHostBridge;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.api.bot.C4BotSnapshot;
import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavConnection;
import org.cubedstrike.bot.nav.NavLinkType;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.player.CsBotPlayer;
import org.cubedstrike.bot.weapon.WeaponAdapter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-bot sensory & hazard perception subsystem: visual enemy detection (FOV, smoke occlusion,
 * entity scale height, low-light reaction delay), local auditory cues (gunshots, footsteps,
 * reloads, C4 plant/defuse), live smoke/fire/flash/HE hazard scanning, and team visibility memory.
 */
public final class BotPerception {

    public enum SoundKind {
        FOOTSTEP,
        GRENADE,
        GUNSHOT,
        RELOAD,
        PLANT_OR_DEFUSE
    }

    public record SoundCue(BotPosition pos, SoundKind kind, int tick, UUID sourcePlayerId) {
    }

    public record FireHazard(double x, double y, double z, double radius) {
        public boolean containsPoint(final double px, final double py, final double pz, final double extraMargin) {
            if (Math.abs(py - this.y) > 2.6d) {
                return false;
            }
            final double r = this.radius + extraMargin;
            final double dx = px - this.x;
            final double dz = pz - this.z;
            return dx * dx + dz * dz <= r * r;
        }
    }

    private List<FireHazard> activeFireHazards = List.of();
    private int lastFireScanTick = -100;
    private List<ActiveSmokeSnapshot> worldSmokeSnapshots = List.of();
    private int lastSmokeScanTick = -100;
    private SoundCue lastHeardCue;
    private int lastAudioScanTick = -100;
    private int lastAreaClearUpdateTick = -100;
    private final Map<UUID, double[]> lastObservedEnemyPos = new HashMap<>();
    private final Map<UUID, Integer> lastObservedEnemyAmmo = new HashMap<>();
    private final Map<UUID, Boolean> flashDodgeDecisions = new HashMap<>();
    private final Map<UUID, Boolean> heDodgeDecisions = new HashMap<>();
    private final Map<UUID, Integer> lastHumanHurtSignalTick = new HashMap<>();
    private final java.util.Set<UUID> prevAliveHumanTeammates = new java.util.HashSet<>();

    public void resetForNewRound() {
        this.activeFireHazards = List.of();
        this.lastFireScanTick = -100;
        this.worldSmokeSnapshots = List.of();
        this.lastSmokeScanTick = -100;
        this.lastHeardCue = null;
        this.lastAudioScanTick = -100;
        this.lastAreaClearUpdateTick = -100;
        this.lastObservedEnemyPos.clear();
        this.lastObservedEnemyAmmo.clear();
        this.flashDodgeDecisions.clear();
        this.heDodgeDecisions.clear();
        this.lastHumanHurtSignalTick.clear();
        this.prevAliveHumanTeammates.clear();
    }

    public void clearLastHeardCue() {
        this.lastHeardCue = null;
    }

    public SoundCue lastHeardCue() {
        return this.lastHeardCue;
    }

    public BotBrain.AudioCueSnapshot recentAudioCueSnapshot(final int tickCounter) {
        if (this.lastHeardCue == null) {
            return null;
        }
        final int age = Math.max(0, tickCounter - this.lastHeardCue.tick());
        if (age > 100) {
            return null;
        }
        return new BotBrain.AudioCueSnapshot(
                this.lastHeardCue.pos(),
                this.lastHeardCue.kind().name(),
                age);
    }

    public List<FireHazard> activeFireHazards() {
        return this.activeFireHazards;
    }

    public BotPlayerSnapshot findVisibleEnemy(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs,
            final BotDifficulty difficulty,
            final UUID currentTargetId
    ) {
        final ServerLevel level = bot.serverLevel();
        final Vec3 eyePos = bot.getEyePosition();
        final float halfFov = difficulty.fovDegrees() * 0.5f;

        BotPlayerSnapshot best = null;
        double bestScore = Double.MAX_VALUE;

        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || !other.connected()) {
                continue;
            }
            if (other.uuid().equals(self.uuid()) || other.team().equals(self.team())
                    || "NONE".equals(other.team())) {
                continue;
            }

            final double dx = other.x() - eyePos.x;
            final double dy = (other.y() + 1.4d) - eyePos.y;
            final double dz = other.z() - eyePos.z;
            final double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq > 64.0d * 64.0d) {
                continue;
            }

            double priorityMult = 1.0d;
            if (other.uuid().equals(currentTargetId)) {
                priorityMult *= switch (difficulty) {
                    case SIMPLE -> 0.85d;
                    case NORMAL -> 0.70d;
                    case HARD -> 0.55d;
                    case PROFESSIONAL -> 0.45d;
                    case GOD -> 0.30d;
                };
            }
            if (difficulty != BotDifficulty.SIMPLE) {
                final Entity entity = level.getEntity(other.uuid());
                if (entity instanceof LivingEntity living && living.getHealth() < 12.0f) {
                    priorityMult *= switch (difficulty) {
                        case SIMPLE -> 1.00d;
                        case NORMAL -> 0.88d;
                        case HARD -> 0.78d;
                        case PROFESSIONAL -> 0.70d;
                        case GOD -> 0.55d;
                    };
                }
            }
            final double score = distSq * priorityMult;
            if (score >= bestScore) {
                continue;
            }

            final float yawToEnemy = AimController.computeYaw(dx, dz);
            final float yawDiff = Math.abs(Mth.wrapDegrees(yawToEnemy - bot.getYRot()));
            final int hurtAge = bot.tickCount - bot.lastHurtTick();
            final boolean godInstantHurtLock = difficulty == BotDifficulty.GOD
                    && hurtAge <= difficulty.hurtTurnWindowTicks()
                    && other.uuid().equals(bot.lastHurtAttackerId());
            if (yawDiff > halfFov && !godInstantHurtLock) {
                continue;
            }

            final Vec3 targetHead = new Vec3(other.x(), resolvePlayerHeadY(level, other), other.z());
            final Vec3 targetChest = new Vec3(other.x(), resolvePlayerChestY(level, other), other.z());

            final boolean pointBlank = distSq <= 2.4d * 2.4d;
            final boolean headVisible = (pointBlank || !isOccludedBySmoke(eyePos, targetHead, smokes, nowMs))
                    && hasLineOfSight(bot, level, eyePos, targetHead);
            final boolean chestVisible = (pointBlank || !isOccludedBySmoke(eyePos, targetChest, smokes, nowMs))
                    && hasLineOfSight(bot, level, eyePos, targetChest);
            if (headVisible || chestVisible) {
                bestScore = score;
                best = other;
            }
        }
        return best;
    }

    public int computeTargetLightPenaltyTicks(
            final CsBotPlayer bot,
            final BotPlayerSnapshot enemy,
            final int tickCounter,
            final BotDifficulty difficulty
    ) {
        if (enemy == null || difficulty == BotDifficulty.GOD) {
            return 0;
        }
        final double d2 = horizontalDistSq(bot.getX(), bot.getZ(), enemy.x(), enemy.z());
        if (d2 <= 16.0d) {
            return 0;
        }
        if (this.lastHeardCue != null
                && this.lastHeardCue.kind() == SoundKind.GUNSHOT
                && (tickCounter - this.lastHeardCue.tick()) <= 15
                && enemy.uuid().equals(this.lastHeardCue.sourcePlayerId())) {
            return 0;
        }
        final BlockPos samplePos = BlockPos.containing(enemy.x(), enemy.y() + 1.2d, enemy.z());
        final int light = bot.serverLevel().getMaxLocalRawBrightness(samplePos);
        return difficulty.lowLightReactionPenaltyTicks(light);
    }

    public SoundCue scanAuditoryCues(
            final CsBotPlayer bot,
            final WeaponAdapter weapons,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final int tickCounter,
            final BotDifficulty difficulty
    ) {
        final int scanInterval = difficulty == BotDifficulty.GOD ? 1 : 3;
        if (tickCounter - this.lastAudioScanTick < scanInterval) {
            return null;
        }
        this.lastAudioScanTick = tickCounter;
        if (arena == null || self == null || "NONE".equals(self.team())) {
            return null;
        }
        final ServerLevel level = bot.serverLevel();
        SoundCue bestCue = null;

        // 1. Local C4 plant / defuse audio (strictly local radius, never global).
        final double objRange = difficulty.objectiveHearingRange();
        final double objRangeSq = objRange * objRange;
        if (objRange > 0.0d) {
            for (final BotPlayerSnapshot other : arena.players()) {
                if (!other.alive() || other.spectator() || !other.connected()
                        || other.team().equals(self.team()) || "NONE".equals(other.team())) {
                    continue;
                }
                final double d2 = horizontalDistSq(bot.getX(), bot.getZ(), other.x(), other.z());
                if (d2 > objRangeSq || Math.abs(other.y() - bot.getY()) > 4.5d) {
                    continue;
                }
                final Entity e = level.getEntity(other.uuid());
                if (!(e instanceof net.minecraft.server.level.ServerPlayer enemyPlayer)) {
                    continue;
                }
                final boolean planting = "T".equals(other.team())
                        && enemyPlayer.isUsingItem()
                        && enemyPlayer.getUseItem().is(Items.GOLDEN_APPLE);
                final boolean defusing = "CT".equals(other.team())
                        && arena.c4().state() == C4BotSnapshot.State.PLANTED
                        && arena.c4().position() != null
                        && horizontalDistSq(other.x(), other.z(),
                                arena.c4().position().x(), arena.c4().position().z()) <= 14.0d
                        && (enemyPlayer.getInventory().selected == 7
                                || enemyPlayer.swinging
                                || (enemyPlayer instanceof CsBotPlayer botEnemy && botEnemy.isMiningBlock()));
                if (planting || defusing) {
                    bestCue = new SoundCue(other.position(), SoundKind.PLANT_OR_DEFUSE, tickCounter, other.uuid());
                    break;
                }
            }
        }

        // 2. Close-range enemy reload audio.
        final double reloadRange = difficulty.reloadHearingRange();
        if (bestCue == null && reloadRange > 0.0d) {
            final double reloadRangeSq = reloadRange * reloadRange;
            for (final BotPlayerSnapshot other : arena.players()) {
                if (!other.alive() || other.spectator() || !other.connected()
                        || other.team().equals(self.team()) || "NONE".equals(other.team())) {
                    continue;
                }
                final double d2 = horizontalDistSq(bot.getX(), bot.getZ(), other.x(), other.z());
                if (d2 > reloadRangeSq || Math.abs(other.y() - bot.getY()) > 4.0d) {
                    continue;
                }
                final Entity e = level.getEntity(other.uuid());
                if (e instanceof net.minecraft.server.level.ServerPlayer enemyPlayer
                        && weapons.isReloading(enemyPlayer)) {
                    bestCue = new SoundCue(other.position(), SoundKind.RELOAD, tickCounter, other.uuid());
                    break;
                }
            }
        }

        // 3. Gunshot audio: detect both magazine ammo drops AND newly fired projectiles.
        final double gunRange = difficulty.gunshotHearingRange();
        if (bestCue == null && gunRange > 0.0d) {
            final double gunRangeSq = gunRange * gunRange;
            double closestGunSq = gunRangeSq;
            for (final BotPlayerSnapshot other : arena.players()) {
                if (!other.alive() || other.spectator() || !other.connected()
                        || other.team().equals(self.team()) || "NONE".equals(other.team())) {
                    continue;
                }
                final Entity e = level.getEntity(other.uuid());
                if (e instanceof net.minecraft.server.level.ServerPlayer enemyPlayer) {
                    final ItemStack held = enemyPlayer.getMainHandItem();
                    final int ammo = weapons.isGun(held) ? weapons.currentMagazineAmmo(held) : -1;
                    final Integer prevAmmo = this.lastObservedEnemyAmmo.put(other.uuid(), ammo);
                    if (ammo >= 0 && prevAmmo != null && prevAmmo > ammo) {
                        final double d2 = horizontalDistSq(bot.getX(), bot.getZ(), other.x(), other.z());
                        if (d2 < closestGunSq) {
                            closestGunSq = d2;
                            bestCue = new SoundCue(other.position(), SoundKind.GUNSHOT, tickCounter, other.uuid());
                        }
                    }
                }
            }
            if (bestCue == null) {
                final List<Projectile> bullets = level.getEntitiesOfClass(
                        Projectile.class,
                        bot.getBoundingBox().inflate(gunRange),
                        p -> p.isAlive() && p.tickCount <= 6 && !isLrtThrowable(p));
                for (final Projectile bullet : bullets) {
                    final Entity owner = bullet.getOwner();
                    if (owner == null || owner.getUUID().equals(self.uuid())) {
                        continue;
                    }
                    final BotPlayerSnapshot shooter = findPlayer(arena, owner.getUUID());
                    if (shooter == null || !shooter.alive() || shooter.spectator()
                            || shooter.team().equals(self.team()) || "NONE".equals(shooter.team())) {
                        continue;
                    }
                    final double d2 = horizontalDistSq(bot.getX(), bot.getZ(), shooter.x(), shooter.z());
                    if (d2 < closestGunSq) {
                        closestGunSq = d2;
                        bestCue = new SoundCue(shooter.position(), SoundKind.GUNSHOT, tickCounter, shooter.uuid());
                    }
                }
            }
        }

        // 4. Close-range enemy footsteps via frame-to-frame displacement.
        final double footRange = difficulty.hearingEnabled() ? difficulty.hearingRange() : 0.0d;
        final double footRangeSq = footRange * footRange;
        double closestFootSq = footRangeSq;
        for (final BotPlayerSnapshot other : arena.players()) {
            if (!other.alive() || other.spectator() || !other.connected()
                    || other.team().equals(self.team()) || "NONE".equals(other.team())) {
                continue;
            }
            final double[] prev = this.lastObservedEnemyPos.put(
                    other.uuid(), new double[]{other.x(), other.y(), other.z()});
            if (bestCue != null || footRange <= 0.0d || other.sneaking() || prev == null) {
                continue;
            }
            final double moveDx = other.x() - prev[0];
            final double moveDy = other.y() - prev[1];
            final double moveDz = other.z() - prev[2];
            final boolean moved = (moveDx * moveDx + moveDz * moveDz) > 0.02d || Math.abs(moveDy) > 0.25d;
            if (!moved) {
                continue;
            }
            final double d2 = horizontalDistSq(bot.getX(), bot.getZ(), other.x(), other.z());
            if (d2 < closestFootSq && Math.abs(other.y() - bot.getY()) <= 3.5d) {
                closestFootSq = d2;
                bestCue = new SoundCue(other.position(), SoundKind.FOOTSTEP, tickCounter, other.uuid());
            }
        }

        if (bestCue != null) {
            this.lastHeardCue = bestCue;
        }
        return bestCue;
    }

    public boolean tryTurnAwayFromIncomingFlash(
            final CsBotPlayer bot,
            final AimController aim,
            final WeaponAdapter weapons,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs,
            final BotDifficulty difficulty,
            final Random random
    ) {
        final double dodgeChance = difficulty.flashDodgeChance();
        if (dodgeChance <= 0.0d) {
            return false;
        }
        final int minAge = difficulty.flashDodgeMinAgeTicks();
        final ServerLevel level = bot.serverLevel();
        final Vec3 eye = bot.getEyePosition();
        final List<Projectile> flashes = level.getEntitiesOfClass(
                Projectile.class,
                bot.getBoundingBox().inflate(28.0d),
                p -> p.isAlive() && p.tickCount >= minAge && isFlashGrenadeEntity(p));
        if (flashes.isEmpty()) {
            return false;
        }
        for (final Projectile flash : flashes) {
            final boolean willDodge = this.flashDodgeDecisions.computeIfAbsent(
                    flash.getUUID(), ignored -> random.nextDouble() < dodgeChance);
            if (!willDodge) {
                continue;
            }
            final Vec3 flashPos = new Vec3(flash.getX(), flash.getY() + 1.0d, flash.getZ());
            if (eye.distanceToSqr(flashPos) > 28.0d * 28.0d) {
                continue;
            }
            if (isOccludedBySmoke(eye, flashPos, smokes, nowMs) || !hasLineOfSight(bot, level, eye, flashPos)) {
                continue;
            }
            final float yawToFlash = AimController.computeYaw(flashPos.x - eye.x, flashPos.z - eye.z);
            final float awayYaw = AimController.wrapDegrees(yawToFlash + 180.0f);
            aim.stepToward(awayYaw, 15.0f, difficulty.maxTurnSpeedDegPerSec() * 1.35f, 0.0f, null);
            bot.input().yaw = aim.yaw();
            bot.input().pitch = aim.pitch();
            weapons.setAiming(bot, false);
            return true;
        }
        return false;
    }

    public BotPosition findIncomingHeThreat(
            final CsBotPlayer bot,
            final BotDifficulty difficulty,
            final Random random
    ) {
        final double dodgeChance = difficulty.heDodgeChance();
        if (dodgeChance <= 0.0d) {
            return null;
        }
        final ServerLevel level = bot.serverLevel();
        final List<Projectile> hes = level.getEntitiesOfClass(
                Projectile.class,
                bot.getBoundingBox().inflate(8.0d),
                p -> p.isAlive() && p.tickCount >= 8 && isExplosiveGrenadeEntity(p));
        if (hes.isEmpty()) {
            return null;
        }
        for (final Projectile he : hes) {
            if (Math.abs(he.getY() - bot.getY()) > 3.0d) {
                continue;
            }
            final double d2 = horizontalDistSq(bot.getX(), bot.getZ(), he.getX(), he.getZ());
            if (d2 > 6.5d * 6.5d) {
                continue;
            }
            final boolean willDodge = this.heDodgeDecisions.computeIfAbsent(
                    he.getUUID(), ignored -> random.nextDouble() < dodgeChance);
            if (willDodge) {
                return new BotPosition(he.getX(), he.getY(), he.getZ());
            }
        }
        return null;
    }

    public void recordVisibleClearedAreas(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final NavMesh navMesh,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs,
            final int tickCounter,
            final BotDifficulty difficulty
    ) {
        if (difficulty.areaClearMemoryTicks() <= 0L || arena == null || self == null
                || "NONE".equals(self.team()) || navMesh == null) {
            return;
        }
        final int interval = difficulty == BotDifficulty.GOD ? 2 : 5;
        if (tickCounter - this.lastAreaClearUpdateTick < interval) {
            return;
        }
        this.lastAreaClearUpdateTick = tickCounter;
        final ServerLevel level = bot.serverLevel();
        final long gameTick = level.getGameTime();
        final ConcurrentHashMap<Integer, Long> clearedMap =
                TeamBlackboard.clearedAreasMutable(arena.arenaName(), self.team());
        final Vec3 eye = bot.getEyePosition();
        final float myYaw = bot.getYRot();
        int rayBudget = 10;
        for (final NavArea area : navMesh.areas()) {
            if (rayBudget <= 0) {
                break;
            }
            if (Math.abs(area.y() - bot.getY()) > 3.0d) {
                continue;
            }
            final double dx = area.centerX() - eye.x;
            final double dz = area.centerZ() - eye.z;
            final double d2 = dx * dx + dz * dz;
            if (d2 > 22.0d * 22.0d) {
                continue;
            }
            if (d2 > 4.0d) {
                final float yawToArea = AimController.computeYaw(dx, dz);
                if (!AimController.isWithinYawCone(myYaw, yawToArea, 55.0f)) {
                    continue;
                }
            }
            final Long prev = clearedMap.get(area.id());
            if (prev != null && (gameTick - prev) < 20L) {
                continue;
            }
            final Vec3 target = new Vec3(area.centerX(), area.y() + 1.3d, area.centerZ());
            rayBudget--;
            if (!isOccludedBySmoke(eye, target, smokes, nowMs) && hasLineOfSight(bot, level, eye, target)) {
                clearedMap.put(area.id(), gameTick);
                final long propagatedTick = Math.max(0L, gameTick - 20L);
                for (final NavConnection conn : area.connections()) {
                    if (conn.type() != NavLinkType.WALK) {
                        continue;
                    }
                    final NavArea neighbor = navMesh.area(conn.targetAreaId());
                    if (neighbor != null && Math.abs(neighbor.y() - area.y()) <= 1.2d) {
                        clearedMap.merge(neighbor.id(), propagatedTick, Math::max);
                    }
                }
            }
        }
    }

    public List<ActiveSmokeSnapshot> collectActiveSmokes(
            final CsBotPlayer bot,
            final BotHostBridge bridge,
            final ArenaBotSnapshot arena,
            final int tickCounter,
            final long nowMs
    ) {
        if (tickCounter - this.lastSmokeScanTick >= 2) {
            this.lastSmokeScanTick = tickCounter;
            final ServerLevel level = bot.serverLevel();
            final List<Projectile> smokeEntities = level.getEntitiesOfClass(
                    Projectile.class,
                    bot.getBoundingBox().inflate(64.0d),
                    p -> p.isAlive() && p.tickCount >= 40 && isSmokeGrenadeEntity(p));
            if (smokeEntities.isEmpty()) {
                this.worldSmokeSnapshots = List.of();
            } else {
                final List<ActiveSmokeSnapshot> live = new ArrayList<>(smokeEntities.size());
                for (final Projectile p : smokeEntities) {
                    live.add(new ActiveSmokeSnapshot(
                            p.getX(), p.getY() + 1.4d, p.getZ(), 5.5d, nowMs + 2_000L));
                }
                this.worldSmokeSnapshots = live;
            }
        }
        final List<ActiveSmokeSnapshot> bridgeSmokes = bridge.activeSmokes(arena.arenaName());
        if (this.worldSmokeSnapshots.isEmpty()) {
            return bridgeSmokes;
        }
        if (bridgeSmokes.isEmpty()) {
            return this.worldSmokeSnapshots;
        }
        final List<ActiveSmokeSnapshot> merged = new ArrayList<>(
                this.worldSmokeSnapshots.size() + bridgeSmokes.size());
        merged.addAll(this.worldSmokeSnapshots);
        merged.addAll(bridgeSmokes);
        return merged;
    }

    public void refreshFireHazards(
            final CsBotPlayer bot,
            final int tickCounter,
            final BotDifficulty difficulty
    ) {
        if (tickCounter - this.lastFireScanTick < difficulty.fireScanIntervalTicks()) {
            return;
        }
        this.lastFireScanTick = tickCounter;
        final ServerLevel level = bot.serverLevel();
        final List<AreaEffectCloud> clouds = level.getEntitiesOfClass(
                AreaEffectCloud.class,
                bot.getBoundingBox().inflate(36.0d),
                cloud -> cloud.isAlive() && cloud.getRadius() > 0.25f && isFireEffectCloud(cloud));
        if (clouds.isEmpty()) {
            this.activeFireHazards = List.of();
            return;
        }
        final List<FireHazard> hazards = new ArrayList<>(clouds.size());
        for (final AreaEffectCloud cloud : clouds) {
            final double liveRadius = Math.max(cloud.getRadius(), cloud.getBoundingBox().getXsize() * 0.5d);
            hazards.add(new FireHazard(cloud.getX(), cloud.getY(), cloud.getZ(), liveRadius + 1.45d));
        }
        this.activeFireHazards = hazards;
    }

    public boolean isPositionInFire(
            final CsBotPlayer bot,
            final double x,
            final double y,
            final double z,
            final double extraMargin
    ) {
        for (final FireHazard fire : this.activeFireHazards) {
            if (fire.containsPoint(x, y, z, extraMargin)) {
                return true;
            }
        }
        final ServerLevel level = bot.serverLevel();
        final BlockPos feet = BlockPos.containing(x, y + 0.1d, z);
        final BlockState state = level.getBlockState(feet);
        return state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE);
    }

    public boolean isAlreadyOnFire(final CsBotPlayer bot, final BotPosition pos) {
        if (pos == null) {
            return false;
        }
        return this.isPositionInFire(bot, pos.x(), pos.y(), pos.z(), 0.75d);
    }

    public double[] computeAwayFromFireVector(final CsBotPlayer bot) {
        double ax = 0.0d;
        double az = 0.0d;
        for (final FireHazard fire : this.activeFireHazards) {
            if (fire.containsPoint(bot.getX(), bot.getY(), bot.getZ(), 1.5d)) {
                final double dx = bot.getX() - fire.x();
                final double dz = bot.getZ() - fire.z();
                final double len = Math.sqrt(dx * dx + dz * dz);
                if (len > 1e-3d) {
                    ax += dx / len;
                    az += dz / len;
                }
            }
        }
        final double len = Math.sqrt(ax * ax + az * az);
        if (len > 1e-3d) {
            return new double[]{ax / len, az / len};
        }
        final double yawRad = Math.toRadians(bot.getYRot());
        return new double[]{Math.sin(yawRad), -Math.cos(yawRad)};
    }

    // ---- Static Sensory & Geometry Utilities ----

    public static boolean hasBlindedMobEffect(final CsBotPlayer bot) {
        for (final MobEffectInstance effect : bot.getActiveEffects()) {
            final String id = effect.getEffect().unwrapKey()
                    .map(key -> key.location().toString())
                    .orElse("");
            if ("lrtactical:blinded".equals(id) && effect.getDuration() > 10) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasLineOfSight(
            final Entity viewer,
            final ServerLevel level,
            final Vec3 from,
            final Vec3 to
    ) {
        final HitResult hit = level.clip(new ClipContext(
                from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, viewer));
        return hit.getType() == HitResult.Type.MISS;
    }

    public static boolean isOccludedBySmoke(
            final Vec3 from,
            final Vec3 to,
            final List<ActiveSmokeSnapshot> smokes,
            final long nowMs
    ) {
        if (smokes == null || smokes.isEmpty()) {
            return false;
        }
        final Vec3 seg = to.subtract(from);
        final double segLenSq = seg.lengthSqr();
        if (segLenSq < 1e-6d) {
            return false;
        }
        for (final ActiveSmokeSnapshot smoke : smokes) {
            if (!smoke.isActiveAt(nowMs) || smoke.radius() <= 0.0d) {
                continue;
            }
            final Vec3 center = new Vec3(smoke.x(), smoke.y(), smoke.z());
            final double t = Mth.clamp(center.subtract(from).dot(seg) / segLenSq, 0.0d, 1.0d);
            final Vec3 closest = from.add(seg.scale(t));
            if (closest.distanceToSqr(center) <= smoke.radius() * smoke.radius()) {
                return true;
            }
        }
        return false;
    }

    public static boolean isAlreadySmoked(
            final List<ActiveSmokeSnapshot> smokes,
            final BotPosition pos,
            final long nowMs
    ) {
        if (smokes == null || smokes.isEmpty() || pos == null) {
            return false;
        }
        for (final ActiveSmokeSnapshot s : smokes) {
            if (!s.isActiveAt(nowMs)) {
                continue;
            }
            final double dx = pos.x() - s.x();
            final double dz = pos.z() - s.z();
            final double r = Math.max(3.5d, s.radius());
            if (dx * dx + dz * dz <= r * r && Math.abs(pos.y() - s.y()) <= 4.0d) {
                return true;
            }
        }
        return false;
    }

    public static double resolvePlayerHeadY(final ServerLevel level, final BotPlayerSnapshot target) {
        if (level != null && target != null) {
            final Entity e = level.getEntity(target.uuid());
            if (e instanceof LivingEntity living && living.isAlive()) {
                return living.getEyeY() - 0.05d * living.getScale();
            }
        }
        return target == null ? 0.0d : target.y() + (target.sneaking() ? 1.25d : 1.55d);
    }

    public static double resolvePlayerChestY(final ServerLevel level, final BotPlayerSnapshot target) {
        if (level != null && target != null) {
            final Entity e = level.getEntity(target.uuid());
            if (e instanceof LivingEntity living && living.isAlive()) {
                return living.getBoundingBox().minY + living.getBbHeight() * 0.62d;
            }
        }
        return target == null ? 0.0d : target.y() + (target.sneaking() ? 0.90d : 1.15d);
    }

    public static boolean isLrtThrowable(final Projectile projectile) {
        final String cls = projectile.getClass().getName();
        return cls.contains("lrtactical") || cls.contains("GrenadeEntity") || cls.contains("ThrowableItemEntity");
    }

    public static boolean isFlashGrenadeEntity(final Projectile projectile) {
        final String cls = projectile.getClass().getName();
        if (cls.contains("StunGrenadeEntity")) {
            return true;
        }
        final ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType());
        return id != null && id.toString().contains("stun_grenade");
    }

    public static boolean isExplosiveGrenadeEntity(final Projectile projectile) {
        final String cls = projectile.getClass().getName();
        if (cls.contains("GrenadeEntity")
                && !cls.contains("SmokeGrenadeEntity")
                && !cls.contains("StunGrenadeEntity")
                && !cls.contains("EffectCloudGrenadeEntity")) {
            return true;
        }
        final ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType());
        if (id == null) {
            return false;
        }
        final String key = id.toString();
        return key.contains("explode_grenade") || key.contains("sticky_grenade");
    }

    public static boolean isSmokeGrenadeEntity(final Projectile projectile) {
        final String cls = projectile.getClass().getName();
        if (cls.contains("SmokeGrenadeEntity")) {
            return true;
        }
        final ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType());
        return id != null && id.toString().contains("smoke_grenade");
    }

    public static boolean isFireEffectCloud(final AreaEffectCloud cloud) {
        if (cloud.getParticle().getType() == ParticleTypes.FLAME) {
            return true;
        }
        final String cls = cloud.getClass().getName();
        return cls.contains("SpEffectCloudEntity") || cls.contains("lrtactical");
    }

    /**
     * Implicit human-teammate synergy: detects when a living human teammate is taking fire
     * or has just been eliminated, publishing {@link TeamBlackboard} intel &amp; trade calls
     * so nearby bots naturally swing to trade or deploy support utility without requiring
     * any manual radio commands.
     */
    public void scanHumanTeammateCombatSignals(
            final CsBotPlayer bot,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self,
            final int tickCounter
    ) {
        if (arena == null || self == null || "NONE".equals(self.team())) {
            return;
        }
        final ServerLevel level = bot.serverLevel();
        final java.util.Set<UUID> currentlyAliveHumans = new java.util.HashSet<>();
        for (final BotPlayerSnapshot mate : arena.players()) {
            if (!mate.connected() || mate.spectator()
                    || mate.uuid().equals(self.uuid())
                    || !mate.team().equals(self.team())) {
                continue;
            }
            final ServerPlayer sp = resolveHumanPlayer(level, mate.uuid());
            if (sp == null) {
                continue;
            }
            if (mate.alive()) {
                currentlyAliveHumans.add(mate.uuid());
                final int lastSig = this.lastHumanHurtSignalTick.getOrDefault(mate.uuid(), -1000);
                if (sp.hurtTime > 0 && (tickCounter - lastSig) >= 12) {
                    final LivingEntity attacker = sp.getLastHurtByMob();
                    final BotPosition enemyPos;
                    if (attacker != null && attacker.isAlive() && !attacker.getUUID().equals(mate.uuid())) {
                        enemyPos = new BotPosition(attacker.getX(), attacker.getY(), attacker.getZ());
                    } else {
                        final double rad = Math.toRadians(sp.getYRot());
                        enemyPos = new BotPosition(
                                sp.getX() - Math.sin(rad) * 8.0d,
                                sp.getY(),
                                sp.getZ() + Math.cos(rad) * 8.0d);
                    }
                    this.lastHumanHurtSignalTick.put(mate.uuid(), tickCounter);
                    TeamBlackboard.reportIntel(arena.arenaName(), self.team(), enemyPos, mate.uuid(), false);
                    TeamBlackboard.reportTradeCall(
                            arena.arenaName(), self.team(), mate.uuid(), enemyPos, mate.position(), false);
                }
            } else if (this.prevAliveHumanTeammates.contains(mate.uuid())) {
                final LivingEntity killer = sp.getLastHurtByMob();
                final BotPosition enemyPos = (killer != null && killer.isAlive() && !killer.getUUID().equals(mate.uuid()))
                        ? new BotPosition(killer.getX(), killer.getY(), killer.getZ())
                        : mate.position();
                TeamBlackboard.reportIntel(arena.arenaName(), self.team(), enemyPos, mate.uuid(), true);
                TeamBlackboard.reportTradeCall(
                        arena.arenaName(), self.team(), mate.uuid(), enemyPos, mate.position(), true);
            }
        }
        this.prevAliveHumanTeammates.clear();
        this.prevAliveHumanTeammates.addAll(currentlyAliveHumans);
    }

    public static ServerPlayer resolveHumanPlayer(final ServerLevel level, final UUID uuid) {
        if (level == null || uuid == null) {
            return null;
        }
        final Entity e = level.getEntity(uuid);
        if (e instanceof ServerPlayer sp && !(sp instanceof CsBotPlayer)) {
            return sp;
        }
        return null;
    }

    public static boolean isHumanPlayer(final ServerLevel level, final UUID uuid) {
        return resolveHumanPlayer(level, uuid) != null;
    }

    /**
     * Returns the living human T teammate currently planting C4 (holding &amp; using the golden-apple C4),
     * or {@code null} if none.
     */
    public static BotPlayerSnapshot findHumanPlanter(
            final ServerLevel level,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        if (level == null || arena == null || self == null || !"T".equals(self.team())) {
            return null;
        }
        final C4BotSnapshot c4 = arena.c4();
        if (c4.state() != C4BotSnapshot.State.CARRIED || c4.carrierId() == null
                || c4.carrierId().equals(self.uuid())) {
            return null;
        }
        final ServerPlayer sp = resolveHumanPlayer(level, c4.carrierId());
        if (sp == null || !sp.isAlive()) {
            return null;
        }
        if (sp.isUsingItem() && sp.getUseItem().is(Items.GOLDEN_APPLE)) {
            return findPlayer(arena, c4.carrierId());
        }
        return null;
    }

    /**
     * Returns a living human CT teammate currently defusing the planted C4, or {@code null} if none.
     */
    public static BotPlayerSnapshot findHumanDefuser(
            final ServerLevel level,
            final ArenaBotSnapshot arena,
            final BotPlayerSnapshot self
    ) {
        if (level == null || arena == null || self == null || !"CT".equals(self.team())) {
            return null;
        }
        final C4BotSnapshot c4 = arena.c4();
        if (c4.state() != C4BotSnapshot.State.PLANTED || c4.position() == null) {
            return null;
        }
        final BotPosition c4Pos = c4.position();
        for (final BotPlayerSnapshot mate : arena.players()) {
            if (!mate.alive() || mate.spectator() || !mate.connected()
                    || mate.uuid().equals(self.uuid())
                    || !"CT".equals(mate.team())) {
                continue;
            }
            final double d2 = horizontalDistSq(mate.x(), mate.z(), c4Pos.x(), c4Pos.z());
            if (d2 > 4.2d * 4.2d || Math.abs(mate.y() - c4Pos.y()) > 2.5d) {
                continue;
            }
            final ServerPlayer sp = resolveHumanPlayer(level, mate.uuid());
            if (sp == null || !sp.isAlive()) {
                continue;
            }
            final ItemStack held = sp.getMainHandItem();
            final boolean holdingDefuser = !held.isEmpty()
                    && (held.getItem() instanceof net.minecraft.world.item.PickaxeItem
                    || held.getHoverName().getString().contains("拆弹")
                    || held.getHoverName().getString().contains("Defuser"));
            if (holdingDefuser && (sp.swinging || sp.isShiftKeyDown() || d2 <= 2.8d * 2.8d)) {
                return mate;
            }
        }
        return null;
    }

    public static BotPlayerSnapshot findPlayer(final ArenaBotSnapshot arena, final UUID id) {
        if (arena == null || id == null) {
            return null;
        }
        for (final BotPlayerSnapshot p : arena.players()) {
            if (p.uuid().equals(id)) {
                return p;
            }
        }
        return null;
    }

    public static double horizontalDistSq(final double x1, final double z1, final double x2, final double z2) {
        final double dx = x1 - x2;
        final double dz = z1 - z2;
        return dx * dx + dz * dz;
    }
}
