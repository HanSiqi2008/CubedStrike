# 假玩家实体与底层驱动（Fake Player & Actuators）

本文档说明 `:bot` 模块如何在 NeoForge 21.1.268 + SpongeNeo 环境下创建、驱动并安全销毁假 `ServerPlayer`，以及如何桥接 TaCZ / LRTactical 和 CubedStrike 的 C4 机制。

---

## 1. 为什么必须采用 Fake `ServerPlayer`

CubedStrike 主插件中存在 200+ 处对 `org.spongepowered.api.entity.living.player.server.ServerPlayer` 与 `Sponge.server().player(UUID)` 的直接依赖（涵盖队伍名册、经济、固定槽位背包、计分板、伤害事件、C4 持有判定、Analyzer 录像等）。

采用 `CsBotPlayer extends net.minecraft.server.level.ServerPlayer` 并通过 `PlayerList#placeNewPlayer` 注册，**目的不是把 Bot 做成模拟客户端协议的“真玩家++”**，而是务实地复用现有生态：
- SpongeNeo 会将 `CsBotPlayer` 透明视作普通在线 `ServerPlayer`，`GameManager`、`InventoryService`、`MatchScoreboard`、`MatchAnalyzerRecorder` 无需为 Bot 写第二套逻辑；
- TaCZ / LRTactical 等内容 Mod 的枪械和道具逻辑天然面向 `ServerPlayer` / `LivingEntity`；
- 真实玩家客户端自动收到皮肤、实体位置、手持物品、护甲、潜行/疾跑姿态、开火动画与 Tab 栏信息；
- 而在 AI 感知、买枪、团队协同等方面，Bot **直接读取服务端权威状态与调用服务端接口**，不走无意义的客户端模拟（如点箱子 GUI、解析聊天文本等）。

---

## 2. 实体构造与哑网络连接

### 2.1 身份与 UUID 规范

- Bot 使用确定性或标记化的离线 UUID（例如 `UUID.nameUUIDFromBytes(("CubedStrikeBot:" + name).getBytes(UTF_8))`），并维护在 `BotManager` 的活跃集合中。
- 名称遵循 `profiles.toml` 中的命名池（如 `[BOT] Goose` 或 `Bot_Alpha`，遵守 Minecraft 16 字符限制与合法字符集）。
- 可选支持离线皮肤属性（`GameProfile` 附带预配置的 `textures` Property），不强制访问 Mojang Session Server。

### 2.2 哑连接（Dummy Connection & PacketListener）

```java
// 概念结构，仅用于说明职责
public final class BotConnection extends Connection {
    public BotConnection() {
        super(PacketFlow.SERVERBOUND);
        // 使用 EmbeddedChannel 避免真实网络套接字与 NPE
    }
    @Override public boolean isConnected() { return true; }
    @Override public void send(Packet<?> packet, @Nullable PacketSendListener listener, boolean flush) {
        // 丢弃所有发往客户端的包，零序列化开销
    }
}

public final class BotPacketListener extends ServerGamePacketListenerImpl {
    // 覆写 send() 为 no-op；覆写 disconnect() 转发到 BotManager 安全回收
}
```

> **SpongeNeo 兼容性要点**：
> 1. 禁止走 `ServerGamePacketListenerImpl#tick()` 中的 keep-alive 超时踢人逻辑（覆写 `tick()` 跳过超时检查，但保留必要的状态同步）。
> 2. 创建假人时必须以**极小改动**接入 `PlayerList#placeNewPlayer`，确保 `ServerPlayer` 的 Sponge `ServerPlayer` 混入字段、容器、权限主题与事件回调完整初始化。
> 3. **禁止直接依赖 Carpet Mod**：`fabric-carpet` 仅面向 Fabric，而 NeoForge 移植版包含大量全局 Mixin，与 SpongeNeo 存在高冲突风险。自研精简版 `CsBotPlayer` 仅 ~300 行代码，可控性高得多。

---

## 3. 服务端物理与移动驱动

原版中，普通 `Mob` 的移动物理在服务端执行，而 `ServerPlayer` 的移动被卸载到了客户端（客户端计算后发 `ServerboundMovePlayerPacket`）。因此 `CsBotPlayer` 必须在服务端自行驱动移动管线。

### 3.1 虚拟输入层（`BotInputState`）

AI 层不直接修改实体坐标（避免穿墙与破坏碰撞），而是每 tick 写入一份虚拟按键输入：

```java
public final class BotInputState {
    public float forwardImpulse; // -1.0 .. +1.0 (W/S)
    public float strafeImpulse;  // -1.0 .. +1.0 (A/D)
    public boolean jumping;      // Space
    public boolean sneaking;     // Shift（静步 + 压低准度惩罚）
    public boolean sprinting;    // Ctrl（疾跑）
    public float targetYaw;      // 目标水平视角
    public float targetPitch;    // 目标俯仰视角
}
```

### 3.2 每 Tick 物理步进（`CsBotPlayer#tick()`）

1. **视角更新**：由瞄准控制器（见 [AI_AND_TACTICS.md](./AI_AND_TACTICS.md)）平滑更新 `yRot`、`xRot`、`yHeadRot`、`yBodyRot`。
2. **姿态同步**：调用 `setShiftKeyDown(input.sneaking)`、`setSprinting(canSprint)`，同步实体碰撞箱高度（潜行状态）与客户端渲染姿态。
3. **移动物理**：
   - 将 `forwardImpulse` / `strafeImpulse` 写入 `this.zza`、`this.xxa`，设置 `this.jumping = input.jumping`。
   - 调用 `super.aiStep()`（内部执行 `travel(new Vec3(xxa, yya, zza))`、重力、摩擦力、台阶自动跨步 `maxUpStep`、液体浮力、梯子攀爬与 `move(MoverType.SELF, ...)`）。
   - 调用 `this.doTick()` 维持原版 `ServerPlayer` 的药水效果、伤害免疫帧、饥饿、物品使用进度（`useItemRemaining`）与块挖掘进度（`gameMode.tick()`）。
