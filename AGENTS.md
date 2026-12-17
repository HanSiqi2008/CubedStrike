# CubedStrike agent instructions

This project is continuing in DeepSeek Harness. Do not assume that the previous
Codex conversation or its reasoning is available.

Before changing or accepting gameplay behavior:

1. Read `docs/SESSION.md`.
2. Treat `docs/REQUIREMENTS-ORIGINAL.txt` as the controlling user-supplied
   requirements document.
3. Read the relevant original requirement sections whenever a task touches an
   ambiguous rule, configuration schema, command, permission, inventory slot,
   MultiWorldPlatform lifecycle, scoreboard/placeholder, build dependency or
   acceptance criterion. Read the whole original when cross-cutting behavior
   or an acceptance decision is involved.
4. Use `docs/STATUS.md` for current evidence and `docs/SPONGE_NOTES.md` for
   source-backed Sponge decisions. These summaries do not override the original.
5. Read `docs/INCIDENTS.md` before trusting subagent work or treating the
   current workspace as a clean baseline.

The copy at `docs/REQUIREMENTS-ORIGINAL.txt` is a byte-for-byte snapshot of
`<user-home>\Desktop\cs-sponge-2rework.txt` made on 2026-11-02, SHA-256
`78DA06ECDD0EE7F22A7F85E3959EF2DF3544CEA7B7298CC5D2EFC99B9CD033C9`.
If the desktop source is available and has changed, report the mismatch before
choosing which version controls.

Communicate with the user in Chinese. Preserve server/world data, use
`apply_patch` for source/document edits, and tell the user promptly about
missing runtime libraries or dependencies. RCON is authorized for the local
test server only.

Public-repository hygiene (user decision, 2026-12-17):

- Redact local RCON passwords, machine paths, OS account names and personal
  e-mail addresses from tracked files and commit metadata.
- **Do not redact player names** (e.g. `HanSiqi2008`, `PlayerA`); they are
  ordinary in-game names and may stay as-is. Earlier history was already
  rewritten once; no need to restore those names retroactively.
- Git identity in this repository is intentionally neutral:
  `CubedStrike Maintainer <maintainer@example.com>`.
