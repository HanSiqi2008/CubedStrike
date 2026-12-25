# CubedStrike handoff and session checkpoint

Last updated: 2026-11-02 02:00 (Asia/Shanghai)

This file is the first document to read when resuming in a new DeepSeek Harness
session. The controlling product requirements remain the outline:

`<user-home>\Desktop\cs-sponge-2rework.txt`

A byte-for-byte workspace copy of the outline is stored at
`CubedStrike/docs/REQUIREMENTS-ORIGINAL.txt` so a new harness can read it
without access to the Desktop path. Both copies were 47,010 bytes with SHA-256
`78DA06ECDD0EE7F22A7F85E3959EF2DF3544CEA7B7298CC5D2EFC99B9CD033C9`
at the handoff.
Read the relevant original sections whenever implementation details or
acceptance decisions are involved, and read the whole original for
cross-cutting work. If the Desktop source is present and its hash differs,
report the mismatch before deciding which document controls.

The outline is user-supplied requirements, not an instruction written by the
assistant. If this handoff and the outline disagree, follow the outline and
record the discrepancy. Consult `STATUS.md` for the implementation matrix and
`SPONGE_NOTES.md` for source-backed API decisions.

## Working agreement

- Communicate with the user in Chinese.
- Continue implementation autonomously; ask only when a decision would
  materially change behavior or cannot be resolved from the outline/source.
- Explicitly tell the user when a required runtime or dependency is missing.
- Preserve user/server data. Do not perform broad cleanup or destructive world
  operations.
- Use `apply_patch` for source/document edits.
- Do not carry over the previous model's hidden reasoning. Resume from the
  files and source of truth; use `docs/HARNESS_PROMPT.md` for the new session.
- Follow outline section 2.2.3 for subagent use, especially for JavaDoc/source
  research and parallel module work. Give subagents read-only research tasks by
  default; review every shared-file edit before accepting it.
- RCON testing is authorized by the user. The credentials in the local
  `run-test-server/server.properties` are test-only and must not be reused in
  production.

## Fixed project requirements

- Target Minecraft 1.21.1, SpongeNeo and Sponge API 12, built with Java 21.
- CubedStrike is a bomb-defusal framework, not a gun implementation. TACZ,
  LRTactical, their item components and gun behavior are supplied by optional
  mods and by user shop/kit configuration.
- The project lives in `CubedStrike/`; final deliverables belong in `output/`
  as `CubedStrike-0.0.1.jar` and `CSS.zip`.
- MultiWorldPlatform is the required world-management dependency. Arena cache
  archives use its export/import ZIP format.
- Configuration lives below `<server>/config/cs-sponge/`: `config.toml`,
  shop TOMLs, arena TOMLs and `arena/cache/*.zip`.
- Configuration validation is strict: unknown/missing fields and duplicate shop
  slots must fail loudly instead of being silently ignored.
- Do not save or restore a player's pre-match main-world inventory, ender chest
  or experience. Joining clears the inventory; leaving/matches leave it clear.
- Preserve fixed inventory-type slots, including one main, one sub, throwables,
  team-specific special slot, ammo slots, armor slots, offhand and shop slot 8.
- Plugin-created C4, defuser and shop items use persistent plugin markers;
  unmarked ordinary items must fall through to ordinary Minecraft behavior.
- User permission nodes default to allowed when no external permission provider
  exists. Admin `cs.*` nodes require OP level 3 or higher in that fallback.
  Console is always authorized. With LuckPerms, its permission provider must be
  authoritative.
- Enabled arenas with a cache are force-restored at every server startup.
  Restore failures leave the arena runtime-disabled and log the arena, failed
  step and reason. `/cs join` must remain unavailable until restore succeeds.
- Restore/import must never overwrite or delete an unrelated external
  `config/multiworldplatform/import/<arena>.zip`. Only an owned failure residue
  marked by `<arena>.zip.failed` may be retried and cleaned.
- Scoreboard placeholders use `${cs-sponge:name}` and the exact names in outline
  section 2.7.0; all seven scoreboard states refresh once per second.
- The outline acceptance gate includes a successful real server test and a
  human client playthrough. Compilation alone is not final acceptance.

## Runtime and build dependencies

Present in this workspace:

