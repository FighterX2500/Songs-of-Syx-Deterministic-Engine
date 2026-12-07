# 0024: the developer debug panels in test sessions

The engine's half of SOSGSGMP's plan [`docs/plan/debug-panel-sync.md`](https://github.com/FighterX2500/SOSGSGMP/blob/main/docs/plan/debug-panel-sync.md) (approved by the owner 2026-12-07; its section 5 holds the decisions D1 to D5). That plan is the source of truth for the scope; this file holds the engine's design, the class of every entry with its reason, and the state. Branch `debug-panels`.

Stages here: 2 (the engine's API call), 3 (entry capture and the entry table), 4 (the popup controls), 5 (the placers).

## Design

- **The switch:** `Engine.devTools(boolean)`, per session (`DebugPanels`, made at first use by `Session`), off by default. Without a session the panels are vanilla; in one with it off every click is refused with a notice.
- **The hooks** (patch `93-debug-panels`):
  - each panel's private `get(name, ACTION)` sets the button's click action to the engine's `DebugEntry` around the entry's action; `get(name, BOOLEAN_MUTABLE)` does the same for a checkbox, whose `clickA` now only flips it (the click action sets the toggle, so the order is vanilla's: flip, then set);
  - the world and city panels' `add(PLACABLE)` overloads mark their arming action with its tool (`Debug.placer`), so a placer is known by its button, whatever its label (some hold race, resource or mineral names, which the game may translate);
  - `IDebugPanelAbs`'s constructor hands the panel's map to `Debug.panelBuilt` before it clears it: every entry learns its panel and key, and the session keeps the panel's entries by key (`ClickableAbs.clickAction` read by reflection, one field). A game's load builds the panels again.
  - the event engine popup's Expire and rows, and the weather panel's sliders (`UIEventDebug`, `UIWeather`).
- **A click** (`Debug.click`): no session, vanilla's click. In one: refused with a notice (beside the mouse for a few seconds, `VIEW.timeBox`, this PC only; the full-screen prompt the first rounds used held this PC's steps, and every PC with them: rig run DBG9) when developer tools are off, the entry is off, or (for a command) this PC only watches or can't send now; a local entry or a tool's arming runs at once; a world or city entry becomes command 9100 or 9101.
- **The command** (`DebugClick`): panel, key, this PC's click counter (a second click on one entry is not dropped as `AiLog`'s repeat), kind (press, toggle with its value, popup control with its name, a text and two numbers). Kind 3 is kept for stage 5: the tool kind, its area as a `TileArea` (as `Tools.multiPlace` writes it) and the placer's options, keyed by panel and entry key so the applier finds the tool through the session's entries (`DebugEntry.placer`).
- **The applier** (`Debug.apply`): 9100 in the world part, with the issuing human current (`GameAi.worldPart`); 9101 at the step's start where `Hooks.cityCommandHere` (the clicker's PC, a viewer's). It finds the entry by panel and key in this PC's kept entries, re-checks its class and kind, and runs vanilla's action or sets the toggle; skipped alike on every PC when the entry is missing or its class differs.
- **Viewers** (D4): a viewer's PC is watch-only and `AiLog` drops its commands; the click is refused with a notice before that, so it isn't lost silently. Local entries still run there.
- **API for the mod's sweep** (stage 6): `Engine.devEntries(panel)` lists the entries as `DevEntry` (key, kind, class), `Engine.devPress(panel, key)` presses one through the click's own path.

## The entries and their classes

The inventory is every `IDebugPanel.add`, `IDebugPanelWorld.add`/`addClear` and `IDebugPanelSett.add` in the V71.44 source (166 call sites; the loops make about 180 entries). `DebugEntries` lists every key by name, two families by prefix (`king message test: <king file>`, `convert to: <religion>`), and every placer by its button. The rig's `debugkeys` fails a run on any key the table doesn't know.

The world part never reads a live city: the treasury, the level, technology, nobles, scripted events and boosts are the city's in a session (reports A3, A7, the city part's `FACTIONS` update). So an entry that changes them is CITY, even when its button is on the general panel.

### World (a command in the world part, as the human who clicked)

