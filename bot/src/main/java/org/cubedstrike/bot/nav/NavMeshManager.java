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

    public record BakeResult(NavMesh mesh, Optional<Path> backupFile, int rejectedLinks) {
    }

    public record FloodFillResult(List<NavArea> addedAreas, int bridgedConnections, String diagnostic) {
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
            final ArenaBotSnapshot snapshot,
            final java.util.function.Consumer<String> progress
    ) throws IOException {
        final Optional<NavMesh> previous = this.get(snapshot.arenaName());
        if (previous.isEmpty() && Files.exists(fileFor(snapshot.arenaName()))) {
            throw new IOException("旧导航文件无法读取，已取消覆盖");
        }
        final List<NavMeshBaker.SeedPoint> seeds = collectSeeds(snapshot);
        final NavMeshBaker.WalkabilitySampler sampler = createLevelSampler(level);
        final List<NavMeshBaker.BombSiteZone> bombSites = collectBombSites(snapshot);
        progress.accept("采样地形、划分区域并验证跳跃和下落连接");
        final NavMesh mesh = NavMeshBaker.bake(
                snapshot.arenaName(),
                seeds,
                sampler,
                NavMeshBaker.DEFAULT_MAX_CELLS,
                bombSites
        );
        if (mesh.areaCount() == 0) throw new IOException("未烘焙出可行走区域，已保留旧图");
        applyTacticalTags(mesh, snapshot);
        previous.ifPresent(mesh::inheritAnnotations);
        final var required = new java.util.HashMap<String, java.util.Set<String>>();
        for (String team : List.of("CT_SPAWN", "T_SPAWN")) {
            var sites = TacticalAnalyzer.reachableSites(mesh, team);
            previous.ifPresent(old -> sites.addAll(TacticalAnalyzer.reachableSites(old, team)));
            required.put(team, sites);
        }
        final int rejected = TraversalCheck.prune(mesh, (x, y, z) ->
                !level.getBlockCollisions(null, new AABB(x-0.299, y+0.001, z-0.299,
                        x+0.299, y+1.799, z+0.299)).iterator().hasNext());
        for (var entry : required.entrySet()) {
            entry.getValue().removeAll(TacticalAnalyzer.reachableSites(mesh, entry.getKey()));
            if (!entry.getValue().isEmpty()) {
                throw new IOException(entry.getKey() + " 失去通往 " + entry.getValue()
                        + " 的路线，已保留旧图。可改用 /csbot nav analyze");
            }
        }
        return analyzeAndSave(level, mesh, rejected, false, progress);
    }

    public BakeResult analyze(ServerLevel level, ArenaBotSnapshot snapshot, boolean preview,
                              java.util.function.Consumer<String> progress) throws IOException {
        NavMesh mesh = get(snapshot.arenaName()).orElseThrow(() -> new IOException("请先烘焙导航网格"));
        if (mesh.areaCount() == 0) throw new IOException("导航网格为空");
        return analyzeAndSave(level, mesh, 0, preview, progress);
    }

    private BakeResult analyzeAndSave(ServerLevel level, NavMesh mesh, int rejected, boolean preview,
                                      java.util.function.Consumer<String> progress)
            throws IOException {
        if (mesh.areasWithFlag("CT_SPAWN").isEmpty() || mesh.areasWithFlag("T_SPAWN").isEmpty()) {
            throw new IOException("缺少 CT_SPAWN 或 T_SPAWN，已取消写入");
        }
        // World reads stay on the server thread. Never publish partial results to active bots.
        final String arena = mesh.arenaName();
        final var points = TacticalAnalyzer.analyze(mesh, (x,y,z,u,v,w) ->
                level.clip(new net.minecraft.world.level.ClipContext(
                        new net.minecraft.world.phys.Vec3(x,y,z), new net.minecraft.world.phys.Vec3(u,v,w),
                        net.minecraft.world.level.ClipContext.Block.COLLIDER,
                        net.minecraft.world.level.ClipContext.Fluid.NONE,
                        net.minecraft.world.phys.shapes.CollisionContext.empty())).getType()
                        != net.minecraft.world.phys.HitResult.Type.MISS, message -> {
                            LOGGER.info("[Nav] {} {}", arena, message);
                            progress.accept(message);
                        });
        final NavMesh next = new NavMesh(arena, List.copyOf(mesh.areas()));
        next.replacePoints(points);
        if (preview) return new BakeResult(next, Optional.empty(), rejected);
        final Optional<Path> backup = backupIfExists(arena);
        NavMeshCodec.save(next, fileFor(arena));
        loaded.put(arena, next);
        return new BakeResult(next, backup, rejected);
    }

    /**
     * Runs an incremental flood-fill bake starting from {@code (seedX, seedY, seedZ)} (e.g. a
     * parkour-only balcony or ledge), stopping automatically at any cells already covered by
     * existing areas in the arena's {@link NavMesh} so existing geometry is never duplicated.
     */
    public FloodFillResult floodFillFrom(
            final ServerLevel level,
            final String arenaName,
            final int seedX,
            final double exactPlayerY,
            final int seedZ,
            final int maxCells
    ) {
        final NavMesh mesh = this.getOrCreateEmpty(arenaName);
        final NavMeshBaker.WalkabilitySampler baseSampler = createLevelSampler(level);
        final NavMeshBaker.WalkabilitySampler boundedSampler = new NavMeshBaker.WalkabilitySampler() {
            @Override
            public NavMeshBaker.SampledCell sample(final int x, final int y, final int z) {
                final NavMeshBaker.SampledCell cell = baseSampler.sample(x, y, z);
                if (!cell.isWalkable()) {
                    return cell;
                }
                if (findCoveringArea(mesh, x + 0.5d, cell.surfaceY(), z + 0.5d) != null) {
                    return NavMeshBaker.SampledCell.BLOCKED;
                }
                return cell;
            }

            @Override
            public boolean isPassable(final int x, final int y, final int z) {
                return baseSampler.isPassable(x, y, z);
            }

            @Override
            public boolean canCrossEdge(final int cx, final int y, final int cz, final int nx, final int nz) {
                return baseSampler.canCrossEdge(cx, y, cz, nx, nz);
            }

            @Override
            public boolean canCrossEdgeInBand(
                    final int cx, final int y, final int cz,
                    final int nx, final int nz,
                    final double minWorldY, final double maxWorldY
            ) {
                return baseSampler.canCrossEdgeInBand(cx, y, cz, nx, nz, minWorldY, maxWorldY);
            }

            @Override
            public boolean hasThinLedgeStep(
                    final int cx, final int cz,
                    final int nx, final int ledgeBlockY, final int nz
            ) {
                return baseSampler.hasThinLedgeStep(cx, cz, nx, ledgeBlockY, nz);
            }

            @Override
            public boolean isClimbable(final int x, final int y, final int z) {
                return baseSampler.isClimbable(x, y, z);
            }
        };

        // Pick the walkable cell at (seedX, y, seedZ) whose surfaceY is closest to exactPlayerY
        // (handles bottom slabs / carpets / stairs where floor(playerY) is 1 below the cell Y).
        final int baseY = (int) Math.floor(exactPlayerY);
        int bestSeedY = Integer.MIN_VALUE;
        double bestDist = Double.MAX_VALUE;
        for (int y = baseY - 1; y <= baseY + 2; y++) {
            final NavMeshBaker.SampledCell c = boundedSampler.sample(seedX, y, seedZ);
            if (c.isWalkable()) {
                final double d = Math.abs(c.surfaceY() - exactPlayerY);
                if (d < bestDist) {
                    bestDist = d;
                    bestSeedY = y;
                }
            }
        }
        if (bestSeedY == Integer.MIN_VALUE) {
            final String reason = diagnoseFloodFillFailure(level, mesh, seedX, exactPlayerY, seedZ);
            return new FloodFillResult(List.of(), 0, reason);
        }

        final int limit = Math.max(16, Math.min(10_000, maxCells));
        final NavMesh patch = NavMeshBaker.bake(
                arenaName,
                List.of(new NavMeshBaker.SeedPoint(seedX, bestSeedY, seedZ)),
                boundedSampler,
                limit
        );
        if (patch.areaCount() == 0) {
            final String reason = diagnoseFloodFillFailure(level, mesh, seedX, exactPlayerY, seedZ);
            return new FloodFillResult(List.of(), 0, reason);
        }

        final List<NavArea> existingSnapshot = new ArrayList<>(mesh.areas());
        final Map<Integer, NavArea> remapped = new java.util.LinkedHashMap<>();
        final List<NavArea> added = new ArrayList<>(patch.areaCount());
        for (final NavArea raw : patch.areas()) {
            final NavArea created = mesh.createArea(
                    raw.minX(), raw.maxX(), raw.minZ(), raw.maxZ(), raw.y(), raw.placeName());
            created.flags().addAll(raw.flags());
            remapped.put(raw.id(), created);
            added.add(created);
        }
        // Remap internal connections among newly flood-filled areas.
        for (final NavArea raw : patch.areas()) {
            final NavArea from = remapped.get(raw.id());
            if (from == null) {
                continue;
            }
            for (final NavConnection conn : raw.connections()) {
                final NavArea to = remapped.get(conn.targetAreaId());
                if (to != null && to.id() != from.id()) {
                    from.putConnection(new NavConnection(
                            to.id(), conn.type(), conn.portalX(), conn.portalY(), conn.portalZ()));
                }
            }
        }
        // Auto-bridge adjacent borders to existing areas (WALK for same floor, DROP off elevated ledges).
        int bridged = 0;
        for (final NavArea fresh : added) {
            for (final NavArea old : existingSnapshot) {
                if (!sharesHorizontalBorder(fresh, old)) {
                    continue;
                }
                final double dy = old.y() - fresh.y();
                final double[] portal = sharedBorderMidpoint(fresh, old);
                if (Math.abs(dy) <= 0.55d) {
                    if (fresh.connectionTo(old.id()).isEmpty()) {
                        fresh.putConnection(new NavConnection(
                                old.id(), NavLinkType.WALK, portal[0], old.y(), portal[1]));
                        bridged++;
                    }
                    if (old.connectionTo(fresh.id()).isEmpty()) {
                        old.putConnection(new NavConnection(
                                fresh.id(), NavLinkType.WALK, portal[0], fresh.y(), portal[1]));
                        bridged++;
                    }
                } else if (dy < -0.55d && dy >= -4.0d) {
                    if (fresh.connectionTo(old.id()).isEmpty()) {
                        fresh.putConnection(new NavConnection(
                                old.id(), NavLinkType.DROP, portal[0], old.y(), portal[1]));
                        bridged++;
                    }
                } else if (dy > 0.55d && dy <= 1.25d) {
                    if (fresh.connectionTo(old.id()).isEmpty()) {
                        fresh.putConnection(new NavConnection(
                                old.id(), NavLinkType.JUMP, portal[0], old.y(), portal[1]));
                        bridged++;
                    }
                    if (old.connectionTo(fresh.id()).isEmpty()) {
                        old.putConnection(new NavConnection(
                                fresh.id(), NavLinkType.DROP, portal[0], fresh.y(), portal[1]));
                        bridged++;
                    }
                }
            }
        }
        return new FloodFillResult(added, bridged, "");
    }

    private static NavArea findCoveringArea(
            final NavMesh mesh,
            final double x,
            final double surfaceY,
            final double z
    ) {
        for (final NavArea area : mesh.areas()) {
            if (Math.abs(area.y() - surfaceY) <= 0.40d && area.contains(x, area.y(), z)) {
                return area;
            }
        }
        return null;
    }

    private static String diagnoseFloodFillFailure(
            final ServerLevel level,
            final NavMesh mesh,
            final int x,
            final double exactPlayerY,
            final int z
    ) {
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        final int baseY = (int) Math.floor(exactPlayerY);
        // First check if a walkable cell exists here but is already covered by an existing NavArea.
        for (int y = baseY - 1; y <= baseY + 2; y++) {
            final NavMeshBaker.SampledCell cell = sampleWalkability(level, cursor, x, y, z);
            if (cell.isWalkable()) {
                final NavArea covering = findCoveringArea(mesh, x + 0.5d, cell.surfaceY(), z + 0.5d);
                if (covering != null) {
                    return "已被现有 Area #" + covering.id()
                            + " (y=" + String.format(java.util.Locale.ROOT, "%.2f", covering.y())
                            + ") 覆盖";
                }
            }
        }
        // Otherwise inspect the block column around exactPlayerY to explain why walkability rejected it.
        final int y = (exactPlayerY - baseY) > 0.05d ? baseY + 1 : baseY;
        cursor.set(x, y - 1, z);
        final BlockState floor = level.getBlockState(cursor);
        final VoxelShape floorShape = floor.getCollisionShape(level, cursor);
        final String floorName = floor.getBlock().getDescriptionId().replace("block.minecraft.", "");
        if (floorShape.isEmpty()) {
            return "脚下(" + (y - 1) + ")方块 " + floorName + " 无碰撞箱";
        }
        final double floorMaxY = floorShape.max(Direction.Axis.Y);
        if (floorMaxY > 1.05d) {
            return "脚下(" + (y - 1) + ")方块 " + floorName
                    + " 碰撞高度=" + String.format(java.util.Locale.ROOT, "%.2f", floorMaxY) + " > 1.05";
        }
        cursor.set(x, y, z);
        final BlockState feet = level.getBlockState(cursor);
        final VoxelShape feetShape = feet.getCollisionShape(level, cursor);
        if (!isHandOpenableDoor(feet) && !feetShape.isEmpty() && !hasHorizontalClearance(feetShape)) {
            final String feetName = feet.getBlock().getDescriptionId().replace("block.minecraft.", "");
            return "脚部(" + y + ")被方块 " + feetName + " 阻挡";
        }
        cursor.set(x, y + 1, z);
        final BlockState head = level.getBlockState(cursor);
        final VoxelShape headShape = head.getCollisionShape(level, cursor);
        if (!isHandOpenableDoor(head) && !headShape.isEmpty() && !hasHorizontalClearance(headShape)) {
            final String headName = head.getBlock().getDescriptionId().replace("block.minecraft.", "");
            final double surfaceY = (y - 1) + floorMaxY;
            final double clearance = ((y + 1) + headShape.min(Direction.Axis.Y)) - surfaceY;
            return "头部(" + (y + 1) + ")被 " + headName
                    + " 挡住（净空=" + String.format(java.util.Locale.ROOT, "%.2f", clearance) + " < 1.50）";
        }
        return "脚下(" + (y - 1) + ")=" + floorName + " 不可站立";
    }

    private static boolean sharesHorizontalBorder(final NavArea a, final NavArea b) {
        final boolean touchX = (a.maxX() + 1 == b.minX() || b.maxX() + 1 == a.minX())
                && Math.max(a.minZ(), b.minZ()) <= Math.min(a.maxZ(), b.maxZ());
        final boolean touchZ = (a.maxZ() + 1 == b.minZ() || b.maxZ() + 1 == a.minZ())
                && Math.max(a.minX(), b.minX()) <= Math.min(a.maxX(), b.maxX());
        return touchX || touchZ;
    }

    private static double[] sharedBorderMidpoint(final NavArea a, final NavArea b) {
        if (a.maxX() + 1 == b.minX()) {
            final double mz = (Math.max(a.minZ(), b.minZ()) + Math.min(a.maxZ(), b.maxZ()) + 1) * 0.5d;
            return new double[]{a.maxX() + 1.0d, mz};
        }
        if (b.maxX() + 1 == a.minX()) {
            final double mz = (Math.max(a.minZ(), b.minZ()) + Math.min(a.maxZ(), b.maxZ()) + 1) * 0.5d;
            return new double[]{a.minX(), mz};
        }
        if (a.maxZ() + 1 == b.minZ()) {
            final double mx = (Math.max(a.minX(), b.minX()) + Math.min(a.maxX(), b.maxX()) + 1) * 0.5d;
            return new double[]{mx, a.maxZ() + 1.0d};
        }
        final double mx = (Math.max(a.minX(), b.minX()) + Math.min(a.maxX(), b.maxX()) + 1) * 0.5d;
        return new double[]{mx, a.minZ()};
    }

    private static NavMeshBaker.WalkabilitySampler createLevelSampler(final ServerLevel level) {
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        return new NavMeshBaker.WalkabilitySampler() {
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
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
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
     * Returns true if {@code shape} leaves a contiguous open strip >= 0.62 blocks wide across
     * the full cell in either horizontal axis (e.g. an open iron door panel 0.1875 thick along
     * one wall leaves a full 0.8125 x 1.0 walkable corridor, while centered iron bars or closed
     * fence gates leave at most 0.4375 and are rejected).
     */
    public static boolean hasHorizontalClearance(final VoxelShape shape) {
        final List<AABB> boxes = shape.toAabbs();
        if (boxes.isEmpty()) {
            return true;
        }
        return maxGapX(boxes) >= MIN_PLAYER_CLEARANCE || maxGapZ(boxes) >= MIN_PLAYER_CLEARANCE;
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
        if (y <= level.getMinBuildHeight() || y >= level.getMaxBuildHeight() - 1) {
            return NavMeshBaker.SampledCell.BLOCKED;
        }
        pos.set(x, y - 1, z);
        final BlockState floor = level.getBlockState(pos);
        final VoxelShape floorShape = floor.getCollisionShape(level, pos);
        if (floorShape.isEmpty()
                || floor.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)
                || floor.is(net.minecraft.tags.BlockTags.CLIMBABLE)
                || floor.getBlock() instanceof DoorBlock) {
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

    /**
     * Local specialized baker: scans existing {@link NavArea}s within {@code radius} blocks of
     * {@code (centerX, centerZ)} and adds verified one-way {@link NavLinkType#DROP} connections
     * for high drops ({@code 0.55 < dy <= 16.0}) whose horizontal exit and vertical shaft are clear.
     */
    public int localBakeHighDrop(
            final ServerLevel level,
            final String arenaName,
            final double centerX,
            final double centerZ,
            final double radius
    ) {
        final Optional<NavMesh> meshOpt = this.get(arenaName);
        if (meshOpt.isEmpty()) {
            return 0;
        }
        final NavMesh mesh = meshOpt.get();
        final double clampedR = Math.max(2.0d, Math.min(64.0d, radius));
        final double rSq = clampedR * clampedR;
        final double lowRSq = (clampedR + 6.0d) * (clampedR + 6.0d);

        final List<NavArea> highCandidates = new ArrayList<>();
        final List<NavArea> lowCandidates = new ArrayList<>();
        for (final NavArea area : mesh.areas()) {
            final double dx = area.centerX() - centerX;
            final double dz = area.centerZ() - centerZ;
            final double d2 = dx * dx + dz * dz;
            if (d2 <= rSq) {
                highCandidates.add(area);
            }
            if (d2 <= lowRSq) {
                lowCandidates.add(area);
            }
        }

        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        final int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        int added = 0;

        for (final NavArea high : highCandidates) {
            final int highFootY = (int) Math.floor(high.y() + 0.05d);
            for (final NavArea low : lowCandidates) {
                if (high.id() == low.id() || high.connectionTo(low.id()).isPresent()) {
                    continue;
                }
                final double drop = high.y() - low.y();
                if (drop <= 0.55d || drop > 16.0d) {
                    continue;
                }
                // Quick bounding-box proximity filter: must touch or be within 1 block horizontally.
                if (low.maxX() < high.minX() - 1 || low.minX() > high.maxX() + 1
                        || low.maxZ() < high.minZ() - 1 || low.minZ() > high.maxZ() + 1) {
                    continue;
                }

                // Search shared / adjacent boundary cells for a clear step-off and vertical drop shaft.
                final double[] portal = findClearHighDropPortal(level, cursor, high, low, highFootY, dirs);
                if (portal != null) {
                    high.putConnection(new NavConnection(
                            low.id(), NavLinkType.DROP, portal[0], low.y(), portal[1]));
                    added++;
                }
            }
        }
        return added;
    }

    private static double[] findClearHighDropPortal(
            final ServerLevel level,
            final BlockPos.MutableBlockPos cursor,
            final NavArea high,
            final NavArea low,
            final int highFootY,
            final int[][] dirs
    ) {
        final int lowFootY = (int) Math.floor(low.y() + 0.05d);
        double sumX = 0.0d;
        double sumZ = 0.0d;
        int count = 0;

        // Inspect perimeter cells of high that border or step directly into low.
        final int minEx = Math.max(high.minX(), low.minX() - 1);
        final int maxEx = Math.min(high.maxX(), low.maxX() + 1);
        final int minEz = Math.max(high.minZ(), low.minZ() - 1);
        final int maxEz = Math.min(high.maxZ(), low.maxZ() + 1);

        for (int ex = minEx; ex <= maxEx; ex++) {
            for (int ez = minEz; ez <= maxEz; ez++) {
                // Only perimeter cells of high can step off a ledge.
                if (ex > high.minX() && ex < high.maxX() && ez > high.minZ() && ez < high.maxZ()) {
                    continue;
                }
                for (final int[] d : dirs) {
                    final int nx = ex + d[0];
                    final int nz = ez + d[1];
                    if (nx >= high.minX() && nx <= high.maxX() && nz >= high.minZ() && nz <= high.maxZ()) {
                        continue;
                    }
                    if (nx < low.minX() || nx > low.maxX() || nz < low.minZ() || nz > low.maxZ()) {
                        continue;
                    }
                    if (!canCrossBlockEdge(level, cursor, ex, highFootY, ez, nx, nz)
                            || !canCrossBlockEdge(level, cursor, ex, highFootY + 1, ez, nx, nz)) {
                        continue;
                    }
                    boolean shaftClear = true;
                    for (int y = lowFootY; y <= highFootY + 1; y++) {
                        if (!isBlockPassable(level, cursor, nx, y, nz)) {
                            shaftClear = false;
                            break;
                        }
                    }
                    if (shaftClear) {
                        sumX += nx + 0.5d;
                        sumZ += nz + 0.5d;
                        count++;
                    }
                }
            }
        }
        return count > 0 ? new double[]{sumX / count, sumZ / count} : null;
    }
}
