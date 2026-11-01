# Development status

Last updated: 2026-11-02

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

- Fresh offline `clean test jar` build succeeded on 2026-11-02
- Both current automated tests passed
- SpongeNeo discovers and loads the plugin
- Generated `config/cs-sponge/config.toml`
- `/cs` help and console `/cs reload main|shop|arena|all` execute
- Basic test-arena save/cache operation through MultiWorldPlatform
- Startup force-restore of a cached, enabled test arena
- External import conflict rejection without overwriting the external ZIP
- Owned `.failed` residue cleanup and successful restore retry
- No CubedStrike stack trace during these smoke tests

## Checkpoint limitations

The latest source build has not yet been copied into the test server or tested
at runtime. The current `output/` artifacts also predate the latest fixes.

The outline's human-play acceptance criterion is not yet satisfied. Still
required:

- Real arena map and complete human match
- Shop purchase/pickup with a connected client
- Actual TACZ/LRTactical item configuration
- LuckPerms-specific permission behavior
- Final runtime smoke test of the latest JAR

These require a client, usable arena assets and preferably the optional mods
used by the production item configuration.
