# Sponge implementation notes

## Command authorization

SpongeAPI documents `CommandCause.subject()` as the subject selected for command
permission checks. The root of the cause is not necessarily that subject: for
console and other system invocations, `root()` may be a server object.

服务器控制台（stdin）的主体是 `SystemSubject`；RCON 不是。Sponge 的
`RconConsoleSourceMixin` 让 RCON 控制台源实现 `SubjectBridge`：

- `bridge$getSubjectCollectionIdentifier()` 返回
  `PermissionService.SUBJECTS_SYSTEM`（`RconConsoleSourceMixin.java:65-68`）；
- `bridge$permDefault(String)` 恒为 `Tristate.TRUE`（同文件 `:60-63`）。

也就是说 RCON 属于系统主体集合、权限默认放行，但它并不是
`SystemSubject` 的实现类。旧实现只判断 `instanceof SystemSubject`，于是 RCON
执行 `cs.*` 管理命令时会落到“玩家 OP 等级”分支并被拒绝。

当前策略（`CommandPermissionGate`，提交 `08eaf69`）：

1. `cause.subject()` 是 `SystemSubject` → 放行；
2. 存在外部权限提供者（如 LuckPerms）→ 以 `cause.hasPermission(node)` 为准；
3. 无外部提供者时，非玩家发送者（控制台、RCON、命令方块/函数）按控制台授权；
4. 玩家仍按 `subjectData().parents()` 中的 `op_3`/`op_4` 判定，即 OP 等级 ≥3。

第 3 条把命令方块也算作系统发送者；如果后续认为过宽，需要重新确认收紧方式。

玩家侧参考：`UserSubject.permissionValue` 在数据与父节点都未定义时，按
`getOpLevel() >= SpongePermissionService.getServerOpLevel()` 返回 TRUE
（`UserSubject.java:127-140`），所以不能简单依赖 `hasPermission` 做 OP 回退。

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

