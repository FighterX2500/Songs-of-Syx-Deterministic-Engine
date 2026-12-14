# Test rig

Runs the same simulation in several game copies at different game speeds and compares them step by step. It is how SOSDET proves determinism on one PC (requirements §4, §5).

Nothing here ships to players. The rig is a second mod, `SOSDET-rig`, built next to the engine:

| Part | What it is |
| --- | --- |
| `java/sosdet/rig/Rig.java` | A script mod that drives one game copy from a command file and logs one state hash per step |
| `patches/90-autoload.patch` | Rig-only change to the game: load a save at start-up, so runs need no clicks |
| `rig.py` | The runner: prepares the copies, starts them, sends the commands, compares the logs |
| `play.py` | A player's hands on one copy of a running session: what the player sees, and the player's actions (the LLM playtests) |
| `relay/Relay.java` | With `--remote`: mirrors the files the copies exchange to the other PC over one TCP connection |

## Running

```
gradlew.bat assemble
python rig\rig.py field --tag F1
python rig\rig.py city --tag C1 --save Mogus-72-19f86f1e048-47002c-0-121c.save
```

- **field:** the SOS-11 battle, 2,000 v 2,000 (seed 12345) next to the capital of the save `sosmp-det-base` in your saves. Copy 1 generates it; every copy loads that battle save, seeds the simulation, deploys as step 0 and runs.
- **city:** the given save from your saves folder with the world held still, under a 1,000-man invasion that starts at step 1 (SOS-23).

