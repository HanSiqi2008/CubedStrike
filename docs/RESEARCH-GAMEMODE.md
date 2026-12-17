# CubedStrike 游戏模式（GameMode）只读研究报告

- 范围：Minecraft 1.21.1 + SpongeNeo 12（SpongeAPI 12.0.4-SNAPSHOT）。
- 只读：未修改 CubedStrike 源码、测试服配置或任何游戏文件；仅读源码/日志/存档，并写本报告。
- 原版依据说明：`net.minecraft.*` 没有可读源码，结论来自对 `Sponge-12.0.4-SNAPSHOT/.gradle/caches/VanillaGradle/v2/jars/net/minecraft/joined_aw-*/1.21.1/*.jar` 的 `javap -p -c`（方法名+字节码偏移），另有一个 jshell/javac 小实验验证 `GameType.byName` 的大小写行为（见 §5）。

---

## 结论摘要（≤15 行）

1. `ServerPlayer#gameMode()` 返回 `Value.Mutable<GameMode>`，但它是**与玩家脱钩的快照值**；`.set()` 只改该临时对象的字段，**不会** `offer` 回玩家 → 无异常、无日志、状态不变。这就是"API set 无效"的根因。
2. SpongeNeo 中玩家 `Keys.GAME_MODE` 的 provider 是 `ServerPlayerData`；只有 `player.offer(Keys.GAME_MODE, x)` 才会走到 `ServerPlayerBridge#bridge$setGameModeNoEvent` → 原版 `ServerPlayer#setGameMode(GameType)`。
3. Sponge 12 **没有**"世界/维度配置强制游戏模式"的机制：`WorldConfig` 是空类，测试服 `worlds/**/*.conf` 只有 `version=4`，`sponge.conf` 也无相关字段。世界默认模式只来自 level.dat/LevelStem 的 `Keys.GAME_MODE`。
4. 重生与传送**不会**重置为世界默认模式：重生把旧玩家的模式复制到新实例（`ServerPlayer#restoreFrom`），跨世界传送用 `ClientboundRespawnPacket(KEEP_ALL_DATA)` 保留模式。唯一覆盖点是新玩家首次进服（无 playerdata）、`force-gamemode=true`（本服为 false）、以及有人执行 `/defaultgamemode`。
5. `GameModes.ADVENTURE.get()` 用法本身正确（注册表 key 必须小写）；推荐写法是 `player.offer(Keys.GAME_MODE, GameModes.ADVENTURE.get())` 并**回读校验**（offer 的返回值恒为 SUCCESS，不能当成功依据）。
6. 命令 `gamemode adventure <player>` 与 API 最终调用**同一个**原版方法，等价；副作用是每次真正改变时多一条原版反馈日志和玩家端提示；`gamemode` 参数**大小写敏感**（`ADVENTURE` 会解析失败）。命令按名字解析目标，对 `doImmediateRespawn=true` 下"死亡后旧 ServerPlayer 实例已失效"的场景反而更稳。
7. 日志/存档证据支持"API set 无效"：18:38:42 死亡后日志无任何 game mode 行；18:42:56 存档 `playerGameType=0`（生存）且无 `previousPlayerGameType`，即服务端权威状态从未改变。命令路径从未被任何已记录会话跑过（含命令的 jar 18:42:49 生成，18:43 重启后无玩家登录）。
8. 同一"断路"还影响 `player.health().set(...)` / `player.foodLevel().set(...)`（`GameManager.java:605,912,913,1151`）：按同一机制同样是空操作，需一并改 `offer`。

---

## 1. `ServerPlayer#gameMode()` 的签名与 `set()` 契约

**签名**：`SpongeAPI/.../api/entity/living/player/server/ServerPlayer.java:323-330`

```java
default Value.Mutable<GameMode> gameMode() {
    return this.requireValue(Keys.GAME_MODE).asMutable();
}
```

返回的是 `Value.Mutable<GameMode>`（不是只读 `Value`），key 定义在 `SpongeAPI/.../api/data/Keys.java:1225`（`Key<Value<GameMode>>`），`PREVIOUS_GAME_MODE` 在 `Keys.java:2721`。

