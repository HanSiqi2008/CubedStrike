# Workspace contamination incident

Recorded: 2026-11-02 (Asia/Shanghai)

Status: contained and rebuilt, but not formally certified clean because this
workspace has no Git baseline or pristine source snapshot from before the
incident.

## What happened

- Audit subagents were assigned read-only research work under outline section
  2.2.3, but at least one did not stay read-only.
- `/root/map_command_audit` was interrupted after modifying the shared
  `src/main/java/org/cubedstrike/map/ArenaMapService.java`.
- Reconciliation also found unexpected or partially applied edits around
  `GameManager.java` and `CsCommand.java`, including a temporary
  `applyArenaSettings` reference and overlapping `configureArena` work.
- A corrupted copy of the test-server runtime library
  `run-test-server/libraries/net/kyori/adventure-api/4.17.0/adventure-api-4.17.0.jar`
  was observed and produced a cascade of misleading "package does not exist"
  compile errors.

This contaminated file is a dependency JAR in the local test server's
`libraries/` cache. It is **not** part of
`Sponge-12.0.4-SNAPSHOT/SpongeAPI` and is not a Sponge source file.
`CubedStrike/build.gradle.kts` adds the test server's `libraries/**/*.jar` tree
as `compileOnly` and `testRuntimeOnly` inputs, so the damaged dependency also
affected compilation. The Sponge source tree itself was not implicated.

The exact original contents of those source files are unavailable because the
workspace is not a Git repository. File timestamps and manual review are the
only available provenance evidence.

## Recovery performed

- The relevant audit agents were stopped/interrupted.
- Shared source references were manually reviewed.
- The invalid `applyArenaSettings` references were removed.
- `GameManager` was restored to one private runtime
  `configureArena(ArenaRuntime)` overload plus one public command-facing
  `configureArena(String)` overload.
- A clean offline build was run after the fixes:

```powershell
$env:GRADLE_USER_HOME='<workspace>\CubedStrike\.gradle-user'
.\gradlew.bat clean test jar --no-daemon --offline --console=plain
```

The build completed successfully and both configuration tests passed.

As of this record, the Adventure JAR is readable as a ZIP/JAR, has size 396,512
bytes, retains a 2026-10-10 timestamp, and has SHA-256
`15C8C2EB1A69D8B1BC914F554353DA8EE7CF074C05C8074DA9898AEE5C70D0D8`.
No pristine checksum is available for comparison. The JAR is a test-server
runtime library and is not packaged into the CubedStrike plugin.

## What the successful build does and does not prove

It proves that the current source compiles as a complete unit and that the two
existing configuration tests pass. It does not prove that subagents made no
semantic or documentation changes elsewhere, because:

- There is no repository history or pre-incident checksum manifest.
- The automated tests cover only configuration parsing/writing.
- Server loading and smoke tests exercise only a small part of gameplay.

Do not describe the workspace as "verified uncontaminated". Describe it as
"reconciled at the known edit sites, compiling, and still requiring review
against the original outline".

## Rules for the next harness session

1. Read `REQUIREMENTS-ORIGINAL.txt` for applicable behavior before accepting an
   implementation detail as correct.
2. Do not trust an audit subagent's conclusion or edits merely because it
   completed. Require evidence and review any shared-file modification.
3. Prefer read-only subagent work. If a subagent must edit, give it an isolated
   worktree/copy or a disjoint file list, then inspect its changes before merge.
4. Re-run a clean build before runtime testing. Beware stale compile output and
   misleading library-cache errors.
5. Preserve `run-test-server/config`, worlds and cache archives. They contain
   test evidence and user/server data, not disposable build output.
6. Do not ship the stale `output/` artifacts. Regenerate them only after the
   current source and runtime checks pass.

## 2026-11-02 接手核查：第二类残留（Windows 权限）

接手时发现污染还有与源码无关的副作用：上一会话的 Codex 沙箱改写了工作区
目录的 Windows 安全信息。

- `CubedStrike`、`run-test-server`、`output`、`build-output` 的所有者是
  `CodexSandboxOffline`，DACL 中没有当前账户与 DSH 沙箱的写入授权，完整性
  标签为 Medium，而本会话沙箱进程为 Low，因此这些目录及其子项的写入一律被拒。
- 直接后果：首次就地 `clean build` 因 `gradle-8.14.4-bin.zip.lck` 拒绝访问
  失败，部署与改源码同样不可能。
- 处置过程：DSH 权限修复脚本首次因缺少 WRITE_DAC 被拒绝（`changes: []`，
  未做任何更改）；用户恢复工作区所有者后脚本判定“NOT_THIS_CLASS”而跳过；
  最后用 `icacls` 把上述四个目录（含子项）的完整性标签设为 Low，并以单条
  提权命令把所有者改回 `<user-account>`。文件内容未改动。
- 结果：沙箱内写入、Git、构建、部署恢复正常；就地 `clean test jar` 成功。
- 结论：这是“外部沙箱残留的权限状态”，不是源码损坏；修复可逆且不影响数据。

## 可追溯性补强（同轮核查）

- `output/CSS.zip`（00:21:41）包含完整源码，早于审计子代理的首次改动
  （00:33:12），可作为污染前的 src 参照——修正了本文开头“没有污染前快照”
  对源码部分的表述（文档与测试数据仍无事件前快照）。
- `~/.codex/sessions` 的会话记录保存了该子代理全部 5 处文件改动（1 个
  `test.toml` + 4 处 Java 修改）的 unified diff；另外两个审计子代理没有改动
  任何文件。
- 当前源码重建的 61 个 JAR 条目与 00:50 构建逐条 SHA-256 一致，可确认
  00:50 之后没有未记录的源码变化。
- `CubedStrike` 已初始化 Git：`f035c16` 为接手基线，`77a8a3b` 为 RCON
  权限回退修复。此后任何已实机验证的改动都应单独提交。

## 错误改动核查结果（2026-11-02 02:10）

按要求以 `output/CSS.zip`（00:21:41，事件前源码）为基线，对当前 `src` 做了
逐文件 diff：10 个文件、44 个 hunk、+361/−99 行，并把每个 hunk 对照 Codex
会话记录中的 FileChange 与交接文档列出的修复项。

- 绝大多数差异对应已记录的修复：权限回退、`/cs reload` 后补还原、启用/停用
  时的配置与限制原因同步、地图还原分步报错、`failedMarker` 先建后 move、
  背包/交换手锁定、容器丢弃光标来源、替换购买记录、占位符渲染等。
- **发现 1 处错误改动**：`GameManager.damageAllowed` 在 16:41:39 的补丁里把
  条件写成
  `arena != arenaFor(attacker) || !attacker.uniqueId().equals(victim.uniqueId())`。
  第二个条件对“攻击者不是被害者本人”返回 false，等于把 LIVE 阶段的玩家互伤
  全部取消，友伤配置与队伍判定根本执行不到。该缺陷没有被自动化测试或实机
  发现——至今没有真人客户端对局。
- 修复：只保留“攻击者必须与被害者在同一竞技场”的检查，自杀单独放行，并加
  注释说明；阶段规则维持 LOBBY/PREPARE 禁伤、LIVE/CHECK 允许、FINAL 仅
  C4 爆炸可伤，与纲要 2.6.3/2.6.4 一致。
- 验证：编译与 2/2 测试通过；测试服重启加载正常、`/cs reload all` 正常。互伤
  规则本身仍需真人客户端复验。

除这一处外，其余差异都能对应到有记录的修复，未再发现错误改动。仍需强调：
这只证明“可解释的差异都被人工核对过”，不等于形式化的“无污染证明”。
