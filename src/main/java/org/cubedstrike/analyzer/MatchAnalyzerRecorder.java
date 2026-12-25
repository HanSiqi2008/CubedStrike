// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.analyzer;

import org.apache.logging.log4j.Logger;
import org.cubedstrike.config.AnalyzerSettings;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-match binary TLV analyzer recorder with dynamic {@code CONTEXT} constant
 * pools and player index references.
 *
 * <p>Supports both streaming append mode ({@code stream = true}) and buffered
 * finalize export mode ({@code stream = false}). All disk I/O, constant-pool
 * interning, and {@code post_hooks} run off the main server thread.</p>
 */
public final class MatchAnalyzerRecorder {
    private static final DateTimeFormatter FILE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    private final AnalyzerSettings settings;
    private final Path outputFile;
    private final Logger logger;
    private final long startEpochMs;
    private final Map<UUID, Integer> playerIndices;
    private final List<UUID> orderedPlayers;
    private final Map<UUID, FireBaseState> fireBases = new HashMap<>();
    private final ExecutorService ioExecutor;
    private final AtomicBoolean finalized = new AtomicBoolean(false);

    // Accessed only on ioExecutor thread
    private OutputStream streamOut;
    private ByteArrayOutputStream bufferedOut;
    private long lastFrameRelMs = 0L;
    private boolean ioFailed = false;
    private final Map<Integer, Map<String, Integer>> contextPools = new HashMap<>();

    public MatchAnalyzerRecorder(
            final AnalyzerSettings settings,
            final Path baseDir,
            final String arenaName,
            final String displayName,
            final List<PlayerIdentity> players,
            final List<UUID> ctPlayers,
            final List<UUID> tPlayers,
            final Logger logger
    ) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.startEpochMs = System.currentTimeMillis();

        final Path configuredDir = Path.of(settings.directory());
        final Path targetDir = configuredDir.isAbsolute()
                ? configuredDir
                : baseDir.resolve(configuredDir).normalize();
        final String timestamp = FILE_TIME_FORMAT.format(Instant.ofEpochMilli(this.startEpochMs));
        final String safeArena = arenaName.replaceAll("[^a-zA-Z0-9_.-]", "_");
        this.outputFile = targetDir.resolve(timestamp + "_" + safeArena + ".csa");

        final Map<UUID, Integer> idxMap = new LinkedHashMap<>();
        final List<UUID> uuidOrder = new ArrayList<>(players.size());
        final List<String> playerList = new ArrayList<>(players.size());
        final Map<String, String> uuidIndex = new LinkedHashMap<>();
        for (int i = 0; i < players.size(); i++) {
            final PlayerIdentity p = players.get(i);
            idxMap.put(p.uuid(), i);
            uuidOrder.add(p.uuid());
            playerList.add(p.name());
            uuidIndex.put(p.name(), p.uuid().toString());
        }
        this.playerIndices = Map.copyOf(idxMap);
        this.orderedPlayers = List.copyOf(uuidOrder);

        this.ioExecutor = Executors.newSingleThreadExecutor(r -> {
            final Thread t = new Thread(r, "cubedstrike-analyzer-" + safeArena);
            t.setDaemon(true);
            return t;
        });

        final Map<String, Object> initialPayload = new LinkedHashMap<>();
        initialPayload.put("time", Instant.ofEpochMilli(this.startEpochMs).toString());
        initialPayload.put("arena", arenaName);
        initialPayload.put("display_name", displayName);
        initialPayload.put("players", playerList);
        initialPayload.put("uuid_index", uuidIndex);
        initialPayload.put("ct_players", this.indicesFor(ctPlayers));
        initialPayload.put("t_players", this.indicesFor(tPlayers));

        final byte[] initialBytes = SimpleJson.stringify(initialPayload)
                .getBytes(StandardCharsets.UTF_8);