**`set()` 的契约**：`SpongeAPI/.../api/data/value/Value.java:411-419` 写"Sets the underlying value… @return The owning {@link ValueContainer}"。但 API 12 的 `Value` 已经**没有** `ValueContainer` 引用（实现类 `src/main/java/.../data/value/SpongeValue.java:34-43` 只有 `key` + `element` 两个字段），这句 javadoc 是 API 7 时代的残留措辞。

**实际行为（关键证据链，全部在 SpongeNeo）**：

1. `requireValue` 只是 `getValue(key).orElseThrow(...)` 的语法糖 —— `SpongeAPI/.../api/data/value/ValueContainer.java:185-188`。
2. `DataHolder#getValue` → provider 的 `value(holder)`：`src/main/java/org/spongepowered/common/data/holder/SpongeDataHolder.java:98-101`。
3. `GenericMutableDataProviderBase#value`：`src/main/java/org/spongepowered/common/data/provider/GenericMutableDataProviderBase.java:196-201` → `getValueFrom` → `constructValue`。
4. `constructValue` 默认返回**不可变**值：`GenericMutableDataProviderBase.java:153-155`（`Value.genericImmutableOf(key, element)`）；`ServerPlayerData` 注册 `GAME_MODE` 时**没有**传 `constructValue`（对比 `DataProviderRegistrator.java:348-353` 的自定义分支），所以返回 immutable。
5. `.asMutable()` 新建一个**独立**对象：`src/main/java/org/spongepowered/common/data/value/ImmutableSpongeValue.java:48-51`（`new MutableSpongeValue<>(this.key(), this.get())`）、构造见 `ValueConstructorFactory.java:66-68`。
6. `Mutable` 的 `set` 只赋值本地字段：`src/main/java/org/spongepowered/common/data/value/AbstractMutableSpongeValue.java:36-40`（`this.element = value; return this;`）——**没有 holder、没有 offer、没有事件**。

**结论**：`player.gameMode().set(x)` 是纯本地写入，玩家状态不变，也不报错。API 12 里凡是 `DataHolder#xxx()` 返回的 `Value.Mutable`（`ServerPlayer#gameMode`、`Living#health`（`SpongeAPI/.../api/entity/living/Living.java:74-76`）、`Player#foodLevel` 等）都有同一问题；写回必须用 `offer`/`offerAll`。

---

## 2. SpongeNeo 12 的实现：谁提供 Value、`set()` 最终调用什么、有哪些前置条件

### 2.1 Value 由谁提供（不是 mixin，而是 DataProvider）

`src/main/java/org/spongepowered/common/data/provider/entity/ServerPlayerData.java:69-75`：

```java
.asMutable(ServerPlayer.class)                       // net.minecraft.server.level.ServerPlayer
    .create(Keys.GAME_MODE)
        .get(h -> (GameMode) (Object) h.gameMode.getGameModeForPlayer())
        .set((h, v) -> ((ServerPlayerBridge) h).bridge$setGameModeNoEvent((GameType) (Object) v))
```

- `get` 读原版 `ServerPlayerGameMode#getGameModeForPlayer()`，**是实时的**（所以 `gameMode().get()` 可以用于判断/回读）。
- `set` 走 `ServerPlayerBridge`，实现于 mixin `src/mixins/java/.../core/server/level/ServerPlayerMixin.java:922-930`：
  ```java
  public void bridge$setGameModeNoEvent(final GameType gameType) {
      try { this.impl$noGameModeEvent = true; this.shadow$setGameMode(gameType); }
      finally { this.impl$noGameModeEvent = false; }
  }
  ```
- `shadow$setGameMode` 声明在 `ServerPlayerMixin.java:188`（`@Shadow public abstract boolean shadow$setGameMode(GameType)`，返回 boolean 说明原版方法有"未改变"分支）。
- 另有 `src/mixins/java/.../api/minecraft/server/level/ServerPlayerMixin_API.java:304`：`values.add(this.requireValue(Keys.GAME_MODE).asImmutable())`（仅用于 `values()` 汇总，不参与写入）。
- 注册表值：`src/main/java/.../registry/loader/VanillaRegistryLoader.java:169` 用 `GameType.values()` 自动命名；`src/mixins/java/.../api/minecraft/world/level/GameTypeMixin_API.java:35-45` 让原版 enum 直接实现 `GameMode`，因此 `==`/`!=` 比较注册表值等价于比较 enum 常量。

### 2.2 `set()` 最终调用什么原版方法

