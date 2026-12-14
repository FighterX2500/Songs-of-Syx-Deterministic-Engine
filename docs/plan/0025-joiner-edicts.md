# Plan 0025: a joining human inherits its NPC's race edicts

A player's report of 2026-12-14 (game 0.71.94), confirmed the same day on the owner's three-player campaign: every human but the host had loyalty ×0.00 for most species, from "Distant: Exile" and "Distant: Massacre", with every edict off in the region screens. Approved by the owner on 2026-12-14 (plan and build in one go).

## The cause

- Every human but slot 0 starts as an NPC. The setups that keep an NPC's realm, the carved setups, hot-join (`GameWorldSetup.addHuman`) and a rejoin's stand-ins all give a region to an NPC first (`GameHumans.activateNpc`, or the world generator). Vanilla's region builder (`world.region.updating.Builder`, its race step) then sets the NPC king's edicts on that region: Persecution, Exile or Massacre for each species his policy dislikes.
- `GameHumans.add(slot)` then puts a Player in the slot. The regions never change owner (`RD.setFaction` doesn't run), so `RDEdicts`' owner-change listener, which clears the edicts when a human takes a region (patched for every human, SOS-46), never sees them. `RDEdicts.Up.init`, which clears a player's edicts, runs only when a world is primed and from the debug panel, never at a load.
- A human's regions are never built again (patched `RDUpdater`), and a player's capital is not in the region list, so no screen can turn them off. Each world update, the capital's `Up.update` counts the realm's edicts and keeps the faction-wide "Distant" value at its maximum; Exile and Massacre give that species' loyalty a factor of 0 in every region of the realm. It shows once the human owns a second region, the first with a region screen.
- Slot 0 is vanilla's player, whose capital is set through an owner change: never affected.

## The fix

1. **`GameEdicts.clear(Faction)`**, called by `GameHumans.add` once the slot is the Player's: every edict of every species off on every region of the new human's realm, and its Distant values 0. That is `Up.init`'s rule for a player, run where the faction becomes one. `add` is the one place every route goes through.
2. **`GameEdicts.repairCapitals()`** at every load in a session, next to `repairCapitalInfo` (`Hooks`, after the load): each human's capital has every edict turned off. For each species and edict it turned off, the human's Distant value goes to 0 unless another region of its realm still has that edict on, since those were the human's own. It returns how many it turned off. No screen reaches a human's capital, so a clean save has none and nothing changes; that keeps it safe at a single PC's resync load, where it runs on one PC only.

Both run on every PC from the same save, outside the step, at the same point: the world stays the same everywhere.

## Not changed

- `add` skips the other owner-change listeners too. Checked by reading: the emissaries' (each human clears its own emissaries on a region it takes; the new human has none) and the region-rebellion timers' (kept per human, the newcomer's start at zero) need nothing. The buildings' (a human's new region drops the buildings it can't have) is a separate question: the NPC's buildings stay on the human's capital, as before.
- Edicts the human set itself on other regions stay, with their Distant value.

## Tests

The engine's game classes can't be built outside the game, so the check is in the rig, with a probe `wedicts` that notes, for every human, the edicts on in its capital and its realm and every Distant value above 0.
- Hot-join route and a setup route: Mogus-72 with `--humans 3 --make-humans A,B`, where A and B are NPCs whose capitals carry edicts (found first with `wedicts npc`): the humans have none and every Distant value is 0; the copies stay identical.
- The repair: the owner's three-player campaign (save 94), `--humans 3 --humans-saves` with the three players' saves: before the fix two humans carry Massacre, after it none, and the copies stay identical.
- The short suite (no scenario has a second human, so it must still match its recordings).

## State on 2026-12-14

Built on branch `joiner-edicts`; game 71.94. `gradlew build`: 539 tests, 0 failures.

- JE1 (Mogus-72, one copy, `wedicts npc`): before any human is added, 46 NPC capitals carry edicts, most with 5; NPC 2 has 5. So on main almost every joining human inherited some.
- JE3 (Mogus-72, 3 copies, `--humans 3 --make-humans 2 --add-human-each 46,2`, 6,000 steps), built **without** the load repair: human 2 (NPC 2) and the hot-join newcomer (slot 37) have no edict in their capitals and no Distant value, at the start and 60 s later; human 0 keeps its own four edicts and their Distant values. All copies identical, hashes agree. So `add` clears on its own.
- JE4 (the owner's save 94, 3 copies, `--humans 3 --humans-saves` with the three players' saves, 6,000 steps), the whole fix: every human's capital clean, no Distant value, on every copy. In the game the owner had seen Distant: Massacre on humans 1 and 2 of that save. All copies identical, hashes agree.
- Short suite: ownworld-short PASS; field-short and assault-short FAIL at step 300, with the same hashes as main's build (`5e1a86f5…` expected, `4f8c9f0e…` got; `7671342d…` expected, `93896474…` got): the recordings predate the game's 71.94 update, so this change leaves both scenarios as main has them. Recording them again on 71.94 is a separate step.
