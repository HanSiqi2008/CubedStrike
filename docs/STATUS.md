# Development status

Last updated: 2026-11-02 02:00

Read `SESSION.md` for the detailed handoff, exact checkpoint, unresolved risks
and resume checklist.

## Implemented

- Java 21 / Sponge API 12 plugin entry point and metadata
- Strict TOML configuration loading, validation, defaults and atomic writes
- MultiWorldPlatform world reuse, cache save/restore and protected lifecycle
- Arena setup coordinates, conflict protection, startup restore and failure
  markers
- Lobby, prepare, live, check and final round phases
- Team assignment, score tracking, halftime and overtime
- Economy, loss streaks and buy-time/shop gating
- Team kits, fixed inventory categories, purchases and pickup restrictions
- Marked C4/defuser/shop items and C4 carry/plant/defuse/explosion flow
- Elimination, win/check transitions and seven-state scoreboard
- Arena selection menu, shop menu, `/shout` and documented `cs.*` permissions
- Console authorization through `CommandCause.subject()` and OP fallback

## Verified

- Fresh offline `clean test jar` build succeeded on 2026-11-02（00:50 与 01:47
  两次；后者在权限修复后的沙箱内完成，2/2 测试通过）
- 源码重建产物与 00:50 构建的 61 个 JAR 条目逐条 SHA-256 一致
- SpongeNeo discovers and loads the plugin（1 个竞技场；测试服当前 5 个测试商品）
- Generated `config/cs-sponge/config.toml`
- `/cs` help and `/cs reload main|shop|arena|all` execute（RCON）
- RCON 发送者可执行 `cs.*` 管理命令（权限回退修复后实机验证）
- 控制台/RCON 执行仅玩家命令时返回“该命令只能由玩家执行。”
- Basic test-arena save/cache operation through MultiWorldPlatform
- Startup force-restore of a cached, enabled test arena
- External import conflict rejection without overwriting the external ZIP
- Owned `.failed` residue cleanup and successful restore retry
- No CubedStrike stack trace during these smoke tests
- 按纲要 2.2.3 完成 4 份只读审计（配置/命令/玩法/地图），报告在工程外
  `.recovery-check/audit-*.md`
- 审计第一批修复（`3930c06`）与地图还原安全修复（`3985666`）已提交；
  坏缓存拒绝、正常还原、启动还原均实机验证
- 严格配置校验与命令/导入边界修复（`64f52d3`）：未知字段拒绝、
  `/cs gui` 权限与槽位校验、设置/对局互斥、`world/` 同名 zip 冲突拦截，
  均已实机验证
- 阵亡重生与预留槽位物品保护（`f4b193b`），需真人客户端复验
- 配置重载按文件容错（`2640272`）：坏文件不再使全部竞技场/商店配置失效；
  已知限制：重写时丢失手写注释
- 计分板挂载优化与保存失败日志（`1c109f3`）
- 独立回归审查（8 条）修复（`094b5df`）：计分板重连、商店容错、终局传送、
  掉线移除、FINAL 伤害判定、还原 in-flight、save 清理、主配置回退
- 自动化测试扩展到 6 个（未知字段拒绝、坏配置保留旧定义、非法竞技场名），
  全部通过
- 最后一轮审计修复（`c06fe8b`）：重生落点、keepInventory、非玩家破坏 C4
  的记录清理
- 测试服预置 5 个测试商品并成功加载（启动日志 5 shop entries），验收清单见
  `docs/CLIENT-TEST.md`
- 客户端实测修复 `/cs leave` 的计分板 NPE（Sponge 的 `Scoreboard#clearSlot`
  缺陷），已重新部署，待复测
- 2026-11-02 20:41 客户端确认：商店**单击**购买正常（日志
  `[shop] click ... buy 雪球 x8` + `[shop] buy ... ok`），商店物品丢弃、
  双击问题一并解决
- 2026-11-02 20:51–20:52 客户端实测日志显示阵亡切旁观、下一回合回冒险、
  离场回生存均按预期执行（`Set ... game mode to Spectator/Adventure/Survival`）
- 2026-11-02 23:50 客户端确认：彩色击杀播报（蓝名/灰字/红名）、C4 去名播报、原版死讯关闭均正常
- 2026-11-02 23:20 客户端确认：立即重生（无死亡界面）、阵亡旁观、CT/T 颜色与
  互相隐藏头顶名/Tab、回合间清理箭矢、商店单击与防丢、任务 2–6 全部正常
- 2026-11-02 竞技场世界已启用 `doImmediateRespawn=true`（MUP 持久化，RCON
  实测 test/de_dust2 均为 true）；SpongeNeo 的 `Value.set()` 失效问题改用
  `offer(Keys.GAME_MODE/HEALTH/FOOD_LEVEL)` 修复（提交 `d552d0f`）
- 污染窗口内 10 个文件、44 个 hunk 已逐条核对；修复 1 处 PvP 误禁缺陷
  （`e54966d`，仅代码与编译验证，未经真人复验）
- Git 基线已建立（`aa7eb5b`），此后改动按提交记录可追溯

## Checkpoint limitations

最新源码已部署到测试服并完成多轮控制台/RCON 冒烟（见 `SESSION.md`）；仍缺
客户端参与的功能验证。`output/` 已按当前源码重新生成，不再是旧快照。

The outline's human-play acceptance criterion is not yet satisfied. Still
required:

- Real arena map and complete human match（按 `docs/CLIENT-TEST.md` 执行）
- Shop purchase/pickup with a connected client（测试服已预置 5 个测试商品）
- Actual TACZ/LRTactical item configuration
- LuckPerms-specific permission behavior
- 玩家侧 OP 等级判定（需要真人客户端）

