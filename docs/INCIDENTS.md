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