- `factions prime`, `trade reset`, `trade all`, `trade debug`: NPC stockpiles, credits and trade; `trade debug` also redraws the NPC production boosts (`randomizeAIBoosts`), which are hashed world state, so it can't be local although it mostly logs.
- `total war`: `DIP` stances of the human `FACTIONS.player()` is, the clicker in the world part.
- `faction bonus max test`, `king message test: *`: they only log, but they read NPC boosts and build king texts; in the world part they touch no lazy cache outside it.
- The raider entries (`raider event`, `spawn`, `appear`, `appear cap`, `clear`, `mess`, `next step`, `raiders reset`, `raider region spawn`): raids are per human (patch 16). They used `RAIDING`'s slot-0 fields (`current`, `entry`, `util`) and `RaidingCurrent`'s own timer; patch 16 now has them use `current()`, `entry()` and `util()`, the human `FACTIONS.player()` is, and `raider next step` the current human's timer. `raiders reset` resets the shared pool and every human's raid, as vanilla's one. `raider mess` builds a raider (people stats, random draws) and sends eight messages: in the world part the messages show on the clicker's PC only (`Hooks.messageHere`).
- The booster entries, `diplomacy + 10000` (and its duplicate), `noble galore` and `unlockrooms`: vanilla's boosters are worth something for any Player, which in a session is every human. `diplomacy + 10000`'s was also a value made after the city report's layout, which the world part (emissaries) reads it from: with several humans the engine stopped the game (rig run DBG1, below). Each now goes through `Debug.boost` (patches 98, 96-cmd-names, 96-cmd-laws): in a session a booster worth 1 for the human who clicked only (`DebugBoost`). As world commands every PC adds the same boosters at one step, and the world part reads their value live (`Debug.everyPc` in `Hooks.reportBoost`): it reads no city. No save holds a booster, and a load builds a new game on the PCs that load (a view's viewer, a local battle's PC), so the game's `DebugBook` lists them, saved with the world (section `SOSDET_DEBUG`, `GameDebug`, in `GameWorldLoad.KEYS`), and the section's load puts back what the game doesn't hold. A resume, a hot-join (a fresh session on the joiner), a world resync and a view therefore all hold them. A viewer who loads the owner's city therefore holds them too, so a view can't split on them (they were city commands before, and a viewer's load dropped them). `unlockrooms` also raises the clicker's technologies to their top (`FACTIONS.player().tech().levelSet`): in the world part that is the live city on the clicker's PC and a viewer's, and the clicker's Player elsewhere, which nothing there reads (the world reads a human's unlocks from its report).
- The light test's slider (patch 40-cosmetic): it replaces the light's time source, and `Light.nightIs` drives the city's AI (sleep, crime, prisoners, children). Each move is a world command (a popup control, key `light test`, control `set`), so every PC's light has the same time of day, every city's AI and its viewers' alike; it is in the same `SOSDET_DEBUG` section, so every load keeps it. Opening the popup no longer resets the time to 0 in a session, as vanilla does: the slider shows the session's time.
- `generate paths`: vanilla's generation rebuilds the world's path graph from the regions and roads, and drops the path steps the carved city-states' links added (`SOSDET_CARVES` records them). After it, the engine puts those steps back from the carve book and builds the path components again (`GameCarve.relinkAfterPathsGenerated`), on every PC in the world part, so every carve stays linked and its undo stays true. The roads, which generation doesn't clear, stay as they are.
- `rebellion`, `conscripts 1000`: the clicker's realm and conscripts. `mercs randomize`, `init_regions`: world data. `path test`: the world's path finders, with random draws and timing logs.

### City (a command where the clicker's city runs)

- `add credits`, `add credits+` (and their `i` duplicates: every human's Player registers them, and the panel keeps the first and the last), `increase level`: they acted on the Player object that built them, which in a session is a spare's or slot 0's, not the clicker's. Patches 12 and 15 now act on `FACTIONS.player()`: in the city part the city's human (and `unlockrooms`' technologies, patch 96-cmd-laws, the same way; see "World").
- `spawn next event` (`EventGeneral`, the city event `ENGINE`), `checkdivisionspotorder` (walks the city's or the battle's soldiers; logs).
- The city panel's events, invasions, people, diseases, insanity, religion, happiness (`happiness++` and the slaves' duplicate: the city panel's `put` doubles a repeated key, `happiness++happiness++i`), tourism, jobs, weather (`weather drought`) and the generators `growth test` and `generate road`.
- `comp debug` and `crimes_test_toggle` flip flags that the city's step reads (`SCOMPONENTS.update` rewrites tiles at random; crime commits at once), so they are commands although they look like switches. Vanilla doesn't save them; the city's section `SOSDET_DEBUG_CITY` (`GameDebugCity`, the city's only, loaded ahead of the settlement) does, so a view's load gives the viewer the owner's flags and the viewer's own load at the view's end gives its own back.
- `find safety`, `unreserve everything`, `maintenance ana`: they run the city's path finders, reserve and unreserve goods, or read recipe rates; in the step on the PCs that run the city they stay alike there.

