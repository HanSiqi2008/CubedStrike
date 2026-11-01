# Sponge implementation notes

## Command authorization

SpongeAPI documents `CommandCause.subject()` as the subject selected for command
permission checks. The root of the cause is not necessarily that subject: for
console and other system invocations, `root()` may be a server object.

CubedStrike therefore treats `SystemSubject` from `cause.subject()` as an
administrator and evaluates player permissions through `cause.hasPermission`.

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