4. **反卡死检测（Stuck Recovery）**：
   - 连续 10 tick 有移动指令但水平位移 `< 0.15` 格时，自动触发短跳 + 侧向脱困；连续 40 tick 仍卡死则标记当前寻路边临时不可用并重算路径。

> **注意**：`GamePhase.PREPARE`（冻结阶段）或主插件传送 Bot 时，物理步进必须尊重冻结状态——当 `BotHostBridge` 指示处于 `PREPARE` 或 Bot 已阵亡（旁观态）时，清零移动输入，避免与主插件的防移动逻辑互相拉扯。

---

## 4. 游戏交互执行器（Actuators）

### 4.1 武器与道具操作（TaCZ / LRTactical 反射桥接）

参考 `:neoforge` 的零强依赖原则，`:bot` 提供 `WeaponAdapter` 接口及两个实现：
- `TaczWeaponAdapter`：运行时通过反射探测 `com.tacz.guns.api.entity.IGunOperator` 与 `com.tacz.guns.api.item.IGun`。
- `VanillaFallbackWeaponAdapter`：未安装 TaCZ 时降级为原版近战挥击 / 弓箭射击。

`TaczWeaponAdapter` 封装的核心原语：
| 操作 | TaCZ 底层调用（反射缓存 `MethodHandle`） | 说明 |
| --- | --- | --- |
| 切枪 | `player.getInventory().selected = slot` + `IGunOperator.fromLivingEntity(player).draw(...)` | 切槽后触发服务端切枪拉栓计时 |
| 开镜 / 关镜 | `IGunOperator.aim(boolean isAim)` | 驱动服务端 `LivingEntityAim#tickAimingProgress()`，满 `1.0f` 后享受 `InaccuracyType.AIM` 精度 |
| 开火 | `IGunOperator.shoot(Supplier<Float> pitch, Supplier<Float> yaw)` | 直接传入 Bot 当前瞄准角；支持全自动连发与半自动点射节拍 |
| 换弹 | `IGunOperator.reload()` | 结合读取枪械当前弹匣余量与备弹 |
| 查询状态 | 读取当前弹药数、`isAiming()`、装弹/切枪剩余冷却 | 供 AI 决策是否换弹或切副武器 |

**投掷物（LRTactical / 原版）**：
- 切换到投掷物槽位（CubedStrike 固定槽位 `2/3/4`），将视角对准弹道解算后的抛射角，调用 `ServerPlayerGameMode#useItem(player, level, stack, InteractionHand.MAIN_HAND)` 触发使用/松手投掷。

### 4.2 C4 安放（T 方）与拆除（CT 方）

完全复刻 CubedStrike 主插件的原生交互机制，**不走任何“作弊快捷键”**：

- **安放 C4**：
  1. Bot 持有带 `ItemMarker.C4` 标记的物品并进入包点范围，主插件会自动把 C4 切换为 `minecraft:golden_apple`（可安放态）。
  2. Bot 切换到 `InventoryType.SPECIAL` 槽位（slot 5），保持静止并调用 `startUsingItem(InteractionHand.MAIN_HAND)`。
  3. 随着 `doTick()` 推进 `useItemRemaining`，进食完成后自动触发主插件监听的进食完成事件，生成黑曜石 C4 并开始倒计时。
- **拆除 C4**：
  1. Bot 走到已安放 C4 黑曜石坐标（距离 ≤ 3.5 格），视角对准该方块中心，切换到拆弹器槽位（slot 5）。
  2. 调用 `gameMode.handleBlockBreakAction(c4Pos, START_DESTROY_BLOCK, direction, ...)`，持续保持面向并等待进度完成，随后触发 `STOP_DESTROY_BLOCK`。
  3. 若中途发现近距离敌人且血量/时间允许，可调用 `ABORT_DESTROY_BLOCK` 中断拆包并切枪反击（模拟“假拆”或保命反打）。

### 4.3 商店购买

Bot 不去点箱子 GUI，而是直接调用 `:api` 中 `BotHostBridge#purchaseItem(UUID botId, String shopEntryId)`，该接口在主插件内复用与玩家点击完全相同的校验逻辑（阶段检查、余额扣除、固定槽位分配、替换旧装备与 Analyzer `buy` 事件记录）。

---

## 5. 生命周期与防泄露安全

1. **自动清理钩子**：
   - 竞技场进入 `FINAL` 结束并 `closeArena` 时，通知 `BotManager` 决定保留（继续下一局等待）或踢出。
   - 服务端关闭（`ServerStoppingEvent`）或插件重载时，强制从 `PlayerList` 移除所有 `CsBotPlayer`，防止假人存档文件（`world/playerdata/<bot-uuid>.dat`）污染磁盘或阻塞停服。
2. **禁止落盘玩家数据**：
   - 覆写或拦截 `PlayerList#save(ServerPlayer)` 对 `CsBotPlayer` 的保存（通过极小的 Mixin 或清理钩子），避免 `playerdata/` 和 `stats/` 目录堆积垃圾文件。
3. **重连与观战**：
   - Bot 阵亡后由主插件切入旁观模式；`CsBotPlayer` 在旁观态下停止移动与决策树运算，仅等待下一回合 `beginRound` 复活。
