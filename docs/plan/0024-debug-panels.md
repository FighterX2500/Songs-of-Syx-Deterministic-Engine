# 0024: the developer debug panels in test sessions

The engine's half of SOSGSGMP's plan [`docs/plan/debug-panel-sync.md`](https://github.com/FighterX2500/SOSGSGMP/blob/main/docs/plan/debug-panel-sync.md) (approved by the owner 2026-12-07; its section 5 holds the decisions D1 to D5). That plan is the source of truth for the scope; this file holds the engine's design, the class of every entry with its reason, and the state. Branch `debug-panels`.

Stages here: 2 (the engine's API call), 3 (entry capture and the entry table), 4 (the popup controls). Stage 5 (placers) is next and separate.

## Design

- **The switch:** `Engine.devTools(boolean)`, per session (`DebugPanels`, made at first use by `Session`), off by default. Without a session the panels are vanilla; in one with it off every click is refused with a notice.
- **The hooks** (patch `93-debug-panels`):
  - each panel's private `get(name, ACTION)` sets the button's click action to the engine's `DebugEntry` around the entry's action; `get(name, BOOLEAN_MUTABLE)` does the same for a checkbox, whose `clickA` now only flips it (the click action sets the toggle, so the order is vanilla's: flip, then set);
  - the world and city panels' `add(PLACABLE)` overloads mark their arming action with its tool (`Debug.placer`), so a placer is known by its button, whatever its label (some hold race, resource or mineral names, which the game may translate);
  - `IDebugPanelAbs`'s constructor hands the panel's map to `Debug.panelBuilt` before it clears it: every entry learns its panel and key, and the session keeps the panel's entries by key (`ClickableAbs.clickAction` read by reflection, one field). A game's load builds the panels again.
  - the event engine popup's Expire and rows, and the weather panel's sliders (`UIEventDebug`, `UIWeather`).
- **A click** (`Debug.click`): no session, vanilla's click. In one: refused with a notice (`VIEW.inters().fullScreen`, this PC only) when developer tools are off, the entry is off, or (for a command) this PC only watches or can't send now; a local entry or a tool's arming runs at once; a world or city entry becomes command 9100 or 9101.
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
- `diplomacy + 10000` (and its duplicate): a booster on diplomacy points. Vanilla's value was 1 for any Player, which in a session is every human, and made after the city report's layout, which the world part (emissaries) reads it from: with several humans the engine stopped the game (rig run DBG1, below). Patch 98 now gives it `DebugBoost`, 1 for the human who clicked only; as a world command every PC adds the same booster at one step, and the world part reads that value live (`Debug.everyPc` in `Hooks.reportBoost`): it reads no city. No save holds a booster, and a load builds a new game on the PCs that load (a view's viewer, a local battle's PC), so the session counts these boosters per human and `Hooks.loadEnd` puts back any a load lost (`Debug.afterLoad`).
- `rebellion`, `conscripts 1000`: the clicker's realm and conscripts. `mercs randomize`, `init_regions`: world data. `path test`: the world's path finders, with random draws and timing logs.

### City (a command where the clicker's city runs)

- `add credits`, `add credits+` (and their `i` duplicates: every human's Player registers them, and the panel keeps the first and the last), `increase level`, `unlockrooms`: they acted on the Player object that built them, which in a session is a spare's or slot 0's, not the clicker's. Patches 12, 15 and 96-cmd-laws now act on `FACTIONS.player()`: in the city part the city's human. `unlockrooms`' boosters go on the shared tech currencies, as vanilla's.
- `noble galore`: boosters on the nobles' global boostables (`BValue.VALUE1`), read for the city's population class only, in the city part and the UI; only the clicker's city gains. `unlockrooms`' boosters are on the technology currencies, read by `PTech` alone (the city part).
- `spawn next event` (`EventGeneral`, the city event `ENGINE`), `checkdivisionspotorder` (walks the city's or the battle's soldiers; logs).
- The city panel's events, invasions, people, diseases, insanity, religion, happiness (`happiness++` and the slaves' duplicate: the city panel's `put` doubles a repeated key, `happiness++happiness++i`), tourism, jobs, weather (`weather drought`) and the generators `growth test` and `generate road`.
- `comp debug` and `crimes_test_toggle` flip flags that the city's step reads (`SCOMPONENTS.update` rewrites tiles at random; crime commits at once), so they are commands although they look like switches.
- `find safety`, `path per test`, `unreserve everything`, `maintenance ana`: they run the city's path finders, reserve and unreserve goods, or read recipe rates; in the step on the PCs that run the city they stay alike there.

### Local (runs at once on this PC)

- Screen, sound and log only: `show stats`, `hideui`, `garbage collect`, `profile` (never shown: added after the panel is built), the audio entries, the battle overlays (`battle general debug` and the rest flip render flags), `event engine`, `values`, `production & trade panel`, `send message`, `toggle fow` (render only since the engine's `seer`), `path overlay`, `region visuals`, `rd check pop`, `yearly finansials`, `prort`, `availability`, `2100 paths/s` (read by nothing), `path comps show`, `path comp` (an action, not a placer overload, that arms a two-click tool which only finds and draws a path; stage 5 may carry its two points), `show patrols` (a render flag and the camera), `terrain test`, `ground: set color`, `weather`, `portraits`, `show roomjobs`.
- Random draws: outside the step `RND` draws from the cosmetic stream (`Streams.pick`), and every step reseeds the simulation stream from the seed and the step, so a local entry's draws (`terrain test`'s height maps, for one) can't shift a step. The entries the plan named for this check (`raider mess`, `king message test`, `path test`, `find safety`, `terrain test`) are all in the step now but `terrain test`, which draws only for its own panel.

### Off (refused with a notice)

- The owner's (2026-12-07): `crash`, `reload assets`, `regenerate settlement`, `battle threads pause` and `unpause`, `battle general pause` and `unpause`, `video maker`, `steam achieve`, `steam achieve_all`, `steam achieve_clear`, the six world battle tests (`battle create`, `assist`, `laststand`, `sally`, `siege`, `conquer`), `place division`, `place division enemy`.
- Added here, open points for the owner:
  - `light test`: its slider replaces the light's time source, and `Light.nightIs` drives the city's AI (sleep, crime, prisoners, children). Only this PC's slider moves it; carrying it would need a new popup control like the weather's.
  - `generate paths`: rebuilds the world's path graph from slot 0's capital, which drops the carved city-states' roads and path steps that `SOSDET_CARVES` records.
- Any key the table doesn't know (another mod's entry).

### Placers

Every entry from an `add(PLACABLE)` overload arms its tool at once, on this PC; the placement is still the tool's own, local (`Tools.multiPlace` leaves tools it doesn't know to vanilla), until stage 5.

### Popup controls (stage 4)

- `event engine`: Expire and a row (an event forced) are city commands: scripted events are the city's (`EVENT_HANDLER`). The forced event is named by its index and key (`EVENT_HANDLER.read`); the popup listing what it picked stays shut in a session.
- `weather`: each slider is a city command with the weather's index and value; a slider counts no clicks, so a value repeated every frame is dropped as `AiLog`'s repeat.

## Open points

- `light test` and `generate paths` are off (above); the owner may want `light test`'s slider carried instead.
- Developer-only entries (`reload assets`, the city path tests from `SFINDERS`) exist only on a PC with the launcher's Developer setting on. A city command for one applies on the clicker's PC and is skipped on a viewer without it. The mod's plan keeps the Developer setting off in test sessions.
- `init_regions`, the invasions and the generators were checked only by the rig run below (no crash, the world alike); their effect on a viewer's copy needs the mod's view check (stage 6).
- Boosters added by `noble galore` and `unlockrooms` are not saved, as in vanilla: a load drops them (city state only; a viewer's copy of the city loses them while the owner's keeps them). `diplomacy + 10000`'s are put back after a load (above); the rig run has no load after a click, so that path is checked by reasoning only.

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
- Rig, `python rigig.py city --tag DBGn --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade --copies 2 --humans 2 --steps 9000 --cmds @rig/cmds/debug.txt` (each copy a human, in own-city mode; each turns developer tools on, lists the panels, presses every world entry of the general and world panels twice, every city entry in its own city once):
  - DBG1: `debugkeys` found two keys the table lacked (`happiness++happiness++i`, `path comp`; added). Copy 1 crashed at the first city sweep: `IllegalStateException: the world part read Emissaries$12$1 live` (`Session.reportMiss` < `Hooks.boostOf` < `Player.boostableValue` < `Boostable.get` < `Emissaries.penaltyMul` < `Emissaries.update`, the world part), from `diplomacy + 10000`'s booster. Fixed (patch 98, `DebugBoost`, the entry a world command; see "World").
  - DBG2 (that entry off for the run): no crash, the world identical at all 9,000 steps; the runner's own summary failed on a bug in the `debugkeys` check (fixed). `comp debug` left on walls random tiles at every update and slowed the copies to about 25 steps a second; the sweep now presses it a second time.
  - DBG4, the final code: `RESULT: all copies identical to step 9000; engine hashes agree`; 300 hashes compared on each copy, 0 missed, no engine desync; 157 commands applied on each copy, 0 skipped; `reportMisses` 0; no crash file; 0 keys missing (general 52, world 35, city 300 entries).

Not checked by a run: a viewer's copy of a city under city entries (the rig has no views; the mod's sweep, stage 6, asks for one), the popup controls (the rig presses buttons through `devPress`, not the popups' controls), the toggles (every vanilla toggle is local), the notices (no click is refused in the sweep), and the diplomacy boosters put back after a load.

Next: stage 5, the placers (`DebugClick` kind 3).