调用链：`offer` → provider.set → `bridge$setGameModeNoEvent` → `shadow$setGameMode` → 原版 `net.minecraft.server.level.ServerPlayer#setGameMode(GameType)`：

- javap（同名类）：`isSpectator()` 先存旧值 → `ServerPlayerGameMode#changeGameModeForPlayer(gameType)` **返回 false 时直接 `return false`**（即模式未变化，静默）→ 否则发 `ClientboundGameEventPacket(CHANGE_GAME_MODE)` → spectator 时 `removeEntitiesOnShoulder/stopRiding/stopLocationBasedEffects`，否则 `setCamera(this)`/恢复效果 → `onUpdateAbilities()`、`updateEffectVisibility()` → `return true`。
- `ServerPlayerGameMode#changeGameModeForPlayer`（javap）：同模式 `return false`；否则 `setGameModeForPlayer(new, previous)`（记录 previous）、`onUpdateAbilities()`、`PlayerList.broadcastAll(UPDATE_GAME_MODE)`、`level.updateSleepingPlayerList()`，CREATIVE 时 `resetCurrentImpulseContext()`。

### 2.3 事件与前置条件（会导致"静默无效"或"抛异常"的点）

| 前置条件 | 行为 | 证据 |
| --- | --- | --- |
| 模式与当前相同 | 原版返回 `false`，静默（幂等，不算失败） | `changeGameModeForPlayer` javap 偏移 0-9 |
| 其它插件取消 `ChangeDataHolderEvent.ValueChange` | `offer` 返回 fail，**不做修改** | `ServerPlayerMixin.java:895-920` 与 `GenericMutableDataProviderBase.java:252-270` |
| `ShouldFire.CHANGE_DATA_HOLDER_EVENT_VALUE_CHANGE == false` | mixin 层不查事件，直接设置 | `ServerPlayerMixin.java:897` |
| 通过 `bridge$setGameModeNoEvent` | `impl$noGameModeEvent=true`，mixin 不再二次发事件（避免双发） | `ServerPlayerMixin.java:923-930` |
| 服务器线程 | 数据层**没有**线程校验：`allowsAsynchronousAccess` 只有定义（`MutableDataProvider.java:40-43` 等 6 处），全仓库**没有调用点**；但原版路径会发包/改 abilities，必须主线程 | grep 结果；`ServerPlayer#setGameMode` javap |
| 玩家在线/实例有效 | provider 绑定在具体 `net.minecraft.server.level.ServerPlayer` 实例上。重生后旧实例已被移除，对旧实例 offer 不会影响新实例（原版 `setGameMode` 也不检查 removed） | §4；`PlayerList` respawn 流程 |
| 权限 | 数据路径**无**权限检查 | `ServerPlayerData.java:74` |
| 世界配置 | **无**任何世界级校验 | §3 |
| `offer` 的返回值 | 不可靠：注册器 `set(BiConsumer)` 恒返回 true（`DataProviderRegistrator.java:366-376`），`setAndGetResult` 只要没被取消就 SUCCESS（`GenericMutableDataProviderBase.java:126-144`）→ **必须回读 `player.gameMode().get()`** | 同左 |

> 结论：真正会"静默无效"的只有两类 —— (a) `.set()` 这种脱钩值（永远无效，§1）；(b) 模式本来相同，或事件被取消。异常只会在数据层 `set` 抛异常时被吞成 `DataTransactionResult.errorResult` 并写 debug 日志（`GenericMutableDataProviderBase.java:139-142`）。

---

## 3. 是否存在"世界/维度配置强制游戏模式"

**没有。**

- Sponge 配置类：`src/main/java/org/spongepowered/common/config/inheritable/WorldConfig.java:27-29` 是空类（所有字段在 `WorldCategory`，而 `grep -i "gamemode|game-mode|game_type"` 在整个 `src/main/java/org/spongepowered/common/config` **0 命中**）。
- 测试服实际配置：`run-test-server/config/sponge/worlds/multiworldplatform/de_dust2.conf`（全文 1-10 行，仅 `version=4`）、`test.conf`、`testarena.conf`、`worlds/minecraft/*.conf` 均同；`config/sponge/sponge.conf` 中与 game/mode 相关的只有 `mode=NONE`、`online-mode`、`game-profile-lookup-task-interval`（转发/查询配置，不是游戏模式）。
- 世界默认模式只来自 level.dat / LevelStem：
  - `Keys.GAME_MODE` 在 `LevelStem` 上是**只读** provider：`src/main/java/.../data/provider/world/LevelStemData.java:50-54`（`asImmutable(LevelStemBridge.class)`）；
  - 在 `ServerLevelData` 上可写，但写的是"世界默认 game type"：`src/main/java/.../data/provider/world/WorldPropertiesData.java:66-69`（`set(h,v) -> h.setGameType(...)`），不会改在线玩家；
  - 世界创建时进入 `LevelSettings`：`src/main/java/.../world/server/SpongeWorldManager.java:345-359`；
  - 写入主世界 level data：`src/mixins/java/.../core/world/level/storage/PrimaryLevelDataMixin.java:203-225`（`bridge$populateFromLevelStem`）。