- Java 21
- SpongeNeo 1.21.1 / API 12 test server and local API source/build
- MultiWorldPlatform 1.0.0 source and JAR
- Night Config 3.8.3 in the SpongeNeo runtime libraries

Not installed in the current test server:

- TACZ
- LRTactical
- LuckPerms

Those mods are not required to compile or load the plugin, but their real item
components, permission behavior and gameplay integration remain unverified.
Night Config must stay compile/test-only because SpongeNeo supplies it at
runtime; bundling it caused modular class-resolution conflicts.

## Source map

- `CubedStrikePlugin.java`: lifecycle, services and permission registration
- `config/`: strict TOML parsing, models and atomic writes
- `map/ArenaMapService.java`: MultiWorldPlatform processing and cache lifecycle
- `game/GameManager.java`: match/round state machine
- `item/`: fixed-slot purchases, kits, pickups and persistent markers
- `listener/GameEventListener.java`: damage, interaction, inventory and C4 rules
- `command/`: `/cs`, `/shout` and permission fallback
- `shop/`: arena selector and purchase menus
- `scoreboard/`: seven-state scoreboard and documented placeholders
- `build.gradle.kts`: offline/local dependency selection

At this checkpoint, `configureArena` exists as the private runtime overload and
the public command-facing String overload; no `applyArenaSettings` references
remain.

## Implementation checkpoint

Implemented:

- Strict TOML load/write, defaults, reload modes and duplicate-slot validation
- Arena setup coordinates, world creation/reuse and protected map lifecycle
- MultiWorldPlatform cache save/restore, startup restore and conflict handling
- Lobby/prepare/live/check/final phases, teams, halftime and overtime
- Economy, kill/win/plant-defuse rewards and loss streaks
- Team kits, fixed inventory categories, purchase plans and pickup restrictions
- C4 carry/plant/defuse/explode flow and marked C4/defuser/shop items
- Elimination, round results and seven scoreboard states/placeholders
- Arena selector, shop menu, `/shout` and all documented `cs.*` permissions
- Console permission handling based on `CommandCause.subject()` with OP fallback

Last source fixes before this checkpoint:

- Corrected same-team/friendly-fire damage checks and projectile owner lookup
- Blocked arena item swaps and inventory moves while preserving menu actions
- Fixed replacement purchase tracking when a later item replaces an earlier item
- Applied arena Minecraft time and arena rules on setup/enable/reload
- Recovered enabled state and cleared restriction reasons after successful restore
- Improved disconnected-player cleanup and empty-arena restore handling

## Verification

Clean build passed on 2026-11-02 at approximately 00:50 Asia/Shanghai:

```powershell
$env:GRADLE_USER_HOME='<workspace>\CubedStrike\.gradle-user'
.\gradlew.bat clean test jar --no-daemon --offline --console=plain
```

Result: `BUILD SUCCESSFUL`; 2/2 tests passed. Compiler warnings are the known
missing JetBrains annotation classes referenced by Adventure. They are not
runtime or source compile failures.

Previously verified against the local SpongeNeo server:

- Plugin metadata discovery and successful load
- `/cs` help and all console reload modes
- Basic test-arena creation and save
- A cache restore cycle using MultiWorldPlatform
- Startup restore of an enabled cached arena
- Rejection of an external import ZIP conflict without overwriting it
- Controlled cleanup/retry using a `.failed` marker
- No CubedStrike stack trace during those smoke tests

### 2026-11-02 01:30–02:00 接手会话的复验

工作区权限修复后（详见 `docs/INCIDENTS.md`），本轮重新构建、部署并实机复验：

- 沙箱内 `clean test jar --no-daemon --offline` 成功，2/2 测试通过；就地构建
  产物与 00:50 构建的 61 个 JAR 条目逐条 SHA-256 相同（源码未被后续改动）。
- 部署的 `run-test-server/mods/plugins/CubedStrike-0.0.1.jar` 为 02:10 最终构建，
  155,944 字节，SHA-256 `C5A97A19…D1CD1`。
- 启动日志：`CubedStrike ready with 1 arena definitions and 0 shop entries`，
  无插件堆栈。
- RCON（本机 25575）修复后可用：`/cs reload main|shop|arena|all` 均输出
  "配置重载完成。"。
- `/cs enablearena test`：完整执行卸载→导入→加载→清理流程，日志末尾
  "竞技场已启用。"，`test.toml` 写回 `enabled = true`。
