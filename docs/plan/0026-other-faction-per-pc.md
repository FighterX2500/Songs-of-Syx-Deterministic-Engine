# Plan 0026: the hot-join's NPC slots never read the game's "other faction"

The owner's manual test of 2026-12-14 (three games on campaign save 94, a fourth hot-joining). Approved by the owner on 2026-12-14 (find the cause, plan and build in one go).

## Seen

A newcomer hot-joined. Every PC restarted from its own copy of save 96 and carved the newcomer's city-state the same way: region 277 cut from region 33 (Qun), which broke away. On three PCs the broken-away region went to NPC slot 8, but on one it went to slot 19. That PC's world then differed from the host's ("world differs from the host's", a different banner for the new Qun), and the session could not go on.

## The cause

`FACTIONS.otherFaction` is the faction vanilla uses for the enemies of a city's invasion and of a battle (`Army`, `Div`, `Induvidual`). Vanilla's `Invasion` sets it to the invading NPC, or else to a random NPC, when a city's invasion is made. Each PC runs its own city, so the value is **per PC**. It is saved with the world (`FACTIONS`) but is not part of the state hash.

The engine's hot-join code skipped it when picking NPC slots: `GameHumans.freeNpc` (the NPC that gets a broken-away region), `joinSlot` (the newcomer's slot), and `activateNpc` and `add` (refused it). Every PC runs those itself, so a PC whose city had set a different other faction picked a different slot.

Rig run HS2 shows this on main. The three PCs' saves 96 give the other faction as slot 4, 4 and 8 (probe `wslots`). Four copies, the fourth a newcomer at 180,74 (`--humans 4 --add-human-each 180,74 --humans-saves` with the saves of slots 0, 1, 2 and 0): the copy with the third PC's save gave the land to faction 19, the others to 8, and the copies differed at step 1.

Vanilla's own pick (`FACTIONS.free`, used by `activateNext`) doesn't skip the other faction, so a world NPC may be it.

## The fix

1. `GameHumans.freeNpc`, `joinSlot` and `activateNpc`'s slot check don't read `FACTIONS.otherFaction()`. Each picks from the slots and their realms alone, which every PC holds the same.
2. `GameHumans.add`: when this PC's other faction is the NPC that becomes a human, it moves to the first NPC left, on this PC only. A Player must never be the other faction: a save would write its slot, and the load casts it to an NPC. This per-PC value only matters to this PC's city and battles, as before.
3. The setups that run on the host alone (`buildForCarving`, `carveHumans`, `build`) keep their own handling: the host sets the other faction past the humans' slots, and every PC then loads the host's save.

## Tests

- HS2 again with the fix: every copy gives the land to the same faction, and the copies stay identical.
- `gradlew build`; the short suite (no scenario hot-joins or carves, so it must match main's results).

## State on 2026-12-14

Branch `hotjoin-slots`. HS1 and HS2 (above) are on main's code.
- HS3 (HS2 with the fix, 6,000 steps): every copy gives the land to faction 8; the third PC's copy keeps its own other faction (8, now that NPC's, as vanilla allows). All copies identical to step 6,000, 600 hashes compared on each, no engine desync.
- `gradlew build`: 539 tests, 0 failures.
- Short suite: ownworld-short PASS; field-short and assault-short FAIL at step 300 with the same hashes as main's build (`4f8c9f0e…`, `93896474…`), recordings from before game 71.94.
