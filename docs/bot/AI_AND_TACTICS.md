# AI 感知、状态机与枪法模型（AI & Tactics）

本文档定义 Bot 的“大脑”架构：包括感知层、有限状态机（FSM）、团队协同黑板、拟人瞄准与射击模型，以及经济购买策略。

---

## 1. 分层架构与调度频率

为了控制 10 Bot 满房时的服务端 CPU 占用，不同模块按不同频率错峰运行（按 `botIndex % interval` 分散到不同 tick）：

| 层级 | 运行频率 | 职责 |
| --- | --- | --- |
| **执行层（Actuator / Physics）** | 每 tick（20 Hz） | 物理步进、视角平滑插值、开火节拍、下包/拆包持续输入 |
| **战斗感知与瞄准（Combat Sensor）** | 每 2 tick（10 Hz） | 敌方视野射线、准星目标点解算、近距离威胁判定 |
| **决策状态机（FSM）** | 每 4 tick（5 Hz） | 状态转移、目标区域选择、战术道具使用判断 |
| **宏观战术与寻路（Strategy / A\*）** | 按事件触发或每 10~20 tick | 重算 A\* 路径、团队攻防分配、经济买枪决策 |

---

## 2. 感知层：服务端数据辅助 + 公平性过滤

与 CS:S `CCSBot` 一样，Bot 运行在服务端内部，**直接访问服务端权威数据**（竞技场内玩家列表/坐标/阵营/血量、C4 位置与倒计时、活跃烟雾/致盲列表、开火/死亡事件），不做“假装自己是纯客户端”的冗余封装。

公平性与拟人感由一层轻量的**过滤规则**保证：

### 2.1 视觉过滤（Vision Filter）
直接遍历竞技场内敌方存活玩家，按开销从低到高做短路过滤：
1. **致盲屏蔽**：若主插件记录该 Bot 当前处于致盲态（`PLAYER_FLASHED`），直接跳过正常索敌（仅允许极近距离盲射或向掩体后退）。
2. **距离与视野锥（FOV）**：计算敌方相对 Bot 朝向的水平/俯仰夹角，超出难度配置 FOV（如 85°~115°）直接过滤。
3. **烟雾遮挡**：检查视线线段是否穿过活跃烟雾球；若被遮挡则过滤（敌人在烟内开火时除外）。
4. **视线射线（LOS）**：向目标头部与躯干做 `Level#clip(ClipContext.Block.VISUAL)` 射线检测，同时记录“是否仅露头”供瞄准层决策。
5. **反应延迟（Reaction Timer）**：敌人首次通过 LOS 检测后，按难度配置的 `reactionTimeMs` 倒计时，到点后才允许开火。

### 2.2 事件驱动的听觉与战术辅助
直接订阅服务端事件（无需模拟声波传播，只需按距离与姿态过滤）：
- **枪声 / 爆炸（`GUN_FIRE` 等）**：半径 ~45 格内直接获取大致方位，触发转身或搜点。
- **下包 / 拆包 / C4 提示**：直接由服务端事件通知全队或附近 Bot，触发 CT 回防或 T 拉出守包。
- **跑步/跳跃脚步**：半径 ~14 格内，若敌方未潜行（`!isShiftKeyDown()`）且在移动，则允许 Bot 察觉其大致方向。

### 2.3 短期记忆（Short-term Memory）
- 敌人脱离 LOS 后，Bot 保留其 `lastKnownPos` 与 `lastSeenTick`（持续 3~6 秒），期间可继续预瞄其消失的拐角或丢雷逼位。

---

## 3. 决策层：有限状态机（FSM）

```mermaid
stateDiagram-v2
    [*] --> WAITING: 加入大厅
    WAITING --> BUYING: 回合 PREPARE 开始
    BUYING --> PATROL_OR_PUSH: 回合 LIVE 开始

    PATROL_OR_PUSH --> ENGAGE: 发现敌人
    PATROL_OR_PUSH --> INVESTIGATE: 听到声音/队友报点
    PATROL_OR_PUSH --> PLANT_C4: T持包抵达包点
    PATROL_OR_PUSH --> DEFUSE_C4: CT抵达已安放C4
    PATROL_OR_PUSH --> RETAKE_OR_GUARD: 收到C4安放/掉落广播

    ENGAGE --> RELOAD_COVER: 弹匣空且无副武器/血量危急
    ENGAGE --> PATROL_OR_PUSH: 敌人死亡或丢失记忆
    RELOAD_COVER --> ENGAGE: 换弹完成/被贴脸

    PLANT_C4 --> GUARD_BOMB: 安放完成
    PLANT_C4 --> ENGAGE: 遭到近距离袭击
    DEFUSE_C4 --> ENGAGE: 发现近距离敌人且时间充裕
    GUARD_BOMB --> ENGAGE: 发现拆包或回防CT
    RETAKE_OR_GUARD --> DEFUSE_C4: 清点完成且接近C4
    RETAKE_OR_GUARD --> ENGAGE: 发现敌人

    ENGAGE --> DEAD: 阵亡
    PATROL_OR_PUSH --> DEAD: 阵亡
    DEAD --> BUYING: 新回合 PREPARE
```