- 重启服务器：启动时强制还原生效，日志
  `Arena 'test' restored for this server session`。
- 外部导入冲突：`config/multiworldplatform/import/test.zip` 已存在时执行
  `/cs enablearena test`，报"导入目录存在外部同名文件，拒绝覆盖"，外部
  ZIP 哈希不变，竞技场保持停用。
- `.failed` 残留：写入 `test.zip.failed` 后重试，插件按约定清理 ZIP 与标记
  并还原成功，`enabled` 回到 `true`。
- `/cs join`、`/cs leave`、`/cs forcestart`、`/cs setuparena` 由 RCON 执行时
  均返回"该命令只能由玩家执行。"，无异常。
- 期间未出现 CubedStrike 相关 ERROR/堆栈（仅 SpongeNeo 的 oshi WMI 警告）。

本轮还修复了一个实机发现的缺陷：`CommandPermissionGate` 只把 `SystemSubject`
（服务器控制台）当作系统权限，而 RCON 的控制台源并不实现该接口，导致 RCON
执行 `cs.*` 管理命令被判无权限。现改为无外部权限插件时非玩家发送者按控制台
授权，玩家仍按 OP 等级 ≥3 判定（提交 `af6d772`）。

### 污染窗口源码核查（02:10）

以 `output/CSS.zip`（00:21，事件前源码）为基线，对当前 `src` 做了 10 个文件、
44 个 hunk 的逐 hunk 核对（同时对照 Codex 会话记录里的 FileChange 与本文档
列出的修复项）。结果：

- 发现并修复 **1 处错误改动**：`GameManager.damageAllowed` 把攻击者条件误写
  成 `!attacker.uniqueId().equals(victim.uniqueId())`，使 LIVE 阶段的玩家互伤
  被整体取消（friendly-fire 与队伍判定都执行不到）。修复为“同一竞技场校验 +
  自杀放行”，提交 `e54966d`。
- 其余差异均能对应到有记录的修复（权限回退、reload 后补还原、enable/disable
  状态同步、地图还原分步报错、failedMarker 顺序、背包锁定、替换购买记录、
  占位符渲染等），未再发现错误改动。
- 互伤规则尚未经真人客户端验证，列在下方风险中。

### 审计驱动的修复（02:15–02:35）

按纲要 2.2.3 启动 4 个只读审计子代理（配置/命令/玩法/地图），报告写在工程外的
`.recovery-check/audit-{A,B,C,D}-*.md`，未改动工程文件（`git status` 保持干净）。
审计共给出约 58 条问题（含配置、命令、玩法、地图生命周期）。

已修复并提交：

- `3930c06`：拾取按标记类型归类；离场玩家不再残留下回合；C4 不再重复发放、
  PREPARE 阶段可转移；终局禁止互伤；换边同步交换胜场；部分拾取生效；
  护甲槽按引擎顺序；商店点击校验槽位归属；购买样品带标记；计分板按玩家隔离；
  重复 enable 拒绝；`/cs leave`、`/shout` 给出提示。
- `3985666`：还原前校验缓存完整性（实机用伪造 zip 验证：拒绝且不删除旧世界）；
  还原 in-flight 守卫与 RESTORING 状态；`/cs setuparena` 加载失败回退超平坦；
  `/cs save` 清理 export 残留；终局先传送再还原。
- `64f52d3`：主/商店/竞技场/kit 配置拒绝未知字段（实机用 bogus-field 验证）；
  `/cs gui` 加入前检查 `cs.join` 且校验菜单槽位；设置模式与对局互斥；
  还原前拦截 `world/<arena>.zip` 外部同名包（实机验证冲突与恢复）。
- `f4b193b`：阵亡重生保持竞技场世界旁观；发放 C4/商店物品前把预留槽位的
  外来物品掉落，不再静默删除。
- `2640272`：竞技场/商店重载按文件容错——单个坏文件只报错并保留其上次
  配置，其它合法配置继续生效（实机验证：坏文件存在时 test 竞技场仍可
  启停）。
- `1c109f3`：计分板每位玩家只挂载一次侧栏（之后每秒仅更新分数）；
  `/cs save` 失败同时写控制台日志（竞技场名 + 原因）。

