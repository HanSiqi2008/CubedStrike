# CubedStrike Match Analyzer Binary Format (`.csa`, v1)

本文档描述 `[analyzer]` 导出的二进制 TLV 对局记录文件格式，供外部分析脚本（例如 Python `analyze_sender.py`）和 ImHex（[csa.hexpat](./csa.hexpat)）解析使用。

## 配置 (`config/cs-sponge/config.toml`)

```toml
[analyzer]
enable = false
directory = "css/analyzer"
stream = false
post_hooks = []
# 示例:
# post_hooks = ["/usr/bin/env python css/analyze_sender.py %s", "rm %s"]
```

- `enable`: 是否启用对局记录。
- `directory`: 导出目录（相对服务端运行目录，也支持绝对路径）。
- `stream`: `true` 时通过后台单线程队列实时追加写盘并 flush；`false` 时内存缓冲并在 `finalize` 时一次性落盘。两种模式产出完全一致的二进制格式。
- `post_hooks`: 文件写入关闭后，在独立后台线程按顺序逐个阻塞执行。`%s` 替换为导出文件路径（自动转义），同时注入环境变量 `CS_ANALYZER_FILE`。若前一条 hook 退出码非 `0`，立即中止后续 hook（防止上传失败仍执行 `rm %s`）。

---

## 容器字节格式（Big-Endian / 网络字节序）

### 1. 文件头（固定 32 字节）

| 偏移 | 长度 | 类型 | 说明 |
| --- | --- | --- | --- |
| `0..7` | 8 B | ASCII | 固定魔数 `"CSANALYZ"` |
| `8..9` | 2 B | `uint16` | 格式版本（当前为 `1`） |
| `10..31` | 22 B | bytes | 保留位，全填 `0x00` |

### 2. 连续帧结构（5 字节帧头 + `Length` 字节载荷）

| 偏移 | 长度 | 类型 | 说明 |
| --- | --- | --- | --- |
| `0` | 1 B | `uint8` | `Type` 帧类型 |
| `1..2` | 2 B | `uint16` | `DTime` 相对上一帧的时间增量（ms），或魔数 `65535` |
| `3..4` | 2 B | `uint16` | `Length` 载荷字节长度（`0..65535`） |
| `5..` | `Length` B | bytes | `Data` 载荷 |

### 3. 帧类型 (`Type`)

| `Type` | 名称 | 说明 |
| --- | --- | --- |
| `128` | `initial` | **必为第一帧**，`DTime = 0`，载荷为 UTF-8 JSON（含 `time`、`arena`、`display_name`、`players`、`uuid_index`、`ct_players`、`t_players`） |
| `129` | `finalize` | **必为最后一帧**，载荷为 UTF-8 JSON（含 `aborted`、`winner`、`ct_wins`、`t_wins`） |
| `127` | `time_sync` | 当两帧间隔 `>= 60000 ms` 时自动插入：`DTime = 65535`、`Length = 4`、`Data = uint32`（相对开局的绝对毫秒数）；紧随其后的事件帧 `DTime = 0` |
| `2` | `context` | **动态常量池追加帧**：`[pool_id: u8][UTF-8 JSON]`。每个池初始索引为 `0`，首次插入分配 ID `1`，后续递增 `2, 3, ...` |
| `1` | `long` | 普通事件帧，载荷为 UTF-8 JSON（无冗余 `time` 字段，时间由帧头累加得出） |
| `0` | `short` | 高频二进制短帧（见下节） |

---

## 常量池 (`Type = 2`, `CONTEXT`) 与玩家下标约定

1. **玩家下标（0-based）**：除 `initial.players` 与 `initial.uuid_index` 外，所有事件中的玩家引用均为 `initial.players` 数组的 0-based 整数下标（`0..N-1`）。
2. **常量池（1-based）**：遇到尚未入池的武器/商品描述时，记录器先发一条 `Type = 2` 帧将其追加至对应池（分配新 ID `= ++pool_index`），紧接着再发引用该整数 ID 的业务帧：
   - **`pool_id = 1` (`weapon`)**：`{"item":"tacz:modern_kinetic_gun","detail":"mcs2:cs_usp"}`（无子 ID 时省略 `detail`）。供 `damage.weapon`、`kill.weapon`、`fire_base.w` 引用。
   - **`pool_id = 2` (`buy_item`)**：`{"item":"...","detail"?: "...","components"?: "..."}`。供 `buy.items[].item_info` 引用。

---

## 长帧 JSON 事件 (`Type = 1`)