- 原版应用点（javap）：
  - `ServerPlayer#calculateGameModeForNewPlayer(GameType)`：先取 `MinecraftServer#getForcedGameType()`，非 null 直接返回它；否则返回传入值（新玩家为 null 时用 `getDefaultGameType()`）。
  - `ServerPlayer#loadGameTypes(CompoundTag)` 调用它；`loadGameTypes` 由 `PlayerList#placeNewPlayer` 调用（javap 中 `placeNewPlayer` 内 `invokevirtual ServerPlayer.loadGameTypes`）。
  - `DedicatedServer#getForcedGameType()`：`forceGameMode ? worldData.getGameType() : null`。
- 本服 `run-test-server/server.properties`：`force-gamemode=false`、`gamemode=survival` → `getForcedGameType()==null`，所以**进服不会强制**；只有"首次进服且无 playerdata"的玩家会拿到主世界 level.dat 的默认模式（本服为 survival）。
- 另一个可覆盖点：`/defaultgamemode <mode>`（原版 `DefaultGameModeCommands` javap：`setDefaultGameType` 后遍历 `PlayerList.getPlayers()` 对每人 `setGameMode`）——会立刻改所有在线玩家，属于管理员显式操作，日志中未出现。

> 因此"竞技场内仍生存"不是世界配置覆盖；即便 `LevelStem`/`WorldProperties` 里写了 game mode，也只影响新玩家/世界默认，不会在传送或重生时重新套用。

---

## 4. 重生/传送是否会重置游戏模式

**不会重置；重生是"复制旧模式"，传送是"保留当前模式"。**

**重生（Sponge 注入点）**：`src/mixins/java/.../core/server/players/PlayerListMixin.java:502-568`
- `502-511`：在 `findRespawnPositionAndUseSpawnBlock` 前打标记（是否床重生）；
- `513-557`：构造并 `post` `RespawnPlayerEvent.Recreate`（可改落点/朝向，`recreatedPlayer()` 此时还没进世界）；
- `559-568`：`@At("RETURN")` 处 post `RespawnPlayerEvent.Post`，`entity()` 是**重生后的新玩家**。
- Sponge 在这三处都**没有**重新应用世界默认模式（全仓库 `setGameMode(` 的调用点只有 `ServerPlayerMixin.java:926` 一处，即数据 provider 的实现）。
- API 语义见 `SpongeAPI/.../api/event/entity/living/player/RespawnPlayerEvent.java`：`SelectWorld`（可 `setDestinationWorld`）、`Recreate`（`recreatedPlayer()`、`isBedSpawn()`、`isDeath()`）、`Post`（重生完成后）。
- 原版 `ServerPlayer#restoreFrom(ServerPlayer, boolean)`（javap 偏移 17-37）：把旧玩家的 `getGameModeForPlayer()`/`getPreviousGameModeForPlayer()` 复制到新实例并 `setGameModeForPlayer` —— 所以重生**继承**死亡前的模式（这也是为什么"死亡时没切成旁观"会被原样带进重生后的实体）。
- 注意：`doImmediateRespawn=true` 时旧 `ServerPlayer` 实例在同 tick 被替换，之后对旧实例的 `offer` 不会影响新实例（见 §2.3）。

