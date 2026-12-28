# CubedStrike Bot 扩展设计文档

本文档目录描述 **CubedStrike Bot（人机扩展）** 的完整技术设计，目标是在 Minecraft 1.21.1 + SpongeNeo + NeoForge 21.1.268 + TaCZ / LRTactical 环境下，实现一套类 Counter-Strike: Source 风格的独立服务端人机系统。

---

## 1. 设计目标与核心原则

1. **独立可选模块**：作为独立 NeoForge 服务端 Mod（Gradle 子项目 `:bot`）发布，与 `:neoforge` 保持相同解耦模式。不安装 `:bot` JAR 时，CubedStrike 主插件与 `:neoforge` 行为零变化。
2. **零侵扰兼容主插件**：通过**假 `ServerPlayer`（Fake Player）**接入原版 `PlayerList`，使 Sponge 侧自动将 Bot 识别为正常 `ServerPlayer`。主插件的队伍平衡、经济、计分板、伤害/击杀结算、C4 流程、Analyzer 录像（`.csa`）几乎无需特判。
3. **无强编译依赖外部内容 Mod**：与 `:neoforge` 一致，`:bot` 不直接硬依赖 TaCZ / LRTactical JAR，所有枪械（开镜/开火/换弹/切枪）与投掷物操作均通过运行时反射桥接，缺失时优雅降级（如使用原版近战/弓）。
4. **类 CS:S 导航网格（`.nav`）**：利用 Minecraft 天然的方块网格特性，支持离线/命令自动烘焙竞技场导航网格与战术点（掩体、遭遇点、包点、地名），运行时采用图上 A\* + 局部避障，避免每 tick 大量 3D 射线拖垮 TPS。
5. **服务端数据辅助 + 公平性过滤（不做“真玩家++”）**：与 CS:S `CCSBot` 运行在服务端内部一样，Bot 直接使用服务端权威数据（对局状态、玩家列表/阵营/坐标、C4 状态、烟雾/闪光列表、开火/死亡事件），不刻意阉割信息或模拟客户端黑盒；“像人、不作弊”通过轻量的公平性过滤层实现（FOV + 视线射线 + 烟雾/致盲屏蔽 + 反应延迟 + 瞄准误差）。
6. **可控性能预算**：单场 5v5（最多 10 个 Bot）在常规服务端下总 AI 开销目标控制在 **≤ 2~3 ms / tick**（感知与决策分帧/错峰调度）。

---

## 2. 总体架构

```mermaid
flowchart TB
    subgraph Host["CubedStrike 主插件 (Sponge API 12)"]
        GM["GameManager / ArenaRuntime"]
        Shop["ShopMenuService / InventoryService"]
        Score["MatchScoreboard / Analyzer"]
        BridgeImpl["SpongeBotHostBridge"]
    end

    subgraph Api[":api (零平台依赖共享契约)"]
        Reg["PlatformSpecializedRegistry"]
        BotApi["BotHostBridge / ArenaBotSnapshot / BotBuyPlan"]
    end

    subgraph BotMod[":bot (独立 NeoForge 21.1.268 服务端 Mod)"]
        Entry["CubedStrikeBotMod (反射探测 :api)"]
        Mgr["BotManager (生命周期 / 补位 / 命令)"]
        FP["CsBotPlayer (extends ServerPlayer + 服务端物理)"]
        Nav["NavMeshManager (.nav 烘焙 / 加载 / A*)"]
        AI["BotBrain (感知 / FSM / 团队黑板 / 瞄准控制器)"]
        Tacz["TaczBotAdapter (反射驱动 IGunOperator)"]
    end

    GM --> BridgeImpl
    Shop --> BridgeImpl
    BridgeImpl -->|注册| Reg
    Reg <--> BotApi
    Entry -->|反射探测并绑定| BotApi
    Mgr --> FP
    Mgr --> Nav
    Mgr --> AI
    AI --> Nav
    AI --> FP
    AI --> Tacz
    FP -.->|"PlayerList 注册\nSponge 自动视为 ServerPlayer"| GM
```

### 模块边界与打包规则

