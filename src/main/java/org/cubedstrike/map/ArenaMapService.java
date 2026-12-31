// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.map;

import org.cubedstrike.config.ArenaConfig;
import org.cubedstrike.config.CubedStrikeConfigStore;
import org.cubedstrike.config.LocationPoint;
import org.multiworldplatform.MultiWorldPlatform;
import org.multiworldplatform.api.MultiWorldPlatformApi;
import org.multiworldplatform.api.MultiWorldPlatformApi.CreateOptions;
import org.multiworldplatform.api.MultiWorldPlatformApi.WorldInfo;
import org.multiworldplatform.api.MultiWorldPlatformApi.WorldKind;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.entity.living.player.server.ServerPlayer;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.util.Ticks;
import org.spongepowered.api.world.server.ServerLocation;
import org.spongepowered.api.world.server.ServerWorld;
import org.spongepowered.plugin.PluginContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.zip.ZipFile;

/**
 * Failure-preserving coordinator around MultiWorldPlatform.
 */
public final class ArenaMapService {
    private final PluginContainer plugin;
    private final CubedStrikeConfigStore configs;
    private final Path importDirectory;
    private final java.util.Map<String, CompletableFuture<Void>> inFlight =
            new ConcurrentHashMap<>();
    private final Object lock = new Object();
    private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);

    public ArenaMapService(final PluginContainer plugin,
            final CubedStrikeConfigStore configs) {
        this.plugin = plugin;
        this.configs = configs;
        final Path configRoot = configs.directory().getParent();
        this.importDirectory = configRoot.resolve("multiworldplatform").resolve("import");
    }

    public CompletableFuture<Void> save(final String arenaName) {
        return this.serialized(() -> this.api().exportWorld(arenaName)
                .thenCompose(source -> CompletableFuture.runAsync(() -> {
                    try {
                        this.installCache(source, this.configs.arenaCache(arenaName));
                        try {
                            // 导出目录里的中间产物不再保留；删除失败不影响保存结果。
                            Files.deleteIfExists(source);
                        } catch (final IOException cleanupError) {
                            this.plugin.logger().warn(
                                    "Could not delete export residue {}: {}",
                                    source, cleanupError.getMessage());
                        }
                    } catch (final IOException error) {
                        throw new CompletionException(error);
                    }
                })));
    }

    public CompletableFuture<Void> restore(final String arenaName) {
        final CompletableFuture<Void> running = this.inFlight.get(arenaName);
        if (running != null) {
            // 同一竞技场只跑一个还原流程；重复调用等待同一个结果，而不是
            // 立刻失败把健康竞技场标成 RESTORE_FAILED。
            return running;
        }
        final CompletableFuture<Void> started = this.serialized(
                () -> this.restoreInternal(arenaName));
        this.inFlight.put(arenaName, started);
        started.whenComplete((ignored, error) -> this.inFlight.remove(arenaName, started));
        return started;
    }

    public CompletableFuture<Void> setupWorld(final ServerPlayer player,
            final ArenaConfig arena) {
        return this.serialized(() -> this.findWorldInfo(arena.name())
                .thenCompose(info -> {
                    if (info.isPresent()) {
                        return info.get().loaded()
                                ? CompletableFuture.completedFuture(info.get())
                                : this.api().loadWorld(arena.name());
                    }
                    if (Files.isRegularFile(this.configs.arenaCache(arena.name()))) {
                        return this.restoreInternal(arena.name())
                                .thenCompose(ignored -> this.api().listWorlds())
                                .thenApply(worlds -> worlds.stream()
                                        .filter(world -> arena.name().equals(world.name()))
                                        .findFirst()
                                        .orElseThrow(() -> new CompletionException(
                                                new IllegalStateException(
                                                        "竞技场世界还原后未出现在世界列表中"))))
                                // 纲要 2.6.5：缓存无法加载时回退到超平坦世界，
                                // 让管理员仍能进入地图修复。
                                .handle((loaded, error) -> {
                                    if (error == null) {
                                        return CompletableFuture.completedFuture(loaded);
                                    }
                                    this.plugin.logger().warn(
                                            "Arena '{}' cache could not be loaded, "
                                                    + "falling back to a flat world: {}",
                                            arena.name(), rootMessage(error));
                                    return this.api().createWorld(arena.name(),
                                            ResourceKey.minecraft("overworld"),
                                            CreateOptions.builder()
                                                    .kind(WorldKind.FLAT)
                                                    .generateStructures(false)
                                                    .adjustSpawn(false)
                                                    .build());
                                })
                                .thenCompose(java.util.function.Function.identity());
                    }
                    return this.api().createWorld(arena.name(),
                            ResourceKey.minecraft("overworld"),
                            CreateOptions.builder()
                                    .kind(WorldKind.FLAT)
                                    .generateStructures(false)
                                    .adjustSpawn(false)
                                    .build());
                }).thenCompose(info -> this.enableArenaFeedback(arena.name())))
                .thenCompose(ignored -> this.teleport(player, arena,
                arena.place().lobby() == null
                        ? new LocationPoint(0, 4, 0) : arena.place().lobby()));
    }

    public CompletableFuture<Void> teleport(final ServerPlayer player,
            final ArenaConfig arena, final LocationPoint point) {
        // 已经在竞技场世界时不要调用 MultiWorldPlatform 的传世接口：
        // transferToWorld 对同世界传送返回 false，会被误判为传送失败。
        final ResourceKey arenaKey = this.api().keyForName(arena.name());
        final boolean sameWorld = player.world().key().equals(arenaKey);
        final CompletableFuture<Boolean> transfer = sameWorld
                ? CompletableFuture.completedFuture(true)
                : this.api().teleport(player, arena.name());
        return this.onServer(() -> transfer
                .thenCompose(success -> {
                    if (!success) {
                        return CompletableFuture.failedFuture(
                                new IllegalStateException("无法传送到竞技场 " + arena.name()));
                    }
                    final CompletableFuture<Void> result = new CompletableFuture<>();
                    Sponge.server().scheduler().submit(Task.builder()
                            .plugin(this.plugin)
                            .delay(Ticks.single())
                            .execute(() -> {
                                final ResourceKey key = arenaKey;
                                final Optional<ServerWorld> world = Sponge.server()
                                        .worldManager().world(key);
                                if (world.isEmpty()) {
                                    result.completeExceptionally(
                                            new IllegalStateException("竞技场世界未加载"));
                                    return;
                                }
                                final ServerWorld target = world.get();
                                // 管理员标的坐标可能落在方块里或地板下；向上/向下
                                // 找一对可通过的方块，避免把玩家卡进地里。
                                final int x = (int) Math.floor(point.x());
                                final int z = (int) Math.floor(point.z());
                                int feet = (int) Math.floor(point.y());
                                if (!(passable(target, x, feet, z)
                                        && passable(target, x, feet + 1, z))) {
                                    int found = Integer.MIN_VALUE;
                                    for (int offset = 1; offset <= 6 && found == Integer.MIN_VALUE;
                                            offset++) {
                                        if (passable(target, x, feet + offset, z)
                                                && passable(target, x, feet + offset + 1, z)) {
                                            found = feet + offset;
                                        }
                                    }
                                    for (int offset = 1; offset <= 6 && found == Integer.MIN_VALUE;
                                            offset++) {
                                        if (passable(target, x, feet - offset, z)
                                                && passable(target, x, feet - offset + 1, z)) {
                                            found = feet - offset;
                                        }
                                    }
                                    if (found != Integer.MIN_VALUE) {
                                        feet = found;
                                    }
                                }
                                final boolean moved = player.setLocation(
                                        ServerLocation.of(target,
                                                point.x(), feet + 0.001, point.z()));
                                if (moved) {
                                    result.complete(null);
                                } else {
                                    result.completeExceptionally(
                                            new IllegalStateException("无法设置竞技场位置"));
                                }
                            })
                            .build());
                    return result;
                }));
    }

    private static boolean passable(final ServerWorld world, final int x,
            final int y, final int z) {
        try {
            final org.spongepowered.api.block.BlockType type =
                    world.block(x, y, z).type();
            return type.equals(org.spongepowered.api.block.BlockTypes.AIR.get())
                    || type.equals(org.spongepowered.api.block.BlockTypes.CAVE_AIR.get())
                    || type.equals(org.spongepowered.api.block.BlockTypes.VOID_AIR.get());
        } catch (final RuntimeException error) {
            return false;
        }
    }

    public CompletableFuture<Void> teleportOut(final ServerPlayer player) {
        return this.onServer(() ->
                this.api().teleport(player, "minecraft:overworld").thenAccept(success -> {
                    if (!success) {
                        throw new CompletionException(
                                new IllegalStateException("无法返回主世界"));
                    }
                }));
    }

    public CompletableFuture<Void> removeWorld(final String arenaName) {
        return this.serialized(() -> this.findWorld(arenaName).thenCompose(exists ->
                exists ? this.api().deleteWorld(arenaName, true)
                        : CompletableFuture.completedFuture(true))
                .thenAccept(deleted -> {
                    if (!deleted) {
                        throw new CompletionException(
                                new IllegalStateException("世界删除失败: " + arenaName));
                    }
                }));
    }

    private CompletableFuture<Void> restoreInternal(final String arenaName) {
        final Path cache = this.configs.arenaCache(arenaName).toAbsolutePath().normalize();
        if (!Files.isRegularFile(cache)) {
            return CompletableFuture.failedFuture(
                    this.failure(arenaName, "检查竞技场缓存",
                            "缺少竞技场缓存: " + cache));
        }
        if (!this.cacheLooksComplete(cache, arenaName)) {
            // 旧维度一旦删除就无法恢复，所以先确认缓存是完整的
            // MultiWorldPlatform 导出包，再进入删除/导入流程。
            return CompletableFuture.failedFuture(
                    this.failure(arenaName, "校验竞技场缓存",
                            "缓存不是完整的 MultiWorldPlatform 导出: " + cache));
        }
        // MultiWorldPlatform 导入会优先读取 world/<arena>.zip；该位置不是本插件
        // 所有，出现同名包时必须报冲突，不能绕过 arena/cache 悄悄导入。
        final Path worldRootArchive = this.configs.directory().getParent().getParent()
                .resolve("world").resolve(arenaName + ".zip");
        if (Files.isRegularFile(worldRootArchive)) {
            return CompletableFuture.failedFuture(
                    this.failure(arenaName, "检查导入冲突",
                            "world 目录存在同名外部压缩包: " + worldRootArchive));
        }
        final Path importArchive = this.importDirectory.resolve(arenaName + ".zip")
                .toAbsolutePath().normalize();
        final Path failedMarker = this.importDirectory.resolve(arenaName + ".zip.failed")
                .toAbsolutePath().normalize();
        if (!importArchive.startsWith(this.importDirectory.toAbsolutePath().normalize())) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("不安全的导入路径"));
        }

        try {
            Files.createDirectories(this.importDirectory);
            if (Files.exists(failedMarker)) {
                Files.deleteIfExists(importArchive);
                Files.deleteIfExists(failedMarker);
            }
            if (Files.exists(importArchive)) {
                return CompletableFuture.failedFuture(new IllegalStateException(
                        "导入目录存在外部同名文件，拒绝覆盖: " + importArchive));
            }
            final Path temporary = Files.createTempFile(this.importDirectory,
                    arenaName + "-", ".zip.tmp");
            try {
                Files.copy(cache, temporary, StandardCopyOption.REPLACE_EXISTING);
                // Claim the import before publishing the archive. If the
                // process stops during the move, the next attempt recognizes
                // both files as CubedStrike-owned and can clean them up.
                Files.createFile(failedMarker);
                Files.move(temporary, importArchive);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (final IOException error) {
            return CompletableFuture.failedFuture(
                    this.failure(arenaName, "准备导入文件", error.getMessage()));
        }

        final CompletableFuture<Void> work = this.stage(arenaName, "查询旧竞技场世界",
                        this.findWorld(arenaName))
                .thenCompose(exists -> exists
                        ? this.stage(arenaName, "删除旧竞技场世界",
                                this.api().deleteWorld(arenaName, true))
                        : CompletableFuture.completedFuture(true))
                .thenCompose(deleted -> {
                    if (!deleted) {
                        throw new CompletionException(
                                this.failure(arenaName, "删除旧竞技场世界",
                                        "MultiWorldPlatform 未删除该世界"));
                    }
                    return this.stage(arenaName, "导入竞技场压缩包",
                            this.api().importWorld(arenaName));
                })
                .thenCompose(ignored -> this.stage(arenaName, "加载竞技场世界",
                        this.api().loadWorld(arenaName)))
                .thenCompose(ignored -> this.enableArenaFeedback(arenaName));
        return work
                .thenCompose(ignored -> this.stage(arenaName, "清理导入文件",
                        CompletableFuture.runAsync(() -> {
                            try {
                                Files.deleteIfExists(importArchive);
                                Files.deleteIfExists(failedMarker);
                            } catch (final IOException error) {
                                throw new CompletionException(error);
                            }
                        })));
    }

    // Older arena exports contain send_command_feedback=false. MultiWorldPlatform
    // imports it again on every restore, even after the live world was corrected.
    private CompletableFuture<Void> enableArenaFeedback(final String arenaName) {
        return this.stage(arenaName, "恢复竞技场命令反馈",
                this.api().setGameRule(arenaName, "sendCommandFeedback", "true"));
    }

    private CompletableFuture<Boolean> findWorld(final String arenaName) {
        return this.findWorldInfo(arenaName).thenApply(Optional::isPresent);
    }

    private CompletableFuture<Optional<WorldInfo>> findWorldInfo(final String arenaName) {
        return this.api().listWorlds().thenApply(worlds -> worlds.stream()
                .filter(world -> arenaName.equals(world.name()))
                .findFirst());
    }

    private boolean cacheLooksComplete(final Path archive, final String arenaName) {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            final String root = arenaName + "/";
            boolean level = false;
            boolean marker = false;
            boolean definition = false;
            for (final var entries = zip.entries(); entries.hasMoreElements(); ) {
                final String name = entries.nextElement().getName();
                if (!name.startsWith(root)) {
                    continue;
                }
                final String file = name.substring(root.length());
                if (file.equals("level.dat")) {
                    level = true;
                } else if (file.equals(".multiworldplatform-world.properties")) {
                    marker = true;
                } else if (file.equals("multiworldplatform-world.conf")) {
                    definition = true;
                }
                if (level && marker && definition) {
                    return true;
                }
            }
            return false;
        } catch (final IOException error) {
            return false;
        }
    }

    private void installCache(final Path source, final Path target) throws IOException {
        if (!Files.isRegularFile(source)) {
            throw new IOException("MultiWorldPlatform export did not produce " + source);
        }
        Files.createDirectories(target.getParent());
        final Path temporary = Files.createTempFile(target.getParent(),
                target.getFileName().toString(), ".tmp");
        try {
            Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (final java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private MultiWorldPlatformApi api() {
        return MultiWorldPlatform.apiIfReady().orElseThrow(() ->
                new IllegalStateException("MultiWorldPlatform 尚未就绪"));
    }

    private <T> CompletableFuture<T> stage(final String arenaName,
            final String step, final CompletableFuture<T> future) {
        return future.handle((value, error) -> {
            if (error == null) {
                return value;
            }
            throw new CompletionException(this.failure(arenaName, step,
                    rootMessage(error)));
        });
    }

    private IllegalStateException failure(final String arenaName,
            final String step, final String reason) {
        return new IllegalStateException(
                "竞技场 " + arenaName + " 在“" + step + "”失败: " + reason);
    }

    private static String rootMessage(final Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private <T> CompletableFuture<T> onServer(
            final Supplier<CompletableFuture<T>> action) {
        final CompletableFuture<T> result = new CompletableFuture<>();
        Sponge.server().scheduler().submit(Task.builder()
                .plugin(this.plugin)
                .execute(() -> {
                    try {
                        action.get().whenComplete((value, error) -> {
                            if (error != null) {
                                result.completeExceptionally(error);
                            } else {
                                result.complete(value);
                            }
                        });
                    } catch (final Throwable error) {
                        result.completeExceptionally(error);
                    }
                })
                .build());
        return result;
    }

    private <T> CompletableFuture<T> serialized(
            final Supplier<CompletableFuture<T>> action) {
        synchronized (this.lock) {
            final CompletableFuture<T> result = this.tail.handle((ignored, error) -> null)
                    .thenCompose(unused -> {
                        try {
                            return action.get();
                        } catch (final Throwable error) {
                            return CompletableFuture.failedFuture(error);
                        }
                    });
            this.tail = result.handle((ignored, error) -> null);
            return result;
        }
    }
}
