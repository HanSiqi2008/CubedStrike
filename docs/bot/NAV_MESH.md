# 导航网格设计（`.nav` Navigation Mesh）

本文档借鉴 Counter-Strike: Source 的 `.nav` 导航网格理念，并针对 Minecraft 方块世界的特点进行简化与优化，说明如何离线烘焙、存储并在运行时使用导航网格。

---

## 1. 为什么采用区域导航网格（NavMesh）而非纯格点 A\*

| 方案 | 优点 | 缺点 |
| --- | --- | --- |
| 运行时方块格点 A\* | 无需烘焙文件 | 竞技场动辄 100×100×30 方块，10 个 Bot 同时寻路易卡顿；缺乏掩体/遭遇点/地名等战术语义 |
| 手动插路点（Waypoints） | 极快 | 人工摆点工作量巨大，容易漏掉转角或走成死板的“排大队”直线 |
| **自动烘焙区域网格（`.nav`）** | **一键自动生成 + 节点数压缩 20~50 倍 + 承载掩体/预瞄/地名等战术数据 + 支持随机微偏移防排大队** | 需要一次离线烘焙命令（几秒内完成）并保存一份文件 |

---

## 2. 核心数据模型

导航网格以竞技场为单位存储在 `<server>/config/cs-sponge/nav/<arena>.nav.json`（或后续升级为紧凑二进制 `.nav`；初期推荐 JSON 方便人工检视与微调）。

### 2.1 `NavArea`（可行走凸矩形区域）

一个 `NavArea` 代表同一高度 `y` 上的一块无障碍矩形地面 `[minX..maxX, minZ..maxZ]`：

```json
{
  "id": 12,
  "minX": 10, "maxX": 15,
  "minZ": -24, "maxZ": -18,
  "y": 64,
  "place": "A_LONG",
  "flags": ["EXPOSED"],
  "connections": [
    { "to": 13, "type": "WALK", "portal": [15, 64, -21] },
    { "to": 18, "type": "JUMP", "portal": [12, 65, -18] },
    { "to": 21, "type": "DROP", "portal": [10, 61, -20] }
  ],
  "hidingSpots": [
    { "x": 10.5, "y": 64.0, "z": -23.5, "type": "CORNER_COVER", "lookYaw": 45.0 }
  ],
  "encounterSpots": [
    { "fromArea": 4, "toArea": 25, "aimAt": [28.5, 65.6, -20.5] }
  ]
}
```

### 2.2 连接类型（`NavLinkType`）

| 类型 | 含义 | 运行时动作 |
| --- | --- | --- |
| `WALK` | 平走或半砖/楼梯（高度差 `<= 0.5`） | 正常前行 |
| `JUMP` | 需要向上跳 1 格（高度差 `0.5 < dy <= 1.25`） | 接近入口 `portal` 时触发 `jumping = true` |
| `DROP` | 单向跳下（高度差 `-4 <= dy < -0.5`，无摔伤或微伤） | 允许单向通行，不生成反向边 |
| `CROUCH` | 净空仅 1.5~1.7 格的矮洞 | 经过该区域时强制 `sneaking = true` |
| `LADDER` | 梯子/藤蔓垂直连接 | 面向梯子并持续前进/跳跃 |

### 2.3 战术标记（`NavFlag`）

- `CT_SPAWN` / `T_SPAWN`：出生区
- `BOMB_SITE_A` / `BOMB_SITE_B`（按 `ArenaConfig.place().c4Plants()` 索引自动标记）
- `SNIPER`：高视线覆盖率点位
- `CHOKE`：高介数中心性咽喉点（CT/T 路径高频交汇处）
- `NO_AVOID` / `AVOID`：允许管理员手动标记避开区域（如易卡死装饰物）

---

## 3. 自动烘焙流水线（`/csbot nav bake <arena>`）

烘焙在竞技场世界加载状态下执行（可异步计算纯数据，仅在主线程快速采样区块方块状态），分为 5 个阶段：