        this.ioExecutor.execute(() -> {
            try {
                if (this.settings.stream()) {
                    Files.createDirectories(this.outputFile.getParent());
                    this.streamOut = new BufferedOutputStream(Files.newOutputStream(
                            this.outputFile,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE));
                    this.streamOut.write(TlvCodec.buildHeader());
                    TlvCodec.writeFrame(this.streamOut, TlvCodec.TYPE_INITIAL, 0, initialBytes);
                    this.streamOut.flush();
                } else {
                    this.bufferedOut = new ByteArrayOutputStream(4096);
                    this.bufferedOut.write(TlvCodec.buildHeader());
                    TlvCodec.writeFrame(this.bufferedOut, TlvCodec.TYPE_INITIAL, 0, initialBytes);
                }
            } catch (final IOException error) {
                this.ioFailed = true;
                this.logger.error("Failed to initialize analyzer recording at {}: {}",
                        this.outputFile, error.getMessage());
            }
        });
    }

    public Path outputFile() {
        return this.outputFile;
    }

    public Integer playerIndex(final UUID playerId) {
        return playerId == null ? null : this.playerIndices.get(playerId);
    }

    public void recordNextRound(final int round, final Map<UUID, Integer> economyByUuid) {
        synchronized (this.fireBases) {
            this.fireBases.clear();
        }
        final List<Integer> economy = new ArrayList<>(this.orderedPlayers.size());
        for (final UUID id : this.orderedPlayers) {
            economy.add(economyByUuid.get(id));
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "next_round");
        payload.put("round", round);
        payload.put("economy", economy);
        this.enqueueLong(payload);
    }

    public void recordRoundStart() {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "round_start");
        this.enqueueLong(payload);
    }

    public void recordBuy(
            final UUID playerId,
            final String shopId,
            final int cost,
            final List<BoughtItem> items
    ) {
        final Integer buyerIdx = this.playerIndex(playerId);
        if (buyerIdx == null) {
            return;
        }
        final List<BoughtItem> snapshot = List.copyOf(items);
        this.enqueueOnIoThread(relMs -> {
            final List<Map<String, Object>> serializedItems = new ArrayList<>(snapshot.size());
            for (final BoughtItem item : snapshot) {
                final int itemInfoRef = this.internContextOnIoThread(
                        TlvCodec.POOL_BUY_ITEM,
                        SimpleJson.stringify(item.itemInfoMap()),
                        relMs);
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("into_slot", item.intoSlot());
                entry.put("count", item.count());
                entry.put("item_info", itemInfoRef);
                serializedItems.add(entry);
            }
            final Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "buy");
            payload.put("by", buyerIdx);
            payload.put("shop_id", shopId);
            payload.put("cost", cost);
            payload.put("items", serializedItems);
            this.writeLongOnIoThread(relMs, payload);
        });
    }

    public void recordPickup(
            final UUID playerId,
            final int count,
            final ItemDescriptor item
    ) {
        this.recordItemTransfer("pickup", playerId, count, item);
    }

    public void recordDrop(
            final UUID playerId,
            final int count,
            final ItemDescriptor item
    ) {
        this.recordItemTransfer("drop", playerId, count, item);
    }

    private void recordItemTransfer(
            final String eventType,
            final UUID playerId,
            final int count,
            final ItemDescriptor item
    ) {
        final Integer playerIdx = this.playerIndex(playerId);
        if (playerIdx == null || count <= 0 || item == null) {
            return;
        }
        this.enqueueOnIoThread(relMs -> {
            final int itemRef = this.internContextOnIoThread(
                    TlvCodec.POOL_WEAPON,
                    SimpleJson.stringify(item.toMap()),
                    relMs);
            final Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", eventType);
            payload.put("by", playerIdx);
            payload.put("count", count);
            payload.put("item", itemRef);
            this.writeLongOnIoThread(relMs, payload);
        });
    }

    public void recordItemDisappeared(
            final int count,
            final ItemDescriptor item,
            final String cause,
            final UUID actorId,
            final double[] pos
    ) {
        if (count <= 0 || item == null) {
            return;
        }
        final Integer actorIdx = this.playerIndex(actorId);
        final double[] roundedPos = pos == null ? null : roundPos(pos);
        this.enqueueOnIoThread(relMs -> {
            final int itemRef = this.internContextOnIoThread(
                    TlvCodec.POOL_WEAPON,
                    SimpleJson.stringify(item.toMap()),
                    relMs);
            final Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "item_disappeared");
            payload.put("item", itemRef);
            payload.put("count", count);
            if (cause != null && !cause.isBlank()) {
                payload.put("cause", cause);
            }
            if (actorIdx != null) {
                payload.put("by", actorIdx);
            }
            if (roundedPos != null) {
                payload.put("pos", roundedPos);
            }
            this.writeLongOnIoThread(relMs, payload);
        });
    }

    public void recordDamage(
            final String cause,
            final UUID attackerId,
            final UUID victimId,
            final String damageText,
            final ItemDescriptor weapon,
            final double[] posBy,
            final double[] posTo
    ) {
        final Integer victimIdx = this.playerIndex(victimId);
        if (victimIdx == null) {
            return;
        }
        final Integer attackerIdx = this.playerIndex(attackerId);
        final double[] roundedBy = posBy == null ? null : roundPos(posBy);
        final double[] roundedTo = posTo == null ? null : roundPos(posTo);
        this.enqueueOnIoThread(relMs -> {
            final Integer weaponRef = weapon == null ? null
                    : this.internContextOnIoThread(
                            TlvCodec.POOL_WEAPON,
                            SimpleJson.stringify(weapon.toMap()),
                            relMs);
            final Map<String, Object> by = new LinkedHashMap<>();
            by.put("cause", cause);
            if (attackerIdx != null) {
                by.put("player", attackerIdx);
            }
            final Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "damage");
            payload.put("by", by);
            payload.put("to", victimIdx);
            payload.put("damage", damageText);
            if (weaponRef != null) {
                payload.put("weapon", weaponRef);
            }
            if (roundedBy != null) {
                payload.put("pos_by", roundedBy);
            }
            if (roundedTo != null) {
                payload.put("pos_to", roundedTo);
            }
            this.writeLongOnIoThread(relMs, payload);
        });
    }

    public void recordHealth(final UUID playerId, final double amount, final double after) {
        final Integer idx = this.playerIndex(playerId);
        if (idx == null) {
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "health");
        payload.put("player", idx);
        payload.put("amount", round1(amount));
        payload.put("after", round1(after));
        this.enqueueLong(payload);
    }

    public void recordKill(
            final String cause,
            final UUID killerId,
            final UUID killedId,
            final ItemDescriptor weapon,
            final boolean headshot,
            final double[] pos
    ) {
        final Integer killedIdx = this.playerIndex(killedId);
        if (killedIdx == null) {
            return;
        }
        final Integer killerIdx = this.playerIndex(killerId);
        final double[] roundedPos = pos == null ? null : roundPos(pos);
        this.enqueueOnIoThread(relMs -> {
            final Integer weaponRef = weapon == null ? null
                    : this.internContextOnIoThread(
                            TlvCodec.POOL_WEAPON,
                            SimpleJson.stringify(weapon.toMap()),
                            relMs);
            final Map<String, Object> killer = new LinkedHashMap<>();
            killer.put("cause", cause);
            if (killerIdx != null) {
                killer.put("player", killerIdx);
            }
            final Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "kill");
            payload.put("killer", killer);
            payload.put("killed", killedIdx);
            if (weaponRef != null) {
                payload.put("weapon", weaponRef);
            }
            if (headshot) {
                payload.put("headshot", true);
            }
            if (roundedPos != null) {
                payload.put("pos", roundedPos);
            }
            this.writeLongOnIoThread(relMs, payload);
        });
    }

    public void recordStartFuse(final UUID playerId, final double[] pos) {
        final Integer idx = this.playerIndex(playerId);
        if (idx == null) {
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "start_fuse");
        payload.put("by", idx);
        if (pos != null) {
            payload.put("position", roundPos(pos));
        }
        this.enqueueLong(payload);
    }

    public void recordFuseInterrupted(final UUID playerId, final double[] pos) {
        final Integer idx = this.playerIndex(playerId);
        if (idx == null) {
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "fuse_interrupted");
        payload.put("by", idx);
        if (pos != null) {
            payload.put("position", roundPos(pos));
        }
        this.enqueueLong(payload);
    }

    public void recordFused(final UUID playerId, final double[] pos) {
        final Integer idx = this.playerIndex(playerId);
        if (idx == null) {
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "fused");
        payload.put("by", idx);
        if (pos != null) {
            payload.put("position", roundPos(pos));
        }
        this.enqueueLong(payload);
    }

    public void recordStartDefuse(final UUID playerId, final double[] pos) {
        final Integer idx = this.playerIndex(playerId);
        if (idx == null) {
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "start_defuse");
        payload.put("by", idx);
        if (pos != null) {
            payload.put("position", roundPos(pos));
        }
        this.enqueueLong(payload);
    }

    public void recordDefused(final UUID playerId, final double[] pos) {
        final Integer idx = this.playerIndex(playerId);
        if (idx == null) {
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "defused");
        payload.put("by", idx);
        if (pos != null) {
            payload.put("position", roundPos(pos));
        }
        this.enqueueLong(payload);
    }

    public void recordBoom(final double[] pos) {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "boom");
        if (pos != null) {
            payload.put("position", roundPos(pos));
        }
        this.enqueueLong(payload);
    }

    public void recordWon(final String camp, final String reason) {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "won");
        payload.put("camp", camp);
        payload.put("reason", reason);
        this.enqueueLong(payload);
    }

    public void recordSwapCamp(final List<UUID> ctPlayers, final List<UUID> tPlayers) {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "swap_camp");
        payload.put("ct_players", this.indicesFor(ctPlayers));
        payload.put("t_players", this.indicesFor(tPlayers));
        this.enqueueLong(payload);
    }

    public void recordOvertimeStart() {
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "overtime_start");
        this.enqueueLong(payload);
    }

    public void recordPlayerLeave(final UUID playerId) {
        final Integer idx = this.playerIndex(playerId);
        if (idx == null) {
            return;
        }
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "player_leave");
        payload.put("player", idx);
        this.enqueueLong(payload);
    }

    public void recordUtility(
            final String kind,
            final UUID actorId,
            final double[] pos,
            final long durationMs
    ) {
        final Integer actorIdx = this.playerIndex(actorId);
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "utility");
        payload.put("kind", kind);
        if (actorIdx != null) {
            payload.put("by", actorIdx);
        }
        if (pos != null) {
            payload.put("pos", roundPos(pos));
        }
        if (durationMs > 0L) {
            payload.put("duration_ms", durationMs);
        }
        this.enqueueLong(payload);
    }

    public void recordFlashed(
            final UUID actorId,
            final UUID targetId,
            final long durationMs
    ) {
        final Integer targetIdx = this.playerIndex(targetId);
        if (targetIdx == null) {
            return;
        }
        final Integer actorIdx = this.playerIndex(actorId);
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "flashed");
        if (actorIdx != null) {
            payload.put("by", actorIdx);
        }
        payload.put("target", targetIdx);
        if (durationMs > 0L) {
            payload.put("duration_ms", durationMs);
        }
        this.enqueueLong(payload);
    }

    /**
     * Records a gun-fire event using Base + Delta compression:
     * first shot of the round (or after switching weapon) emits a JSON
     * {@code fire_base} long frame referencing pool 1 ({@code weapon});
     * subsequent shots emit compact binary {@code Type=0} short frames.
     */
    public void recordGunFire(
            final UUID playerId,
            final ItemDescriptor weapon,
            final double x,
            final double y,
            final double z,
            final double yaw,
            final double pitch
    ) {
        final Integer playerIdx = this.playerIndices.get(playerId);
        if (playerIdx == null) {
            return;
        }
        final ItemDescriptor normalizedWeapon = weapon == null
                ? new ItemDescriptor("", null) : weapon;
        final int x10 = (int) Math.round(x * 10.0);
        final int y10 = (int) Math.round(y * 10.0);
        final int z10 = (int) Math.round(z * 10.0);
        final int yaw10 = (int) Math.round(yaw * 10.0);
        final int pitch10 = (int) Math.round(pitch * 10.0);

        synchronized (this.fireBases) {
            final FireBaseState previous = this.fireBases.get(playerId);
            if (previous == null || !previous.weapon.equals(normalizedWeapon)) {
                this.fireBases.put(playerId, new FireBaseState(
                        normalizedWeapon, x10, y10, z10, yaw10, pitch10));
            } else {
                final int dx10 = x10 - previous.x10;
                final int dy10 = y10 - previous.y10;
                final int dz10 = z10 - previous.z10;
                final int dyaw10 = yaw10 - previous.yaw10;
                final int dpitch10 = pitch10 - previous.pitch10;
                previous.x10 = x10;
                previous.y10 = y10;
                previous.z10 = z10;
                previous.yaw10 = yaw10;
                previous.pitch10 = pitch10;
                final byte[] delta = TlvCodec.encodeFireDelta(
                        playerIdx, dx10, dy10, dz10, dyaw10, dpitch10);
                this.enqueueRaw(TlvCodec.TYPE_SHORT, delta);
                return;
            }
        }

        final double[] posArr = new double[] { x10 / 10.0, y10 / 10.0, z10 / 10.0 };
        final double[] rotArr = new double[] { yaw10 / 10.0, pitch10 / 10.0 };
        this.enqueueOnIoThread(relMs -> {
            final int weaponRef = this.internContextOnIoThread(
                    TlvCodec.POOL_WEAPON,
                    SimpleJson.stringify(normalizedWeapon.toMap()),
                    relMs);
            final Map<String, Object> basePayload = new LinkedHashMap<>();
            basePayload.put("type", "fire_base");
            basePayload.put("p", playerIdx);
            basePayload.put("w", weaponRef);
            basePayload.put("pos", posArr);
            basePayload.put("rot", rotArr);
            this.writeLongOnIoThread(relMs, basePayload);
        });
    }

    /**
     * Emits the final {@code Type=129} frame, flushes/closes the file, and
     * runs configured {@code post_hooks} sequentially on a separate thread.
     */
    public void finalizeMatch(
            final boolean aborted,
            final String winner,
            final int ctWins,
            final int tWins
    ) {
        if (!this.finalized.compareAndSet(false, true)) {
            return;
        }
        final long relMs = Math.max(0L, System.currentTimeMillis() - this.startEpochMs);
        final Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("aborted", aborted);
        if (winner != null) {
            payload.put("winner", winner);
        }
        payload.put("ct_wins", ctWins);
        payload.put("t_wins", tWins);
        final byte[] finalizeBytes = SimpleJson.stringify(payload)
                .getBytes(StandardCharsets.UTF_8);

        this.ioExecutor.execute(() -> {
            boolean wroteSuccessfully = false;
            try {
                if (!this.ioFailed) {
                    this.writeTimedFrameOnIoThread(
                            TlvCodec.TYPE_FINALIZE, relMs, finalizeBytes);
                    if (this.settings.stream()) {
                        if (this.streamOut != null) {
                            this.streamOut.flush();
                            this.streamOut.close();
                            this.streamOut = null;
                            wroteSuccessfully = true;
                        }
                    } else if (this.bufferedOut != null) {
                        Files.createDirectories(this.outputFile.getParent());
                        Files.write(this.outputFile, this.bufferedOut.toByteArray(),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.TRUNCATE_EXISTING,
                                StandardOpenOption.WRITE);
                        this.bufferedOut = null;
                        wroteSuccessfully = true;
                    }
                }
            } catch (final IOException error) {
                this.logger.error("Failed to finalize analyzer file {}: {}",
                        this.outputFile, error.getMessage());
            } finally {
                if (this.streamOut != null) {
                    try {
                        this.streamOut.close();
                    } catch (final IOException ignored) {
                    }
                    this.streamOut = null;
                }
            }
            if (wroteSuccessfully) {
                this.logger.info("Exported match analyzer log to {}", this.outputFile);
                this.runPostHooksAsync();
            }
        });
        this.ioExecutor.shutdown();
    }

    public boolean awaitIo(final long timeoutMs) throws InterruptedException {
        return this.ioExecutor.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS);
    }

    private List<Integer> indicesFor(final List<UUID> uuids) {
        final List<Integer> indices = new ArrayList<>(uuids.size());
        for (final UUID id : uuids) {
            final Integer idx = this.playerIndices.get(id);
            if (idx != null) {
                indices.add(idx);
            }
        }
        return indices;
    }

    private void enqueueLong(final Map<String, Object> payload) {
        final byte[] bytes = SimpleJson.stringify(payload).getBytes(StandardCharsets.UTF_8);
        this.enqueueRaw(TlvCodec.TYPE_LONG, bytes);
    }

    private void enqueueRaw(final int frameType, final byte[] data) {
        this.enqueueOnIoThread(relMs -> this.writeTimedFrameOnIoThread(frameType, relMs, data));
    }

    private void enqueueOnIoThread(final IoWriter writer) {
        if (this.finalized.get()) {
            return;
        }
        final long relMs = Math.max(0L, System.currentTimeMillis() - this.startEpochMs);
        this.ioExecutor.execute(() -> {
            if (this.ioFailed) {
                return;
            }
            try {
                writer.write(relMs);
                if (this.settings.stream() && this.streamOut != null) {
                    this.streamOut.flush();
                }
            } catch (final IOException error) {
                this.ioFailed = true;
                this.logger.error("Analyzer write error on {}: {}",
                        this.outputFile, error.getMessage());
            }
        });
    }

    private int internContextOnIoThread(
            final int poolId,
            final String canonicalJson,
            final long relMs
    ) throws IOException {
        final Map<String, Integer> pool = this.contextPools.computeIfAbsent(
                poolId, ignored -> new HashMap<>());
        final Integer existing = pool.get(canonicalJson);
        if (existing != null) {
            return existing;
        }
        // Pool index starts at 0 (empty); first inserted entry gets ID 1.
        final int assignedId = pool.size() + 1;
        pool.put(canonicalJson, assignedId);
        final byte[] ctxPayload = TlvCodec.encodeContextPayload(
                poolId, canonicalJson.getBytes(StandardCharsets.UTF_8));
        this.writeTimedFrameOnIoThread(TlvCodec.TYPE_CONTEXT, relMs, ctxPayload);
        return assignedId;
    }

    private void writeLongOnIoThread(
            final long relMs,
            final Map<String, Object> payload
    ) throws IOException {
        final byte[] bytes = SimpleJson.stringify(payload).getBytes(StandardCharsets.UTF_8);
        this.writeTimedFrameOnIoThread(TlvCodec.TYPE_LONG, relMs, bytes);
    }

    private void writeTimedFrameOnIoThread(
            final int frameType,
            final long relMs,
            final byte[] data
    ) throws IOException {
        final OutputStream target = this.settings.stream() ? this.streamOut : this.bufferedOut;
        if (target == null) {
            return;
        }
        final long effectiveMs = Math.max(this.lastFrameRelMs, relMs);
        long delta = effectiveMs - this.lastFrameRelMs;
        if (delta >= TlvCodec.TIME_SYNC_THRESHOLD_MS) {
            TlvCodec.writeTimeSyncFrame(target, effectiveMs);
            this.lastFrameRelMs = effectiveMs;
            delta = 0L;
        }
        TlvCodec.writeFrame(target, frameType, (int) delta, data);
        this.lastFrameRelMs = effectiveMs;
    }

    private void runPostHooksAsync() {
        final List<String> hooks = this.settings.postHooks();
        if (hooks.isEmpty()) {
            return;
        }
        final Path file = this.outputFile.toAbsolutePath().normalize();
        final Thread hookThread = new Thread(() -> runPostHooksBlocking(hooks, file, this.logger),
                "cubedstrike-analyzer-hooks-" + file.getFileName());
        hookThread.setDaemon(true);
        hookThread.start();
    }

    static void runPostHooksBlocking(
            final List<String> hooks,
            final Path file,
            final Logger logger
    ) {
        final boolean windows = System.getProperty("os.name", "")
                .toLowerCase(Locale.ROOT).contains("win");
        final String filePath = file.toString();
        final String quotedPath = windows
                ? "\"" + filePath.replace("\"", "\\\"") + "\""
                : "'" + filePath.replace("'", "'\\''") + "'";
        for (int i = 0; i < hooks.size(); i++) {
            final String template = hooks.get(i);
            final String command = template.contains("%s")
                    ? template.replace("%s", quotedPath)
                    : template;
            final ProcessBuilder pb = windows
                    ? new ProcessBuilder("cmd", "/c", command)
                    : new ProcessBuilder("sh", "-c", command);
            pb.environment().put("CS_ANALYZER_FILE", filePath);
            pb.redirectErrorStream(true);
            try {
                final Process process = pb.start();
                final String output = new String(
                        process.getInputStream().readAllBytes(),
                        StandardCharsets.UTF_8).trim();
                final int exitCode = process.waitFor();
                if (exitCode != 0) {
                    logger.warn(
                            "Analyzer post_hook #{} exited with code {}; aborting remaining hooks. cmd='{}' output='{}'",
                            i + 1, exitCode, command, output);
                    return;
                }
                if (!output.isEmpty()) {
                    logger.info("Analyzer post_hook #{} output: {}", i + 1, output);
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                logger.warn("Analyzer post_hook #{} interrupted; aborting remaining hooks.", i + 1);
                return;
            } catch (final IOException error) {
                logger.error("Analyzer post_hook #{} failed to launch ({}): {}; aborting remaining hooks.",
                        i + 1, command, error.getMessage());
                return;
            }
        }
    }

    private static double[] roundPos(final double[] pos) {
        final double[] out = new double[pos.length];
        for (int i = 0; i < pos.length; i++) {
            out[i] = round1(pos[i]);
        }
        return out;
    }

    private static double round1(final double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    @FunctionalInterface
    private interface IoWriter {
        void write(long relMs) throws IOException;
    }

    public record PlayerIdentity(UUID uuid, String name) {
    }

    /**
     * Structured item/weapon representation serialized as
     * {@code {"item": "<registry_id>", "detail": "<mod_sub_id>"}}.
     */
    public record ItemDescriptor(String item, String detail) {
        public Map<String, Object> toMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("item", this.item == null ? "" : this.item);
            if (this.detail != null && !this.detail.isBlank()) {
                map.put("detail", this.detail);
            }
            return map;
        }
    }

    /**
     * Purchased item entry whose {@code item_info} is interned into pool 2.
     */
    public record BoughtItem(
            int intoSlot,
            int count,
            String item,
            String detail,
            String components
    ) {
        public Map<String, Object> itemInfoMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("item", this.item == null ? "" : this.item);
            if (this.detail != null && !this.detail.isBlank()) {
                map.put("detail", this.detail);
            }
            if (this.components != null && !this.components.isBlank()) {
                map.put("components", this.components);
            }
            return map;
        }
    }

    private static final class FireBaseState {
        final ItemDescriptor weapon;
        int x10;
        int y10;
        int z10;
        int yaw10;
        int pitch10;

        FireBaseState(
                final ItemDescriptor weapon,
                final int x10,
                final int y10,
                final int z10,
                final int yaw10,
                final int pitch10
        ) {
            this.weapon = weapon;
            this.x10 = x10;
            this.y10 = y10;
            this.z10 = z10;
            this.yaw10 = yaw10;
            this.pitch10 = pitch10;
        }
    }
}