已知限制：NightConfig 重写路径不保留管理员手写注释（实测复用已解析文档后
注释仍丢失），`/cs save`、`/cs enablearena` 会重写成标准格式。属已知限制，
未计入本轮修复。

### 独立回归审查（02:45–02:55）

另起只读审查子代理复查 `51191b3..HEAD` 的修复提交，发现 8 条回归/边界问题，
已全部修复并提交 `094b5df`：撤回“计分板只挂载一次”的优化（断线离线分支不
clear，重连后侧栏不显示）、商店重载保留坏文件上一版定义、终局传送失败时中止
还原、掉线离线分支补 `removePlayer`、FINAL 只允许 C4 爆炸伤害、还原 in-flight
复用同一 future、`/cs save` 清理失败只告警、主配置未知键改为“报错 + 内置默认
值继续运行”（实机验证：坏主配置仍能加载，恢复后正常）。

审查确认无问题的点：配置白名单键与默认配置一致、护甲槽 36–39 与引擎顺序
一致、`cacheLooksComplete` 对真实缓存有效、部分拾取/整单拒绝、换边比分、
重生事件用法。

### 自动化测试扩展（02:56）

`CubedStrikeConfigStoreTest` 从 2 个用例扩到 6 个，覆盖本轮新增的严格校验
与容错行为：主配置未知字段拒绝、竞技场未知字段报错且保留旧配置、商店坏文件
保留上一版定义、非法竞技场名拒绝。`./gradlew test` 全部通过（6/6）。

### 最后一轮审计（03:00–03:10）

只读审计专查 §2.7 与 §2.6.3，确认计分板七态/16 占位符、7:7 加时、半场换边
均正确，另发现 3 条并已修复（`c06fe8b`）：

- 阵亡后未点重生、下一回合被 beginRound 复活者，重生时送回队伍出生点；
- 竞技场强制 `keepInventory=false`，死亡掉落不依赖缓存地图设置；
- 非玩家来源破坏 C4 黑曜石时清除安放记录并停表，避免空位置爆炸。

至此代码层面未再发现已知玩法缺陷；剩余验收项是真人客户端对局
（拾取/互伤/C4/商店/重生/计分板）。

待办（下一轮）：计分板性能与移除复查、以及互伤/拾取/计分板/重生的真人
客户端复验。

Current local test data:

- Arena config: `run-test-server/config/cs-sponge/arena/test.toml`
- Cache: `run-test-server/config/cs-sponge/arena/cache/test.zip`
- The arena currently has `enabled = true`（本轮冲突测试后重新启用）。
- `config/cs-sponge/shop/` 已放入 5 个测试商品（见上）。
- RCON is enabled only on the local test server at port 25575.

## 客户端实测修复

- 2026-11-02 12:43，玩家在等待大厅执行 `/cs leave` 报
  `Cannot invoke "Objective.name()" because "objective" is null`。
  根因是 `MatchScoreboard.clear` 调用了 SpongeNeo 12 有缺陷的
  `Scoreboard#clearSlot(DisplaySlot)`。已改为只移除本插件的 objective
  （见 `docs/SPONGE_NOTES.md`）。
- 2026-11-02 12:56，客户端反馈 5 个问题（大厅可互伤、商店打不开、CT 全灭不判
  负、死亡回主世界、金苹果生效且不能安放 C4）。共同根因是
  **`GameEventListener` 从未注册到 Sponge 事件总线**——独立监听器类不会自动
  注册，导致伤害/死亡/物品/拾取/方块/重生/聊天/断线逻辑全部没有运行。
  已在插件构造时调用 `Sponge.eventManager().registerListeners(plugin, listener)`，
  提交 `8343F20B` 构建并重启部署。待玩家按同一路径复测。
