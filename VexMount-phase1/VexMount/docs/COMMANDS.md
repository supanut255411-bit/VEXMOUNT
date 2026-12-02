# Command reference (Phase 1)

All commands start with `/vexbot vexmount`. `<bot>` is a VexBot bot name, `<mount-id>` is the id shown by
`list` (`m1`, `m2`, ...), `<mob>` is a registered mount name without namespace (`horse`, `camel`,
`happy_ghast`, `oak_boat`, `minecart`, ...). Use `help [page]` in game for the live list.

| Command | Effect |
|---|---|
| `help [page]` | Paged command list. |
| `status` | VexBot integration status, mount/seat totals, types, measured reconcile cost. |
| `list` | All managed mounts with occupancy, pilot, loaded state, last position. |
| `inspect <bot>` | Riding state (IDLE/RIDING), vehicle, managed mount and seat. |
| `inspect mount <mount-id>` | Capability, state, passengers by seat, airborne flag for flyers. |
| `spawn <bot> <mob>` | Spawn a mount at the bot and seat the bot. Fails if the bot is already riding or managed. |
| `dismount <bot>` | Take the bot off its mount (also works for unmanaged vehicles). |
| `despawn <mount-id>` | Dismount everyone and remove the mount entity. |
| `capacity <mount-id> <1-4>` | Set capacity. Rejected above the vehicle's native seats, and below current occupancy (never ejects). |
| `capacity status <mount-id>` | Occupancy and native capacity. |
| `passenger list <mount-id>` | Passengers in seat order (seat 1 = pilot). |
| `passenger add <mount-id> <bot>` | Seat a bot within 32 blocks, same dimension, not riding, not already managed. |
| `passenger remove <mount-id> <bot>` | Dismount one passenger. |
| `passenger clear <mount-id>` | Dismount all. |
| `passenger seat <mount-id> <bot> <seat>` | Re-seat. Seats fill in order. Refused for airborne flying mounts (it dismounts bots briefly). |
| `happy_ghast capacity <1-4>` | Default capacity for Happy Ghasts spawned afterwards. |
| `happy_ghast capacity status` | Default plus each managed Happy Ghast. |
| `happy_ghast capacity <mount-id> <1-4>` | Capacity of one Happy Ghast. |
| `happy_ghast pilot auto` | Force a pilot re-check on every managed Happy Ghast (succession is already automatic). |
| `happy_ghast pilot <mount-id> <bot>` | Promote an aboard passenger to pilot (seat 1). |
| `happy_ghast pilot status <mount-id>` | Pilot and vehicle state. |
| `happy_ghast pilot replace <mount-id> <bot>` | Bring the bot aboard if there is a free seat, then make it pilot. |

Pilot succession: when seat 1 empties (dismount, death, bot removed) the next passenger becomes seat 1
automatically and the mount reports `PILOT_TRANSFER` for one reconcile cycle. Preserving a flight
destination is not applicable yet because no flight controller exists.

## Spec commands not implemented yet

`team ...` (massspawn, status, mount, dismount, regroup, stop, formation, inspect), `formation ...`,
`armor`, `color`, `variant`, `customize`, `appearance`, `equipment`, `randomize`, `happy_ghast harness ...`,
`assign`, `replace`, `respawn`, `spawn team|random`, `dismount team`, `ai status`, `navigation status`,
`performance ...`, `debug ...`. They are not registered, so they cannot appear to work.