Options: `--copies 4`, `--speeds 5,7,8,10`, `--steps 36000` (10 minutes of game time), `--keep` to leave the copies open, `--step-workers 1,3,8` (each copy's number of step workers, ADR 0005).

The slowest copy is the reference: it runs exactly `--steps`, and its speed names the run. The default is a **5x baseline test**: the reference at 5×, the others at 7×, 8× and 10× (owner, 2026-10-22). SOS-27's acceptance runs used a 1× reference (`--speeds 3,1,5,2`). The others run with no last step, and the rig holds them the moment the reference stops, each wherever it got to; the faster copies end well past `--steps`.
- **Acceptance:** every copy matches the reference at every step up to `--steps`.
- **Stopping early:** while the copies run, the runner compares their logs every 2 s. At the first step where any copy differs, it holds every copy and ends the run, so a divergence costs only the time up to it. `--run-on` runs the whole length anyway. The copies are past that step by then; to see the state right at it, run again: everything before that step replays identically.
- **Logged too** in `summary.txt`:
  - each copy's end step;
  - whether the hashes agree over every step all copies reached;
  - each copy's end state against the copies that passed that step.

Each copy gets its own data folder under `build\rig\inst\<k>`: windowed and tiny, muted, with both mods enabled. Your own settings and saves are only read. Results go to `build\rig\runs\<tag>\`:
- `summary.txt`: start and end hashes per copy, engine stats (step times, draws), the first step where a copy differs;
- `<tag>-c<k>.csv`: the per-step hashes;
- `events-c<k>.jsonl`: everything the rig reported;
- `battle.save` (field).

The exit code is 0 when every copy is identical to copy 1. Only one rig run at a time: the game copies compete for the CPU, and the timing numbers mean little while anything else runs.

## The AI general on the host

`--ai host` runs the multiplayer setup:
- **Copy 1 is the host.** Its AI general plans on its own thread, and every change it makes goes into the AI log. Copy 1 appends that log to a file every frame.
- **The other copies are peers.** Their general is off. Every frame they read what is new in the host's file and feed it to the engine, which never lets a peer run past the host's horizon: its last confirmed step plus the log's delay, 30 steps at 1x and up to 400 at high speeds.
- **The host is the reference.** When it stops, each peer is held once it has passed the host's last step.

This is the flow the multiplayer mod will use, with a file in place of the network, and the default since the owner made host mode the engine's default (2026-10-22): inside the step, the general's planning stalls the simulation. `--ai instep` runs the general inside the step in every copy instead.

## State hashes and desyncs

In every run, each copy also hands its engine's state hashes (every 30 steps) to the others, the way the mod will over the network: every frame it appends `Engine.hashOut()` to its `hashes.bin` and feeds the other copies' new bytes to `Engine.hashIn`. The engine compares them; on the first difference the copy writes the engine's desync report (`desync-c<k>.txt` in the run folder) and a `desync` event. `summary.txt` says, per copy, whether the engine found a desync, and how many hashes it compared.

```
python rig\rig.py field --tag D1 --copies 2 --steps 1200 --nudge 601
```

`--nudge STEP` forces a desync: at that step, inside it, one soldier of the last copy (or `--nudge-copy K`) gets fatal injuries; the game kills them on their next update. The run doesn't stop at the difference. It passes when every copy's engine reports it at the first hashed step at or after `STEP`, in the `soldiers` section, against the nudged copy (SOS-29 acceptance).

## Resync

```
python rig\rig.py field --tag R1 --resync 12000
python rig\rig.py field --tag R2 --steps 12000 --nudge 6001 --resync-on-desync
```

`--resync STEP`: copy 1 holds at that step and saves a resync (`Engine.resyncSave`); then every copy, copy 1 included, loads it (`Engine.resyncLoad`) and runs on. `--resync-on-desync`: the first desync any engine reports makes copy 1 save a resync at its current step, and every copy loads it: the mod's recovery loop. With `--nudge`, copies are compared only after the resync. The rig keeps its run state across the load; `summary.txt` gives the save time and size and each copy's load time.

## Own cities (SOS-38)

```
python rig\rig.py city --tag F1 --no-invade --follow --world-resync 3000
```

`--follow`: every copy runs in own-city mode (`Engine.ownCity`). Copy 1's city is the one the world reads: its reports go to a file (`reportsout`), and the other copies feed that file to their engines (`reportsfrom 0`) and run cities of their own, which differ from copy 1's at once. The per-step log holds the world hash (`GameHash.worldHash`) instead of the city's, so the copies are compared on the world only. Needs the AI on the host; refuses `--replay`, `--resync` and `--resync-on-desync`, which would reload the followers' cities. `--world-resync STEP`: copy 1 holds at that step and saves (`Engine.worldResyncSave`); every copy, copy 1 included, then loads only the world from it (`Engine.worldResyncLoad`) and runs on. `summary.txt` gives the save time and size, each copy's load time, and each copy's `reportsReceived`.

`--follower-saves A,B` (with `--follow`): each follower, copies 2 to N, loads its own save instead of `--save`, as a player who joins with a city of their own. A follower's world is its save's until the world resync, so `--world-resync` must come before the first state hash (1 to 29): the resync then gives every copy the host's world, calendar, temporary boosts and world events before anything is compared or the host's first AI log entry applies (step 30). The runner compares the copies' logs from the step after the world resync. Example, the SOS-32 session's setup: `--copies 3 --save Mogus-72-19f86f1e048-47002c-0-121c.save --follow --world-resync 15 --follower-saves Mogus-40-19f4c29b177-47002c-0-c19.save,Mogus-20-19f32767f80-47002c-0-76d.save`.

With `--humans N` (SOS-52), `--world-resync STEP` works the same way: copy 1 saves every human's world sections and ledger, and every copy loads them, keeping its own city. `--on-desync resync|exit` (with `--humans`, SOS-53) runs the desync flow as the mod's window would, with the host's choice made in advance: when the host's hashes first differ from a copy's, every copy holds at the step of the host's hold entry; `resync` makes that a world resync (copy 1 saves, every copy loads, and the runner compares the copies from the step after it), `exit` saves each copy's game to `desync-exit.save` and stops it (the runner checks that every copy held at the same step). The rig action `wcorrupt [army]` makes a desync on one copy: the second human's rebellion timer, and with an army that army's movement remainder.

`--pace-lead N` (default 60; 0 turns it off): copy 1, the host, runs at most N steps past the slowest copy, as the mod will (mod spec §4: the slowest PC caps the speed). It learns each copy's step from that copy's state hashes (`Engine.peerStep`), which come every 30 steps, so N is at least 30. Between hashes the host counts the slowest copy on at its measured pace (at most N more steps), so it slows down evenly instead of reaching the cap and standing still until the next hash; on the laptop rig this cut copy 1's standstills of 30+ frames from 109 to 26 (runs LT1, LT2). A follower runs at most one report window (under 60 steps) past the host, so every copy stays within about N + 60 steps of the slowest. `summary.txt` gives how many frames and seconds the host was held by the others. Any run with more than one copy is paced.

`--govern`: every copy starts at copy 1's speed and follows the agreed speed, and the host lowers it once a second when the slowest copy holds it back for over a tenth of that second, to the fastest speed that copy's steps per second allow; after 10 s unheld it tries a quarter faster (SOS-42). The summary lists each copy's agreed speed changes and speed lines, and the longest hold.

`--link-delay MS[:JITTER]` (SOS-94): what each copy reads from the others arrives MS ms late, plus up to JITTER ms, in order, as over a slow link between PCs; with `--govern` it shows whether the governor tells a slow link from a slow PC.

## Several humans (SOS-46)

```
python rig\rig.py city --tag H1 --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade --copies 3 --humans 3 --remote 3 --cmds @<file>
```

`--humans N` (a city run with N copies and the AI on the host; not with `--follow`, `--replay` or `--resync`): before the run, copy 1 loads the save, makes N - 1 NPCs humans (`makehuman auto N-1`: the first active NPCs) and saves `humans.save` in the run folder. Every copy then starts from that save. Copy k is human k: it runs only that human's city, in own-city mode, writes its city's reports to a file and reads every other copy's (`pchuman`, `reportsout`, `reportsin`), as the mod will over the network. The copies are compared on the world only. `--remote K` works with it, so one human can run on the laptop.

`--new-world SEED` (with `--humans N`, SOS-55): instead of `makehuman`, copy 1 generates a fresh terrain from the seed on the save's map and builds a world around N humans (`newworld SEED auto N`, `Engine.buildWorld`). Human 0 is at the first free location from the map's centre outwards, and the others 7 to 15 tiles from it where the terrain allows. The runner logs the locations and checks a route between every two humans 6 to 15 tiles apart (mod spec §5). It then checks that a save → load round trip (`roundtrip`) keeps every human's slot and capital, and fails otherwise. The rig builds inside the game it loaded, so it first removes that game's NPCs and the player's armies; the mod builds in a fresh game. Example: `python rig\rig.py city --tag NW --copies 3 --humans 3 --new-world 4242 --steps 6000 --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade`.

`--make-humans A,B` (with `--humans N`, SOS-77): the N - 1 NPC slots that become humans, instead of the first ones. A human trades only with capitals it reaches (never across unclaimed land, except a human 6 to 15 tiles away, SOS-120) and has a trade stance with, so pick NPCs that border the player for a market run: the probe `wtradeinfo` lists a city's trade partners with distance and toll. The market run: `--copies 3 --humans 3 --make-humans 2,24 --steps 45000 --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade`, with `dealpropose`, `export-resource RES_FURNITURE`, `export-price RES_FURNITURE 30`, `tariff 2 50` and the `deals` probe (plan 0010). Resource arguments take a key (`RES_FURNITURE` or `FURNITURE`) or an index.

`--new-world-at 'x,y;x,y;...'` (with `--new-world`, SOS-122): the humans' tiles, such as a playtest's, instead of the rig's own choice. The log gives each pair's tiles apart and tiles walked.

`--carve-setup` (with `--new-world`, SOS-187): setup by carving. Copy 1 builds the world around human 0 alone (`newworld SEED carve N`, `Engine.buildWorldForCarving`), picks a spot for each other human (7 to 15 tiles from human 0 where one fits, else anywhere) and carves them in (`Engine.carveHumans`). The runner logs each carve. Example, the SOS-187 check: `--copies 3 --humans 3 --new-world 12345 --carve-setup --steps 3000`.

`--carve SPEC` (with `--world-resync`, SOS-184/186): copy 1 carves a city-state (`inside`, `border` or `X,Y`) just before it saves the world resync, through `Engine.carve`. `--world-resync2 STEP --uncarve`: a second world resync at that step, copy 1 un-carving first. `--resync-savegame`: every copy saves its game right after the first load (`carved-K.save`). Probes for `--cmds`: `wcarvespots N`, `wcarvecases`, `wcarveprobe X Y`, `wcarved`, `wlayout`, `wregion R`, `whumanregions`; `rig/cmds/carve.txt` and `carve-shots.txt` (with `--window`, `wlook X Y Z`). Example, the SOS-186 check: `--copies 3 --humans 3 --world-resync 2000 --carve 128,2 --world-resync2 8000 --uncarve --steps 11000 --cmds @rig/cmds/carve.txt`.

`--difficulty MODE` (with `--new-world`, SOS-69): after the build, every human gets that difficulty mode (`newworld SEED auto N MODE`, a file in the game's `player/mode` folder such as `00_FIRST_NAME`), as the mod's world build gives the lobby's. Without it the humans have none, and the difficulty's boosters never enter the run. Example, the SOS-69 check: `--copies 2 --humans 2 --new-world 4242 --difficulty 00_FIRST_NAME --world-resync 600 --steps 2400`.

In `--cmds`, `k: <action>` is copy k's player's action, so each human acts for itself; the other copies get it through the host's log at the same step.

`play <action>`, sent to a running copy (the LLM playtests send it): like `cmd`, but an action that fails gives a `refused` event instead of a failed run. Any scripted action that throws in its call between steps, such as a bad index past the end of a game list, gives a `cmdskipped` event with the exception's name; nothing was captured, so the copies stay comparable (PT4, PT5).

Test tooling (rig only): `wraidcapital [men]` (default 600): the raider whose army is nearest that size invades this human's capital at once, as vanilla's debug "RAIDER appear cap", through a command on every copy (SOS-143); follow it with `wevents`, whose `raid` shows whether the raid still runs. `wnpcvassal <faction>`: the NPC in that slot becomes this human's vassal at once, through a world command on every copy (SOS-146); `wwar` then shows whether it is still another human's potential enemy. `wsally`: the invasion message's Attack on this human's oldest running invasion, as the player's click (SOS-145); with `wraidcapital` it starts the sally, a local battle. `wcaravans`: notes this PC's human, the caravans on their way to each human's capital, and what vanilla's inbound list (the world map's top-left caravan button) counts on this PC (SOS-147). `wraidend`: notes this PC's city's invasions (and whether each can still be attacked), this human's raid and its state, the raiders still active and those defeated, the treasury and the last four messages' classes: what a sally's end changes (SOS-149). With `wipeenemy 0` after `wsally` the sally is won. `wnpcstance <slot> neutral|trade|pact|ally human|npc`: this human and the NPC in that slot (-N: the N-th free NPC, nobody's vassal or overlord and neutral to every human when first asked, then kept for the run) get that stance at once, through a diplomacy command on every copy, made by the human (as its accepted deal, with vanilla's betrayal) or by the NPC (as its court cancels a treaty); `wdealnpc <slot> war|cancel`: the faction screen's deal with that NPC, Declare war or Cancel all agreements, accepted; `rig/cmds/betrayal.txt` uses both with `wrelations` (SOS-227). `soldierprobe spawn N|muster 1|0|report|clear` (SOS-234 spike, one copy only, as it changes that copy's city alone): N people of the battle map's kind `SOLDIER` in the first empty division of the city's army 0, at entry points, as a stationed ally's soldiers would be; every answer notes the population, citizens, `SOLDIER` and subjects counts, that division's target, men, mustering and recruits, and the probe soldiers' homes, jobs, mean needs and what they are doing. `rig/cmds/soldierprobe.txt` runs the whole probe.

Probes for a player. Each notes what it reads between steps and changes nothing:
- `wstatus`: this human's slot, treasury, capital, regions, armies and wars, wars with other humans included.
- `wcredits`: this human's credits in and out by kind, today and yesterday, to explain a treasury drop.
- `wtech`: this human's tech points per currency (total, frozen, allocated, available) and each source of the total that adds something (SOS-142). On a human other than slot 0 it also notes slot 0's points objects in this game: what the Technology header showed before SOS-142.
- `wrelations [npc slot]` (-N: the N-th free NPC, as for `wnpcstance`): the NPC's king, and its stance, stored opinion entries, dealings, opinion and trust toward each human.
- `wwar`: each human's potential enemies as the next war timer reads them, with their trust, and the war timer.
- `wevents`: each human's war timer and warner, rebellion timer and realm cursor, raid and raid timer.
- `wroutes`: the capitals, and between every two humans the tiles apart, the path armies walk, and whether the market's walk reaches.
- `wstock N`: NPC N's goods, rates and total rates, and every recipe's boost for it.
- `wmap X1 Y1 X2 Y2`: a map of those tiles: land, roads, the path network.
- `wfired`: how often each scripted event has fired in this city.
- `wwalkto ARMY SLOT`: the army walks the route to that human's capital, stopping 2 tiles short (SOS-122).
- `wnewarmy [army]`: a new army at the capital, which the step skips when this human has an army already; with an army, a new one on that army's tile (SOS-249). `wlook X Y`: the world view on that tile, zoomed out once; `wshot`: a screenshot (with `--window`). `whover SLOT`: the map shows that human's capital as hovered, arrows included. The world view's move order needs a tile on the path network; `wroutes` lists some as a route's `way`.
- `wglobal KEY`: this city rolls scripted event KEY as its roller would (SOS-125); `wfired` then shows which cities ran it.
- `wstale`: an NPC's capital moves for a moment and the world's battle table is filled with one value, then both go back. Notes whether the cached distance followed the capital and whether a draw came from the table (SOS-129, SOS-130).
- `wconv`: the first NPC's king's religion weights, read live and as the world part reads them: only the first may differ per PC (SOS-121).
- `rings <step>`: the AI log entries applied and the world army orders of the 600 steps up to that step (`Engine.applied`, `Engine.armyOrders`): how many, a checksum and the kinds counted, a skipped entry apart. Every copy past the step notes the same (SOS-249).
- `wedicts`: per human, the race edicts on in its capital, how many are on in the rest of its realm, and its Distant values above 0; `wedicts npc`: the NPC slots whose capitals have edicts on, with how many ([plan 0025](../docs/archive/0025-joiner-edicts.md)).
- `wslots`: every slot that is a human or holds land (slot, kind, capitol region, regions), the slots with no land, and this PC's other faction, which each city's invasions set ([plan 0026](../docs/archive/0026-other-faction-per-pc.md)).
- `wsprite <army>`: the call the army's sprite makes each frame it is drawn (`WPath.moving`), on this copy only. Rig copies don't draw the world map, so a UI call that writes world state shows only with this probe (PT3).

World actions for several humans: `wpeace` makes the peace deal with the strongest NPC at war with this human, at the denari it asks. `wraiderpay` and `wallyhelp` answer this human's own raider. `wbesiegenear` skips settlements of other humans. `wsiege` notes each human capital's siege (its start, the days to the assault, Storm's refusal, and whether a goods deal could go) and this human's sally refusal; `sally` sallies this human out of its besieged capital, and `sallyother` does so as soon as a world prompt asking another human is open, such as the besieger's siege window (SOS-92). `siegewait <slot>` makes the siege of that human's capital old enough that its wait has passed, at its step on every copy (test tooling), and `wassault` notes the assault running and the last one over (SOS-92 B).

`--mod-fixture` (engine ADR 0006): the rig registers a tiny outside mod through the engine's mod API alone (`rig/java/sosdet/rig/act/ModFixture.java`, `docs/modding.md`): a world command (`modgive N`, credited to the issuing human), a world section (per human: what was given, what the crossing delivered, the report value it last read), a report value (the city's treasury) and a crossing (each city sends every 60 and 90 steps). The section is in the world hash; `modfixture` notes it. Local copies only. The check: `--copies 2 --humans 2 --no-invade --world-resync 3000 --steps 7000 --mod-fixture --cmds @rig/cmds/modapi.txt` (run M2A, 2026-12-07: identical to step 7000, engine hashes agree).

`wprofile` turns the step profile on, and each later call notes each game part's mean milliseconds a step since the call before, nested as the game logs them (SOS-106).

`wcompverify` turns the component search check on (SyxSpeed plan, stage 1): every 8th component search runs both the dense way (patch 37) and vanilla's, the game takes vanilla's result, and each later call notes how many searches of each kind were compared and how many differed. Run it on one copy alone, apart from the timed runs and never compared with other copies: it slows the searches, and the dense pass asks the finders too (a finder that draws, such as a safety search, draws twice), so the copy's game no longer matches one without it.

`wprod` notes, for up to 8 goods, this human's net production rate and how many workplaces count in it, as the goods window reads them (SOS-102). `wtrade` notes each human's capital, regions, stance with every other human and the factions its traders reach, with the distance (SOS-101).

Profile actions (SOS-98): `rulertype <name>` and `factiontype <name>` type the name into the profile window's own input as a player does (click, delete key by key, type, click away), so its hooks run as for a player; `identity` notes every human's faction name and ruler name as this PC has them.

When the world section differs, the desync report lists the world at that step part by part, with every army and each human's timers, so two copies' reports can be compared line by line. The world line names the part where the world first differs, from the other copy's record (SOS-250), and for each differing part with items the report has one line per item, `factions|regions|courts|stocks <index> <hash>`.

## Playing a copy (SOS-32)

```
python rig\rig.py field --tag P1 --play --copies 3
```

`--play`: copy 1 opens in a normal window with your own settings, as the host, at 1x. Give orders and change the speed as you like; every order and speed change goes into the host's log and the other copies (small, at 25x so they never lag) replay it at the same steps. The step length follows the agreed speed (1/60 s at 1x or slower, 1/30 s below 2x, 1/16 s from 2x). At the first difference every copy is held, your window included, and each copy writes the engine's desync report. Close your window to end the run: the others are held and compared up to the last step yours reached. Don't retreat or leave the battle (that loads another save). In a city run the city and the world map are commands (SOS-34, SOS-35); `rig\play-v01.bat` starts such a session (see "A co-op play session"). Without `--play`, copy 1's player answers world-battle prompts and the simulation's yes/no questions by itself (`answerprompts`).

`wassaultend held|taken|retreat` (test tooling): the running assault's invasion ends so at the next city tail on every copy. `wterms sack|vassalage <percent> [moved:killed:freed]`: the attacker chooses what it takes after a taken throne, the people being of the defender's largest race; `wassault` notes a throne awaiting terms and the terms applied (SOS-92 D).

`--answer-copies 1,2`: in a `--humans` run, these copies' players answer their own world-battle prompts (default: copy 1 only). A besieger on copy 2 then storms a human's capital once its wait has passed: `siegewait`, then a new siege order opens the besieger's prompt, and Auto is Storm (SOS-92).

`--unanswered`: copy 1 leaves world-battle prompts unanswered (it still says yes to the yes/no questions), so each one's time runs out and every copy gives the default answer at the same step (SOS-45). The events log each prompt as it opens and closes: `open WBattleSiege, armies held 1`, then `closed after 2400 steps; while it was open held armies moved 0 of 2, other armies moved 3 of 44`. The time limit is 30 s at the agreed speed: 2,400 steps at the host copy's 5x.

`--play` with `--remote K` (SOS-15): copy K runs on the other PC in a 1600×900 window with sound, to watch there; add `--govern` so it runs at the agreed speed. `--watch K[,K]`: those copies' players only watch (`Engine.watchOnly`): orders and commands clicked there are dropped, and the summary counts them. Without it, a peer's clicks go to the host and apply on every copy.

```
python rig\rig.py field --tag V1 --play --copies 2 --remote 2 --watch 2 --govern --trace-draws 600
```

`--commanders "ARMY0 ARMY1"` (field, SOS-15): copy 1 sets who commands each army at the battle's start: a PC (0 the host, K-1 copy K), `ai`, or `A/B`, the army's divisions with men split in half between PCs A and B (the artillery A's). The summary counts the entries skipped as not commanded by their source.

```
python rig\rig.py field --tag V3 --play --copies 2 --remote 2 --govern --commanders "0 1"
python rig\rig.py field --tag V4 --play --copies 2 --remote 2 --govern --commanders "0/1 ai"
```

`--warm K[,K]`: those copies play the autoloaded game normally for 30 game seconds before the session, so their session game is not the first one their process ran (the competing mod's first-game desync; SOS-32 found none).

`--trace-draws N` adds the call site of every simulation draw for the last N steps, dumped around a desync; it slows the copies by roughly half.

## A co-op play session

```
rig\play-v01.bat
```

The script builds the engine and the rig, then starts three copies on `Mogus-72-19f86f1e048-47002c-0-121c.save` with no invasion, and opens copy 1 in a normal window at 1x. That copy is the host, and you play it. The other two run small and off-screen and replay everything you do at the same steps. Every copy plays the same save and the same player faction, and it needs Python 3 and that save in your saves folder; the save isn't in this repository.

- **Arguments:** `rig\play-v01.bat V01B` names the run (default `V01A`). Arguments after the name go to `rig\rig.py`, for example `rig\play-v01.bat V01B --save Other.save`.
- **Ending:** close your window. The other copies are held and compared up to the last step yours reached.
- **When the copies split:** at the first difference every copy is held, your window included.
- **The result:** in `build\rig\runs\<name>\`. `summary.txt` says whether the copies stayed identical; `desync-c<k>.txt` is each copy's desync report if they split.

## Map battles (SOS-32)

```
python rig\rig.py city --tag MB10 --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade --engage 900 --cmds "wbesiegenear 0 stronger"
```

`--engage N` (default -1: off): copy 1 answers a field battle's prompt with Engage instead of auto-resolve, so the battle is fought on the battle map on every copy. It clicks Start as soon as the battle deploys, Retreat N steps later (0: fights on to the end), and Close on the victory or defeat panel; every copy then loads the game saved before the battle and goes on at the same step. A siege waits instead of being resolved, so the region's defenders come out and fight in the field.

**Own cities (plan 0006, SOS-61):** `--engage` works with `--humans N`. The battle PC, the asked human's copy, generates the battle and writes it to its rig folder (`battle.save`, then `battle.done` with the Engage step). Every copy, that one too, loads it at the Engage step, and each copy loads its own city back after the battle. Example: `python rig\rig.py city --tag OB2 --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade --engage 900 --humans 2 --copies 2 --speeds 5,7 --steps 18000 --cmds "wbesiegenear 0 stronger"` engages at about step 11,830.

**The hold before a battle (SOS-70):** `--battle-hold` (with `--humans`) turns on `Engine.battleHold`: every copy holds before the step whose commands engage the battle, saves its game there as `beforebattle.save` in its rig folder (event `battleahead`), as the mod's campaign save does, and lets the step run. `--humans-saves A,B,...` (with `--humans N`, one save per copy from your saves folder) has copy k resume save k as human k-1, as the mod's campaign resume does, instead of making the humans: copy each copy's `beforebattle.save` there to check that the prompt opens again. Runs H70A (`OB2` above with `--battle-hold --steps 13500`: held at 11,864, the battle and Retreat, identical) and H70B (`--humans-saves` of H70A's two saves, `--engage 300 --steps 1500`: the prompt opened at step 1, the battle again, identical).

**Removing a human (SOS-66):** `--remove K:STEP` (with `--humans N`) stops copy K once copy 1 passes STEP, as a PC that drops out. Once every copy has read its last report, copy 1 removes its human (`removehuman <slot>`, `Engine.removeHuman`). The runner compares the other copies to the end without copy K. Each of them logs `humanretired` with what that human still owns (regions, armies, and whether it is in `FACTIONS.active()`), and the run fails unless all three are none. `--remove K:bN` (with `--engage`) stops copy K N steps after copy 1 loads a battle instead. `--engage-copy K` has copy K's player fight its own human's battles, not copy 1's, so that the battle is the removed human's. Runs H66A (`--remove 2:2400 --steps 6000`), H66B (H66A with `--world-resync 3600`) and H66C (`--engage 900 --engage-copy 2 --cmds "2: wwarnear 0 stronger still;wait 5;2: winterceptnear 0 stronger still" --remove 2:b300 --steps 4500`: human 1's field battle loads at about step 1,385).

**Freezing a human at the start of a resume ([plan 0021](../docs/archive/0021-freeze-at-start.md)):** `--freeze-at-start SLOT` (with `--humans N` and `--humans-saves`, one save per copy, N - 1 copies) gives the human in SLOT no copy: every copy calls `freezeatstart SLOT` (`Engine.freezeHumanAtStart`) at step 0, and the run fails if it is refused. Copy k runs the k-th slot other than SLOT, so list the saves in that order. Each copy logs `humanfrozen` once it froze, and the run fails unless every copy did and the human is still active. With `--world-resync STEP --resync-savegame`, copy 1 also writes the host's rejoin files (`rejoin-world.save`, `rejoin.state`) for `--rejoin`, as with `--freeze`.

**Viewing a city (SOS-82):** `--view STEP:V:O[:END]` (with `--humans`): copy 1 starts a view at STEP, copy V's human viewing copy O's city, and ends it at END. The owner's copy sends its city through its rig folder, and the viewer's copy compares its copy of that city with the owner's view hashes. `--view-limits CATCHUP:KEEPUP:STEPS` sets the viewer's limits in seconds and steps instead of the spec's 60:60:60, so a short run hits one; `--view-stall STEP:MS` makes the viewer's copy stall one frame for MS ms at STEP, to fall behind after catching up. `--dump-at STEP:K,K` makes copies K write the world's state right after STEP (`<tag>-at<STEP>.txt`), and `--dump-reload STEP:K[:PREFIXES]` makes copy K reload its own game at STEP and write the world's state before and after (with PREFIXES, it writes those values from before back after), to find what a load changes.

**Battles between two humans (SOS-83):** `--engage-copy 1,3` makes both humans of a battle fight it: each copy presses Fight and Start for its own side and orders only its own army (the host stamps the commanders table as the battle loads; `notcommanded` events count the AI general's orders for army 1 that every copy skips). `--retreat-copy K` makes only copy K retreat after `--engage` steps, the others fight on, so either army can be the one that retreats. Once a battle between two humans starts, each fighting copy logs `battle probe`: every battle boost of army 1's first division, of army 1's faction and of army 0's first division (army 0's is read outside the step, as this copy's own human, so only army 1's columns compare across copies). An `outcome` event gives the winner, the loser, whether it was a retreat and each side's losses. Runs W83B (`--humans 3 --make-humans 2,24 --engage 1500 --engage-copy 1,3 --cmds "3: dealwar 0;3: winterceptnear 0 slot=0"`), W83C (W83B with `--engage 900 --retreat-copy 1`), W83D (a sally: `--cmds "3: dealwar 0;3: wbesiegehuman 0 0" --engage 900 --engage-copy 1,3 --retreat-copy 3`) and W83E (the sally declined: W83D with `--engage-copy 3`).

**Watching a local battle (SOS-109, plan 0017):** `--view 999999999:V:O --view-battle AFTER:END` makes the view a watch: it starts AFTER steps after copy O's local battle froze and ends END steps after, or with the battle for -1. `SOSDET_LOCAL_START=N` keeps the battle in deployment for N steps. `--view-join AFTER:J` makes copy J's human join the same view or watch AFTER steps after it began, so the first viewer loads the owner's save again there (SOS-151); both viewers' copies compare their hashes with the owner's. `--in-battle "N divorders H"` gives human slot H's divisions a player's orders, N steps after Start, on that human's copy.

`--restart K` (with `--engage`): copy 1 restarts the battle once, K steps after Start, through the battle panel's restart; every copy loads the battle as generated and goes on at the same step, and copy 1 clicks Start again (SOS-41).

`--in-battle "STEPS ACTION..."` (with `--engage`): copy 1 does the player action once, STEPS steps after the battle's Start, for example `--in-battle "100 warmyname 0 Renamed"`. A world command whose step falls in a map battle is skipped on every copy, and the copy that gave it shows a notice, which the rig closes (`notice` event); the summary's `commandsSkipped` counts it (SOS-41).

`--stall-profile`: during a step over 100 ms every copy records its stack every 50 ms instead of once (`<tag>-stalls.txt`), so the samples show where a long step's time goes, such as the Engage step (SOS-41).

A field battle needs an enemy that stands: a weaker NPC army withdraws without a prompt, and a chase after a marching army stalls (the game's intercept re-paths only once the target has moved a tenth of the path away). `wbesiegenear 0 stronger` besieges the nearest settlement of a faction with at least twice the army's power, whose defenders then attack it. `wwarnear`, `winterceptnear` (with `stronger` and `still`) and the `warmystate` probe are there for other setups.

## Other options

- `--agreed-speed S`: the speed every copy agrees on at the start, which sets the step length; by default copy 1's speed.
- `--artillery N` (field): artillery pieces per side in the generated battle.
- `--hold-world` (city): holds the world map still, as before SOS-35.
- `--trace-from STEP` (with `--trace-draws`): starts the trace at that step.
- `--remote-root DIR` (with `--remote`): the folder on the other PC for the game, the relay and the copies; by default `C:\SOSTest`.
- `--world-at STEP`, `--world-load`, `--world-keys` (a SOS-38 spike): copy 1 saves at STEP and runs on, and the `--world-load` copies load only the `--world-keys` sections from that save into their running game.

## The scenario suite (SOS-31)

`rig\suite.py` runs its four scenarios in one command and prints pass or fail per scenario, with the first step that differs:

```
python rig\suite.py --short     the short suite, about 6 minutes once recorded
python rig\suite.py             the full suite, about 49 minutes once recorded
python rig\suite.py --record    record the expected hashes again (a change meant to alter the simulation)
python rig\suite.py --dry-run   what would run, and the state of each recording; starts no game
```

| Scenario | Full | Short | Checked by |
|---|---|---|---|
| `field` | the field battle, 3 copies at 5, 7 and 10x, 36,000 steps | 3,000 steps | copies, expected hashes |
| `assault` | Mogus-72 with its invasion, 3 copies, 36,000 steps | 6,000 steps | copies, expected hashes |
| `ownworld` | Mogus-72 own cities (M4): followers, world resync at 3,000, `m3.txt` actions, 108,000 steps | 6,000 steps, resync at 1,500, no actions | copies only |
| `mapbattle` | Mogus-72 besieged, Engage, the battle on the battle map (MB12), 2 copies, 36,000 steps | not in it | copies, expected hashes |

Every scenario passes only when its copies are identical at every step and no engine reports a desync. A recorded one must also match its expected hashes. `--record` runs it with copy 1 as the host and keeps two things in `rig\golden\<scenario>.txt` and `<scenario>.log.gz`: copy 1's hash every 300 steps and at the end, and the host's AI log, which holds the general's changes and the player's actions at their steps. A field recording also keeps its generated battle in your saves folder as `SOSDET-suite-<scenario>.save`, since a generated battle's bytes differ between runs. A later run replays that log on every copy (`--replay`, with `--battle-save` for the field battle), so its steps must give the same hashes. A recording names the scenario's arguments, its save's checksum, the start hash and the engine's AI log and hash formats; when one differs, the scenario says `RECORD` and to record again, and starts no game. Any `RECORD` makes the suite's overall result FAIL. The own-city world can't be replayed, since a `--follow` run needs a host, so only its copies are compared.

`--only NAME,NAME` runs only those scenarios.

`--battle-save NAME` (field) starts from that battle save instead of generating one; in a `--replay` run, `--cmds` is ignored, since the log already holds the actions.

The recordings in `rig\golden` were made on the main dev PC (2026-10-25; the short ones again for SOS-56 and SOS-83). None is in the current formats (the AI log's format 8 since SOS-90, the hash format 8 since SOS-94), so every recorded scenario said `RECORD` until it was recorded again. The hash format 9 (SOS-250) only adds the world's parts to each record and leaves every section and total as it was, so the short recordings' header says format 9 without a new recording, and the short suite checks just that. The short ones were recorded again on 2026-11-06 (SOS-154, whose tile sweep changes the city), and the short suite passes; the full suite's long scenarios still say `RECORD`. The suite's saves (`Mogus-72-19f86f1e048-47002c-0-121c.save`, and `sosmp-det-base` for the field battle) aren't in this repository, so it runs only on a PC that has them. It has no scenario with several humans, an assault or a local battle. A field recording needs its battle save, which stays in that PC's saves folder; on another PC the field scenario says `RECORD` until it is recorded there. Checked on 2026-10-25: the short suite passes in about 6 minutes (field and assault match their recordings, the own-city world stays identical through a world resync at step 1,500), and a probe that changed every step's seed made the field scenario fail at step 300, naming the expected and the actual hash. The full suite passes in 49 minutes: field, assault and map battle each match 121 expected hashes, and the own-city world stays identical for 108,000 steps through a world resync at step 3,000.

## The timing rule

```
python rig\rig.py field --tag E1 --evals
python rig\rig.py city --tag E2 --save Mogus-72-19f86f1e048-47002c-0-121c.save --evals
```

Not run for SOS-28: the owner deferred the timing evals until timing becomes an issue (2026-10-22).

`--evals` runs one copy at a time, 10 minutes of game time at speed 1 each (requirements §4):
- **host:** the general on its own thread, writing the AI log;
- **peer:** replaying that log;
- **vanilla,** only with `--vanilla`: no engine session, the game's own stepping and threads. By default the baseline is SOS-23's vanilla measurement on the same saves.

All runs start from the same save. The engine times each frame's game update (`Engine.lastFrameUpdateNanos`, the SOS-23 measure: update time per 1/60 s of game time), and a stall sampler records the simulation thread's stack for every step over 100 ms. Without a session (the vanilla baseline) there is no frame timing; the baseline comes from SOS-23's figures.

`evals.txt` shows the percentiles, the steps over 100 ms per 10 minutes, the steps over 1 s, the most frequent stall causes, whether host and peer stayed identical, and the verdict. The rule passes when p99.9 is at most 20 ms, no step takes over 1 s, and no more steps go over 100 ms than in vanilla.

In the field battle the first frame after the battle save loads is left out (owner, 2026-10-21): it holds the game's own load stall, the guards' patrol search, in vanilla too.

## The commands

`Rig.java` lists the commands a copy understands (`begin`, `loadseed`, `holdworld`, `load`, `generate`, `loadbattle`, `seed`, `invade`, `run`, `hash`, `end`). A copy reads them from `%APPDATA%\songsofsyx\sosdet-rig\command.txt` in its own data folder and answers in `events.jsonl` there.

## Hashes

- **Battle:** every soldier in a division (index, id, position, speed, injuries, division).
- **City:** every person and animal (index, type, id, position, speed; people also injuries).

Rooms, stock and stats are not hashed; a difference there shows up in the entities a few steps later. The engine's own state hash is another thing: see "State hashes and desyncs".