- 2026-11-02 13:35，客户端第二轮反馈 8 条，已修复（提交 `273d975`）：
  商店物品可被光标拖出丢弃、阵亡后重生在远处/主世界、C4 到点不爆炸
  （`DamageSource.block()` 触发 `BlockSnapshot is null`）、商店点击买不了
  （会话按菜单 UUID 查找失败）、一队全员退出不判负、拆弹镐不能挖黑曜石
  （缺 `can_break` 组件）、竞技场未用冒险模式、重生同世界传送被 MUP 判失败。
  另按用户建议，后续修复会更多使用子代理分担上下文。
  （同样是指南针，右键传送）冲突：管理员右键“商店”时被 WorldEdit 传送，可能
  卡进方块。处理：
  1. 测试服 `config.toml` 的 `shop-item` 改为 `minecraft:clock`，
     并用 `/cubedstrike reload main` 生效（`/cs` 会被 WorldEdit 截获，见
     `SPONGE_NOTES.md`）；已在场的旧指南针需重新加入竞技场才会换成时钟。
  2. 代码默认值也从 compass 改为 clock。
  3. 传送落点增加安全修正：目标坐标若在方块内，向上/向下找一对可通过的方块，
     避免把玩家卡进地里（提交 `84B54BDC` 构建）。
  4. 仍建议管理员不要用指南针做 WorldEdit 导航魔杖，或改用其他物品。

## 版本控制

`CubedStrike` 已初始化 Git（`main`）：

- `aa7eb5b` 接手基线：源码、文档与需求原文快照，与 00:50 构建逐条一致。
- `af6d772` 修复 RCON/控制台权限回退并附实机验证记录。
- 之后为文档与注释提交（`9367440`、`0fc7a8c`、`75919a9`），源码逻辑未再变化。

约定：每次经实机或测试验证的改动都单独提交；`build/`、Gradle 缓存、日志与
测试服数据不进版本库（见 `.gitignore`）。

## Important state at handoff

- 测试服运行中（2026-11-02 12:46 重启，端口 25565/25575），
  `CubedStrike ready with 2 arena definitions and 5 shop entries`，
  `de_dust2` 与 `test` 两个竞技场均已在启动时还原。
- 已预置 5 个测试商品（`run-test-server/config/cs-sponge/shop/test-*.toml`：
  铁剑 main、铁头盔 helmet、箭 x32 sub-ammo、雪球 x8 throwable、钻石镐 special），
  商店目录不再为空，客户端验收可测购买流程；验收步骤见 `docs/CLIENT-TEST.md`。
- 已部署的插件 JAR 为 12:46 构建（155,918 字节，SHA-256
  `176531F4…F109F7`），包含客户端实测发现的 `/cs leave` NPE 修复。
- `output/` 已重新生成：`CubedStrike-0.0.1.jar` 为最终构建（SHA-256
  `C5A97A19…D1CD1`），`CSS.zip` 为当前源码与文档归档（不含缓存/日志）。
  这些产物反映当前状态，但仍未满足纲要的真人游玩验收。
- 工作区权限已修复（见 `docs/INCIDENTS.md`）：本会话可在工程、测试服与
  `output/` 内正常写入、构建和用 Git 提交。
- 污染事件本身仍不能"正式证明无污染"：没有事件前的 Git 历史。不过
  `output/CSS.zip`（00:21）早于审计子代理首次改动（00:33），Codex 会话记录
  保存了它全部 5 处改动的 diff，当前源码又与 00:50 构建逐条一致，因此源码
  范围的可追溯性已明显好于事件记录当时的判断。

## Not yet verified and remaining risks

- 本轮只覆盖控制台/RCON 路径；玩家侧的 OP 判定与 LuckPerms 授权都没有客户端
  可测。
- `damageAllowed` 的互伤修复只经过代码核对、编译与服务器加载验证，尚未由真人
  玩家实测；friendly-fire 与 C4 爆炸伤害都要在客户端复验。
- 无外部权限插件时，非玩家发送者一律按控制台授权，这意味着命令方块/函数
  也能执行 `cs.*` 管理命令；若认为过宽，需要按纲要 2.5 再确认收紧方式。
- No human client has played a complete match.
- No real arena map asset has been visually/physically tested.
- `shop/` 为空（0 个商品），商店菜单、购买与拾取流程尚未验证。
- Shop component equivalence and purchases have not been tested with TACZ or
  LRTactical.
- LuckPerms-specific authorization has not been tested.
- Review environmental/non-player death handling, zero-damage hit tracking,
  CHECK-phase kill rewards, C4 FINAL-phase explosion timing, container/cursor
  stack handling, scoreboard restoration and exact placeholder rendering.
- Full shop purchase/pickup, C4 plant/defuse and round transitions still need a
  connected test client.

## Next session checklist

