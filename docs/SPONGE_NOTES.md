# Sponge implementation notes

## 命令别名与 WorldEdit 冲突

CubedStrike 注册 `/cs`（别名 `/cubedstrike`）。安装 WorldEdit（Sponge 平台）后，
WorldEdit 也占用了 `cs` 这个命令名（对应它的 `//cs`）。两个插件的别名冲突时，
Sponge 按加载/注册顺序选择，结果可能把 `/cs` 路由到 WorldEdit 的原始命令；在
RCON 上执行就会报
`UnsupportedOperationException: Cannot wrap class net.minecraft.server.rcon.thread.RconClient`
（WorldEdit 无法包装 RCON 的 cause），日志标为
`Could not execute command 'cs ...' from plugin 'worldedit'`。

实测：同一时刻 `/cubedstrike reload main` 正常，而 `/cs reload main` 被
WorldEdit 截获。管理命令请优先使用 `/cubedstrike`；玩家侧 `/cs` 是否被截获
取决于加载顺序，若失效改用 `/cubedstrike`。

## Command authorization

SpongeAPI documents `CommandCause.subject()` as the subject selected for command
permission checks. The root of the cause is not necessarily that subject: for
console and other system invocations, `root()` may be a server object.

服务器控制台（stdin）的主体是 `SystemSubject`；RCON 不是。源码核对
（Sponge-12.0.4-SNAPSHOT，只读）结论如下：

- RCON 命令的主体是原版 `RconConsoleSource` 实例，Sponge 用 mixin 给它附加
  `SubjectBridge`，主体引用为 `("system", "Recon")`
  （`RconConsoleSourceMixin_API.java:46,56-59`；注意官方代码里 "Recon" 的拼写）。
  全仓库没有任何代码把 RCON 包装成 `SystemSubject`。
- `RconConsoleSourceMixin` 自己的 `bridge$permDefault` 返回 `TRUE`
  （`src/mixins/.../core/server/rcon/RconConsoleSourceMixin.java:60-63`），但该
  方法被优先级更高的 `SubjectMixin`（`priority = 1001`）覆盖为 `FALSE`
  （`src/mixins/.../core/service/permission/SubjectMixin.java:48,78-81`）；
  优先级 1000 的先合并、1001 的后合并并替换，所以运行时生效的是 `FALSE`。
- RCON 主体属于系统主体集合，但集合数据里没有 `cs.reload` 这类节点，解析为
  UNDEFINED 后回落到 `permDefault`，即 false。因此**不能**用
  `cause.hasPermission(node)` 判断 RCON 是否被授权。
- 服务器控制台 stdin 走 `SpongeGame.systemSubject()`
  （`SpongeGame.java:101-107`），是真正的 `ServerConsoleSystemSubject`
  （`ServerConsoleSystemSubject.java:46-51`，identifier "console"），默认值为
  TRUE。两者行为不同，这一点旧文档没有区分。

旧实现只判断 `instanceof SystemSubject`，于是 RCON 执行 `cs.*` 管理命令时会
落到“玩家 OP 等级”分支并被拒绝（实机复现见 `SESSION.md`）。

当前策略（`CommandPermissionGate`，提交 `af6d772`）：

1. `cause.subject()` 是 `SystemSubject` → 放行；
2. 存在外部权限提供者（如 LuckPerms）→ 以 `cause.hasPermission(node)` 为准；
3. 无外部提供者时，非玩家发送者（控制台、RCON、命令方块/函数）按控制台授权；
4. 玩家仍按 `subjectData().parents()` 中的 `op_3`/`op_4` 判定，即 OP 等级 ≥3。

第 3 条把命令方块也算作系统发送者；如果后续认为过宽，需要重新确认收紧方式。

玩家侧参考：`UserSubject.permissionValue` 在数据与父节点都未定义时，按
`getOpLevel() >= SpongePermissionService.getServerOpLevel()` 返回 TRUE
（`UserSubject.java:127-140`），所以不能简单依赖 `hasPermission` 做 OP 回退。

## 事件监听器注册

Sponge 只会自动注册插件主类实例上的 `@Listener` 方法。像
`GameEventListener` 这种独立监听器类，必须在插件构造时显式调用
`Sponge.eventManager().registerListeners(plugin, listener)`，否则其中的
`@Listener` 方法不会收到任何事件。CubedStrike 曾因漏掉这一步导致伤害、死亡、
物品交互、拾取、方块、重生、聊天、断线等逻辑全部失效（2026-11-02 客户端实测）。

