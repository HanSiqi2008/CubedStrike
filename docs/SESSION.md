# CubedStrike handoff and session checkpoint

Last updated: 2026-11-02 (Asia/Shanghai)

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

Current local test data:

- Arena config: `run-test-server/config/cs-sponge/arena/test.toml`
- Cache: `run-test-server/config/cs-sponge/arena/cache/test.zip`
- The arena currently has `enabled = false`.
- RCON is enabled only on the local test server at port 25575.

## Important state at handoff

- No server process is listening on ports 25565 or 25575.
- The latest source build is
  `CubedStrike/build/libs/CubedStrike-0.0.1.jar` from 00:50.
- The test-server plugin JAR is older, from 00:46, and does not include the
  latest documented fixes. It must be replaced before resuming runtime tests.
- `output/CubedStrike-0.0.1.jar` and `output/CSS.zip` are older snapshot
  artifacts from 00:21. Do not present them as current builds.
- A subagent previously modified shared Java files despite a read-only audit
  assignment. It was stopped. A separately corrupted test-server Adventure JAR
  caused a false package-compilation cascade; a clean offline build now passes.
  See `docs/INCIDENTS.md` for the affected files, recovery evidence and the
  limits of the current verification. The workspace is reconciled at known
  edit sites but is not formally certified contamination-free.

## Not yet verified and remaining risks

- The latest JAR has not been redeployed or server-smoke-tested.
- No human client has played a complete match.
- No real arena map asset has been visually/physically tested.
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
2. Inspect shared-file timestamps/diffs if any subagent has worked in parallel.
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