### 核心状态说明

- **`BUYING`**：仅在 `PREPARE` 阶段执行一次，根据自身余额、当前已有装备、队伍经济（简单 eco / full-buy 判断）调用 `BotHostBridge#purchaseItem`。
- **`PATROL_OR_PUSH`**：
  - **T 方**：持包者在团队黑板选定主攻包点（A 或 B）并沿安全路线推进；其余 T 分工拉枪线或打默认控图。若 C4 掉落，最近的 T 自动切换为捡包任务。
  - **CT 方**：按包点数量自动均分防守（例如 5 人局 2A + 1 中路 + 2B），抵达目标后优先占据 `.nav` 里的 `hidingSpots` 或架住 `encounterSpots`。
- **`ENGAGE`**：根据距离与武器类型选择交火姿态：
  - 远/中距离步枪：**急停（清零移动）+ 开镜（若支持）+ 短点射/压枪**，利用 TaCZ 的 `InaccuracyType.STAND` / `AIM` 精度优势。
  - 近距离冲锋枪/霰弹枪：允许边横向平移（AD 晃动）边连射。
  - 狙击枪：开火后切副武器或退回掩体拉栓。
- **`PLANT_C4` / `DEFUSE_C4`**：抵达坐标后检查周围安全（或听声判断），执行真实进食/挖掘交互；CT 在剩余时间极短（如 `< 6s`）时强制硬拆不松手。

---

## 4. 团队协同黑板（Team Blackboard）

每支队伍（CT / T）维护一份轻量级回合黑板，每回合清空：

- `targetBombsite`：T 方本回合主攻包点（由队长 Bot 在 `PREPARE` 阶段随机/按权重选定）。
- `siteAssignments`：CT 方各成员分配的防守区域，防止全队扎堆。
- `spottedEnemies`：队友看到敌人时写入共享最后位置（延迟 0.5~1.0s 模拟报点延迟，并可选在队内频道发送简短中文报点，如“发现敌人 - A大”）。
- `bombStatus`：C4 掉落位置、已安放位置、当前是否已有队友正在拆包（防止多个 CT 抢着一起拆而不架枪）。
- `areaDanger[navAreaId]`：各区域动态危险权重。

---

## 5. 瞄准、枪法与难度 Profile

### 5.1 弹簧-阻尼视角控制器（避免机械锁头）

Bot 不直接把 `yRot/xRot` 赋值为精确目标角，而是每 tick 维护角速度 `yawVel`、`pitchVel`：

```text
error   = normalizeAngle(targetAngle + aimNoise - currentAngle)
accel   = error * stiffness - velocity * damping
velocity = clamp(velocity + accel * dt, -maxTurnSpeed, +maxTurnSpeed)
current += velocity * dt
```

- **预瞄机制**：未发现敌人时，准星自动指向路径前方下一 `portal` 的胸/头高度，或在进入 `.nav` 标记的 `encounterSpots` 时提前对准敌方常规露头点。
- **爆头倾向**：根据 `headshotBias` 决定瞄准骨骼高度（头部 `eyeY` vs 躯干 `chestY`），并叠加随距离和移动状态变化的平滑噪声 `aimNoise`。

### 5.2 四档预设难度（`profiles.toml`）

| 参数 | `easy` | `normal` | `hard` | `expert` |
| --- | --- | --- | --- | --- |
| `reaction_time_ms` | 450 | 300 | 200 | 130 |
| `fov_degrees` | 85 | 95 | 105 | 115 |
| `max_turn_speed_deg_per_sec` | 180 | 260 | 360 | 520 |
| `aim_noise_deg` | 4.5 | 2.5 | 1.2 | 0.45 |
| `headshot_bias` | 0.15 | 0.35 | 0.60 | 0.85 |
| `counter_strafe`（急停开火） | false | false | true | true |
| `use_ads`（中远距离开镜） | false | true | true | true |
| `use_utility`（闪光/烟雾/手雷） | false | false | true | true |
| `hearing_enabled` | false | true | true | true |
| `pre_aim_encounters`（遭遇点预瞄） | false | false | true | true |

---

## 6. 经济与自动买枪策略

主插件通过 `BotHostBridge` 提供商店商品列表（含 `id`、`price`、`inventoryType`、`team`、`itemId`、`detailId`）。Bot 不写死具体枪名，而是按配置中的**购买优先级清单**（`buy_priorities`）匹配当前服务器实际配置的商店商品：

1. **防具优先**：余额充足时先买头盔/护甲（或半甲）。
2. **CT 拆弹器**：CT 至少保证队内 2~3 名 Bot 持有拆弹器。
3. **主武器分级**：按 `rifles` → `smgs` → `pistols` 优先级匹配当前余额可负担的最高档商品；若连最低主武器都买不起且余额低于保底线（如 `< 2000`），进入 **Eco 回合**（只买手枪或裸起存钱）。
4. **弹药与道具**：自动补齐主/副武器弹药；`hard` / `expert` 余额充裕时按预算购买烟雾弹、闪光弹、高爆手雷。