| 模块 | 职责 | 打包与依赖规则 |
| --- | --- | --- |
| `:api` | 新增 `org.cubedstrike.api.bot.*` 契约，并在 `PlatformSpecializedRegistry` 注册 `BotHostBridge` | 打入宿主 `CubedStrike-*.jar`，JVM 中唯一一份 |
| 根项目（Sponge） | 实现 `SpongeBotHostBridge`，向 `:bot` 暴露竞技场只读快照与受控操作（加入、选队、买枪、离场） | 无对 `:bot` 的任何编译/运行依赖 |
| `:bot`（NeoForge Mod） | 假玩家实体、物理步进、`.nav` 烘焙与寻路、感知/FSM/枪法 AI、TaCZ 适配器、`/csbot` 管理命令 | `compileOnly(project(":api"))`，**绝不打包 `:api`** |

---

## 3. 文档导航

| 文档 | 内容摘要 |
| --- | --- |
| [FAKE_PLAYER.md](./FAKE_PLAYER.md) | 假 `ServerPlayer` 实体设计、哑网络连接、服务端 `aiStep()`/`travel()` 物理驱动、C4 下包/拆包模拟、TaCZ 反射桥接、SpongeNeo 兼容性与防泄露机制 |
| [NAV_MESH.md](./NAV_MESH.md) | `.nav` 导航网格数据结构、自动洪泛烘焙与矩形合并算法、战术语义（地名/掩体/遭遇点/可见性）、存储格式与运行时 A\* + 局部避障 |
| [AI_AND_TACTICS.md](./AI_AND_TACTICS.md) | 感知层（视野/听觉/烟雾/致盲/记忆）、有限状态机（FSM）、弹簧阻尼瞄准与难度配置、经济买枪策略、团队黑板与攻防协同 |
| [API_AND_CONFIG.md](./API_AND_CONFIG.md) | `:api` 桥接接口定义、TOML 配置文件与难度 Profile、命令与权限、分阶段验收清单 |

---

## 4. 分阶段实施路线（Milestones）

为降低在 SpongeNeo + NeoForge 混合环境中的集成风险，严格按阶段推进，每阶段均可独立实机验证：

| 阶段 | 目标 | 核心交付物 | 验收标准 |
| --- | --- | --- | --- |
| **Phase 0：假玩家原型（MVP）** | 验证 SpongeNeo 下假 `ServerPlayer` 的存活、物理、进退竞技场与 TaCZ 开枪 | `CsBotPlayer`、哑 `Connection`、基础物理步进、`TaczBotAdapter`、`/csbot spawn/kick` | 假人能受重力落地、按目标点移动跳跃、加入竞技场被计分板识别、使用 TaCZ 武器开火并造成正常伤害 |
| **Phase 1：`:api` 桥接与导航网格** | 打通主插件状态查询与 `.nav` 烘焙/A\* 寻路 | `BotHostBridge`、`/csbot nav bake`、`.nav` 读写、图上 A\* + 跳跃/楼梯通行 | 在 `de_dust2` 上一键烘焙 `.nav`，假人能从 CT/T 出生点无卡顿走到 A/B 包点及任意路点 |
| **Phase 2：基础战斗与回合闭环** | 跑通一局完整的全 Bot 或人机混排对局 | 视野/射线感知、基础 FSM（买枪→推进→交火→下包/拆包）、弹簧瞄准、难度 Profile | 5v5 全 Bot 能自动完成买枪、对枪、下包、拆包、换边与整局结算，无异常堆栈 |
| **Phase 3：战术智能与道具** | 贴近 CS:S 风格的高阶人机体验 | 团队黑板协同、遭遇点预瞄、掩体换弹、烟雾/闪光感知、手雷/闪光投掷、危险度学习 | Expert 难度具备明显压迫感；致盲与烟雾能有效克制 Bot 视线；自动补位/踢出顺滑 |
| **Phase 4：性能调优与发布** | 压测、边界加固与文档收尾 | 错峰调度、断线/重载/地图还原边界测试、实机 10 Bot 压测 | 10 Bot 满房下 MSPT 增量稳定可控，连续 3 局 + 地图还原无内存/实体泄露 |
