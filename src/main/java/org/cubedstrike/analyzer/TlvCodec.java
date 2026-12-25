// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.analyzer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Binary TLV container codec for CubedStrike match analyzer recordings.
 *
 * <pre>
 * File header (32 bytes, big-endian):
 *   [0..7]   ASCII magic "CSANALYZ" (8 bytes)
 *   [8..9]   uint16 version = 1 (2 bytes)
 *   [10..31] unused, zero-filled (22 bytes)
 *
 * Frame layout (5-byte header + payload, big-endian):
 *   [0]      uint8  type
 *   [1..2]   uint16 dtime  (ms since previous frame, or 65535 for time sync)
 *   [3..4]   uint16 length (payload byte length, 0..65535)
 *   [5..]    byte[length] data
 *
 * Frame types:
 *   0   = short binary frame (subType 1 = fire_delta)
 *   1   = long UTF-8 JSON event frame
 *   2   = context pool append frame ([poolId: u8][UTF-8 JSON data])
 *   127 = time sync frame (dtime = 65535, length = 4, data = uint32 absRelMs)
 *   128 = initial frame (always first, dtime = 0, UTF-8 JSON)
 *   129 = finalize frame (always last, UTF-8 JSON)
 * </pre>
 */
public final class TlvCodec {
    public static final byte[] MAGIC = "CSANALYZ".getBytes(StandardCharsets.US_ASCII);
    public static final int HEADER_SIZE = 32;
    public static final int FORMAT_VERSION = 1;

    public static final int TYPE_SHORT = 0;
    public static final int TYPE_LONG = 1;
    public static final int TYPE_CONTEXT = 2;
    public static final int TYPE_TIME_SYNC = 127;
    public static final int TYPE_INITIAL = 128;
    public static final int TYPE_FINALIZE = 129;

    public static final int POOL_WEAPON = 1;
    public static final int POOL_BUY_ITEM = 2;

    public static final int DTIME_SYNC_MAGIC = 0xFFFF;
    public static final int TIME_SYNC_THRESHOLD_MS = 60_000;
    public static final int MAX_PAYLOAD_LENGTH = 0xFFFF;

    public static final int SHORT_SUBTYPE_FIRE_DELTA = 1;

    private TlvCodec() {
    }

    public static byte[] buildHeader() {
        final byte[] header = new byte[HEADER_SIZE];
        System.arraycopy(MAGIC, 0, header, 0, MAGIC.length);
        header[8] = (byte) ((FORMAT_VERSION >>> 8) & 0xFF);
        header[9] = (byte) (FORMAT_VERSION & 0xFF);
        return header;
    }

    public static void writeFrame(
            final OutputStream out,
            final int type,
            final int dtime,
            final byte[] data
    ) throws IOException {
        if (type < 0 || type > 255) {
            throw new IllegalArgumentException("Frame type out of range: " + type);
        }
        if (dtime < 0 || dtime > 0xFFFF) {
            throw new IllegalArgumentException("Frame dtime out of range: " + dtime);
        }
        if (data.length > MAX_PAYLOAD_LENGTH) {
            throw new IllegalArgumentException(
                    "Frame payload exceeds 65535 bytes: " + data.length);
        }
        out.write(type & 0xFF);
        out.write((dtime >>> 8) & 0xFF);
        out.write(dtime & 0xFF);
        out.write((data.length >>> 8) & 0xFF);
        out.write(data.length & 0xFF);
        out.write(data);
    }

    public static byte[] encodeContextPayload(final int poolId, final byte[] utf8Json) {
        if (poolId < 0 || poolId > 255) {
            throw new IllegalArgumentException("Context poolId out of range: " + poolId);
        }
        final byte[] payload = new byte[1 + utf8Json.length];
        payload[0] = (byte) (poolId & 0xFF);
        System.arraycopy(utf8Json, 0, payload, 1, utf8Json.length);
        return payload;
    }

    public static ContextEntry decodeContextPayload(final byte[] payload) {
        if (payload.length < 1) {
            throw new IllegalArgumentException("Context payload empty");
        }
        final int poolId = payload[0] & 0xFF;
        final String json = new String(payload, 1, payload.length - 1, StandardCharsets.UTF_8);
        return new ContextEntry(poolId, json);
    }

    public static void writeTimeSyncFrame(
            final OutputStream out,
            final long absoluteRelMs
    ) throws IOException {
        final long clamped = Math.max(0L, Math.min(0xFFFFFFFFL, absoluteRelMs));
        final byte[] payload = new byte[] {
                (byte) ((clamped >>> 24) & 0xFF),
                (byte) ((clamped >>> 16) & 0xFF),
                (byte) ((clamped >>> 8) & 0xFF),
                (byte) (clamped & 0xFF)
        };
        writeFrame(out, TYPE_TIME_SYNC, DTIME_SYNC_MAGIC, payload);
    }