**传送**：
- `Player#transferToWorld` 来自 `Entity`：`SpongeAPI/.../api/entity/Entity.java:230-244`（默认用目标世界出生点）→ `src/mixins/java/.../api/minecraft/world/entity/EntityMixin_API.java:180-185`（`setLocation`）→ `src/mixins/java/.../core/world/entity/EntityMixin.java:226-275`（发 `ChangeEntityWorldEvent.Pre/Reposition`，失败返回 false）。
- 玩家分支被覆写：`src/mixins/java/.../core/server/level/ServerPlayerMixin.java:236-259`（同世界 `connection.teleport`；跨世界 `bridge$changeDimension`）。
- 跨世界实现：`ServerPlayerMixin.java:451-526`，使用 `ClientboundRespawnPacket(createCommonSpawnInfo, KEEP_ALL_DATA)`，`createCommonSpawnInfo` 里带的正是当前 `gameMode`（javap 偏移 23/30 读 `getGameModeForPlayer`）→ 模式随包保留、不重置。
- MultiWorldPlatform：`MultiWorldPlatform/src/main/java/org/multiworldplatform/world/WorldService.java:366-385`（`teleport` → `player.transferToWorld`，false 时抛 `IllegalStateException("Could not teleport ...")`）；整个 MultiWorldPlatform 仓库 `grep -i gameMode|GAME_MODE|GameModes` **0 命中**，不做任何模式处理。

---

## 5. `GameModes.ADVENTURE.get()` 的用法与推荐写法

- `GameModes.ADVENTURE` 是 `DefaultedRegistryReference<GameMode>`（`SpongeAPI/.../api/entity/living/player/gamemode/GameModes.java:47`），注册表类型 `RegistryTypes.GAME_MODE`（`SpongeAPI/.../api/registry/RegistryTypes.java:378`），`GameModes.registry()` 见 `GameModes.java:62-68`。
- `get()` 语义：`DefaultedRegistryReference.java:39-55` —— "defaulted" 指的是**默认 RegistryHolder**，值缺失时**抛 `ValueNotFoundException`**（不是静默回退到 survival）。所以 `GameModes.ADVENTURE.get()` 正常且安全。
- 大小写：注册表 key 与命令参数都**区分大小写**。实测（用 joined jar + 全量 libraries 编译运行一个探针）：`GameType.byName("adventure")=ADVENTURE`、`byName("ADVENTURE")=null`、`byName("Adventure")=null`、`byName("1")=null`、`byId(2)=ADVENTURE`。因此"与大小写无关"的说法**不成立于** `gamemode` 命令（插件传的是小写字面量，正确）。
- `GameModes.ADVENTURE` 本身是 `Supplier<GameMode>`。注意**不能**写 `player.offer(Keys.GAME_MODE, GameModes.ADVENTURE)` —— 带值 Supplier 的重载要求 key **也是** Supplier（`SpongeAPI/.../api/data/DataHolder.java:133-135`），所以那样写无法编译；写成 `player.offer(() -> Keys.GAME_MODE, GameModes.ADVENTURE)` 虽然能编译，但没有意义（多一层无谓间接），直接 `GameModes.ADVENTURE.get()` 更清楚。
- **推荐**：
  ```java
  player.offer(Keys.GAME_MODE, GameModes.ADVENTURE.get());   // 或 SPECTATOR.get()
  ```
  并回读 `player.gameMode().get()` 校验（`get` 是实时的，见 §2.1）。注意 `offer` 会触发一次可取消的 `ChangeDataHolderEvent.ValueChange`（`GenericMutableDataProviderBase.java:252-270`），而 `.set()` 不会触发任何事件。

---

## 6. 命令 `gamemode adventure <player>` 是否等价可靠

**等价**：原版 `GameModeCommand#setMode`（javap）对每个目标调用 `ServerPlayer#setGameMode(mode)`，与 `offer` 路径最终到达的是**同一个方法**。区别只在：命令路径会额外触发 `ChangeDataHolderEvent`（mixin 的 `@ModifyVariable` 因 `impl$noGameModeEvent=false` 而生效，`ServerPlayerMixin.java:895-920`），并产生原版反馈。