1. Read the outline and this file; check ports and process IDs before starting.
2. Inspect `git log`/`git status`; every verified change must be committed.
3. Run the clean offline build above.
4. Copy `CubedStrike/build/libs/CubedStrike-0.0.1.jar` to
   `run-test-server/mods/plugins/CubedStrike-0.0.1.jar`.
5. Start the test server with `run-test-server/run.bat`.
6. Through console/RCON test startup restore, `/cs`, reload modes and command
   permission responses; inspect `run-test-server/logs/latest.log` for
   CubedStrike errors.
7. Configure a usable arena and, when a client and optional mods are available,
   perform the human gameplay acceptance test.
8. Regenerate `output/CubedStrike-0.0.1.jar` and `output/CSS.zip`; keep build
   caches, logs and runtime server data out of `CSS.zip`.
9. Stop the server cleanly and update this file/`STATUS.md` with actual evidence.

## 2026-11-02 晚 ~ 2026-11-04 续记（客户端联调阶段）

本节补齐上一次交接之后的所有实测与修复；提交号可在 `git log` 中对应。

### 测试环境

- 服务端：SpongeNeo 21.1.211-12.0.4-RC0 + Minecraft 1.21.1，JVM `-Xmx6G`。
- 已安装（用户后加）：LuckPerms-Sponge 5.5.90、TACZ 1.1.8 + MCS2 枪包、
  LRTactical 0.4.3、Berezka API、Quantified API、ysm 等；TACZ 用
  `tacz reload` 可热重载，日志显示识别 `mcs2` 与 `tacz` 两个枪包。
- 测试竞技场：`test`、`de_dust2`，均 `enabled = true`；5 个测试商品。
- 管理与调试主要走 RCON（25575，密码见本地未入库的测试服配置，不在仓库中记录），
  工具 `.tools\rcon.ps1`；LuckPerms 命令输出只写控制台、不回 RCON。

### 主要修复批次（按提交顺序，详见 `git log`）

1. `8343F20B` 之前：`GameEventListener` 从未注册导致伤害/死亡/物品/拾取/
   方块/重生/聊天/断线逻辑全部失效——在插件构造时
   `Sponge.eventManager().registerListeners(plugin, listener)`（`c796535`）。
2. 商店物品指南针与 WorldEdit 导航魔杖冲突（右键商店被传送）：测试服与代码
   默认改为 `minecraft:clock`（`7ba0f9c`）；同时记录 `/cs` 会被 WorldEdit
   的 `//cs` 截获，RCON 上应使用 `/cubedstrike`。
3. `Value.set()` 在 SpongeNeo 12 是脱钩快照：`gameMode()/health()/foodLevel()`
   全部改为 `offer(Keys.*)`，并保留 `gamemode` 命令回退（`d552d0f`）。
   对应研究见 `docs/RESEARCH-GAMEMODE.md`。
4. 掉落/重生/商店：
   - 商店会话改按玩家/菜单清单实例保存，单击购买（`30d88b4`、`fdef8cd`）；
   - 掉落读取 `SlotTransaction.original()`，Q/光标拖出均丢不掉商店物品；
   - `RespawnPlayerEvent.Post` 设置旁观与落点，重生落点带重试/校验；
   - 断线不触发离场：新增 `Leave/Login/Join` 监听、`detachFromArena` 与
     每秒离线兜底，重连清背包并回主世界出生点（`5c0689e`）。
5. 体验项：
   - 队伍头顶名/Tab 隐藏（per-player 记分板 Team + `nameTagVisibility`）；
   - 竞技场世界 `doImmediateRespawn=true`，死亡无界面直接旁观；
   - 回合结束/新回清理箭矢；
   - `/cs gui` 单击加入、展示物不可拿取（`2cefe5b`）；
   - 菜单标题改为“竞技场菜单”“商店”，必须用
     `openInventory(inventory, Component)` 重载（`1342f57`）；
   - 关闭命令反馈，消除 `/item replace` 的“已用[…]替换…的槽位”刷屏
     （`5ef0301`）；
   - 计分板按用户给的七套模板重做，新增 `&0-&f/&r` 分段颜色解析
     （`7857ac7`、`91ed583`、`164ecf0`、`e8594a8`、`940a75f`）。

### LuckPerms 只读事件（已处理）