- `next_round`: `{"type":"next_round","round":1,"economy":[800,800]}`（`economy` 按 `players` 下标排列；每回合重置所有玩家的 `fire_base`）
- `round_start`: `{"type":"round_start"}`
- `buy`: `{"type":"buy","by":0,"shop_id":"gun-ak47.toml","cost":2700,"items":[{"into_slot":0,"count":1,"item_info":1}]}`
- `pickup`: `{"type":"pickup","by":0,"count":1,"item":2}`（`item` 指向 `pool_id = 1`）
- `drop`: `{"type":"drop","by":0,"count":1,"item":2}`（仅存活玩家主动丢弃，`item` 指向 `pool_id = 1`）
- `item_disappeared`: `{"type":"item_disappeared","item":2,"count":1,"cause":"minecraft:in_fire","by":0,"pos":[x,y,z]}`（由 `ExtraGameActionProvider` 提供，记录精确 `cause` 与可选触发者下标 `by`，`item` 指向 `pool_id = 1`）
- `damage`: `{"type":"damage","by":{"cause":"direct|explosion|c4|environment","player":0},"to":1,"damage":"13@body","weapon":1,"pos_by":[x,y,z],"pos_to":[x,y,z]}`
- `health`: `{"type":"health","player":0,"amount":1,"after":19}`（仅非回合重置的血量上升）
- `kill`: `{"type":"kill","killer":{"cause":"...","player":0},"killed":1,"weapon":1,"headshot":true,"pos":[x,y,z]}`
- `start_fuse` / `fuse_interrupted` / `fused`: `{"type":"...","by":1,"position":[x,y,z]}`
- `start_defuse` / `defused`: `{"type":"...","by":0,"position":[x,y,z]}`
- `boom`: `{"type":"boom","position":[x,y,z]}`
- `won`: `{"type":"won","camp":"ct|t","reason":"elimination|c4_exploded|c4_defused|time_expired"}`
- `swap_camp`: `{"type":"swap_camp","ct_players":[1],"t_players":[0]}`
- `overtime_start`: `{"type":"overtime_start"}`
- `player_leave`: `{"type":"player_leave","player":1}`
- `utility`: `{"type":"utility","kind":"smoke|smoke_clear|flash|he|incendiary","by":0,"pos":[x,y,z],"duration_ms":20000}`
- `flashed`: `{"type":"flashed","by":0,"target":1,"duration_ms":3000}`
- `fire_base`: `{"type":"fire_base","p":0,"w":1,"pos":[10.2,64.0,-5.1],"rot":[90.0,-1.5]}`（每回合首枪或切枪后首枪发送，`w` 指向 `pool_id = 1`）

---

## 短帧二进制格式 (`Type = 0`)

### 子类型 `0x01`：`fire_delta`

```text
[subType = 0x01: u8][playerIdx: u8][flags: u8][non-zero ZigZag varints...]
```

- `playerIdx`: 对应 `initial` 帧中 `players` 数组的下标（`0..255`）。
- `flags` 位掩码（为 `1` 时按顺序出现对应字段，为 `0` 时省略，增量单位为 `0.1` 格 / `0.1` 度）：
  - `bit 0`: `dx10`
  - `bit 1`: `dy10`
  - `bit 2`: `dz10`
  - `bit 3`: `dyaw10`
  - `bit 4`: `dpitch10`
- 每个非零字段使用 protobuf 风格 **Signed ZigZag + LEB128 Varint** 编码。

---

## Python 3 最小解析示例

```python
import json, struct

def read_zigzag_varint(buf, pos):
    res, shift = 0, 0
    while True:
        b = buf[pos]; pos += 1
        res |= (b & 0x7F) << shift
        if not (b & 0x80):
            return ((res >> 1) ^ -(res & 1)), pos
        shift += 7

def parse_csa(path):
    pools = {}  # pool_id -> list (1-based lookup: pools[pid][ref - 1])
    with open(path, "rb") as f:
        header = f.read(32)
        assert header[:8] == b"CSANALYZ"
        version = struct.unpack(">H", header[8:10])[0]
        clock = 0
        while hdr := f.read(5):
            if len(hdr) < 5:
                break
            ftype, dtime, length = struct.unpack(">BHH", hdr)
            data = f.read(length)
            if len(data) < length:
                break
            if ftype == 127 and dtime == 65535 and length == 4:
                clock = struct.unpack(">I", data)[0]
                continue
            clock += dtime
            if ftype == 2 and length >= 1:
                pid = data[0]
                entry = json.loads(data[1:].decode("utf-8"))
                pools.setdefault(pid, []).append(entry)
                yield clock, ftype, {"pool": pid, "id": len(pools[pid]), "value": entry}
            elif ftype in (1, 128, 129):
                yield clock, ftype, json.loads(data.decode("utf-8"))
            elif ftype == 0 and data[0] == 1:
                pidx, flags = data[1], data[2]
                pos = 3
                vals = []
                for bit in range(5):
                    if flags & (1 << bit):
                        v, pos = read_zigzag_varint(data, pos)
                        vals.append(v / 10.0)
                    else:
                        vals.append(0.0)
                yield clock, ftype, {"type": "fire_delta", "p": pidx, "d": vals}
```