### Local (runs at once on this PC)

- Screen, sound and log only: `show stats`, `hideui`, `garbage collect`, `profile` (never shown: added after the panel is built), the audio entries, the battle overlays (`battle general debug` and the rest flip render flags), `event engine`, `values`, `production & trade panel`, `send message`, `toggle fow` (render only since the engine's `seer`), `path overlay`, `region visuals`, `rd check pop`, `yearly finansials`, `prort`, `availability`, `2100 paths/s` (read by nothing), `path comps show`, `light test` (opens its slider; the slider is a world command), `path comp` and `path compare astar` (developer only) (actions, not placer overloads, that arm tools which only find and draw paths: their placements change nothing, so they stay this PC's), `show patrols` (a render flag and the camera), `terrain test`, `ground: set color`, `weather`, `portraits`, `show roomjobs`, `path per test` (developer only: `SFINDERS` makes it only with the launcher's Developer setting, so a city command for it would apply on the clicker's PC and be missing on a viewer's; its path searches undo their reservations, and outside the step its random draws are the cosmetic stream's, so it changes no state).
- Random draws: outside the step `RND` draws from the cosmetic stream (`Streams.pick`), and every step reseeds the simulation stream from the seed and the step, so a local entry's draws (`terrain test`'s height maps, for one) can't shift a step. The entries the plan named for this check (`raider mess`, `king message test`, `path test`, `find safety`, `terrain test`) are all in the step now but `terrain test`, which draws only for its own panel.

### Off (refused with a notice)

- The owner's (2026-12-07): `crash`, `reload assets`, `regenerate settlement`, `battle threads pause` and `unpause`, `battle general pause` and `unpause`, `video maker`, `steam achieve`, `steam achieve_all`, `steam achieve_clear`, the six world battle tests (`battle create`, `assist`, `laststand`, `sally`, `siege`, `conquer`), `place division`, `place division enemy`.
- Nothing else (owner rule, 2026-12-07: anything else that crashes or splits is fixed). The first round had `light test` and `generate paths` off; both work now (see "World").
- Any key the table doesn't know (another mod's entry).

### Placers

Every entry from an `add(PLACABLE)` overload arms its tool at once, on this PC. Each placement with the tool is a command (`DebugPlacements`, patch 93 on the four point tools, and `Tools.multiPlace` for the area tool): a world map placer's a world command, applied in the world part as the human who placed (the terrain painters, the army spawners, `army debug`, `world path`); a city placer's a city command (the six world battle tests and the two division placers are off, the owner's). The command carries:

- the tool: an area drag (the placer type and the area's tiles as a `TileArea`), a pixel point (the point tool repeats while the button is held: one command per pixel it moves to), a tile, a single tool's start tile (every PC runs the flood fill from the same map), a fixed tool's tile with its rotation and size;
- which placer placed: the entry's, or its undo, which the tool swaps in (the undo button or key);
- the placer's option buttons (`getAdditionalButt`: climate, ground type, water depth, kill cause, resources and the rest), one character each, refreshed from the placer's state (`renAction`). The applier clicks the buttons (`clickA`, refreshing after each) until they show the sender's selection, places, then clicks them back to its own: a radio group and a set of toggles both end right, with no code per placer. A control that holds no selection (the projectile's ammunition dial, unused by its placement) is skipped;
- the two-click placers, `projectile` and `projectile mass`: their first click only notes the point and arms a second tool, on this PC; the second tool's placement is the command, with both points (the first from the placer's `sx` and `sy`, reflected), and the applier sets the first point before it places.

Only a tool a panel armed places as a debug command (`DebugArming`; owner review, 2026-12-07): each tool's `activate` tells the engine which placer it takes up, and a tool stays armed while it swaps to its entry's undo or second tool and back. The same placer armed by other UI places as vanilla: the city panel's `complex: landing party` is the landing view's own landing party, and matching by identity refused every landing in a session (the review's blocker). A debug drag that can't be sent now is refused with a notice rather than placed here. If the applier's option buttons can't be brought to the sender's selection, it stops the game with a message rather than place with this PC's options.

The applier replays the tool's own placement as vanilla's tool runs it (its checks, then each tile), and skips alike on every PC when the placement no longer fits. A tool that is no debug entry's places as vanilla, and `Tools.multiPlace`'s own tools keep their command (6000).

Decided here (the owner delegated these, 2026-12-07): `Engine.devPlace` places over a rectangle as the sweep's one call for every tool kind (an area tool drags over it, a point tool clicks the first tile's centre, a two-click placer clicks the first tile then the last); the options travel as the buttons show them rather than per-placer codecs, so a placer added by a mod needs nothing new; the placement's class follows the panel, not the placer.

