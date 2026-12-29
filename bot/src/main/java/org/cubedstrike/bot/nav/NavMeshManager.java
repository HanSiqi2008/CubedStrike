// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages loading, synchronous baking (with automatic backup), pure-geometry door/stair
 * walkability sampling, and saving of per-arena {@link NavMesh} files.
 */
public final class NavMeshManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(NavMeshManager.class);
    private static final double MIN_PLAYER_CLEARANCE = 0.62d;

    public record BakeResult(NavMesh mesh, Optional<Path> backupFile) {
    }

    private final Path navDirectory;
    private final Map<String, NavMesh> loaded = new ConcurrentHashMap<>();

    public NavMeshManager(final Path navDirectory) {
        this.navDirectory = navDirectory;
    }

    public Path fileFor(final String arenaName) {
        return this.navDirectory.resolve(arenaName + ".nav.json");
    }

    public Path backupDirectory() {
        return this.navDirectory.resolve("backups");
    }

    public Optional<NavMesh> get(final String arenaName) {
        if (arenaName == null || arenaName.isBlank()) {
            return Optional.empty();
        }
        final NavMesh existing = this.loaded.get(arenaName);
        if (existing != null) {
            return Optional.of(existing);
        }
        final Path file = this.fileFor(arenaName);
        if (Files.isRegularFile(file)) {
            try {
                final NavMesh mesh = NavMeshCodec.load(file);
                this.loaded.put(arenaName, mesh);
                return Optional.of(mesh);
            } catch (final IOException error) {
                LOGGER.warn("Failed to load NavMesh for arena '{}': {}", arenaName, error.getMessage());
            }
        }
        return Optional.empty();
    }

    public NavMesh getOrCreateEmpty(final String arenaName) {
        return this.get(arenaName).orElseGet(() -> {
            final NavMesh empty = new NavMesh(arenaName, List.of());
            this.loaded.put(arenaName, empty);
            return empty;
        });
    }

    public BakeResult bake(
            final ServerLevel level,
            final ArenaBotSnapshot snapshot
    ) throws IOException {
        final Optional<Path> backup = this.backupIfExists(snapshot.arenaName());
        final List<NavMeshBaker.SeedPoint> seeds = collectSeeds(snapshot);
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        final NavMeshBaker.WalkabilitySampler sampler = new NavMeshBaker.WalkabilitySampler() {
            @Override
            public NavMeshBaker.SampledCell sample(final int x, final int y, final int z) {
                return sampleWalkability(level, cursor, x, y, z);
            }

            @Override
            public boolean isPassable(final int x, final int y, final int z) {
                return isBlockPassable(level, cursor, x, y, z);
            }

            @Override
            public boolean canCrossEdge(final int cx, final int y, final int cz, final int nx, final int nz) {
                return canCrossBlockEdge(level, cursor, cx, y, cz, nx, nz);
            }

            @Override
            public boolean canCrossEdgeInBand(
                    final int cx, final int y, final int cz,
                    final int nx, final int nz,
                    final double minWorldY, final double maxWorldY
            ) {
                return canCrossBlockEdgeInBand(level, cursor, cx, y, cz, nx, nz, minWorldY, maxWorldY);
            }

            @Override
            public boolean hasThinLedgeStep(
                    final int cx, final int cz,
                    final int nx, final int ledgeBlockY, final int nz
            ) {
                return canStepOntoThinLedge(level, cursor, cx, cz, nx, ledgeBlockY, nz);
            }

            @Override
            public boolean isClimbable(final int x, final int y, final int z) {
                cursor.set(x, y, z);
                return level.getBlockState(cursor).is(net.minecraft.tags.BlockTags.CLIMBABLE);
            }
        };
        final List<NavMeshBaker.BombSiteZone> bombSites = collectBombSites(snapshot);
        final NavMesh mesh = NavMeshBaker.bake(
                snapshot.arenaName(),
                seeds,
                sampler,
                NavMeshBaker.DEFAULT_MAX_CELLS,
                bombSites
        );
        applyTacticalTags(mesh, snapshot);
        this.loaded.put(snapshot.arenaName(), mesh);
        NavMeshCodec.save(mesh, this.fileFor(snapshot.arenaName()));
        return new BakeResult(mesh, backup);
    }

    public Optional<Path> backupIfExists(final String arenaName) throws IOException {
        final Optional<Path> backup = NavMeshCodec.backupIfExists(
                this.fileFor(arenaName), this.backupDirectory(), arenaName);
        backup.ifPresent(file -> LOGGER.info(
                "Backed up existing NavMesh '{}' -> {}", this.fileFor(arenaName), file));
        return backup;
    }

    public void save(final String arenaName) throws IOException {
        final NavMesh mesh = this.loaded.get(arenaName);
        if (mesh != null) {
            NavMeshCodec.save(mesh, this.fileFor(arenaName));
        }
    }

    public void reloadAll() {
        this.loaded.clear();
    }

    private static List<NavMeshBaker.SeedPoint> collectSeeds(final ArenaBotSnapshot snapshot) {
        final List<NavMeshBaker.SeedPoint> seeds = new ArrayList<>();
        for (final BotPosition p : snapshot.ctSpawns()) {
            seeds.add(new NavMeshBaker.SeedPoint(
                    (int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z())));
        }
        for (final BotPosition p : snapshot.tSpawns()) {
            seeds.add(new NavMeshBaker.SeedPoint(
                    (int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z())));
        }
        for (final BotPosition p : snapshot.c4PlantZones()) {
            seeds.add(new NavMeshBaker.SeedPoint(
                    (int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z())));
        }
        if (seeds.isEmpty() && snapshot.lobby() != null) {
            final BotPosition p = snapshot.lobby();
            seeds.add(new NavMeshBaker.SeedPoint(
                    (int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z())));
        }
        return seeds;
    }

    private static List<NavMeshBaker.BombSiteZone> collectBombSites(final ArenaBotSnapshot snapshot) {
        final List<NavMeshBaker.BombSiteZone> sites = new ArrayList<>();
        final double radius = Math.max(0.5d, snapshot.c4PlantRadius());
        int idx = 0;
        for (final BotPosition p : snapshot.c4PlantZones()) {
            sites.add(new NavMeshBaker.BombSiteZone(
                    p.x(), p.y(), p.z(), radius, "SITE_" + (char) ('A' + (idx % 26))));
            idx++;
        }
        return sites;
    }

    private static void applyTacticalTags(final NavMesh mesh, final ArenaBotSnapshot snapshot) {
        for (final BotPosition p : snapshot.ctSpawns()) {
            final NavArea area = mesh.findNearestArea(p.x(), p.y(), p.z());
            if (area != null) {
                area.flags().add("CT_SPAWN");
            }
        }
        for (final BotPosition p : snapshot.tSpawns()) {
            final NavArea area = mesh.findNearestArea(p.x(), p.y(), p.z());
            if (area != null) {
                area.flags().add("T_SPAWN");
            }
        }
        // BOMB_SITE areas are partitioned strictly during bake; only fall back to nearest area
        // if a configured site has no baked BOMB_SITE area yet.
        int siteIdx = 0;
        for (final BotPosition p : snapshot.c4PlantZones()) {
            final String siteName = "SITE_" + (char) ('A' + (siteIdx % 26));
            boolean hasSiteArea = false;
            for (final NavArea area : mesh.areas()) {
                if (area.flags().contains("BOMB_SITE") && siteName.equals(area.placeName())) {
                    hasSiteArea = true;
                    break;
                }
            }
            if (!hasSiteArea) {
                final NavArea area = mesh.findNearestArea(p.x(), p.y(), p.z());
                if (area != null) {
                    area.flags().add("BOMB_SITE");
                    if (area.placeName().isEmpty()) {
                        area.setPlaceName(siteName);
                    }
                }
            }
            siteIdx++;
        }
    }

    /**
     * Pure-geometry passability check: returns true if the block is empty, is a hand-openable
     * door/gate, OR leaves at least {@value #MIN_PLAYER_CLEARANCE} horizontal clearance in X and Z.
     * Never inspects {@code DoorBlock.OPEN} so sideways/backwards doors work accurately.
     */
    public static boolean isBlockPassable(
            final ServerLevel level,
            final BlockPos.MutableBlockPos pos,
            final int x,
            final int y,
            final int z
    ) {
        if (y <= level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
            return false;
        }
        pos.set(x, y, z);
        final BlockState state = level.getBlockState(pos);
        if (state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
            return false;
        }
        if (isHandOpenableDoor(state)) {
            return true;
        }
        final VoxelShape shape = state.getCollisionShape(level, pos);
        return shape.isEmpty() || hasHorizontalClearance(shape);
    }

    /**
     * Checks whether a player can physically cross the shared boundary edge between
     * {@code (cx, y, cz)} and {@code (nx, y, nz)} based solely on collision geometry.
     */
    public static boolean canCrossBlockEdge(
            final ServerLevel level,
            final BlockPos.MutableBlockPos pos,
            final int cx,
            final int y,
            final int cz,
            final int nx,
            final int nz
    ) {
        return canCrossBlockEdgeInBand(level, pos, cx, y, cz, nx, nz, y, y + 1.0d);
    }

    /**
     * Vertical-band variant of {@link #canCrossBlockEdge} that ignores collision sub-boxes
     * strictly above {@code maxWorldY} or strictly below {@code minWorldY} (e.g. a top-slab
     * ceiling at y+0.5 when the player's head tops out at y+0.25 on a bottom-slab floor).
     */
    public static boolean canCrossBlockEdgeInBand(
            final ServerLevel level,
            final BlockPos.MutableBlockPos pos,
            final int cx,
            final int y,
            final int cz,
            final int nx,
            final int nz,
            final double minWorldY,
            final double maxWorldY
    ) {
        final double localMinY = Math.max(0.0d, minWorldY - y);
        final double localMaxY = Math.min(1.0d, maxWorldY - y);
        if (localMinY >= localMaxY - 1e-4d) {
            return true;
        }
        final int dx = nx - cx;
        final int dz = nz - cz;
        pos.set(cx, y, cz);
        final BlockState srcState = level.getBlockState(pos);
        if (!isHandOpenableDoor(srcState)) {
            final VoxelShape srcShape = srcState.getCollisionShape(level, pos);
            if (!srcShape.isEmpty() && isEdgeBlockedInBand(srcShape, dx, dz, localMinY, localMaxY)) {
                return false;
            }
        }
        pos.set(nx, y, nz);
        final BlockState dstState = level.getBlockState(pos);
        if (!isHandOpenableDoor(dstState)) {
            final VoxelShape dstShape = dstState.getCollisionShape(level, pos);
            if (!dstShape.isEmpty() && isEdgeBlockedInBand(dstShape, -dx, -dz, localMinY, localMaxY)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks if {@code (nx, ledgeBlockY, nz)} holds a thin obstacle (such as iron bars or a glass
     * pane) standing on top of a solid full block at {@code ledgeBlockY - 1}, leaving at least
     * 0.30 blocks of exposed horizontal rim on the side facing {@code (cx, cz)} so a player can
     * step onto the rim and then jump onto the top of the thin obstacle.
     */
    public static boolean canStepOntoThinLedge(
            final ServerLevel level,
            final BlockPos.MutableBlockPos pos,
            final int cx,
            final int cz,
            final int nx,
            final int ledgeBlockY,
            final int nz
    ) {
        if (ledgeBlockY <= level.getMinBuildHeight() + 1 || ledgeBlockY >= level.getMaxBuildHeight() - 2) {
            return false;
        }
        // Require solid full-height support block B directly beneath the thin obstacle F.
        pos.set(nx, ledgeBlockY - 1, nz);
        final VoxelShape baseShape = level.getBlockState(pos).getCollisionShape(level, pos);
        if (baseShape.isEmpty() || baseShape.max(Direction.Axis.Y) < 0.95d) {
            return false;
        }
        pos.set(nx, ledgeBlockY, nz);
        final BlockState obsState = level.getBlockState(pos);
        final VoxelShape obsShape = obsState.getCollisionShape(level, pos);
        if (obsShape.isEmpty() || obsShape.max(Direction.Axis.Y) > 1.05d) {
            return false;
        }
        final int dx = nx - cx;
        final int dz = nz - cz;
        final double exposedRim;
        if (dx > 0) {
            exposedRim = obsShape.min(Direction.Axis.X);
        } else if (dx < 0) {
            exposedRim = 1.0d - obsShape.max(Direction.Axis.X);
        } else if (dz > 0) {
            exposedRim = obsShape.min(Direction.Axis.Z);
        } else if (dz < 0) {
            exposedRim = 1.0d - obsShape.max(Direction.Axis.Z);
        } else {
            return false;
        }
        return exposedRim >= 0.30d;
    }

    public static boolean isHandOpenableDoor(final BlockState state) {
        if (state.getBlock() instanceof DoorBlock door) {
            return door.type().canOpenByHand();
        }
        return state.getBlock() instanceof FenceGateBlock;
    }

    /**
     * Returns true if {@code shape} leaves a contiguous open gap >= 0.62 blocks wide in both
     * horizontal axes (e.g. open door panel 0.1875 thick leaves 0.8125 open space).
     */
    public static boolean hasHorizontalClearance(final VoxelShape shape) {
        final List<AABB> boxes = shape.toAabbs();
        if (boxes.isEmpty()) {
            return true;
        }
        return maxGapX(boxes) >= MIN_PLAYER_CLEARANCE && maxGapZ(boxes) >= MIN_PLAYER_CLEARANCE;
    }

    /**
     * Returns true if {@code shape} blocks the exit edge in direction {@code (dx, dz)}
     * (leaving < 0.62 horizontal passage width along that face).
     */
    public static boolean isEdgeBlocked(final VoxelShape shape, final int dx, final int dz) {
        return isEdgeBlockedInBand(shape, dx, dz, 0.0d, 1.0d);
    }

    public static boolean isEdgeBlockedInBand(
            final VoxelShape shape,
            final int dx,
            final int dz,
            final double localMinY,
            final double localMaxY
    ) {
        final List<AABB> boxes = shape.toAabbs();
        if (boxes.isEmpty()) {
            return false;
        }
        final List<AABB> onFace = new ArrayList<>();
        for (final AABB box : boxes) {
            if (box.maxY <= localMinY + 1e-4d || box.minY >= localMaxY - 1e-4d) {
                continue;
            }
            if (dx > 0 && box.maxX > 0.78d) {
                onFace.add(box);
            } else if (dx < 0 && box.minX < 0.22d) {
                onFace.add(box);
            } else if (dz > 0 && box.maxZ > 0.78d) {
                onFace.add(box);
            } else if (dz < 0 && box.minZ < 0.22d) {
                onFace.add(box);
            }
        }
        if (onFace.isEmpty()) {
            return false;
        }
        return dx != 0
                ? maxGapZ(onFace) < MIN_PLAYER_CLEARANCE
                : maxGapX(onFace) < MIN_PLAYER_CLEARANCE;
    }

    private static double maxGapX(final List<AABB> boxes) {
        final List<double[]> intervals = new ArrayList<>(boxes.size());
        for (final AABB b : boxes) {
            intervals.add(new double[]{Math.max(0.0d, b.minX), Math.min(1.0d, b.maxX)});
        }
        return maxFreeInterval(intervals);
    }

    private static double maxGapZ(final List<AABB> boxes) {
        final List<double[]> intervals = new ArrayList<>(boxes.size());
        for (final AABB b : boxes) {
            intervals.add(new double[]{Math.max(0.0d, b.minZ), Math.min(1.0d, b.maxZ)});
        }
        return maxFreeInterval(intervals);
    }

    private static double maxFreeInterval(final List<double[]> intervals) {
        intervals.sort(Comparator.comparingDouble(a -> a[0]));
        double cursor = 0.0d;
        double bestGap = 0.0d;
        for (final double[] iv : intervals) {
            if (iv[0] > cursor) {
                bestGap = Math.max(bestGap, iv[0] - cursor);
            }
            if (iv[1] > cursor) {
                cursor = iv[1];
            }
        }
        return Math.max(bestGap, 1.0d - cursor);
    }

    private static NavMeshBaker.SampledCell sampleWalkability(
            final ServerLevel level,
            final BlockPos.MutableBlockPos pos,
            final int x,
            final int y,
            final int z
    ) {
        if (y <= level.getMinBuildHeight() + 1 || y >= level.getMaxBuildHeight() - 2) {
            return NavMeshBaker.SampledCell.BLOCKED;
        }
        pos.set(x, y - 1, z);
        final BlockState floor = level.getBlockState(pos);
        final VoxelShape floorShape = floor.getCollisionShape(level, pos);
        if (floorShape.isEmpty() || floor.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
            return NavMeshBaker.SampledCell.BLOCKED;
        }
        final double floorMaxY = floorShape.max(Direction.Axis.Y);
        // Reject fences/walls whose collision box extends above 1 block (e.g. 1.5 blocks tall).
        if (floorMaxY > 1.05d) {
            return NavMeshBaker.SampledCell.BLOCKED;
        }
        final boolean isStair = floor.getBlock() instanceof StairBlock
                && floor.hasProperty(StairBlock.HALF)
                && floor.getValue(StairBlock.HALF) == Half.BOTTOM;
        final double surfaceY = (y - 1) + floorMaxY;

        pos.set(x, y, z);
        final BlockState feet = level.getBlockState(pos);
        if (feet.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
            return NavMeshBaker.SampledCell.BLOCKED;
        }
        // Allow wading through 1-block-deep shallow water (e.g. fountains/puddles),
        // but reject deep water (>= 2 blocks deep) where the head block is also submerged.
        if (!feet.getFluidState().isEmpty()) {
            pos.set(x, y + 1, z);
            if (!level.getBlockState(pos).getFluidState().isEmpty()) {
                return NavMeshBaker.SampledCell.BLOCKED;
            }
            pos.set(x, y, z);
        }
        final boolean isDoor = isHandOpenableDoor(feet);
        if (!isDoor) {
            final VoxelShape feetShape = feet.getCollisionShape(level, pos);
            if (!feetShape.isEmpty() && !hasHorizontalClearance(feetShape)) {
                return NavMeshBaker.SampledCell.BLOCKED;
            }
        }

        // Player standing height is 1.8 blocks (crouch 1.5 blocks) above surfaceY.
        // For stairs, the lower step is at surfaceY - 0.5, so tight stairwells remain passable.
        final double clearanceBase = isStair ? (surfaceY - 0.5d) : surfaceY;
        final double headTopY = clearanceBase + 1.8d;
        final int headBlockY = (int) Math.floor(headTopY);
        if (headBlockY >= y + 1) {
            pos.set(x, y + 1, z);
            final BlockState head = level.getBlockState(pos);
            if (!isHandOpenableDoor(head)) {
                final VoxelShape headShape = head.getCollisionShape(level, pos);
                if (!headShape.isEmpty() && !hasHorizontalClearance(headShape)) {
                    final double ceilingBottomY = (y + 1) + headShape.min(Direction.Axis.Y);
                    final double clearance = ceilingBottomY - clearanceBase;
                    if (clearance >= 1.8d) {
                        return NavMeshBaker.SampledCell.walkable(surfaceY, isStair, isDoor);
                    }
                    return clearance >= 1.5d
                            ? NavMeshBaker.SampledCell.crouch(surfaceY, isStair, isDoor)
                            : NavMeshBaker.SampledCell.BLOCKED;
                }
            }
        }
        return NavMeshBaker.SampledCell.walkable(surfaceY, isStair, isDoor);
    }
}
