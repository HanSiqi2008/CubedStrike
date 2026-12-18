# CubedStrike — AI / 维护向说明

> 本文件是面向 AI 代理与维护者的工程说明；面向玩家的 README 由仓库根目录
> `README.md` 单独提供（人工撰写，不在本文件范围内）。

CubedStrike is a Counter-Strike style bomb-defusal minigame for Minecraft 1.21.1
on SpongeNeo. It registers as Sponge plugin `cubedstrike` and targets Sponge
API 12.

## Build

Requirements:

- Java 21
- Network access to Maven Central / Sponge repository for dependencies (unless
  building inside the original development workspace, which can use prebuilt
  local artifacts)
- `libs/MultiWorldPlatform-1.0.0.jar` (vendored; BSD-3-Clause, see
  `libs/LICENSE-MultiWorldPlatform`)

Public / clean clone build:

```powershell
.\gradlew.bat build --no-daemon
```

The build script also accepts local fallbacks when the original workspace is
present: `../Sponge-12.0.4-SNAPSHOT`, `../run-test-server` and
`../MultiWorldPlatform`. To override the vendored dependency:

```powershell
.\gradlew.bat build --no-daemon -PmwpJar=<path-to-MultiWorldPlatform-1.0.0.jar>
```

The output JAR is `build/libs/CubedStrike-0.0.1.jar`.

## Runtime dependencies

- SpongeNeo 12.x on Minecraft 1.21.1
- MultiWorldPlatform 1.0.0 (declared as a required plugin dependency)
- Night Config 3.8.3, supplied transitively by SpongeNeo
- Java 21

Item IDs from optional gun/tactical mods such as `tacz` and `lrtactical` only
need those mods to be installed. The plugin can load without them and falls
back to vanilla kit items when so configured.

## Configuration

Configuration is generated below the server's `config/cs-sponge` directory:

- `config.toml`: game, timer, economy, team kit and rule settings
- `shop/*.toml`: shop catalogs
- `arena/*.toml`: arena metadata and marked positions
- `arena/cache/*.zip`: saved arena world snapshots

The loader is strict. Unknown or missing fields and duplicate shop slots cause a
reload error instead of silently discarding configuration.

## Commands

```text
/cs gui
/cs join <arena>
/cs leave
/cs setuparena <arena>
/cs setwaitinglobby
/cs tspawn
/cs ctspawn
/cs c4pos
/cs save
/cs enablearena <arena>
/cs disablearena <arena>
/cs rmarena <arena>
/cs forcestart
/cs reload [main|shop|arena|all]
/shout <message>
```

Administrative commands use `cs.*` permission nodes and also accept the
server's permission-level fallback where available. Console command senders
are recognized as system subjects.

For a new DeepSeek Harness session, use
[docs/HARNESS_PROMPT.md](docs/HARNESS_PROMPT.md), then follow
[docs/SESSION.md](docs/SESSION.md). The verbatim user-supplied outline is
available at [docs/REQUIREMENTS-ORIGINAL.txt](docs/REQUIREMENTS-ORIGINAL.txt);
read its relevant original sections whenever implementation rules or acceptance
criteria are involved. See [docs/STATUS.md](docs/STATUS.md) for the
implementation and verification matrix, and [docs/INCIDENTS.md](docs/INCIDENTS.md)
for the subagent workspace-contamination record before deploying a production
server. Sponge source-backed findings live in [docs/SPONGE_NOTES.md](docs/SPONGE_NOTES.md);
the GameMode/DataHolder investigation is archived at
[docs/RESEARCH-GAMEMODE.md](docs/RESEARCH-GAMEMODE.md), and the acceptance
checklist is [docs/CLIENT-TEST.md](docs/CLIENT-TEST.md).

## License

CubedStrike is licensed under the **GNU General Public License v3.0 only**
(`GPL-3.0-only`). See [LICENSE](LICENSE) for the full text. Source files carry
`SPDX-License-Identifier: GPL-3.0-only` headers.

