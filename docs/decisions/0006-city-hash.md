# 0005: A shared city's whole save data is in every state hash, a thirtieth of it each step

Status: Accepted (Stonefletcher fork, 2026-11-29; owner direction: the most performant and scalable design, our fork may diverge) · Builds on: `HashLog` (B13), SOS-250's named world parts, the old Syx Multiplayer mod's `SaveDiff` section hashes · Proposal: `city-hash-proposal.md` (port notes, outside the repository)

## Context

- **What the hash missed.** In a shared city (co-op, no own cities) the state hash covered the clock, soldiers, divisions, projectiles, entities (index, id, tile, speed, injuries), the world and the city report. Rooms, tiles, stockpiles, jobs and stats were not hashed. A city that went differently there (a house's lights, a furniture layout, a stockpile count) showed only once it moved a person or changed the report, minutes later, far from its cause.
- **The size.** Measured with the rig's probe (`--city-parts`) on the largest city save we have, Jamtopia (768 x 768 tiles, 565 people, 60,000 entity slots): the city's save data is 20.6 MB. Through the game's own `save` methods and a wide hash, each part is about 0.05 to 1.4 ms warm, the whole city about 4.5 ms (quiet PC) to 8.5 ms (PC shared with other game copies); a part's first save after a load is up to 2.6 ms (cold code).
- **The timing rule** (requirements §4): p99.9 step at most 20 ms. A city section taken whole at each hash (every 30 steps) adds 5 to 9 ms to one step in 30 (3.3 % of steps), so it is the p99.9.
- **Desync detection** (requirements §4): within 2 s. The hash interval is 30 steps. A second of real time holds 60 steps at 1x, 30 to 60 between 1x and 2x (steps of 1/30 s), and 32 or more from 2x (1/16 s, `StepClock`); below 1x fewer.
- **Per-PC saved bytes.** The old mod had to mask saved bytes that only one PC's UI changes (its `SaveDiff.maskPerPlayer`): the rooms' "finished" and "broken" notification queues, the event message's "read" flag and the titles' "new" badge.

## Decision

**The city's save data, cut into parts, all of it in every record: each step hashes the parts whose number is the step's remainder by the interval.**

- **Parts** (`GameCity`), resolved again at every load: each city resource vanilla saves (`SETT.SettResource`) on its own; the tile map's layers one by one; the rooms' data, furniture, map, extra bits, updater, underflow, employment and experience one by one; the room types 16 at a time; the stats tables in eight parts (by key, sorted); the player's own data (goods, credits, technology, levels, races, trade, bonuses); the people and animals 2,048 slots at a time, up to the last slot in use. Each is the game's own `save` into one preallocated buffer, hashed eight bytes at a time (`HashLog.mixWide`). 78 parts on Jamtopia.
- **Schedule.** At the end of step `s`, parts `s % 30`, `s % 30 + 30`, ... are hashed (`HashLog.cityStep`). So the 30 steps of a record cover the whole city once, a step hashes two or three parts (about 0.25 ms mean), and a step's parts are 30 apart in the list, so two big neighbours (the rooms' three tile maps, the big tile layers) never share a step. Which parts a step hashes depends only on the step and the city: a PC that has just loaded (a resync, a hot-join restart) hashes the same parts as every other, with no state carried between steps.
- **Record.** Section `city` (index 7, `SECTIONS` 8) is the hash of the record's part hashes; the record carries them too, 4 a step one by one (`CITY_SLOTS`; the 4th holds the rest of that step's parts, 120 parts before any share), 0 for a step not hashed in this epoch. Hash format 10. A resync drops the steps hashed before its load. In own-city mode (`worldOnly`) the section and its parts are 0.
- **Naming.** `Desync.cityStep()` and `citySlot()` are the first part that differs; `StateSource.cityPart` (`Engine.desyncCityPart()`) names it, for the mod's window, and the desync report lists that part item by item now (each room type, stats table or person, `<item> <hash>`), so two PCs' reports compare line by line. The rig's `--city-dump STEP:NAME` writes a part's bytes on every copy, to find the field.
- **Detection latency:** a change to any part is hashed at most 29 steps later and is in that step's record at most 29 steps after that: at most 59 steps plus the link (30 on average). That is 1.0 s at 1x, 2.0 s just above 1x, 1.8 s at 2x and under 1 s from 4x; the rig measured 20 steps for a change at step 1000 (`--city-nudge`).
- **Per-PC saved bytes, ruled one by one** (docs/hooks.md, the city section's row): left out are the rooms' notification queues (`RoomStats`: only this PC's clicks empty them, and the step never reads them), the player's titles (this PC's hover clears their "new" badge; their strength is in the world section) and the player's name, banner and colours (the world section's identity). The event message's "read" flag and the message log are UI state, not in the city's save. The projectiles keep their own section; particles and point lights save nothing. Room plans are lifted around every step already ([ADR 0003](0003-room-planning.md)).

## Options rejected

- **The whole city at each hash** (every 30 steps): 5 to 9 ms in one step of 30 on Jamtopia, more on a larger map; it sets the p99.9 and grows with the city.
- **One part a step, round the list** (the first version built here): 0.25 ms a step too, but a cycle of 78 steps on Jamtopia (more with more room types or people), so up to 108 steps from a change to its record: 1.8 s at 1x, 3.4 s at 2x, over the 2 s target, and growing with the city.
- **Rotating the big parts with cheap counters at every hash** (the proposal): needs a second, semantic hash of totals, which cannot name a field and misses state with no counter; with the whole city in every record it adds nothing.
- **Incremental or dirty-tracked hashing:** every write to a tile array, a room's data or a person's stats would have to be hooked (hundreds of game write sites in many files, against "one patch per game file"); a missed write is a silent blind spot. The measured cost of rehashing everything every 30 steps is small enough that it buys nothing.
- **Reading the game's arrays directly (by reflection), in byte ranges:** faster than `save`, but the arrays include caches the save leaves out, some filled by drawing, which differ per PC (false desyncs); the save is the game's own definition of its state, and keeps the engine free of field lists.
- **A schedule weighted by each part's size:** balances steps better, but a size measured on one PC at one time could differ on a PC that resolved at another time (a load), and the schedule then differs forever: a false desync. The fixed remainder schedule needs nothing measured.
- **A separate city hash stream:** duplicates `HashLog`'s ring, epochs and comparison (DRY), and the mod would carry a second stream.

## Consequences

- The record grows by 960 bytes (30 x 4 parts), about 1.9 KB a second per PC at 1x; SOSGSGMP carries it as bytes, and needs a new protocol number (a format 9 PC refuses format 10's header).
- A step costs about 0.25 ms more on Jamtopia (mean; up to about 2 ms when its parts are the big ones; once per load up to tens of ms while the parts' code warms up). It grows with the map's area and the population, spread over 30 steps.
- The suite's short recordings name hash format 9: their expected hashes are the rig's per-step entity hash, which this change doesn't touch, so they need only their header, as for format 9 (SOS-250), or a new recording.
- A save method with a side effect would now run in the step on every PC alike; none of the parts' saves writes game state (they are what every game save runs).
