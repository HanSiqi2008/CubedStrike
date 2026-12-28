# API 契约、配置与命令设计（API, Config & Commands）

本文档定义 `:api` 层的新增接口、`:bot` 配置文件结构、管理命令与权限，以及验收清单。

---

## 1. `:api` 扩展契约（`org.cubedstrike.api.bot`）

为保持 `:bot` 与 Sponge 主插件彻底解耦，在 `:api` 中新增 `BotHostBridge` 接口，并由宿主插件在启动时注册到 `PlatformSpecializedRegistry`：

```java
// 注册表入口（PlatformSpecializedRegistry）
public static void setBotHostBridge(BotHostBridge bridge);
public static Optional<BotHostBridge> botHostBridge();
```

### 1.1 `BotHostBridge` 接口方法

```java
public interface BotHostBridge {
    // --- 竞技场与对局快照（只读，供 AI 感知与导航）---
    List<String> listEnabledArenas();
    Optional<ArenaBotSnapshot> arenaSnapshot(String arenaName);
    Optional<String> arenaOfPlayer(UUID playerId);
    Optional<BotPlayerSnapshot> playerSnapshot(UUID playerId);

    // --- 活跃战术环境（来自 RoundActionTracker）---
    List<ActiveSmokeSnapshot> activeSmokes(String arenaName);
    long remainingFlashMs(UUID playerId);

    // --- 受控对局操作（复用主插件全部规则校验）---
    BotActionResult joinArena(UUID botId, String arenaName, @Nullable String preferredTeam);
    BotActionResult leaveArena(UUID botId);
    BotActionResult purchaseItem(UUID botId, String shopEntryId);
    List<ShopCatalogItem> availableShopItems(UUID botId);

    // --- 队内报点（可选，走主插件队内聊天格式）---
    void sendTeamRadio(UUID botId, String message);
}
```

### 1.2 核心只读快照模型（Record）

- **`ArenaBotSnapshot`**：
  - `arenaName`、`worldKey`、`phase`（`LOBBY` / `PREPARE` / `LIVE` / `CHECK` / `FINAL`）
  - `roundNumber`、`ctScore`、`tScore`、`phaseRemainingSeconds`
  - `ctSpawns`、`tSpawns`、`c4PlantZones`（含半径）
  - `c4State`：`CARRIED(carrierUuid)` / `DROPPED(x, y, z)` / `PLANTED(x, y, z, remainingSeconds)` / `NONE`
  - `players`：`List<BotPlayerSnapshot>`
- **`BotPlayerSnapshot`**：
  - `uuid`、`name`、`team`（`CT` / `T` / `NONE`）、`alive`、`spectator`、`money`、`isBot`
  - `x`、`y`、`z`、`yaw`、`pitch`、`sneaking`（服务端直接提供，避免 Bot 重复反查或模拟黑盒）
- **`ShopCatalogItem`**：
  - `id`、`inventoryType`（`MAIN` / `SUB` / `THROWABLE` / `SPECIAL` / `HELMET` / `CHESTPLATE` / `MAIN_AMMO` / `SUB_AMMO`）、`price`、`itemId`、`detailId`、`affordable`
- **`ActiveSmokeSnapshot`**：
  - `x`、`y`、`z`、`radius`、`expiresAtMs`

> **数据与公平性原则**：`BotHostBridge` 直接提供服务端权威快照（含场内玩家状态与坐标、C4、烟雾/致盲等），不人为隐藏服务端已有数据；Bot 的“不作弊/拟人表现”统一在 AI 层的公平性过滤器（FOV + 视线射线 + 烟雾/致盲屏蔽 + 反应延迟 + 瞄准噪声）中控制。这样既贴合 CS:S 服务端 Bot 的实际架构，也能让工程实现更直接、调试更方便。

---

## 2. 配置文件设计

配置文件统一放在 `<server>/config/cs-sponge/bot/` 目录下（保持与主插件同源管理）：

### 2.1 `bot.toml`（总配置）

