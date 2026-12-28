// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.cubedstrike.api.bot.ArenaBotSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Manages loading, baking, saving, and debug visualization of per-arena {@link NavMesh} files.
 */
public final class NavMeshManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(NavMeshManager.class);

    private final Path navDirectory;
    private final Map<String, NavMesh> loaded = new ConcurrentHashMap<>();
    private final ExecutorService bakeExecutor = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "CubedStrike-NavBaker");
        t.setDaemon(true);
        return t;
    });

    public NavMeshManager(final Path navDirectory) {
        this.navDirectory = navDirectory;
    }

    public Path fileFor(final String arenaName) {
        return this.navDirectory.resolve(arenaName + ".nav.json");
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

    /**
     * Two-stage asynchronous bake: samples reachable blocks on the calling server thread,
     * then merges rectangular areas, builds connections, tags spawns/sites, and saves JSON
     * on the dedicated {@code CubedStrike-NavBaker} background thread.
     */
    public CompletableFuture<NavMesh> bakeAsync(
            final ServerLevel level,
            final ArenaBotSnapshot snapshot
    ) {
        final List<NavMeshBaker.SeedPoint> seeds = collectSeeds(snapshot);
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        final Map<Long, NavMeshBaker.CellType> sampled = NavMeshBaker.sampleCells(
                seeds,
                (x, y, z) -> sampleWalkability(level, cursor, x, y, z),
                NavMeshBaker.DEFAULT_MAX_CELLS
        );
        return CompletableFuture.supplyAsync(() -> {
            final NavMesh mesh = NavMeshBaker.buildFromCells(snapshot.arenaName(), sampled);
            applyTacticalTags(mesh, snapshot);
            this.loaded.put(snapshot.arenaName(), mesh);
            try {
                NavMeshCodec.save(mesh, this.fileFor(snapshot.arenaName()));
            } catch (final IOException error) {
                throw new CompletionException(error);
            }
            return mesh;
        }, this.bakeExecutor);
    }

    public NavMesh bake(
            final ServerLevel level,
            final ArenaBotSnapshot snapshot
    ) throws IOException {
        final List<NavMeshBaker.SeedPoint> seeds = collectSeeds(snapshot);
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        final NavMesh mesh = NavMeshBaker.bake(
                snapshot.arenaName(),
                seeds,
                (x, y, z) -> sampleWalkability(level, cursor, x, y, z),
                NavMeshBaker.DEFAULT_MAX_CELLS
        );
        applyTacticalTags(mesh, snapshot);
        this.loaded.put(snapshot.arenaName(), mesh);
        NavMeshCodec.save(mesh, this.fileFor(snapshot.arenaName()));
        return mesh;
    }

    public void shutdown() {
        this.bakeExecutor.shutdownNow();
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
        int siteIdx = 0;
        for (final BotPosition p : snapshot.c4PlantZones()) {
            final NavArea area = mesh.findNearestArea(p.x(), p.y(), p.z());
            if (area != null) {
                area.flags().add("BOMB_SITE");
                if (area.placeName().isEmpty()) {
                    area.setPlaceName("SITE_" + (char) ('A' + (siteIdx % 26)));
                }
            }
            siteIdx++;
        }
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

    public void renderDebugParticles(final ServerPlayer viewer, final NavMesh mesh) {
        if (viewer == null || mesh == null) {
            return;
        }
        final ServerLevel level = viewer.serverLevel();
        final double vx = viewer.getX();
        final double vy = viewer.getY();
        final double vz = viewer.getZ();
        for (final NavArea area : mesh.areas()) {
            if (area.distanceSquaredTo(vx, vy, vz) > 256.0d) {
                continue;
            }
            final double y = area.y() + 0.15d;
            level.sendParticles(viewer, ParticleTypes.END_ROD, true,
                    area.minX() + 0.1d, y, area.minZ() + 0.1d, 1, 0, 0, 0, 0);
            level.sendParticles(viewer, ParticleTypes.END_ROD, true,
                    area.maxX() + 0.9d, y, area.minZ() + 0.1d, 1, 0, 0, 0, 0);
            level.sendParticles(viewer, ParticleTypes.END_ROD, true,
                    area.minX() + 0.1d, y, area.maxZ() + 0.9d, 1, 0, 0, 0, 0);
            level.sendParticles(viewer, ParticleTypes.END_ROD, true,
                    area.maxX() + 0.9d, y, area.maxZ() + 0.9d, 1, 0, 0, 0, 0);
        }
    }

    private static NavMeshBaker.CellType sampleWalkability(
            final ServerLevel level,
            final BlockPos.MutableBlockPos pos,
            final int x,
            final int y,
            final int z
    ) {
        if (y <= level.getMinBuildHeight() + 1 || y >= level.getMaxBuildHeight() - 2) {
            return NavMeshBaker.CellType.BLOCKED;
        }
        pos.set(x, y - 1, z);
        final BlockState floor = level.getBlockState(pos);
        final VoxelShape floorShape = floor.getCollisionShape(level, pos);
        if (floorShape.isEmpty() || !floor.getFluidState().isEmpty()) {
            return NavMeshBaker.CellType.BLOCKED;
        }

        pos.set(x, y, z);
        final BlockState feet = level.getBlockState(pos);
        if (!feet.getCollisionShape(level, pos).isEmpty() || !feet.getFluidState().isEmpty()) {
            return NavMeshBaker.CellType.BLOCKED;
        }

        pos.set(x, y + 1, z);
        final BlockState head = level.getBlockState(pos);
        if (!head.getCollisionShape(level, pos).isEmpty()) {
            // Check if crouch clearance (~0.5 block intrusion from top) is possible.
            final double minY = head.getCollisionShape(level, pos).min(net.minecraft.core.Direction.Axis.Y);
            return minY >= 0.5d ? NavMeshBaker.CellType.CROUCH : NavMeshBaker.CellType.BLOCKED;
        }
        return NavMeshBaker.CellType.WALKABLE;
    }
}
