#pragma description CubedStrike Match Analyzer Binary Log (.csa)
#pragma endian big
#pragma magic [ 43 53 41 4E 41 4C 59 5A ] @ 0x00

import std.mem;
import std.string;
import std.core;

enum FrameType : u8 {
    ShortBinary = 0,
    LongJson    = 1,
    ContextPool = 2,
    TimeSync    = 127,
    Initial     = 128,
    Finalize    = 129,
};

enum ContextPoolId : u8 {
    Weapon  = 1,
    BuyItem = 2,
};

struct FileHeader {
    char magic[8]   [[color("55AAFF")]];
    u16 version     [[color("55FF55")]];
    u8 unused[22]   [[color("666666")]];
};

fn decode_zigzag_varint(u64 start_addr, u64 byte_len) {
    u32 raw = 0;
    u32 shift = 0;
    for (u64 i = 0, i < byte_len, i += 1) {
        u8 b = std::mem::read_unsigned(start_addr + i, 1);
        raw |= (b & 0x7F) << shift;
        shift += 7;
    }
    s32 signed_val = (raw >> 1) ^ -(raw & 1);
    return signed_val;
};

fn format_tenths(ref auto v) {
    s32 tenths = decode_zigzag_varint(addressof(v), sizeof(v));
    if (tenths < 0) {
        s32 abs_t = -tenths;
        return std::format("-{}.{}", abs_t / 10, abs_t % 10);
    }
    return std::format("{}.{}", tenths / 10, tenths % 10);
};

struct ZigZagTenths {
    u8 cont[while($ < std::mem::size() && (std::mem::read_unsigned($, 1) & 0x80) != 0)];
    u8 last;
} [[format("format_tenths")]];

bitfield FireDeltaFlags {
    has_dx     : 1;
    has_dy     : 1;
    has_dz     : 1;
    has_dyaw   : 1;
    has_dpitch : 1;
    reserved   : 3;
};

struct FireDeltaPayload {
    u8 sub_type         [[color("FFAA00")]];
    u8 player_idx       [[color("00DDFF")]];
    FireDeltaFlags flags [[color("FF66AA")]];

    if (flags.has_dx)     ZigZagTenths dx;
    if (flags.has_dy)     ZigZagTenths dy;
    if (flags.has_dz)     ZigZagTenths dz;
    if (flags.has_dyaw)   ZigZagTenths dyaw;
    if (flags.has_dpitch) ZigZagTenths dpitch;
};

fn format_frame(ref auto f) {
    if (f.type == FrameType::TimeSync) {
        return std::format("TIME_SYNC -> {} ms", f.abs_time_ms);
    } else if (f.type == FrameType::Initial) {
        return std::format("INITIAL ({} B)", f.length);
    } else if (f.type == FrameType::Finalize) {
        return std::format("FINALIZE (+{} ms, {} B)", f.dtime, f.length);
    } else if (f.type == FrameType::LongJson) {
        return std::format("JSON (+{} ms, {} B)", f.dtime, f.length);
    } else if (f.type == FrameType::ContextPool) {
        return std::format("CONTEXT[pool={}] (+{} ms, {} B)", u8(f.pool_id), f.dtime, f.length);
    } else if (f.type == FrameType::ShortBinary) {
        return std::format("SHORT (+{} ms, {} B)", f.dtime, f.length);
    }
    return std::format("TYPE_{} (+{} ms, {} B)", u8(f.type), f.dtime, f.length);
};

struct Frame {
    FrameType type [[color("FFCC00")]];
    u16 dtime      [[color("88CCFF")]];
    u16 length     [[color("AA88FF")]];

    u64 payload_start = $;

    if (type == FrameType::TimeSync && dtime == 0xFFFF && length == 4) {
        u32 abs_time_ms [[color("FF5555")]];
    } else if (type == FrameType::Initial || type == FrameType::Finalize || type == FrameType::LongJson) {
        char json[length] [[color("88FF88")]];
    } else if (type == FrameType::ContextPool && length >= 1) {
        ContextPoolId pool_id [[color("FF88FF")]];
        char context_json[length - 1] [[color("88FFFF")]];
    } else if (type == FrameType::ShortBinary && length >= 3 && std::mem::read_unsigned($, 1) == 1) {
        FireDeltaPayload fire_delta;
    } else {
        u8 raw[length];
    }

    // Ensure cursor advances exactly `length` bytes even if a future subtype has trailing bytes
    u64 consumed = $ - payload_start;
    if (consumed < length) {
        u8 trailing[length - consumed];
    }
} [[format("format_frame")]];

FileHeader header @ 0x00;
Frame frames[while((std::mem::size() - $) >= 5)] @ 0x20;