```toml
[general]
enable = true
max-bots-per-arena = 10
# 自动补位模式: "off" | "fill"（不足目标人数时自动补 Bot，真人加入时自动踢出 Bot）
quota-mode = "off"
quota-target = 10
default-difficulty = "normal"
# 是否在队内聊天发送简短中文报点
team-radio = true

[performance]
vision-interval-ticks = 2
fsm-interval-ticks = 4
path-replan-interval-ticks = 20

[buy]
eco-threshold = 2000
# 按关键字匹配商店 entry id 或 detailId 的优先级顺序
rifles = ["ak47", "m4a1", "m4a4", "aug", "sg553"]
smgs = ["mp5", "p90", "ump45", "mac10"]
pistols = ["deagle", "usp", "glock", "p250"]
```

### 2.2 `profiles.toml`（难度与角色池）

定义 `easy` / `normal` / `hard` / `expert` 的瞄准、反应、战术开关参数以及 Bot 名字列表（详见 [AI_AND_TACTICS.md](./AI_AND_TACTICS.md#52-四档预设难度profilestoml)）。

### 2.3 `nav/<arena>.nav.json`

每个竞技场一份导航网格文件，由 `/csbot nav bake <arena>` 生成，支持热重载。

---

## 3. 命令与权限设计

命令前缀使用 `/csbot`（避免与 WorldEdit 冲突，且与主插件 `/cubedstrike` 清晰隔离）：

| 命令 | 说明 | 默认权限（无 LP 时 OP≥3） |
| --- | --- | --- |
| `/csbot add <arena> [ct\|t\|auto] [difficulty] [count]` | 向指定竞技场添加 Bot | `cs.bot.admin` |
| `/csbot kick <arena> [name\|all]` | 移除指定竞技场的 Bot | `cs.bot.admin` |
| `/csbot quota <arena> <off\|fill> [target]` | 设置竞技场自动补位配额 | `cs.bot.admin` |
| `/csbot difficulty <arena> <easy\|normal\|hard\|expert>` | 动态调整场内 Bot 难度 | `cs.bot.admin` |
| `/csbot nav bake <arena>` | 离线扫描竞技场并生成 `.nav.json` | `cs.bot.nav` |
| `/csbot nav show [on\|off]` | 粒子可视化当前脚下附近的导航网格 | `cs.bot.nav` |
| `/csbot nav place <name>` | 为脚下 `NavArea` 设置战术地名 | `cs.bot.nav` |
| `/csbot nav save <arena>` | 保存导航网格改动 | `cs.bot.nav` |
| `/csbot reload` | 重载 `bot.toml`、`profiles.toml` 与 `.nav` | `cs.bot.admin` |
| `/csbot debug <botName>` | 在 ActionBar/聊天打印目标 Bot 当前状态、路径与目标 | `cs.bot.admin` |

---

## 4. 测试与验收清单

### 单元测试（无需启动服务端）
- `NavMeshBakerTest`：模拟方块体素地图，验证矩形合并、`WALK/JUMP/DROP/CROUCH` 边生成与 A\* 最短路正确性。
- `AimControllerTest`：验证弹簧阻尼视角平滑收敛、角速度上限与跨越 `±180°` 角度归一化无跳变。
- `BuyStrategyTest`：验证不同经济（手枪局、Eco、Full-buy）与阵营下的购买决策。

### 实机集成验收（SpongeNeo + TaCZ + LRTactical）
1. **假人基础**：`/csbot add test auto normal 2` 后，假人正常出现在等待大厅、Tab 栏与计分板，受重力落地不卡地。
2. **导航寻路**：`/csbot nav bake de_dust2` 耗时 < 5 秒，Bot 能从 CT/T 出生点顺畅走到 A/B 包点，楼梯与 1 格台阶无卡死。
3. **枪械与伤害**：Bot 使用 TaCZ 武器开镜/开火命中真人或另一 Bot，正确触发爆头判定、死亡播报与 Analyzer `.csa` 记录。
4. **C4 闭环**：T 方 Bot 持包进入包点成功吃金苹果下包；CT 方 Bot 靠近黑曜石成功挖块拆包；无人拆包时 C4 正常爆炸。
5. **烟雾与致盲**：向 Bot 投掷闪光弹后 Bot 停止精准锁头；在烟雾后方移动时 Bot 无法透视开火。
6. **清理与稳定**：整局结束、竞技场地图还原、`/csbot kick all` 及停服后，无残留实体、无 `playerdata` 垃圾文件、无异常堆栈。