These require a client, usable arena assets and preferably the optional mods
used by the production item configuration.

## 已知环境问题

- 2026-11-02 23:39/23:55 出现 `world\level.dat -> level.dat_old` 重命名失败
  （文件被其它进程占用），发生在“旧服务端未完全退出就启动新实例”的窗口内。
  重启前应先确认旧 java 进程已结束。
- 2026-11-03 00:17 玩家执行 `/stop`，服务端正常保存并退出
  （`All dimensions are saved`），无数据丢失报告。
- 2026-11-03 21:19 LuckPerms H2 库曾以只读打开（`The database is read only`），
  权限改动只落在内存、无法持久化。尝试切 YAML 时发现该 LuckPerms/Sponge
  构建缺少 `org.yaml.snakeyaml.DumperOptions`，不可用；最终备份旧库
  （`luckperms/luckperms-h2-v2.mv.db.bak-20261103`）并让 H2 重建新库，
  已用 `lp ... permission set` 验证可写（库文件增长、无保存错误）。
  旧库中的用户/组数据未迁移。

## 2026-11-04 状态快照

- 服务端：2026-11-04 01:57 由用户确认关闭，`All dimensions are saved`，
  无残留 java 进程；端口 25565 已关闭。
- 交付物：`output/CubedStrike-0.0.1.jar` 与部署 JAR 同为
  `6D2E773AF5D6DD25`；最新提交 `940a75f`。
- 运行环境新增：LuckPerms 5.5.90、TACZ 1.1.8 + MCS2 枪包、LRTactical 0.4.3
  等；TACZ 可用 `tacz reload` 热重载。
- 已由真人客户端确认：加入/离场、商店单击购买与防丢、阵亡旁观、立即重生、
  CT/T 颜色与头顶名/Tab 隐藏、C4 爆炸、单队弃权、拆弹镐、计分板七套布局、
  `/cs gui` 与商店标题、命令反馈屏蔽。
- 仍未完成：一次完整整局验收（`CLIENT-TEST.md` 全项）、TACZ/LRTactical
  正式物品配置、LuckPerms 组/前缀配置。
- 详细过程与启停规范见 `SESSION.md` 的“2026-11-02 晚 ~ 2026-11-04 续记”。

## 2026-11-23 状态

- 离场游戏模式改为读取主世界默认模式（`world.properties().gameMode()`），
  `/cs leave`、断线清理、重连、比赛结束统一使用（提交 `e1c375a`）。
- 用户实测通过后于 2026-11-23 01:04 正常停服，`All dimensions are saved`。
- 部署 JAR / `output/`：`05393C0F24DBBB2E`。

## 2026-12-02 竞技场隔离修复

- 基线标签 `pre-arena-isolation`（`f52edf1`）。
- 提交 `3dda21d`：
  - `playerArenas` 为唯一权威索引；tick 双向核对索引↔名册，自动修正并告警；
  - `releasePlayer` 原子成对移除名册+索引（含离线玩家）；
  - join 同时校验索引与任一名册，不一致先清理；`beginRound`/`refreshC4Appearance`/
    `closeArena` 传送前校验归属，避免被另一竞技场拉走。
- `C4State` 增加 world key；安放/比较/清块/爆炸按世界隔离，音效只对本场玩家。
- 删除对所有世界下发 `sendCommandFeedback` 的全局逻辑，仅 `configureArena`
  对本竞技场世界设置 gamerule。
- 部署 JAR：`1DAB90A0A7C64B54`；服务端 2026-12-02 00:29 启动，
  `2 arena definitions and 19 shop entries`。

## 2026-12-25 `:api` + `:neoforge` 子项目与 `DamageInfoProvider`

- 新增 `flake.nix`（JDK 21 Nix devShell）、`:api` 共享接口子项目与 `:neoforge`（NeoForge `21.1.268` + ModDevGradle `2.0.151`）服务端 Mod 子项目。
- 实现 `PlatformSpecializedRegistry`（数值越小优先级越高，自动切换 active provider 并门控事件转发）及 `DamageInfoProvider` 统一模型：
  - Sponge 默认实现 `SpongeDamageInfoProvider`（`priority = 2000`）；
  - NeoForge 平台实现 `NeoForgeDamageInfoProvider`（`priority = 1000`），通过反射探测与多阶段幂等重试注册，不强依赖宿主类路径。
- 打包边界验证：`CubedStrike-0.0.1.jar` 内置 `org/cubedstrike/api/**`，`CubedStrike-NeoForge-0.0.1.jar` 不重复打包 `:api`。
- 自动化构建与测试通过：`./gradlew :api:test :api:jar :test :jar :neoforge:jar`（`:api` 单元测试与根项目配置测试全绿）；实机 SpongeNeo + NeoForge Bridge 运行与 TaCZ 事件扩展待后续测试服验证。
- 后续扩展（同日）：
  - 补齐 `ItemCreationProvider`、`ArenaCleanupProvider`、`CombatActionGuard`、`ExtraGameActionProvider`（含空实现与主插件回合清理）及三层优先级常量 `IMPL_PRIORITY_BASE / GAMEPLATFORM / GAMECONTENT`，接入规范见 `docs/PLATFORM_INTEGRATION.md`。
  - 实现旁观功能（`[spectator]` 配置、`/cs spectate <arena>` + `cs.spectate`、`/cs leave` 退出旁观、`/cs gui` 进行中竞技场旁观入口）。
  - 实现 `[chat]`（`basic` / `enhanced` 死亡消息）与 `[chat.round_diagnostic]`（`applicable + priority + dramatic` 回合结算引擎）地基并通过单元测试。