**CubedStrike 的调用方式**：
- `CubedStrike/src/main/java/org/cubedstrike/game/GameManager.java:761-763`：`this.runConsoleCommand("gamemode " + mode + " " + player.name());`
- `GameManager.java:1171-1179`：`Sponge.server().commandManager().process(Sponge.systemSubject(), Sponge.systemSubject(), command);`，异常仅 WARN。
- `SpongeCommandManager.java:326-336`：`process` 只是压 cause frame 后**同步** `dispatcher.execute`，**不切线程**——必须在主线程调用。当前调用点都在主线程：`GameManager.java:1431-1436`（`onServer` 用 scheduler 提交）与 `tick()`（`CubedStrikePlugin.java:88-95` 每 20 tick 调度）。
- 权限：`SpongeCommandCauseFactory.java:55-96` 在 cause 中没有 `CommandSource` 时用 `systemSubject()`，并构造 **permissionLevel=4** 的 `CommandSourceStack`（第 91 行）；`CommandSourceStackMixin.java:198-207` 在存在 permission node 时改走 `CommandCause.hasPermission(...)`。因此原版 `/gamemode`（`GameModeCommand.PERMISSION_LEVEL`，javap 中 `hasPermission(2)`）对 `Sponge.systemSubject()` 放行；这也意味着**无论谁触发（控制台/RCON/玩家命令），插件内部这条命令都以控制台身份执行**（`docs/SPONGE_NOTES.md` 已记录 console 与 RCON 主体不同）。

**副作用与坑**：
1. 日志/客户端提示：只有真正改变时 `logGamemodeChange` 才 `sendSuccess`（javap：`commands.gamemode.success.other/self`，以及给玩家的 `gameMode.changed`），模式已正确时 `setGameMode` 返回 false → **不写日志**，不会每秒刷屏（`enforceGameModes` 的 `gameMode().get() != ...` 守卫也保证只在需要时调用）。
2. 目标必须在线：`EntityArgument.getPlayers` 找不到人时抛 `CommandException`（`commands.player.notFound`），会被 `runConsoleCommand` 捕获并打 WARN —— 这条路径**不是静默失败**。
3. 参数大小写敏感（§5），`"ADVENTURE"` 会 `argument.gamemode.invalid`。
4. `gameMode.changed` 会在玩家聊天栏显示一条系统消息（本地化），有轻微观感噪声。
5. 命令会经过 Sponge 的 `ExecuteCommandEvent`（可被其它插件取消）和命令别名/注册解析；若命令名被其它插件占用会打到错误目标（本服未装冲突插件）。
6. 旁观可被命令正常设置（原版无限制）；死亡时 `onServer` 延迟一 tick 执行，若 `doImmediateRespawn=true` 旧实体已失效 —— 命令按名字重新解析目标，**这一点比直接对 `victim` 实例 `offer` 更稳**。

---

## 7. 日志/存档中的直接证据

**会话与日志**（`run-test-server/logs/`）：

- `2026-11-02-7.log.gz`（18:31:02–18:43:11，含真实对局）：
  - `18:34:33` 两名玩家登录（PlayerA / Test）；
  - `18:36:13` `[PlayerA: Gamerule doImmediateRespawn is now set to: true]`（**原版命令反馈确实会进日志**）；
  - `18:37:34` 起大量 `Replaced a slot on <player> with [Clock]` 等（插件发装备触发的原版 `/item replace` 反馈，同样证明命令反馈会落日志）；
  - `18:38:42` `PlayerA was slain by Test`（死亡，插件应在此切旁观）；
  - 之后到 `18:42:56` 停机：**没有任何** `Set <player>'s game mode to ...` / `game mode` 行。
- 全量扫描 `logs/2026-*.log.gz`（10-10 起）与 `latest.log`：`(?i)game ?mode|Could not run` **0 命中** —— 历史上从未执行过 `/gamemode`（包括手动 RCON）。
- 对照证据：`18:17:41 [MinecraftServer/INFO]: Displaying particle minecraft:explosion` 是插件 `runConsoleCommand("execute in ... run particle ...")` 的反馈（`GameManager.java:1163-1168`），说明**该通道能执行并会打日志**。

**存档证据（服务端权威状态）**：`run-test-server/world/playerdata/*.dat`（18:42:56 停机保存，NBT 解析结果）：

| 文件 | playerGameType | previousPlayerGameType | Dimension |
| --- | --- | --- | --- |
| `27cb0697-...-964e68e6b565.dat` | **0（survival）** | 缺失 | minecraft:overworld |
| `444cf323-...-612345bfec67.dat` | **0（survival）** | 缺失 | minecraft:overworld |

`storeGameTypes`（`ServerPlayer` javap）只在 `previous != null` 时写 `previousPlayerGameType`；缺失 = 该会话内**从未切换过模式**。这直接反驳"API set 生效了但客户端没刷新"，也反驳"被重生/传送重置"（根本没有发生过切换）。