### Popup controls (stage 4)

- `event engine`: Expire and a row (an event forced) are city commands: scripted events are the city's (`EVENT_HANDLER`). The forced event is named by its index and key (`EVENT_HANDLER.read`). The popup listing what it picked is an action the row hands the engine (patch 93): the clicking PC keeps it by its click number, and runs it when the command applies there (`Hooks.issuedHere`), after the event is set. Other PCs show nothing; the action only builds a window.
- `weather`: each slider is a city command with the weather's index and value; a slider counts no clicks, so a value repeated every frame is dropped as `AiLog`'s repeat.
- `light test`: its slider is a world command, as the weather's (see "World").

## Open points

- Developer-only entries (`reload assets`, off; the city path tests from `SFINDERS`, local) exist only on a PC with the launcher's Developer setting on; none is a command now.
- `init_regions`, the invasions and the generators were checked only by the rig run below (no crash, the world alike); their effect on a viewer's copy needs the mod's view check (stage 6).
- The saved debug state is checked by the rig through a world resync and a view (below); a hot-join and a resume load the same sections, checked by reasoning and the codec's round trip.
- A placement's option buttons are synchronised through their `renAction` and `clickA`; a placer whose buttons don't show its state in `renAction` would place with this PC's option. All the vanilla placers' do.
- The world placers paint terrain and spawn armies; vanilla doesn't rebuild the world's paths after painting, and neither does a session: the paths stay as they were, the same on every PC.

## State on 2026-12-07

Commits on `debug-panels` (stages 2 to 4, not pushed):
- `acab32f` Engine.devTools: the developer tools switch for test sessions
- `3e7241b` Debug panel clicks become commands by the entry's class
- `d13bc9e` Debug panels: the event engine's and the weather's popup controls
- `d4a6941` Tests for the debug panel commands, and the rig's debug actions
- and this docs commit.

Tests:
- `gradlew.bat build`: passes (the byte-for-byte checks, `menuSafetyCheck`, `staticDrawCheck`); 498 unit tests, 0 failures, 10 of them new (`DebugClickTest` 4, `DebugEntriesTest` 6).
- The first two commits compile on their own (`compileJava`).
- Rig, `python rig
ig.py city --tag DBGn --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade --copies 2 --humans 2 --steps 9000 --cmds @rig/cmds/debug.txt` (each copy a human, in own-city mode; each turns developer tools on, lists the panels, presses every world entry of the general and world panels twice, every city entry in its own city once):
  - DBG1: `debugkeys` found two keys the table lacked (`happiness++happiness++i`, `path comp`; added). Copy 1 crashed at the first city sweep: `IllegalStateException: the world part read Emissaries$12$1 live` (`Session.reportMiss` < `Hooks.boostOf` < `Player.boostableValue` < `Boostable.get` < `Emissaries.penaltyMul` < `Emissaries.update`, the world part), from `diplomacy + 10000`'s booster. Fixed (patch 98, `DebugBoost`, the entry a world command; see "World").
  - DBG2 (that entry off for the run): no crash, the world identical at all 9,000 steps; the runner's own summary failed on a bug in the `debugkeys` check (fixed). `comp debug` left on walls random tiles at every update and slowed the copies to about 25 steps a second; the sweep now presses it a second time.
  - DBG4, the final code: `RESULT: all copies identical to step 9000; engine hashes agree`; 300 hashes compared on each copy, 0 missed, no engine desync; 157 commands applied on each copy, 0 skipped; `reportMisses` 0; no crash file; 0 keys missing (general 52, world 35, city 300 entries).

