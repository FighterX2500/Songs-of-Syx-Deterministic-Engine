# SOSDET for agents: architecture and desync causes

A short map for an AI agent (or a person) about to change SOSDET. Read it first, then the files your task touches. The rules themselves live in [AGENTS.md](../AGENTS.md) (coding) and [.claude/rules/determinism.md](../.claude/rules/determinism.md) (determinism). [CLAUDE.md](../CLAUDE.md) is the owner's own workflow; outside contributors can skip its approval steps.

## What it is

- **A mod jar for Songs of Syx V71, build 71.96 only.** It holds the engine (package `sosdet`) and game classes compiled from [patches/](../patches/README.md). The game's launcher puts an enabled mod's jar ahead of `SongsOfSyx.jar`, so the patched classes replace the game's own ([ADR 0001](decisions/0001-build-and-packaging.md)). The game folder and `SongsOfSyx.jar` are never changed, and no game file is committed.
- **Lockstep:** the same save, seed and inputs at the same steps give a bit-identical state on every PC. Inputs travel between PCs, state never does.
- **No network inside.** The engine hands out and takes in bytes; the multiplayer mod ([SOSGSGMP](https://github.com/FighterX2500/SOSGSGMP)) carries them. The main pairs are `aiLogOut`/`aiLogIn`, `ordersOut`/`ordersIn`, `hashOut`/`hashIn`, `reportsOut`/`reportsIn`, `battleOut`/`battleIn` and `viewOut`/`viewIn` in [`Engine`](../src/main/java/sosdet/Engine.java). [docs/api.md](api.md) says how a mod calls them.
- **No session, almost no change:** until something calls `Engine.begin()`, a hook gives the game's own behaviour. The known exceptions are listed at the top of [docs/hooks.md](hooks.md).

## A session, step by step

1. **The mod starts a session:** `Engine.begin()`, then `aiHost` or `aiPeer`, `localPc`, `ownCity` for own cities, `seed`, `speed`, and `runFreely` or `runUntil`. [docs/api.md](api.md) gives the order around the load.
2. **Every frame,** `GAME.update` (patch `10`) asks `Hooks.stepsFor(frame time × this PC's speed)` how many whole fixed steps to run; the rest carries over.
   - A step is 1/60 s at an agreed speed of 1x or slower, 1/30 s below 2x, and 1/16 s from 2x (vanilla's longest sub-step; the middle band since SOS-42). See [`StepClock`](../src/main/java/sosdet/StepClock.java).
   - A peer never runs past the host's horizon: its last confirmed step plus the log's delay, 30 steps at 1x and up to 400 at high speeds.
   - The host runs at most a lead of steps (the mod's choice) past the slowest PC, learnt from that PC's hashes (`Engine.peerStep`), so the slowest PC sets the pace.
   - Speed only sets how fast a PC runs. A paused PC runs no steps.
3. **`Hooks.stepBegin`:**
   - lifts this PC's unbuilt room plans out of the simulation;
   - enters the simulation random stream, reseeded from the seed and the step number;
   - applies the log entries due at this step: orders, commands, speed changes and the AI general's settings.
4. **The step itself:** the city part, then the world part (patch `12`), each updating the game's resources by the step length; or the battle.
   - The parts and what runs in each: "The step's parts", below.
   - The world part never reads a live city: it reads the city report (patches `13`, `14`, `98`; `GameReport`) and changes the city only through transactions applied exactly once (`sosdet/txn`, `GameTxns`).
   - In own-city mode (`Engine.ownCity`) each PC runs its own human's city, and the world reads each human's reports from that human's PC. The world part runs each human's world half in slot order, with that human as `FACTIONS.player()` (several humans, [ADR 0004](decisions/0004-several-humans.md), [requirements](requirements.md) §2).
   - The lockstep windows stay half a second of real time at every speed (SOS-90): a report applies at least 30 steps after it is taken, more at high speeds, and promises the step its city's next report applies at, at the earliest (`CityReport.nextAt`). Another PC's world runs to the step before without waiting. The host's AI log delay grows the same way; a peer runs to the host's horizon, which never goes back. A frame that waited for another PC counts as held, in the status line and for the speed governor.
   - A removed human stays in its slot, retired (SOS-66, [plan 0007](archive/0007-remove-human.md)). The host logs a REMOVE entry (`Engine.removeHuman`) that carries the step of the last report it read from that human's PC. At the entry's step, by when every PC has that report, the human's battle ends with no result, its regions go free and its armies disband. From then on it runs nothing: `FACTIONS.active()` and every per-human loop skip it (`Hooks.retired`), and the world waits for no more of its reports. Its slices keep their index.
   - A frozen human (SOS-193, [plan 0020](archive/0020-freeze.md)) also stays in its slot: it goes by the same REMOVE entry, marked as a freeze, at one step on every PC, and from it nobody waits for that PC's reports. Unlike a removed human it keeps its capital, every PC reads its city as its last report showed it, and a restart brings it back (`rejoinLoad`, `thawHuman`). A resume can freeze a missing player's human at the start (`freezeHumanAtStart`, [plan 0021](archive/0021-freeze-at-start.md)); for that the world save keeps every playing human's last report too.
   - A carve (`Engine.carve`, `uncarve`, `addHuman`, `carveHumans`; SOS-184 to SOS-189) changes the world's regions between steps on the PC that saves the world, from the generator seeded from the carve layout and the step, and every PC loads the result. Its undo log, `SOSDET_CARVES`, is saved with the world and hashed. See [docs/api.md](api.md), "Carved city-states".
   - Battle jobs run inside the step, not on their threads (patch `30`).
   - Path jobs queued in the step run at its end, before the hash: share 0 on the simulation thread, shares 1 and 2 on path threads, job i always on share i % 3 (patch `35`, `PathWorkers`). Game 71.94's own path workers (`FinderThreads`) get no job in a session; its "big jobs" (the guards' patrol map) run at once on the step's thread (patch `35`).
   - The path component searches are game 71.94's own (`Pathing1D`, which replaced our dense search). The upper levels of a search by tile and a fill with no finder come from exact caches keyed on the graph's version and the upper components' 0/1 flips (patches `37` and `38`, `NearestCache`, `FillCache`; the SyxSpeed plan, stage 2), and a search to a destination looks its five components up once (stage 1b). `wcompverify` runs the uncached search beside every cache hit and counts any difference.
   - A path request with a known destination answers from the start's top component and queues its first leg as a path job for the step's end; the walker waits for it. Since game 71.94 that is vanilla's own code (`SPath`, `SCOMPONENTS.isReachable`, `PathWalker`); our patch `41` is gone, and patch `35` makes the leg a job of the step's end ([ADR 0005](decisions/0005-citizens-on-threads.md)).
   - The entity loop moves each entity between tile lists as it goes, then the grid phase (patch `42`, stage 6b): the step workers (`StepTeam`, size from `sosdet.stepWorkers`, entity k on share k % size) list each moved entity's overlaps and look up the components around the tiles it left and entered; the simulation thread then counts presence and resolves collisions in entity order. An entity that stayed on its tile resolves only its first overlap, as game 71.94's `Grid` does. An entity leaving the grid or moving again first has its held reports made at once (`Grid.sosdetFlush`).
   - The host's AI general keeps its own thread, but writes only to the log (patch `90`).
5. **`Hooks.stepEnd`:** every 30 steps the state hash ([`GameHash`](../src/main/java/sosdet/game/GameHash.java), [`HashLog`](../src/main/java/sosdet/hash/HashLog.java)). It has seven sections: clock, soldiers, divisions, projectiles, entities, world and report (the city report the world part reads, [ADR 0005](https://github.com/FighterX2500/SOSGSGMP/blob/main/docs/decisions/0005-world-lockstep-and-city-world-link.md) in SOSGSGMP). Rooms, stock and stats are not hashed, so a split there shows up in the entities a few steps later.
   - The clock section also holds the human slots and each PC's human, when there are several humans in own-city mode (SOS-46), and marks each retired human (SOS-66).
   - The world section holds the armies, every world entity, region owners, each faction's credits (in own-city mode not a human's), each human's name, ruler name and banner, each faction's overlord and stance with every other faction (not only wars), every NPC king's opinion of each human after slot 0, the raiders, each human's war and rebellion timers and current raider, the deals, tariffs and sieges between humans, the recipes' NPC production boosts, every NPC's goods and production rates, region populations, NPC courts, the global events under way, the regional divisions' reserved conscripts, and the calendar. Hash format 10 (10 added the reserved conscripts, so a recording made before it has to be recorded again; 7 came with several humans; later ones added each PC's capacity to every record; and the running hash after each of the world section's 14 parts, so the PC that finds a desync names the part where the world first differs, `Desync.worldParts()`). When it differs, the desync report lists it part by part, and for factions, regions, NPC courts and NPC stocks item by item.
6. **Between steps** come the UI and rendering. They draw from the cosmetic stream and must never write simulation state (patches `65`, `67`, `98`).

## The step's parts

`GAME.update` runs the game's resources in the order the game builds them: `ScriptEngine`, `TIME`, `Intervals`, `TmpBoosting`, `SETT`, `Armies`, `BattleThreads`, `GCOUNTS`, `WORLD`, `RAIDING`, `EVENTS`, `TOURISM`, `NOBLES`, `FACTIONS`, `EVENT_HANDLER`. Vanilla mixes city and world work in that list, so patch `10` runs it twice a step, once per part, and [`StepParts`](../src/main/java/sosdet/game/StepParts.java) says what runs where ([ADR 0005](https://github.com/FighterX2500/SOSGSGMP/blob/main/docs/decisions/0005-world-lockstep-and-city-world-link.md) in SOSGSGMP). Each part keeps vanilla's order among its own resources.

1. **The step's start** (`Hooks.stepBegin`): the log entries due. A city's commands apply here; the world's wait for the world part.
2. **The city part,** this PC's own city: every resource but `WORLD` and `RAIDING`, a mod's script included. `EVENTS` runs its 9 city events (`CITIZEN`, `SLAVES`, `DISEASE`, `DISEASE_MILD`, `KILLER`, `TEMP`, `ADVICE`, `ACCIDENTS`, `ENGINE`), and `FACTIONS` only this PC's human's own update (tech, titles, levels, price history, inflation). Scripted events (`EVENT_HANDLER`) are the city's: their world marks and world actions travel in the report (B6).
3. **The world part,** in lockstep on a stream reseeded from the seed and the step (`Hooks.stepPart`): it takes this PC's report when one is due, applies the reports now due and their inputs, then the step's world commands (`CommandParts.world`: armies, regions, diplomacy, world battles, sieges, stationing, a local battle's result, raider payments, the player's name and banner). Then it runs `WORLD`, `RAIDING`, the 7 world events (`FACTION_EXPAND`, `FACTION_COLLAPSE`, `FACTION_POPUP`, `FACTION_WAR`, `FACTION_PEACE`, `DIPLOMACY`, `REBELLION`) and the rest of `FACTIONS`: the NPCs, trade, emissaries and diplomacy, and each human's world half with that human current.
4. **The tail** (`Hooks.stepEnd`): the path jobs queued in the step, the transactions the world part queued for this PC's city, then the hash.

A world resync loads the 7 world events, never the city's ones (`GameWorldLoad`).

## The scan's codes

SOS-38's scan of the city↔world boundary gave each crossing a code; `report/Field`, `report/InputKind`, `txn/TxnKind` and the reasons in [docs/hooks.md](hooks.md) use them. They are not the hook map's points in hooks.md's Point column (B7 to B16, E1 to E3), which come from SOSGSGMP's hook map. The full scan, with every site, is [docs/archive/notes/city-world-link-scan.md](archive/notes/city-world-link-scan.md) (history).

| Code | What crosses | How |
| --- | --- | --- |
| A1, A2 | The city's stock per tradable; its trade settings and export and import capacity | The world reads report fields |
| A3 | The treasury | |
| A4 | Population by race and class | |
| A5 | The capital's garrison, its power and whether the city is invaded | |
| A6 | The city divisions that world divisions are made of | |
| A7 | Boosts: every boost value's player value | |
| A8 | Data-driven values and locks (`GVALUES.FACTION`) | |
| A9, A10 | Laws per race (prosecution, war standing, tourism permit); the entry | |
| B3, B5, B7 | The capital's population per race; mercy; the treasury and progress as the city keeps them | |
| B1 | A soldier leaves the city for their world division | The city sends report inputs |
| B2 | Goods into an army's supply | |
| B4 | An invasion's outcome: its listeners, the army stats, a lost invasion's vassalage, the survivors | |
| B6 | A scripted event's world marks and world actions | |
| C1, C2 | Goods bought into the city; goods sold out of it, and army supplies from its stockpiles | The world queues transactions |
| C3 | Credits in and out | |
| C4 | People made in the city: a soldier home or retiring | |
| C5 | City people the world kills or changes: garrison survivors, the relation table | |
| C6 | Invasions of the city and their cancels | |

The scan's other codes (A11, B8, B9, C7 to C9, and D for objects that are both) cross nothing: they stay local, or the engine handles them another way.

## Battles, views and assaults

- **A battle with own cities** (`OwnBattle`): the asked human's PC generates the battle and sends its save (`battleOut`). Every PC loads it at the Engage step (`battleIn`), and each returns to its own city after it. Between humans and allies, each division has an owner (`BattleRoster`, the commanders table).
- **A local battle** (`LocalBattle`, `Engine.localBattles`): a human's battle against an NPC army runs on that human's PC only. Every PC's world keeps stepping, at 1x while one runs, with that human frozen from the freeze step. The result is a command (7964). Another human can watch the battle.
- **A city view** (`View`, `ViewCity`): the viewer's PC freezes at the next report step, takes the owner's city through `viewOut` and `viewIn`, and runs it in lockstep with the owner's. View hashes compare the two. When another viewer joins, every viewer already there loads the owner's new save at that step (`View.rejoinAt`, `viewRejoin`, SOS-151).
- **An assault** (`Assault`): the besieger's Storm starts it. Every other human views the defender's city, so every PC runs that city, and the world is held from the views' freeze to their thaw. It ends held, taken or in retreat. After a taken throne the attacker sets the terms (7973).
- **A restart by vote** (`BattleKey`, `Engine.restartBattle`, SOS-231): the mod runs the vote; the host logs a restart entry (AI log kind 22), which every PC applies at one step or skips alike. A battle every PC runs loads its `__battle` save there, as at Engage. A local battle's PC loads its battle as generated and puts the world it ran into it; the assault's defender loads its city as saved the step the invasion started (`__assaultStart`). Their watchers and viewers load the owner's save from there, as when a viewer joins (`View.rejoinAt`), and every other PC reloads its own world.

## Player input: commands

A player's action never changes state on the PC where it was clicked. It becomes a command that every PC applies at the same step ([ADR 0002](decisions/0002-player-commands.md)).

1. **A hook captures the click,** in the method that commits the action: `if (sosdet.game.cmd.Laws.curfew(...)) return;`. It goes at the UI call site instead when the declaring class is menu-unsafe or on a hot path. `Commands.capturing()` is true only in a session and outside the step, so the game's own calls inside the step run as before.
2. **The command is written with `CmdWriter`:** an id, then ints, booleans, doubles and strings (a long goes as two ints). [`Args`](../src/main/java/sosdet/game/cmd/Args.java) has codecs for rooms, entities, races, divisions, armies and regions.
3. **The host stamps it** for step = last confirmed + the delay (30 steps at 1x, up to 400 at high speeds). Every PC, the host included, applies it at that step, in sequence order.
4. **The applier** (`new Command(id, name, r -> ...)`) decodes the command, re-checks what the UI checked, and calls the game. If its target is gone, it returns false and the command is skipped on every PC alike.
5. **Rules for a command:**
   - Everything the action reads from the clicking PC (rotation, a draft, the typed value, the profile's blueprints) travels inside the command.
   - Sounds, camera moves and windows happen only where `Hooks.issuedHere()` is true.
   - An identical command repeated every frame (a held button) is captured once.

| Ids | Class | What |
| --- | --- | --- |
| 1000s | `Laws` | laws, decrees, technology, immigration |
| 2000s | `Rooms` | room settings, removal, upgrades |
| 3000s | `Employment` | work priorities, employment |
| 4000s | `Military` | divisions in the city |
| 5000s | `Names` | names, banners, nobles, map marks |
| 6000s | `Tools` | placing tools; area-room Build and refurnish, whose plans the `Plan*` classes hold ([ADR 0003](decisions/0003-room-planning.md)); 6100s: copier and blueprints |
| 7000s | `World` | armies, recruiting, regions |
| 7900s | `WorldBattles` | world-battle prompt decisions; 7903: an ally's answer |
| 7950, 7951 | `StepPrompts` | yes/no questions the step asks: 7950 a city's, 7951 a world one, answered by the human asked (SOS-46) |
| 7960s | `MapBattles` | a battle fought on the battle map: Start, Retreat, the victory or defeat panel's Close, Restart (SOS-41; with own cities Restart asks for the players' vote instead, SOS-231); 7964 a local battle's result, 7965 a battle's speed vote, 7966 and 7967 an ally's order and vote in a local battle. A world command whose step falls in the battle is skipped, with a notice to its PC: the battle's end loads the game saved before it, which would undo it |
| 7970s | `Sieges` | a human's sally from its besieged capital, 7970; the attacker's terms, 7973 (SOS-92); 7971, 7972 and 7974 to 7977 are test tooling |
| 8000s | `Diplomacy` | deals, emissaries, an overlord's tribute (8005) |
| 8100s | `HumanDeals` | deals between humans: propose 8100, answer 8101, cancel 8102, tariff 8103, war 8104 (SOS-72 to SOS-74, SOS-77) |
| 9000s | `Events` | event choices, raiders |
| 9100s | `Debug` | the game's developer debug panels in a test session with developer tools on: 9100 a world entry, 9101 a city entry or a popup control ([plan 0024](archive/0024-debug-panels.md), [commands.md](commands.md#the-developer-debug-panels-plan-0024)) |
| 9200, 9201 | `sosdet.ext` | another mod's city and world command: the key, then its arguments ([ADR 0006](decisions/0006-mod-api.md), [modding.md](modding.md)) |

[docs/commands.md](commands.md) lists every player entry point in the game and its status.

**Prompts the step opens** (a world battle, "declare war and besiege?") open on every PC at the same step. Their answer is a command, so game time keeps running under them in a session (patch `65`); otherwise no PC would ever reach the step where the answer applies.

## Code map

| Path | What |
| --- | --- |
| `sosdet/Engine.java` | The API the mod calls ([docs/api.md](api.md)); the records it hands back sit beside it (`Notice`, `Applied`, `ArmyOrder`, ...) |
| `sosdet/Hooks.java` | Every call the patches make into the engine; not for mods |
| `sosdet/Session.java`, `StepClock`, `Streams` | One session's state, the fixed step, the simulation and cosmetic random streams |
| `sosdet/OwnBattle`, `LocalBattle`, `BattleRoster`, `View`, `ViewCity`, `Assault` | Battles, views and assaults: what the mod reads, and the engine's state for each |
| `sosdet/Pacer`, `Resync`, `WorldResync`, `DesyncHold` | The speed governor, and the resync and desync hold states |
| `sosdet/ai/` | The log: `AiLog` (host and peer, stamping, confirmations, the delay: 30 steps at 1x, half a second of real time at higher speeds, SOS-90), `AiEntry`, `CmdWriter`/`CmdReader`, `AppliedLog` (every entry applied or skipped, for the logs, SOS-249) |
| `sosdet/game/` | Everything that touches game classes: `GameAi` (applies log entries), `GameHash`, `GameResync`, `AiHooks`, world fixes; the city↔world link: `StepParts`, `GameReport`, `GameTxns`, `GameSoldiers`, `GameWorldLoad` (the world resync); several humans: `GameHumans` (the human slots, spares, `SOSDET_HUMANS`), `GameEdicts` (the race edicts a human made from an NPC doesn't keep, and their repair at a load, plan 0025), `GameCityDivs`, `GameRelations` (NPC relations per human), `GameEvents` (event timers and raids per human); `ArmyOrders` (every world army order, for the logs); the component search's caches: `NearestCache`, `FillCache`; the regional divisions' reserved conscripts: `GameReserved` |
| `sosdet/txn/` | Transactions: the world's changes to a city, each applied exactly once |
| `sosdet/report/` | The city report the world part reads (`CityReport`, its fields and layout) |
| `sosdet/game/deal/`, `sosdet/game/siege/` | Deals and tariffs between humans; sieges and the assault's terms |
| `sosdet/game/cmd/` | Commands per area, room-plan records (`Plan*`) |
| `sosdet/ext/` | The API for other mods ([ADR 0006](decisions/0006-mod-api.md), [modding.md](modding.md)): `Mods` and the handles a mod registers, `Humans`; `ModRegistry` (the process's registrations, in key order), `CrossingBook` (crossing totals), `SectionFrame`. `sosdet/game/GameMods` holds them in a game: the mods' save sections, the city's and the world's crossing totals |
| `sosdet/hash/` | The hash log and the desync report |
| `patches/` | The game files the engine changes, one patch per topic; [docs/hooks.md](hooks.md) has one row per hook with the reason |
| `rig/` | The test rig: a second mod plus `rig.py`, which runs several game copies and compares them ([rig/README.md](../rig/README.md)); never shipped |

## What causes desyncs, and where each is fixed

Each line is a class of cause found in practice. The patch named holds the fix; [docs/hooks.md](hooks.md) has the details.

| Cause | Examples found | Fix |
| --- | --- | --- |
| **Frame time drives the simulation** | Sub-steps cut from the frame; the battle view updated once per frame | `10` |
| **Threads** | Battle jobs and path finding on wall-clock threads | `30`, `35` |
| | Path threads sharing a static heuristic target and a list's single iterator | `35` |
| | Graphics-thread jobs drawing random numbers | `80` |
| | The AI general sharing a lazy count and a scratch vector with the step | `90` |
| **Random draws** | One shared `RND` | `20` |
| | Visual draws inside the step: tree sway, sound picks skipped at zero volume, light flicker only with the light cycle on, the earthquake's camera shake, the world minimap's colour grit when this PC's render hadn't redrawn the chunk first | `40` |
| | Static initializers drawing whenever their class happens to load | `40`, `50` |
| | Start-up tables from an unseeded stream | `50` |
| | Draws while loading a save | `70` |
| | A message's window built inside the step on one PC only (since SOS-89 a message shows on its player's PC alone): the random text picked when raiders destroy a helping NPC split the world draws by one (SOS-223) | `16` |
| **This PC's settings or view read by the simulation** | Whether the battle view is open; the placement being previewed; the weather-effects setting; where the camera looks (the serial killer) | `60`, `65` |
| | The developer flag; titles from this PC's profile | `98` |
| | Whether this PC shows a world-battle prompt (`UIWBattlePrompt.isBusty`), which held world battles on that PC only (SOS-46 PT2) | `99` |
| **UI or rendering writing simulation state** | Drawing placing floor tiles or bleeding gore | `67` |
| | Caches filled by whoever calls first; caches keyed on the render frame (`VIEW.RI()`) | `67`, `98` |
| | Drafts the UI refills every frame and the step reads (`DIP.TMP`, `RDLevelsTmp`) | `98` |
| | Getters the UI calls that write world state: an army's move remainder (`WPath.moving`), an interceptor's lost target, a region's previous owner, `FACTIONS.active()`'s fresh mark (SOS-46 PT3) | `98`, `99`, `16`, `12` |
| | Lazy world caches rebuilt or stamped outside the world part, and a rebuild inside a loop over the same list resetting its one iterator (SOS-46 PT1) | `15`, `14` |
| | A formation's unused tail carrying this PC's move preview | `66` |
| | The game's "other faction" (`FACTIONS.otherFaction`), which each city's invasion sets and the world save carries but the hash doesn't: the hot-join's NPC slots skipped it, so one PC gave a broken-away region to another slot ([plan 0026](archive/0026-other-faction-per-pc.md)) | `GameHumans` reads it nowhere but `add` (no patch) |
| **The world reading a live city** | Trade stock, credits, population, the garrison, army power, opinion and trust read from this PC's city in the world step; own cities differ per PC | `12`, `13`, `14`, `98`: the city report and transactions (ADR 0005 in SOSGSGMP) |
| **Loading part of a save** | The world resync loaded only the world's sections of a whole save; the game writes one object stream for the whole file, so the skipped city sections broke its back-references, the raiders misread and were regenerated per PC | `GameWorldLoad.save` writes a world-only save (no patch) |
| | A game loaded from an older save keeps that save's build in `GAME.version()`, and the game's loaders branch on it: this build's world file was read by the older layout (game 71.94's emissaries, a campaign carried over from 71.44) | `GameWorldLoad.currentVersion` |
| **State no save holds** | A game loaded whole starts it afresh while a running one goes on, so a view, a battle's return or a resync parts the PCs: the move remainders, the entity pools, the war timer, the courts' days, and whose turn it is to send a soldier home (each PC sent home different men, and every resync split again: a player's looping desync) | `GameWorldLoad.unsaved` carries it to every PC (no patch) |
| **Tick order** | Commands applied before the tick counted up, so they read a tick-keyed cache only this PC's UI had filled | `10` |
| **Static state surviving a load** | Garrison supply sums, a static world generator, static tick keys (race target, employee list) | `98` (`WorldStatics`) |
| **A player action applied at once on one PC** | Every UI setter, tool and dialog | commands: `95`, `96-*`, `97`, `99` |
| **Iteration and maths** | Object-keyed `HashMap` order; `Math` against `StrictMath` | rules only: [determinism.md](../.claude/rules/determinism.md) |

## Measured costs

- **The step** (SOS-106, 2026-10-30: Mogus-72, own-city mode, two copies at 25x on the dev PC): 3.34 ms a step. Citizens (`ENTETIES`) take 59%, the path jobs at the step's end 18%, the rest of the city 7%, scripts 4%, the world 4%, and battle threads, events, the hash and reports 8%. Only citizens on worker threads would move the step much. The path heap (patch `36`) took 13% off the path jobs and 2 to 3% off the step.
- **The SyxSpeed plan** (2026-12-02, Mogus-72, plain city mode, two copies at 25x, `docs/archive/syxspeed-report.md`): the step 3.56 to 3.20 ms (-10%), bit-identical to before; citizens are now half of it and the rig's own per-step hash 15%. A game save takes 1.0 s (was 1.6 s; patch `39` dropped vanilla's two forced collections), and no step after a load takes over 250 ms (the minimap repaints on the load screen).
- **Citizens on threads** (2026-12-02, the plan's stage 6, the same setup, measured in one session against main before the plan): 3.634 / 3.591 to 3.024 / 2.978 ms a step, -16.8% / -17.1% for the whole plan. The same hashes with 1, 3 and 8 step workers and with a second PC.
- **The world resync** (2026-10-24): the world-only save is about 625 KB, saved in 150 to 230 ms and loaded in 115 to 310 ms, the laptop included.
- **Engage** (MB13, 2026-10-24, Mogus-72): the Engage step took 13.9 s: 11.0 s generating the battle (tile map 6.5 s, pathing 1.9 s, settlement 1.5 s, the minimap 0.65 s, armies 0.6 s) and 2.5 s for the two saves. A local battle's generation holds the other PCs about 12.7 s.
- **Two CPUs:** the dev PC and the laptop have shown no maths difference so far; no `StrictMath` change was needed (2026-10-24).
- **Why `StepClock` uses real time times the speed:** vanilla gives a frame at most 1/32 s of game time and slows a PC under 40 frames a second. The laptop draws about 25 and ran below every speed it was given (SOS-42). In a session a frame's game time is its real time times the speed; vanilla's comes back only after a frame over 0.25 s, such as a pause or a load.

## Debugging a desync

- **Reproduce it with the rig:** `python rig/rig.py city --save <file> --copies 3 --speeds 5,7,7 --steps N`. The copies are compared at every step, and all are held at the first difference. Each copy's `desync-c<k>.txt` names the step and the hash section. `--play` lets a person play copy 1.
- **Trace the random draws:** `Engine.traceDraws` and `Engine.drawTrace` show which code drew, step by step.
- **What worked before:** compare whole saves at step 0 and just before the split. If those are identical, the cause is state the save doesn't hold, such as a table filled at class load or a cache. Then look for state written outside the step, or a per-PC value read inside it, using the table above.

## Pitfalls that cost us time

- **The engine compiles against the shipped jar.** It can't use members a patch adds. Patches call into the engine, never the other way round.
- **One patch per game file.** Add to the patch that already owns the file (`grep -l "^+++ b/<path>" patches/*.patch`). Make patches with `python tools/mkpatch.py <patch> <edits.py>`.
- **Menu safety:** the main menu loads every class in the mod jar. A patched class whose static initializer touches `GAME`, `SETT`, `TIME`, `STATS` and the like crashes the menu, and `menuSafetyCheck` fails the build; hook at the UI call site instead.
- **Hook the commit, never a draft:** a deal window that rewrote its draft every frame produced 185,792 commands.
- **Anything that stops this PC's steps deadlocks a command-answered prompt:** a pause (`tmpPause`), or an interrupter whose `update` returns false (VIEW then gives the game no time).
- **Inputs redraw every frame:** with the 30-step delay a typed "12" came out as "02" (`GInputInt`).
- **Build levels:** the engine compiles with `--release 21`. The rebuild of the game's own source uses `--release 16` and `-proc:none`, so it matches the shipped jar byte for byte.
- **Environment:** never rebuild while a rig run is live, because the build swaps jars under the running copies. On Windows, never run `cmd /c` from Git Bash (it hangs).
- **A fresh process never matches running copies:** a save resumed in a fresh process differs from copies that keep running from the first step, with or without a carve (rig runs CV5, CV6; the world-load spike found the same). An in-place load is not transparent, so every PC loads, never one alone.
- **Refurnish plans:** between steps a refurnish plan puts the placer's room on the site's tiles, a room with no icon, degrader or `remove()`. Closing the room tool ends the plan (`Refurnish.leave`), which keeps `UIRoom.hover`, `Deleter.place` and the default tool's Ctrl-click unreachable while a plan is down: they would throw or clear the plan outside the step (SOS-181; the rig's `plan-switch-tool` checks it). Keep it that way. Known cosmetic glitches under a plan: phantom piles in pastures and orchards, a hunter's gore count, and zeros in the room panel.

## Checking a change

- `gradlew.bat build` runs the tests and the byte-for-byte checks. It also fails if any static initializer the game runs draws from `RND`, directly or through what it calls (`staticDrawCheck`).
- Unit tests only for logic that needs no game.
- Anything inside the step needs a rig run with several copies at different speeds.