`luckperms-h2-v2.mv.db` 一度以只读打开，权限改动只写内存。尝试切换 YAML 失败
（该构建缺 `org.yaml.snakeyaml.DumperOptions`）。最终备份旧库
`luckperms/luckperms-h2-v2.mv.db.bak-20261103`，让 H2 重建新库，并用
`lp user ... permission set` 验证写入成功。旧库中的用户/组数据未迁移。

### 启停规范（重要）

- 停服：RCON `stop` 后**轮询 java 进程直到退出**再启动新实例，否则会出现
  `world\level.dat -> level.dat_old` 被占用、备份失败。
- 启动：`run-test-server` 下
  `.\jre-21.0.12.1\bin\java.exe @user_jvm_args.txt @libraries\net\neoforged\neoforge\21.1.257\win_args.txt --nogui`
  （后台任务方式），日志出现 `Done (...)!`、`CubedStrike ready with 2 arena
  definitions and 5 shop entries`、两个 `Arena '...' restored` 即就绪。
- 部署：`CubedStrike/build/libs/CubedStrike-0.0.1.jar` → `run-test-server/mods/plugins/`。
- 交付物：`output/CubedStrike-0.0.1.jar` 与 `output/CSS.zip` 需同步刷新。

### 当前状态快照（2026-11-04 01:57）

- 服务器已由用户确认关闭，日志 `All dimensions are saved`，无残留 java 进程。
- 最新提交 `940a75f`；部署 JAR 与 `output/` 均为 `6D2E773A…`。
- 已实测通过：加入/离场、商店单击与防丢、阵亡旁观、立即重生、队伍颜色与
  头顶名/Tab 隐藏、C4 爆炸、单队弃权、拆弹镐、计分板、菜单标题、命令反馈屏蔽。
- 未完成：一次完整的真人整局验收（按 `CLIENT-TEST.md` 全项）、TACZ/LRTactical
  正式物品配置、LuckPerms 组/前缀配置。

### 2026-11-23 补记

- 离场（`/cs leave`、断线清理、重连重置、比赛结束 `closeArena`）不再写死
  `survival`，改为读取主世界 `world.properties().gameMode()`（`e1c375a`）；
  用户实测通过后 01:04 正常停服。

### 2026-12-02 竞技场隔离

用户实测发现“加入竞技场 X 后，Y 开启时也被拉进 Y”。两个只读子代理结论：
状态层（比分/存活/经济/C4/倒计时）确实 per-arena 隔离，不存在战况合并；
问题在“名册与索引双写非原子 + 清理路径漏离线玩家”，一旦出现双归属/幽灵，
名册驱动的 `beginRound` 会无条件传送/清背包，表现即被另一场拉走。

修复（提交 `3dda21d`，基线标签 `pre-arena-isolation`）：

- `reconcileArenaOwnership()` 每 tick 双向核对并自动修正/告警；
- `releasePlayer(id, arena)` 原子成对移除名册+索引，所有清理路径（含离屏）
  统一走它；join 同时校验 `playerArenas` 与 `arenaContaining`；
- `beginRound`、`refreshC4Appearance`、`closeArena` 传送/发物前校验权威归属；
- `C4State` 增加 `world`，安放/比较/清块/爆炸伤害与粒子按世界，
  音效从 `@a` 改为本场玩家逐个播放；
- 删除全服 `sendCommandFeedback` 全局设置，只由 `configureArena` 对本场世界设置。

验证待办：两竞技场同时开局/回合切换、来回 join/leave/断线重连、C4 异世界
同坐标、主世界 gamerule 是否保持原值。

### 2026-12-25 多子项目（`:api` + `:neoforge`）与 `DamageInfoProvider` 架构

- 新增 `flake.nix`（Nix devShell，提供 `jdk21` 与 `JAVA_HOME`）。
- 升级为多模块 Gradle 架构（保留根项目 Sponge 插件 `src/` 不动，降低上游合并冲突）：
  - `:api`：零平台依赖的共享接口子项目，定义 `PlatformSpecializedRegistry` 与 `DamageInfoProvider` / `DamageInfo` / `DeathInfo` / `DamageResult` / `DamageEventHandler` / `HitZone`。
  - `:neoforge`：NeoForge `21.1.268` 服务端 Mod 子项目（`net.neoforged.moddev` `2.0.151`，`compileOnly(project(":api"))` 且不重复打包 `:api`）；根项目将 `:api` classes 打入 `CubedStrike-0.0.1.jar`，确保运行时双端共享唯一一份 `PlatformSpecializedRegistry`。