Not checked by a run: a viewer's copy of a city under city entries (the rig has no views; the mod's sweep, stage 6, asks for one), the popup controls (the rig presses buttons through `devPress`, not the popups' controls), the toggles (every vanilla toggle is local), the notices (no click is refused in the sweep), and the diplomacy boosters put back after a load.

## State on 2026-12-07, second round

The owner's rule, again: only the owner's exclusions are off; anything else that crashes or splits is fixed. The owner delegated the decisions for the rest of this work; each is recorded above, where its entry is, and here.

Commits:
- `0bfe671` Debug panels: the entries that split or were off now work
- `332fd03` Debug panels: a placer's placements are commands
- `31ac666` Tests for the placements and the fixed entries; the rig places and uses popups
- and this docs commit.

Decisions:
- The booster entries (`diplomacy + 10000`, `noble galore`, `unlockrooms`) are world commands with boosters for the clicker only, kept in the session and put back after a load, rather than city commands carried in a view's city: a later viewer gets them from its own session, and no view format changes.
- The light test's slider is a world command: the light is one per process, read by every city's AI, so every PC sets it; a city command would have left a viewer's own city with another PC's time of day.
- `generate paths` runs vanilla's generation, then puts the carved city-states' path steps back from the carve book; their roads stay, as generation doesn't clear roads.
- A forced event's info popup runs on the clicking PC when its command applies; nothing of it is in the step's state.
- Placements: one generic codec for every tool, the options as the buttons show them (no code per placer), the class by panel, and `Engine.devPlace` over a rectangle for the sweep.
- `path comp` and `path compare astar` stay local: their tools only find and draw paths.

Tests:
- `gradlew.bat build`: passes; 501 unit tests, 0 failures (13 for the debug panels). The fixes' commit compiles and passes the debug tests on its own.
- Rig DBG5, the same command as DBG4 with `debugplacesweep` and `debugpopups` added: `RESULT: all copies identical to step 9000; engine hashes agree`, no crash file, 0 unknown keys; but the run's waits put the popups past step 9,000, so they never applied.
- Rig DBG6, the waits cut to 5 s (`rig/cmds/debug.txt` as committed): `RESULT: all copies identical to step 9000; engine hashes agree`; 300 hashes compared on each copy, 0 missed, no engine desync, no crash file, 0 keys missing (general 52, world 35, city 300 entries); 716 commands applied on each copy, 80 skipped (placements that no longer fitted, on the PC that runs the city). Every world entry pressed four times (20 general, 6 world), the city entries once in each copy's own city (7 general, 34 city), every world placer (19) near each capital and every city placer (252) near each throne, the weather and light sliders, a forced event (its popup opened on the clicking copy) and Expire, all before step 5,709.

Not checked by a run: a viewer's copy (the rig has no views; the mod's sweep, stage 6, asks for one), the boosters and the light put back after a load (no load follows a click in the rig), a placer's options other than the defaults (the sweep doesn't click option buttons), the undo placers, the point tool's repeat while held, and the refusal notices.

Next: the mod's stages (the switch, the buttons, the sweep driver) and the acceptance run.

## State on 2026-12-07, review fixes

An independent review of the engine's branch found the items below; each is fixed in a commit of its own (the owner delegated the decisions; each is recorded here and above).

Commits (after a rebase onto main):
- `893f1a0` item 9: two comments that named old cards reworded (and the commands table's row, in the docs commit).
- `e925f68` item 4: `path per test` is local (developer only; it changes no state outside the step).
- `fcc8a9d` item 1, the blocker: only a tool a panel armed places as a debug command (`DebugArming`, each tool's `activate` hook). The landing view's landing party, the same object as the city panel's `complex: landing party`, places as vanilla again; matching by identity had refused every landing in a session. `DebugArmingTest` covers it.
- `cb44c5b` item 10: `Engine.toolClickAt(int tx, int ty)`, test tooling: the armed point tool's click at a tile, through the same hooks (patch 93's `sosdetClickAt`), for the mod's autopilot to land with the landing party as a player.
- `ceac8e0` item 6: a debug area drag that can't be sent now is refused with the notice instead of placed here.
- `6eccb32` item 5: option buttons that can't take the sender's selection stop the game with a message.
- `2b8c14b` item 7: a skipped forced event drops its popup.
- `bee0460` item 2: the boosters and the light's time are the world save's section `SOSDET_DEBUG` (`DebugBook`, `GameDebug`), so a hot-join's fresh session, a resume, a world resync and a view hold them; decided over a session list, which a later PC never had.
- `43f2d6b` item 3: the city's debug flags are the city's section `SOSDET_DEBUG_CITY` (`GameDebugCity`).
- `f8d9620`: a refusal is a timed message by the mouse (`VIEW.timeBox`), not the full-screen prompt, which holds this PC's steps and every PC with them until dismissed (decided while looking at the view stall below; kept as the better notice).
- `4c64559`: the rig's `debug-load.txt`.
- and this docs commit.

Tests:
- `gradlew.bat test assemble` and `build`: 507 unit tests, 0 failures (debug panels: 19). The commits for items 1, 10, 7, 2 and 3 compile and pass the debug tests on their own.
- Rig DBG7 (`rig/cmds/debug.txt`, 2 copies, 2 humans, 9,000 steps, all fixes but the notice): `RESULT: all copies identical to step 9000; engine hashes agree`; no crash file, 0 unknown keys; 717 commands applied per copy, 80 skipped.
- Rig DBG8 (`debug-load.txt`, `--world-resync 6000 --view 7000:2:1:8500`): `RESULT: all copies identical to step 9000; engine hashes agree` across the world resync, which loads the world save with `SOSDET_DEBUG` after the booster presses; the view was cancelled ("A battle prompt is open", from the spawned enemy armies), so it checked nothing.
- Rig DBG9 and DBG10 (the view moved to 2400 to 3800): both copies stalled right after the view began (the host held at step 2469, the viewer at 2509, frames running with no game time); stopped. DBG10 had the timed notice, so the notice wasn't the cause. Slices that passed: DBGV1 (a view, no debug commands), DBGV2 (the general panel's world entries, then the view: 33 view hashes compared, identical), DBGV3 (the city sweeps with `comp debug` on and off, then the view: 34 compared, identical). The world panel's sweep with the view (DBGV4) was stopped unfinished: the owner deferred the hunt.