## 计分板

不要用 `Scoreboard#clearSlot(DisplaySlot)` 清理侧栏：SpongeNeo 12 的实现会走到
`ServerScoreboard.updateDisplaySlot(null)`，并在 `Objective.name()` 上抛 NPE
（2026-11-02 实测：`/cs leave` 在等待大厅触发 `Cannot invoke Objective.name()
because "objective" is null`）。清理插件自有的 per-player 记分板时，先把玩家
切回原记分板，再对已摘下的板调用 `removeObjective(objective)` 即可。

## World state

MultiWorldPlatform's `WorldInfo.loaded` distinguishes an existing but unloaded
world from a loaded one. Calling `loadWorld` for an already loaded world raises
`IllegalStateException`. Arena setup checks this flag and only loads when
needed.

`listWorlds()` is asynchronous. World mutation and teleport setup are serialized
through `ArenaMapService`, with server-thread task scheduling at the Sponge
boundary.

## Items

Configured item component syntax is delegated to the server `item` command,
allowing Minecraft/Sponge component strings to be parsed by the running server.
Plugin-owned shop, C4 and defuser markers use persistent custom data and are
not placed in the custom inventory model slot.

## Dependencies

Night Config is compile/test-only in this project because SpongeNeo supplies it
at runtime. Packaging it into the plugin caused modular class-resolution
conflicts in the test server.

## Data values: set() vs offer()

SpongeNeo 12 的 `DataHolder#gameMode()/health()/foodLevel()` 返回的
`Value.Mutable` 是与 holder 脱钩的快照：`.set(x)` 只改本地对象，不会写回玩家，
也不报错。写回必须用 `holder.offer(Keys.X, value)`，并回读校验（`offer` 的
返回值总是 SUCCESS）。完整源码证据见 `docs/RESEARCH-GAMEMODE.md`。
`/gamemode` 命令与 offer 最终走同一个原版方法，可作回退。

## Custom inventory titles

`ViewableInventory.Custom` 的 `getDisplayName()` 固定返回
`"ViewableCustomInventory"`，因此给清单 `offer(Keys.DISPLAY_NAME, ...)` 不会
改变玩家看到的窗口标题。标题必须通过
`player.openInventory(inventory, Component)` 传入（`ServerPlayer.java:118`）。

## Custom inventory click routing

`ViewableInventory` 的 `UNIQUE_ID` 不保证可读，不能用它做会话键。可靠做法：

- 会话按菜单清单实例保存（`IdentityHashMap<Inventory, Session>`）；
- 点击时用 `ClickContainerEvent#container().viewed()` 反查菜单实例；
- `Keys.SLOT_INDEX` 在 9x6 菜单为 0–53、玩家背包为 54–89，可据此区分；
- 命中后先 `event.setCancelled(true)`，否则展示物会被拿进背包；
- 点击事件处理期间不能 `player.closeInventory()`（原版会抛
  `This player is currently modifying an open container`），需延后 1 tick。

## Connection lifecycle

`ServerSideConnectionEvent.Disconnect` 由 netty 线程异步发出，且可能在玩家
已离开在线列表后才到，甚至漏发。稳定做法：

- 同时监听 `ServerSideConnectionEvent.Leave`（服务器线程、实体有效）、
  `Disconnect`（兜底）、`Login`/`Join`（重连重置）；
- 处理统一调度回主线程并按 UUID 重新解析玩家；
- 每 tick 核对名单中已离线的玩家，按断线处理，避免“幽灵玩家”让对局继续。

## Per-arena gamerules

`MultiWorldPlatform#setGameRule` 会持久化到 `config/multiworldplatform/worlds/<name>.conf`
并对已加载世界生效；新世界需在创建/加载后重设。CubedStrike 在
`configureArena` 里设置 `keepInventory=false`、`doImmediateRespawn=true`、
`showDeathMessages=false` 等。

旧地图 ZIP 的 `multiworldplatform-world.conf` 可能携带 `send_command_feedback=false`。
每次导入并加载竞技场、进入设置模式时，ArenaMapService 等待 MWP 将目标竞技场的
`sendCommandFeedback` 设为 true 后再继续。不会修改主世界或直接改写缓存 ZIP。