    /**
     * Encodes a compact binary gun-fire delta payload:
     * {@code [subType=1: u8][playerIdx: u8][flags: u8][non-zero zigzag varints...]}.
     *
     * <p>Units for dx/dy/dz/dyaw/dpitch are tenths (0.1 block / 0.1 degree).</p>
     */
    public static byte[] encodeFireDelta(
            final int playerIdx,
            final int dx10,
            final int dy10,
            final int dz10,
            final int dyaw10,
            final int dpitch10
    ) {
        int flags = 0;
        if (dx10 != 0) flags |= 1;
        if (dy10 != 0) flags |= 1 << 1;
        if (dz10 != 0) flags |= 1 << 2;
        if (dyaw10 != 0) flags |= 1 << 3;
        if (dpitch10 != 0) flags |= 1 << 4;

        final ByteArrayOutputStream out = new ByteArrayOutputStream(16);
        out.write(SHORT_SUBTYPE_FIRE_DELTA);
        out.write(playerIdx & 0xFF);
        out.write(flags & 0xFF);
        if ((flags & 1) != 0) writeSignedVarint(out, dx10);
        if ((flags & (1 << 1)) != 0) writeSignedVarint(out, dy10);
        if ((flags & (1 << 2)) != 0) writeSignedVarint(out, dz10);
        if ((flags & (1 << 3)) != 0) writeSignedVarint(out, dyaw10);
        if ((flags & (1 << 4)) != 0) writeSignedVarint(out, dpitch10);
        return out.toByteArray();
    }

    public static FireDelta decodeFireDelta(final byte[] payload) {
        if (payload.length < 3) {
            throw new IllegalArgumentException("Fire delta payload too short");
        }
        final int subType = payload[0] & 0xFF;
        if (subType != SHORT_SUBTYPE_FIRE_DELTA) {
            throw new IllegalArgumentException("Unexpected short subtype: " + subType);
        }
        final int playerIdx = payload[1] & 0xFF;
        final int flags = payload[2] & 0xFF;
        final int[] cursor = new int[] { 3 };
        final int dx10 = (flags & 1) != 0 ? readSignedVarint(payload, cursor) : 0;
        final int dy10 = (flags & (1 << 1)) != 0 ? readSignedVarint(payload, cursor) : 0;
        final int dz10 = (flags & (1 << 2)) != 0 ? readSignedVarint(payload, cursor) : 0;
        final int dyaw10 = (flags & (1 << 3)) != 0 ? readSignedVarint(payload, cursor) : 0;
        final int dpitch10 = (flags & (1 << 4)) != 0 ? readSignedVarint(payload, cursor) : 0;
        return new FireDelta(playerIdx, dx10, dy10, dz10, dyaw10, dpitch10);
    }

    public static DecodedFile readAll(final byte[] bytes) {
        if (bytes.length < HEADER_SIZE) {
            throw new IllegalArgumentException("File shorter than 32-byte header");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (bytes[i] != MAGIC[i]) {
                throw new IllegalArgumentException("Invalid CSANALYZ magic header");
            }
        }
        final int version = ((bytes[8] & 0xFF) << 8) | (bytes[9] & 0xFF);
        final List<Frame> frames = new ArrayList<>();
        int pos = HEADER_SIZE;
        long clockMs = 0L;
        while (pos + 5 <= bytes.length) {
            final int type = bytes[pos] & 0xFF;
            final int dtime = ((bytes[pos + 1] & 0xFF) << 8) | (bytes[pos + 2] & 0xFF);
            final int length = ((bytes[pos + 3] & 0xFF) << 8) | (bytes[pos + 4] & 0xFF);
            pos += 5;
            if (pos + length > bytes.length) {
                break; // truncated trailing frame
            }
            final byte[] data = Arrays.copyOfRange(bytes, pos, pos + length);
            pos += length;
            if (type == TYPE_TIME_SYNC && dtime == DTIME_SYNC_MAGIC && length == 4) {
                clockMs = ((long) (data[0] & 0xFF) << 24)
                        | ((long) (data[1] & 0xFF) << 16)
                        | ((long) (data[2] & 0xFF) << 8)
                        | (long) (data[3] & 0xFF);
            } else {
                clockMs += dtime;
            }
            frames.add(new Frame(type, dtime, clockMs, data));
        }
        return new DecodedFile(version, List.copyOf(frames));
    }

    private static void writeSignedVarint(final ByteArrayOutputStream out, final int value) {
        int zigzag = (value << 1) ^ (value >> 31);
        while ((zigzag & ~0x7F) != 0) {
            out.write((zigzag & 0x7F) | 0x80);
            zigzag >>>= 7;
        }
        out.write(zigzag & 0x7F);
    }

    private static int readSignedVarint(final byte[] bytes, final int[] cursor) {
        int result = 0;
        int shift = 0;
        while (cursor[0] < bytes.length) {
            final int b = bytes[cursor[0]++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return (result >>> 1) ^ -(result & 1);
            }
            shift += 7;
            if (shift > 35) {
                throw new IllegalArgumentException("Varint overflow");
            }
        }
        throw new IllegalArgumentException("Truncated varint");
    }

    public record ContextEntry(int poolId, String json) {
    }

    public record FireDelta(
            int playerIdx,
            int dx10,
            int dy10,
            int dz10,
            int dyaw10,
            int dpitch10
    ) {
    }

    public record Frame(int type, int dtime, long absoluteTimeMs, byte[] data) {
        public String dataAsUtf8() {
            return new String(this.data, StandardCharsets.UTF_8);
        }
    }

    public record DecodedFile(int version, List<Frame> frames) {
    }
}