Open points:
- A view during the world panel's sweep stalled in DBG9/DBG10; not investigated (owner, 2026-12-07). The mod's acceptance run before this round had views during full sweeps with no stall.
- The city flags' view check (DBG9/DBG10's purpose) didn't run, for the stall: checked by the codec's round trip and reasoning only. So is a hot-join's load of `SOSDET_DEBUG`.

## State on 2026-12-07, after the acceptance run and the second review

- **Booster count after a view's end (the mod's acceptance run, `dpacc2.log`):** a PC whose view ended reported 7 boosts fewer than the host ("BOOSTS: 1439 here, 1432 on Local's PC"). The city report's layout counted every booster's value, the debug boosters' too, and a PC builds the layout when it loads: the viewer built it from its own city save, made before the host's presses, ahead of the world load that puts the boosters back. Fix: the layout leaves debug boosters out (`GameReport`); the world part reads them live anyway (`Debug.everyPc`). Every load path still ends with the same boosters: the world save's `SOSDET_DEBUG` is loaded at a view's start (the owner's full save) and end (the world the viewer ran, after its own city), a world resync, a hot-join, a resume and a battle's loads. Decided over re-applying a session list at every load's end: the world save is the one source every PC shares, and the layout was the only thing that saw the order.
- **Second review (code review, high), each fixed:**
  - E1: `devPlace` refuses a rectangle off the map (`UNKNOWN`); the appliers skip a placement off its map, every PC alike; the fixed tool's footprint must lie on the map.
  - E2: a tool put away and armed afresh from other UI is no longer the panel's (`ToolPlacer.activate` marks a fresh arming, patch 93); `DebugArmingTest` covers undo, Esc, then the landing party in the same tool manager.
  - E3: a two-click placement's applier puts this PC's own first point back after it places.
  - E4: after the carve relink, vanilla's `validateInit` runs on the relinked graph, as after its own generation.
  - E5: kept forced-event popups are dropped at every load, resync and view switch, and when the command is skipped anywhere in its applier.
  - E6: `PlacableFixedTool` sends a debug placement only after its own checks pass (`init`, `placableWhole`, `placable`), as the other tools do.
  - E7: a bad saved light time is an `IOException`, as the codec's other checks.
  - E8: a refusal repeated every frame (a held slider, a drag) shows once (the same notice not again within 2 s); a point tool's drag sends a placement only when it reaches another tile.
  - E9, E10: `GameHumans.debug()` below `titles()`; `devPlace` takes the send's result; `Hooks`' two debug-booster branches folded into the miss check.
- Tests: `gradlew.bat test assemble` and `build` green, 508 unit tests, 0 failures. Rig DBGV5 (2 copies, 2 humans, 5,000 steps; copy 2 views copy 1's city from 960 to 2670 while copy 1 presses the general panel's world entries twice, at 2082 and 2248): `RESULT: all copies identical to step 5000; engine hashes agree`, 166 hashes compared, the report layout's boosts 1432 on both copies after the view's end, 0 report misses.