**边界（诚实说明）**：这两份存档属于 18:31 启动的会话，其运行的 jar 是命令版提交（`19d3989`，18:44:08）之前构建的（现存 jar 时间 18:42:49，且其中已含 `"gamemode "` 字符串常量 —— 说明 18:42:49 那次构建才切到命令版；18:43 重启后直到现在没有玩家登录）。也就是说：**日志能证明"服务器端游戏模式从未改变"，但当时那版构建是 `.set()` 版本这一点由 git/构建时间间接确定，而非日志直读**。命令版尚未被任何会话验证。

---

## 建议的正确实现方式（API 优先，命令兜底）

```java
// 统一入口：按 UUID 在“执行时”重新解析玩家，避免持有重生前/已移除的实例
private void applyGameMode(final UUID playerId, final GameMode mode) {
    Sponge.server().player(playerId).filter(ServerPlayer::isOnline).ifPresent(player -> {
        player.offer(Keys.GAME_MODE, mode);              // 真正写回的路径
        if (player.gameMode().get() != mode) {           // get() 实时，可作校验
            this.plugin.logger().warn("Game mode {} not applied to {} (now {})",
                    mode, player.name(), player.gameMode().get());
            this.runConsoleCommand("gamemode " + modeName(mode) + " " + player.name()); // 兜底
        }
    });
}
```

要点：
1. **一律不要**用 `xxx().set(...)` 写数据（`gameMode`、`health`、`foodLevel`、`maxHealth`…）；用 `offer(Keys.X, value)` / `offerAll`。`GameManager.java:605, 912, 913, 1151` 的 `health().set`/`foodLevel().set` 目前同样是空操作，应一并改为 `offer(Keys.HEALTH, ...)`、`offer(Keys.FOOD_LEVEL, ...)`。
2. 死亡处理（`GameManager.java:478`）不要依赖捕获的 `victim` 实例：`doImmediateRespawn=true` 下它下一 tick 就失效；改按 UUID 取当前玩家（`finishRespawn` 用 `event.entity()` 是对的，`PlayerListMixin.java:559-568` 保证 Post 的 `entity()` 是新玩家）。
3. `offer` 的返回值不可信（恒 SUCCESS，`DataProviderRegistrator.java:366-376`），必须回读 `gameMode().get()`。
4. 每次写模式都要在主线程（`tick()` 或 `onServer` 的调度任务里），因为原版 `setGameMode` 会发包/改 abilities。
5. 命令只用于兜底/排障：`gamemode` 参数小写、目标必须在线、每次真实改变会在控制台留一行并且玩家会收到一条系统消息。

---

## 尚需实测验证的点

1. **命令版是否真的生效**：当前 `run-test-server/mods/plugins/CubedStrike-0.0.1.jar`（18:42:49）已含命令路径，但自 18:43 重启后没有玩家登录。进服 → `/cs join de_dust2` → 期望日志出现 `Set <player>'s game mode to Adventure Mode`，并在 `save-all` 后读到 `playerGameType=2`。
2. **`offer` 版对照实验**：把入口换成 `offer(Keys.GAME_MODE, ...)`，预期模式变化但**没有** game mode 日志（用来确认 §1 结论，并作为长期方案）。
3. **死亡→旁观**：分别在 `doImmediateRespawn=true/false` 下验证"立即旁观、点重生后仍在竞技场旁观、`playerGameType=3`"，并确认旧实例失效场景不会吞掉设置。
4. **重生后 Post 阶段设置是否被后续 `restoreFrom`/传送覆盖**：在 `RespawnPlayerEvent.Post` 设置后加一条回读日志，确认 1 tick 后仍是目标模式。
5. **跨世界传送**（de_dust2 ↔ test）后模式保持；顺带确认 `transferToWorld` 的 false 分支不会掩盖问题（`WorldService.java:366-385` 会抛 "Could not teleport"）。
6. **重登/重启**后模式不被覆盖：本服 `force-gamemode=false`，预期保持；若把 `force-gamemode=true` 打开，预期每次进服被强制为 `gamemode=survival`（用于确认 §3 的结论边界）。
7. **命令失败可见性**：对离线玩家执行一次内部命令，确认得到 WARN 日志而不是静默。