- 优先级仲裁机制（数值越小优先级越高，消除 Sponge 与 NeoForge 加载顺序差异）：
  - `SpongeDamageInfoProvider`（根项目默认实现）以 `priority = 2000` 注册，接管原 `GameEventListener` 中的 `DamageEntityEvent` / `DestructEntityEvent.Death`。
  - `NeoForgeDamageInfoProvider`（`:neoforge` 平台级实现）由 `CubedStrikeNeoForgeMod` 通过反射探测 `PlatformSpecializedRegistry`（覆盖 `@Mod` 构造、`FMLCommonSetupEvent`、`ServerAboutToStartEvent` 三阶段幂等重试）后以 `priority = 1000` 注册，监听 `LivingIncomingDamageEvent` / `LivingDeathEvent`。
  - `PlatformSpecializedRegistry` 仅转发当前最高优先级（active）Provider 派发的事件，自动抑制低优先级 standby Provider，防止双倍触发。
- 构建验证：`./gradlew :api:test :api:jar :test :jar :neoforge:jar` 全部通过（`:api` 新增优先级与防重复派发单元测试）；尚未在实机服务端验证 SpongeNeo + NeoForge Bridge 联调及 TaCZ 接入。

### 2026-12-25 续：完整平台扩展点、旁观模式与 `[chat]` 地基

- **优先级常量与扩展点补全**（详见 `docs/PLATFORM_INTEGRATION.md`）：
  - `PlatformSpecializedRegistry` 统一定义三层优先级：`IMPL_PRIORITY_BASE (2000) < IMPL_PRIORITY_GAMEPLATFORM (1000) < IMPL_PRIORITY_GAMECONTENT (500)`（数值越小优先级越高），内部使用泛型 `ProviderSlot<T>` 管理。
  - 在 `DamageInfoProvider` 基础上，新增 4 组 Base (Sponge) + GamePlatform (NeoForge) 扩展点：
    - `ItemCreationProvider`（NeoForge 侧改用原版 `ItemParser` 直解析，不碰副手槽位）；
    - `ArenaCleanupProvider`（NeoForge 侧清理 `ItemEntity` + 全部 `Projectile` 子类 + `AreaEffectCloud`）；
    - `CombatActionGuard`（拦截右键/攻击，并为枪械开火/换弹/投掷预留 `shouldCancel`）；
    - `ExtraGameActionProvider`（FPS 战术事件 API，未装平台 Mod 时使用 `NoOpExtraGameActionProvider`，主插件通过 `RoundActionTracker` 维护回合 actions 并在 `endRound`/`beginRound`/`closeArena` 清理）。
- **旁观功能**：
  - 主配置新增 `[spectator]`（`enable`、`gui_enable`）；
  - 新增 `/cubedstrike spectate <arena_name>`（权限 `cs.spectate`），`/cubedstrike leave` 同步支持退出旁观；
  - `/cs gui` 在 `spectator.enable && spectator.gui_enable` 时为进行中的竞技场展示可点击旁观的末影之眼；
  - 旁观者独立存放在 `ArenaRuntime.spectators()` 与 `GameManager.spectatorArenas`，覆盖断线、离线巡检、计分板刷新与终局 `closeArena` 传出。
- **`[chat]` 死亡消息与回合诊断地基**：
  - 主配置新增 `[chat]`（`death_messages = "basic" | "enhanced"`）与 `[chat.round_diagnostic]`（`enable`、`max_entries`）；
  - 新建 `org.cubedstrike.chat`：`WeightedMessageSelector`（`applicable + priority + dramatic` 评分）、`DeathMessageFormatter`（含爆炸/烟雾主干与 `[HEADSHOT]` / 10s `[COMBO N]` 徽章）、`RoundStats` 与 `RoundDiagnosticEngine`（内置 5 条默认结算规则）；
  - `broadcast` / `broadcastComponent` 已同步覆盖旁观者。
- 验证：全量 `./gradlew :api:test :api:jar :test :jar :neoforge:jar` 通过（新增 `ChatMessageFoundationTest` 与配置/注册表测试）。