### 阶段 1：种子 BFS 洪泛采样
- **种子点**：从 `ArenaConfig` 中读取全部 `ctSpawns`、`tSpawns` 和 `c4Plants` 坐标作为起点，确保只覆盖玩家真实可达区域，不扫进装饰性外景。
- **可站立判定**：方块 `(x, y-1, z)` 具有实心顶面碰撞箱，且 `(x, y, z)` 与 `(x, y+1, z)` 头部净空 ≥ 1.8 格（若仅 1.5 格则标为 `CROUCH`）。
- **邻居扩展**：四邻域（支持 `dy ∈ {-4, -3, -2, -1, 0, +1}`）+ 可选对角线检查（要求两侧相邻格无阻挡，避免擦墙卡死）。

### 阶段 2：最大矩形合并（Greedy Rectangular Merging）
- 按 `y` 分层，将同高度、同通行属性的可行走格贪心合并为尽量大的矩形 `NavArea`（限制单块最大边长如 8×8，避免区域过大导致视线/掩体粒度过粗）。
- 效果：10,000 个可行走方块通常可压缩为 **250 ~ 500 个 `NavArea`**。

### 阶段 3：连通图构建
- 扫描相邻 `NavArea` 的公共边界，按高度差和方向生成有向边（`WALK` / `JUMP` / `DROP` / `CROUCH` / `LADDER`），并在边界中点记录 `portal` 过境点。

### 阶段 4：可见性矩阵与战术点自动分析
1. **粗糙可见性（PVS）**：对每对 `NavArea` 中心点（眼高 `y + 1.62`）做射线检测，记录互相可见的 Area 集合（用 BitSet 紧凑存储）。
2. **掩体点（Hiding Spots）**：在每个 Area 的贴墙角落采样，若某点对周围多数相邻 Area 不可见、但仅暴露于 1~2 个方向，标记为 `CORNER_COVER` 并记录朝向出口的 `lookYaw`。
3. **遭遇点（Encounter Spots）**：从每个 CT 出生点到每个 T 出生点、以及从出生点到各包点跑最短路，找出两条阵营路径**首次互相进入 PVS 可见**的 Area 对，写入 `encounterSpots`（供专家 Bot 提前预瞄）。

### 阶段 5：人工微调与可视化（可选）
- `/csbot nav show`：在管理员附近用粒子高亮 `NavArea` 边框、连接线和掩体点。
- `/csbot nav place <name>`：给脚下 `NavArea` 命名地名（如 `A_SITE`、`MID`、`B_TUNNEL`），用于 Bot 报点。
- `/csbot nav save <arena>`：原子写盘。

---

## 4. 运行时寻路与避障

### 4.1 动态代价函数（A\*）

Bot 在 `NavArea` 图上跑 A\* 时，边的移动代价不只是欧氏距离：

```text
cost(u -> v) = dist(u, v)
             + linkPenalty(type)           // JUMP/LADDER 略加惩罚
             + dangerWeight[v] * caution   // 队友刚阵亡的高危区（激进 Bot 忽略，谨慎 Bot 绕路）
             + smokePenalty[v]             // 烟雾覆盖区（防守避开，进攻可穿烟）
             + crowdPenalty[v]             // 同队 Bot 扎堆惩罚，避免 5 人挤一条道
```

- **动态危险度**：每当队友在 Area `v` 阵亡或受击，提升该队黑板上 `dangerWeight[v]`，每回合重置。

### 4.2 路径平滑与局部移动

- **漏斗/拉直（String Pulling）**：从当前位置向路径上后续 `portal` 做地面直视检查，能直走就跳过中间折点，走路更自然。
- **微随机偏移**：Bot 在穿过宽阔 `NavArea` 时对目标点叠加固定个体的横向偏移（`±0.4` 格），防止多个 Bot 走成完全重合的“一字长蛇”。
- **实时动态避障**：接近队友/燃烧弹区域时施加轻微侧向斥力，避免互相卡位或直踩火海。
