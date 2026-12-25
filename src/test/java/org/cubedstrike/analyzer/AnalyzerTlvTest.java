// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.analyzer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.cubedstrike.config.AnalyzerSettings;
import org.cubedstrike.config.CubedStrikeConfigStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AnalyzerTlvTest {
    private static final Logger LOGGER = LogManager.getLogger(AnalyzerTlvTest.class);

    @Test
    void headerAndTimeSyncFrameRoundTrip() throws Exception {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final byte[] header = TlvCodec.buildHeader();
        assertEquals(32, header.length);
        assertEquals("CSANALYZ", new String(header, 0, 8, StandardCharsets.US_ASCII));
        assertEquals(0, header[8]);
        assertEquals(1, header[9]);
        for (int i = 10; i < 32; i++) {
            assertEquals(0, header[i]);
        }
        out.write(header);

        TlvCodec.writeFrame(out, TlvCodec.TYPE_INITIAL, 0,
                "{\"arena\":\"de_dust2\"}".getBytes(StandardCharsets.UTF_8));
        TlvCodec.writeFrame(out, TlvCodec.TYPE_LONG, 500,
                "{\"type\":\"round_start\"}".getBytes(StandardCharsets.UTF_8));
        TlvCodec.writeTimeSyncFrame(out, 75_000L);
        TlvCodec.writeFrame(out, TlvCodec.TYPE_LONG, 0,
                "{\"type\":\"boom\"}".getBytes(StandardCharsets.UTF_8));
        TlvCodec.writeFrame(out, TlvCodec.TYPE_FINALIZE, 1200,
                "{\"aborted\":false}".getBytes(StandardCharsets.UTF_8));

        final TlvCodec.DecodedFile decoded = TlvCodec.readAll(out.toByteArray());
        assertEquals(1, decoded.version());
        assertEquals(5, decoded.frames().size());

        assertEquals(TlvCodec.TYPE_INITIAL, decoded.frames().get(0).type());
        assertEquals(0, decoded.frames().get(0).dtime());
        assertEquals(0L, decoded.frames().get(0).absoluteTimeMs());

        assertEquals(TlvCodec.TYPE_LONG, decoded.frames().get(1).type());
        assertEquals(500L, decoded.frames().get(1).absoluteTimeMs());

        assertEquals(TlvCodec.TYPE_TIME_SYNC, decoded.frames().get(2).type());
        assertEquals(65535, decoded.frames().get(2).dtime());
        assertEquals(4, decoded.frames().get(2).data().length);
        assertEquals(75_000L, decoded.frames().get(2).absoluteTimeMs());

        assertEquals(TlvCodec.TYPE_LONG, decoded.frames().get(3).type());
        assertEquals(75_000L, decoded.frames().get(3).absoluteTimeMs());

        assertEquals(TlvCodec.TYPE_FINALIZE, decoded.frames().get(4).type());
        assertEquals(76_200L, decoded.frames().get(4).absoluteTimeMs());
    }

    @Test
    void fireDeltaEncodesCompactlyAndRoundTrips() {
        // Stationary shot: dx=dy=dz=0 -> only 3 header bytes + 2 varint bytes = 5 bytes
        final byte[] stationary = TlvCodec.encodeFireDelta(2, 0, 0, 0, 4, -8);
        assertEquals(5, stationary.length);
        final TlvCodec.FireDelta decodedStationary = TlvCodec.decodeFireDelta(stationary);
        assertEquals(new TlvCodec.FireDelta(2, 0, 0, 0, 4, -8), decodedStationary);

        // Moving shot with large signed deltas
        final byte[] moving = TlvCodec.encodeFireDelta(7, -152, 23, 980, -1800, 455);
        final TlvCodec.FireDelta decodedMoving = TlvCodec.decodeFireDelta(moving);
        assertEquals(new TlvCodec.FireDelta(7, -152, 23, 980, -1800, 455), decodedMoving);
    }

    @Test
    void streamingAndBufferedModesProduceValidTlvMatches(@TempDir final Path tempDir) throws Exception {
        for (final boolean stream : new boolean[] { false, true }) {
            final Path outDir = tempDir.resolve(stream ? "stream" : "buffered");
            final AnalyzerSettings settings = new AnalyzerSettings(
                    true, outDir.toString(), stream, List.of());
            final UUID foo = UUID.randomUUID();
            final UUID bar = UUID.randomUUID();

            final MatchAnalyzerRecorder recorder = new MatchAnalyzerRecorder(
                    settings,
                    tempDir,
                    "de_dust2",
                    "沙2",
                    List.of(
                            new MatchAnalyzerRecorder.PlayerIdentity(foo, "foo"),
                            new MatchAnalyzerRecorder.PlayerIdentity(bar, "bar")),
                    List.of(foo),
                    List.of(bar),
                    LOGGER);

            recorder.recordNextRound(1, Map.of(foo, 800, bar, 800));
            recorder.recordBuy(foo, "armor-helmet.toml", 350, List.of(
                    new MatchAnalyzerRecorder.BoughtItem(
                            39, 1, "minecraft:iron_helmet", null, "[minecraft:damage=66]")));
            // Repeat buy of identical item reuses pool 2 index 1 without emitting another CONTEXT frame
            recorder.recordBuy(bar, "armor-helmet.toml", 350, List.of(
                    new MatchAnalyzerRecorder.BoughtItem(
                            39, 1, "minecraft:iron_helmet", null, "[minecraft:damage=66]")));
            recorder.recordRoundStart();
            // First shot -> CONTEXT(pool=1, id=1) + fire_base(w=1)
            final MatchAnalyzerRecorder.ItemDescriptor ak47 =
                    new MatchAnalyzerRecorder.ItemDescriptor("tacz:modern_kinetic_gun", "mcs2:cs_ak47");
            final MatchAnalyzerRecorder.ItemDescriptor usp =
                    new MatchAnalyzerRecorder.ItemDescriptor("tacz:modern_kinetic_gun", "mcs2:cs_usp");
            recorder.recordGunFire(foo, ak47, 10.2, 64.0, -5.1, 90.0, -1.5);
            // Second shot same weapon -> fire_delta (short frame)
            recorder.recordGunFire(foo, ak47, 10.2, 64.0, -5.1, 90.4, -2.3);
            // Weapon switch -> CONTEXT(pool=1, id=2) + fire_base(w=2)
            recorder.recordGunFire(foo, usp, 11.0, 64.0, -5.0, 91.0, -2.0);
            // Damage & kill reuse pool=1 id=2 without extra CONTEXT frames
            recorder.recordDrop(foo, 1, usp);
            recorder.recordPickup(bar, 1, usp);
            recorder.recordItemDisappeared(1, usp, "minecraft:in_fire", foo,
                    new double[] { 12.5, 64.0, -4.5 });
            recorder.recordDamage("direct", foo, bar, "28@head", usp,
                    new double[] { 11.0, 64.0, -5.0 }, new double[] { 15.0, 64.0, -5.0 });
            recorder.recordKill("direct", foo, bar, usp, true,
                    new double[] { 15.0, 64.0, -5.0 });
            recorder.recordWon("ct", "elimination");
            recorder.finalizeMatch(false, "ct", 1, 0);

            assertTrue(recorder.awaitIo(5_000L));
            assertTrue(Files.exists(recorder.outputFile()));

            final TlvCodec.DecodedFile decoded = TlvCodec.readAll(Files.readAllBytes(recorder.outputFile()));
            assertEquals(1, decoded.version());
            assertEquals(TlvCodec.TYPE_INITIAL, decoded.frames().get(0).type());
            assertEquals(0, decoded.frames().get(0).dtime());
            assertTrue(decoded.frames().get(0).dataAsUtf8().contains("\"ct_players\":[0]"));
            assertTrue(decoded.frames().get(0).dataAsUtf8().contains("\"t_players\":[1]"));
            assertEquals(TlvCodec.TYPE_FINALIZE,
                    decoded.frames().get(decoded.frames().size() - 1).type());

            final List<TlvCodec.ContextEntry> contextEntries = decoded.frames().stream()
                    .filter(f -> f.type() == TlvCodec.TYPE_CONTEXT)
                    .map(f -> TlvCodec.decodeContextPayload(f.data()))
                    .toList();
            // Exactly 3 CONTEXT frames: 1 buy item (pool 2) + 2 distinct weapons (pool 1)
            assertEquals(3, contextEntries.size());
            assertEquals(TlvCodec.POOL_BUY_ITEM, contextEntries.get(0).poolId());
            assertEquals(TlvCodec.POOL_WEAPON, contextEntries.get(1).poolId());
            assertTrue(contextEntries.get(1).json().contains("mcs2:cs_ak47"));
            assertEquals(TlvCodec.POOL_WEAPON, contextEntries.get(2).poolId());
            assertTrue(contextEntries.get(2).json().contains("mcs2:cs_usp"));

            // Verify damage frame references player indices and pool 1 id 2
            final String damageJson = decoded.frames().stream()
                    .filter(f -> f.type() == TlvCodec.TYPE_LONG)
                    .map(TlvCodec.Frame::dataAsUtf8)
                    .filter(s -> s.contains("\"type\":\"damage\""))
                    .findFirst()
                    .orElseThrow();
            assertTrue(damageJson.contains("\"player\":0"));
            assertTrue(damageJson.contains("\"to\":1"));
            assertTrue(damageJson.contains("\"weapon\":2"));

            final long shortFrames = decoded.frames().stream()
                    .filter(f -> f.type() == TlvCodec.TYPE_SHORT)
                    .count();
            assertEquals(1L, shortFrames);

            final TlvCodec.Frame shortFrame = decoded.frames().stream()
                    .filter(f -> f.type() == TlvCodec.TYPE_SHORT)
                    .findFirst()
                    .orElseThrow();
            final TlvCodec.FireDelta delta = TlvCodec.decodeFireDelta(shortFrame.data());
            assertEquals(new TlvCodec.FireDelta(0, 0, 0, 0, 4, -8), delta);
        }
    }

    @Test
    void postHooksRunSequentiallyAndAbortOnFailure(@TempDir final Path tempDir) throws Exception {
        final Path exported = tempDir.resolve("match.csa");
        Files.writeString(exported, "dummy", StandardCharsets.UTF_8);
        final Path marker1 = tempDir.resolve("hook1.txt");
        final Path marker2 = tempDir.resolve("hook2.txt");

        MatchAnalyzerRecorder.runPostHooksBlocking(
                List.of(
                        "echo ok > '" + marker1 + "'",
                        "exit 1",
                        "echo should-not-run > '" + marker2 + "'"),
                exported,
                LOGGER);

        assertTrue(Files.exists(marker1));
        assertFalse(Files.exists(marker2));
    }

    @Test
    void configStoreReadsAndWritesAnalyzerSection(@TempDir final Path tempDir) throws Exception {
        final CubedStrikeConfigStore store = new CubedStrikeConfigStore(tempDir, LOGGER);
        store.initialize();
        assertFalse(store.main().analyzer().enable());
        assertEquals("css/analyzer", store.main().analyzer().directory());
        assertFalse(store.main().analyzer().stream());
        assertTrue(store.main().analyzer().postHooks().isEmpty());

        final String updated = Files.readString(store.mainFile(), StandardCharsets.UTF_8)
                .replace("enable = false", "enable = true")
                .replace("stream = false", "stream = true")
                .replace("post_hooks = []",
                        "post_hooks = [\"/usr/bin/env python css/analyze_sender.py %s\", \"rm %s\"]");
        Files.writeString(store.mainFile(), updated, StandardCharsets.UTF_8);
        store.reloadMain();

        assertTrue(store.main().analyzer().enable());
        assertTrue(store.main().analyzer().stream());
        assertArrayEquals(
                new String[] { "/usr/bin/env python css/analyze_sender.py %s", "rm %s" },
                store.main().analyzer().postHooks().toArray(new String[0]));
    }
}
