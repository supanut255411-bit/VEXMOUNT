# VexMount (Phase 1)

Standalone Fabric mod (`vexmount`, Minecraft Java 1.21.11) that adds mount and passenger management
to VexBot 3.2.5. Every command lives under `/vexbot vexmount`; there is no `/vexmount` root.

> **Status: written, not compiled, not run.** The authoring environment had no JDK compiler, no
> Gradle and no network, so nothing here has been built or tested in game. The only checks performed
> were a brace/paren balance, package-path and unused-import scan. Treat the first build as the first
> real test (see "First-compile friction points").

## What Phase 1 contains

| Area | State |
|---|---|
| Command tree grafted under VexBot's existing `/vexbot` node (no separate root) | written |
| VexBot integration through `vexbot.api.VexBotApi` (reflection, signature-verified at startup, clear error when missing/incompatible) | written |
| Mount capability registry (horse family, camel, pig, strider, all boats/rafts, minecart, `happy_ghast`), filtered against the live entity registry | written |
| Spawn a mount at a bot and seat it (tame + saddle for steerable animals, harness for Happy Ghast) | written |
| Passenger add/remove/clear/seat with capacity rules, duplicate prevention, native-seat verification | written |
| Happy Ghast capacity (1-4, default 4), pilot = seat 1, pilot status/set/replace, automatic succession when the pilot leaves | written |
| Real-passenger reconcile pass (staggered, once per second per mount), stale-mount purge, dead/offline bot cleanup | written |
| Persistence (`<world>/vexmount/mounts.json`, durable data only, corrupt file backed up) | written |
| `status`, `list`, `inspect`, paged `help` backed by real data and measured reconcile cost | written |

## What is NOT in Phase 1

Mounts hold passengers; **they do not move by themselves yet.** Not implemented, and therefore not
exposed as commands:

- Ground, water, rail and flight navigation; Happy Ghast flight AI; obstacle avoidance; stuck recovery
- Automatic mounting/dismounting decisions, combat dismount logic, per-bot riding state machine (enums only)
- Formations, armor/color/variant/cosmetic customization, harness colors
- Team commands and `team massspawn` (VexBot's `vexbot.team` classes still need inspecting)
- Custom multi-seat systems (capacities above a vehicle's native seats are rejected)
- Per-subcommand permissions (access is inherited from VexBot's `/vexbot` node)
- Config file, network sync (vanilla entity tracking is used, no custom packets), large-scale benchmarks

## Build

Needs JDK 21.

- GitHub: push the project; `.github/workflows/build.yml` runs `gradle build` and uploads the jar.
- Local: `gradle build` (no wrapper is included because it could not be generated offline). The jar is
  `build/libs/vexmount-0.1.0-phase1.jar`.

Version pins in `gradle.properties` (Loom 1.14-SNAPSHOT, Yarn 1.21.11+build.4, Fabric API 0.141.1+1.21.11,
Loader 0.18.4) came from a third-party snippet pack, not from fabricmc.net/develop. Confirm them there.

## Install

Put `vexmount-*.jar` next to `vexbot-3.2.5+mc1.21.11.jar` and Fabric API in `mods/`. The original VexBot
jar is never modified. VexMount lists VexBot as `recommends`, so it still loads without it and then
logs a clear error and registers nothing.

## First-compile friction points

These Minecraft 1.21.11 (Yarn) calls were written from memory and are the most likely to need a rename:

1. `Entity.getEntityWorld()` in `util/Compat.java` (world accessors changed around 1.21.9).
2. `Entity.startRiding(Entity, boolean)` in `PassengerManager`.
3. `EquipmentSlot.SADDLE` / `EquipmentSlot.BODY` and `AbstractHorseEntity.setTame(boolean)` in `MountSpawner`.
4. `EntityType.create(World, SpawnReason)` in `MountSpawner`.
5. `World.isChunkLoaded(int, int)` in `MountManager`.

Paste the compiler output and each is a one-line fix.

## Things only an in-game test can confirm

- That a bot (a real `ServerPlayerEntity`) can ride each registered mount via `startRiding`, especially
  a harnessed Happy Ghast with up to 4 bots.
- That VexBot's own AI does not fight the seating (see docs/VEXBOT_INTEGRATION.md, "Overlap risks").
- That seat order in the vanilla passenger list matches seat numbers after re-seating.

License field in `fabric.mod.json` is `All-Rights-Reserved` as a neutral placeholder; change it as you see fit.
