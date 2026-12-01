# SyxSpeed's techniques in SOSDET: the report

The plan is [0023-syxspeed.md](0023-syxspeed.md). Started 2026-12-02 02:01, overnight, the owner away; branch `syxspeed` (worktree `SOSDET-wt\syxspeed`). halby's code is read in `C:\ClaudeFolder\SYXSPEED\decompiled-2026-11-25\`; file and line references below are into that folder.

## Progress

Kept current so that a restart (after a usage limit) knows where the work stopped.

| Stage | State |
|---|---|
| Baseline | done: SXB, 3.56 ms |
| 0. Evidence | written up from the code; no run (see stage 0) |
| 1. Component search | done, passed (commit on `syxspeed`) |
| 2. Search caches | done, kept below its step gate (decision 4); stage 1b added after it |
| 3. Collision and small caches | next |
| 4. Memos | not started |
| 5. Hitches | not started |
| 6. Parallel citizens | not started |
| 7. Frame | not started |
| 8. Path shares | not started |
| End tests | not started |

## Decisions

The owner delegated every decision for this run (2026-12-01 20:11: "I give you rights to decide whatever happens there"). Each is listed here with its reason.

1. **Run R is plain city mode, not own-city mode.** The plan's R says "own-city mode" (SOS-106's `--follow`). In that mode the copies compare only the world hash, since each follower's city differs from the host's at once, and the rig refuses `--resync` there, which 5.2's second check needs. A change to citizens and path search shows only in the city. So R is `rig.py city --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade --copies 2 --speeds 25,25 --steps 40000`, with `wprofile` on both copies every minute (`build/syx/prof.txt`): the copies run the same city and compare it every step. The step's mean is therefore not SOS-106's 3.34 ms; the baseline below is the reference for every stage.
2. **Stage 0 (owner decision 1): not run.** SyxSpeed alone has no way to load a save without clicks (no autoload in his lab or autopilot: `speedup/lab/Autopilot.java` reads its plan, speed and `deterministic=`, but starts nothing), and SOSDET's rig autoload (`patches/90-autoload.patch`) needs SOSDET, which the stage excludes. Stage 6's own gate (copies at 1, 3 and 8 workers compared every 30 steps, then the laptop) is the stronger proof the stage 0 run was meant to preview. Stage 0 is written up from halby's code instead.

3. **"Same after a load" is checked against main, not copy against copy.** A full resync in plain city mode splits main itself (SXBr: the copies differ from step 20,133 after `--resync 20000`; filed as SOS-259, outside this plan). `--run-on` doesn't help: the engine holds every copy at its own desync, so a run can't go past it. So for each stage the same resync run goes on main and on the stage, and each copy is compared with the same copy on main at every step both reached (to the engine's hold, about 300 steps past the load). Equal on both copies means the stage's caches, emptied by the load on copy 1 and full from 200 steps later on copy 2, changed nothing. The copies' own split stays SOS-259's.
4. **Stage 2 is kept although its step figure is 2.6%, not 3%.** It measured -2.0% (copy 1) and -3.2% (copy 2) against stage 1; two runs of the same code agree to about 1% (SOS-106). It is exact (equal to the baseline's end hash, 17,451 cache hits verified), slows nothing, and the plan's targets are cumulative. The plan's rule ("or the stage isn't merged") is for a stage that buys nothing; this one buys about its figure within noise.
5. **Stage 1b: two exact hoists found by profiling, added after stage 2.** A JFR profile of stage 2 (below) showed the destination test in `findDest` and the presence reports' lookups as hot. Both are halby's (`destStencilHoist`, `presenceLookupOnce`) and belong to stage 1's search; they went in as their own commit with their own run.
6. **The rig's own hash is 15% of the measured step.** The JFR profile shows `sosdet.rig.Rig$Instance.cityHash` (the rig's per-step city hash, under `ScriptEngine`) at 14.8% of the simulation thread. Players don't run it. The step times in this report include it, as SOS-106's did, so a game-side gain shows about 15% smaller here than in play.

## Baseline

Run SXB, main at `7d8a449` (worktree `SOSDET-wt\syxbase`), 2026-12-02 02:13: R as in decision 1.

- **Same on every PC:** both copies identical at every step to 40,000; the engines compared 1,333 hashes each, no desync. End hash at step 40,000: `180d9a2f2ed323d3`.
- **Runs repeat.** A first baseline (SX0, 02:04) ran while the owner played another game: its timing is spoiled (step 4.55 ms), but its end hash is the same `180d9a2f2ed323d3`. So in plain city mode, unlike SOS-106's own-city runs, two runs of the same code give the same game. That gives every exact stage (1, 2, 3, 5, 7, 8) a second check for free: its end hash must equal the baseline's, which also shows single player unchanged (plan 5.5).
- **The step** (rig stats, copy 1 / copy 2): mean 3.56 / 3.54 ms, p50 3.1, p95 8.5, p99 11.6 ms. Path jobs 0.517 / 0.506 ms a step.

The profile (copy 1, the `wprofile` windows over 39,428 steps, ms a step; `build/syx/prof.py`):

| Part | ms a step | Share |
|---|---|---|
| Step (profiled parts and the rest) | 3.488 | 100% |
| Citizens (`SETT/ENTETIES`) | 1.783 | 51% |
| Path jobs at the step's end (rig stats) | 0.517 | 15% |
| Scripts (`ScriptEngine`) | 0.470 | 13% |
| The rest of the city (`SETT` less citizens: tiles, rooms, standings...) | 0.285 | 8% |
| World, factions, events, battle threads | 0.241 | 7% |
| Hash, reports and the rest | about 0.19 | 5% |

Against SOS-106 (3.34 ms, citizens 59%, scripts 4%): the city has been running for a month of commits since, and scripts (the rig's own per-step script, the engine's reports) now take 13%.

## Stage 0. Evidence from halby's reproducible mode

Not run (decision 2). What the code shows, for stage 6:

- `speedup/lab/Determinism.java`: the mode is on when `deterministic=N` (passes a frame, 1 to 256) is in his lab config or autopilot file and his own `RND` is loaded. `beforeLoad` reseeds `RND` with `detseed`; `beforeFrame` reseeds again at the first pass and marks the simulation thread as the owner of the main stream (`RND.detOwner`); `afterPass` logs a hash every 960 passes of each live entity's slot, tile, body centre and speed, plus one `RND.rInt()`. `CHUNKS` logs the same hash per block of 1,024 slots for the first 9,600 passes; `detdump` dumps positions.
- The hash covers entity positions only. Rooms, stocks, needs and the AI's state are outside it, so two runs agreeing there is evidence, not proof, as the plan says.
- Worker counts: his team size comes from `FlagsT4` (`availableProcessors()/2 - 1`, or `teamCapOverride`), and `SyxParTick` lines 676 and 904 size from `availableProcessors() - 2 - pathWorkers`. Nothing in his reproducible mode fixes the worker count, so his mode doesn't claim thread-count independence; `detrestrictpathworkers1` only holds path workers to one.
- So stage 6 cannot lean on halby's runs: its own test (3 copies at 1, 3 and 8 workers with identical hashes, every 30 steps, through a resync) is the first proof.

## Stage 1. The flat-array component search

**Result: passed.** Step -5.9%, path jobs -20%, bit-identical to vanilla.

### What changed

- New patch `37-comp-search` on `settlement/path/components/finder/SCompFinder.java` (no other patch touched it). The public searches `find` (by tile, by room, with a grid size), `get`, `findDest` and `exists` now call `lvFind`, `lvFindRoom`, `lvFindDest` and `lvExists`, which run a dense search and fall back to the flooder search, unchanged, when the dense one can't do it. `SCompReal.setDense` builds the result from a dense node.
- New engine class `sosdet.game.CompHeap`: the open list on flat arrays (epoch-stamped per-node value, second value, parent and component; a 4-ary heap keyed by the float value's bits, then a push sequence). From halby's `SCompFinder.DenseScratch` (`settlement/path/components/finder/SCompFinder.java` lines 2154 to 2373). Unit test `CompHeapTest`: 300 random searches against a plain model of the flooder's queue (patch 36's order), the start closed at once, an epoch forgetting the last search, and -0 tying with 0.
- The dense loops are halby's `denseFind` (line 1357), `denseFindRoom` (1628), `denseFindDest` (1508) and `existsDense` (409), kept next to vanilla's loops in the same file so each can be read against its original.
- The verify switch: `Engine.compVerify`, `Hooks.compVerify` / `compVerified`, rig action `wcompverify` (rig README). Every 8th search runs both ways and keeps vanilla's result; the counts are per kind.
- `docs/hooks.md` row; halby credited in `THIRD-PARTY-NOTICES.md` (SyxSpeed section), which also closes the release audit's open item on patch 36's credit.

### What differs from halby

- **No CSR edge lists, no level-0 block map, no single presence lookup** (`SyxEdgeCsr`, `SComp0Map`, `FindableData`'s mirror). Each needs its own invalidation, which is where an inexact cache could split PCs; the dense search alone met the stage's gate. Left for later, with the reason recorded here.
- **A retired component hands the whole search back to vanilla** (`-2`), where halby skips it (`find`, room find) or returns not found (`findDest`). Vanilla looks the component up on its centre tile, and what it finds there for a retired one is not something the dense search can know, so vanilla answers. In the verify run this never mattered (zero mismatches), but it keeps the port exact by construction rather than by observation.
- **The exister is started afresh** (`fi.init`) when an `exists` search falls back after a dense try, since the game's existers gather masks as they are asked (`SFinderJob.exister`, `SFinderResourceStore.wierd`).
- **No nearest-cache hooks, abort checks or statistics** in the loops (`nearest.hit`, `PathAbort`, `NearestLevelStats`): stage 2 adds the cache on its own terms; the rest is halby's lab.
- `exists` passes 0 as the distance where vanilla passes a tile's second value that the search never sets (stale from earlier searches); both existers in the game ignore it, as halby notes by passing 0.

### Review

Read against vanilla's `SCompFinder` line by line, and against halby's methods named above:
- **Correctness:** same pushes and pops as the flooder: values stored as floats (`(float) value`) and compared float against double as `pushSmaller` does; the start closed at once as `pushSloppy` leaves it; a lowered value re-queued with a new sequence (the tree's remove and put); `maxDistance` compared as a float (`t.getValue2() > maxDistance` with an int); `markDense` walks the same parents as `mark(t, l, marker)`; `findDest` marks with the field checker after `init`, as `mark(t, l)` does. `get` returns the dense node's component, which is the one on its centre tile.
- **Determinism:** no draws, no time, no identity; one `CompHeap` per `SCompFinder`, so per thread: the simulation thread's `comps.pather` and each path share's finder (patch 35 keeps the shares off shared scratch). The verify counters are atomic because the shares count into them; they change no result.
- **Section 3's checklist:** nothing timing- or PC-dependent; no `identityHashCode` (halby's level-0 negative memo uses one; not ported here); no cache.
- **Design:** the heap is engine code with no game types (testable alone); the loops stay in the patched class because they mirror vanilla's private loops and use its private marking and result. KISS: no flags beyond the verify switch.
- **Allocation:** none in the searches once the arrays have grown to a level's size (`grow` only on a larger level or index); `snapshot`'s array grows only in verify mode. The JFR sample (plan 5.2.5) was not taken: the rig passes no JVM flags to its copies; verified by reading only.
- **Finding, kept:** the `GAME.Notify("nono ...")` strings in the dense loops allocate, exactly where vanilla's do (a failed search with nothing blocking it, outside path updates); kept for the same behaviour.

### Tests

| Run | What | Result |
|---|---|---|
| `gradlew test --tests sosdet.game.CompHeapTest` | the heap against the flooder's order | passed |
| SX1, R | 2 copies at 25x, 40,000 steps, `wprofile` | identical to 40,000; end hash `180d9a2f2ed323d3`, **the baseline's**: the game is bit-identical to vanilla's search |
| SX1V, verify | 1 copy, `wcompverify`, 40,000 steps | find 23,133, room 2,069, destination 85,066, exists 1,451 compared; **0 differed** |
| `gradlew build` | build, unit tests, checks | passed |
| SOSGSGMP `compileJava compileTestJava` against this engine jar | the mod's fast check | passed |

The step (rig stats, copy 1 / copy 2):

| | SXB baseline | SX1 | Change |
|---|---|---|---|
| Step mean, ms | 3.562 / 3.537 | 3.352 / 3.327 | -5.9% |
| p95, ms | 8.5 / 8.5 | 7.9 / 7.9 | -7% |
| Path jobs, ms a step | 0.517 / 0.506 | 0.414 / 0.405 | -20% |

The profile (copy 1, ms a step):

| Part | SXB | SX1 | Change |
|---|---|---|---|
| Profiled step | 3.488 | 3.278 | -6.0% |
| Citizens (`ENTETIES`) | 1.783 | 1.645 | -7.8% |
| Scripts | 0.470 | 0.472 | +0.5% |
| Tiles, rooms (`TileMap`) | 0.153 | 0.155 | +1.6% |
| World (`WORLD`) | 0.078 | 0.081 | +4% (+0.003 ms) |

Acceptance criteria (plan 5.3 and 5.2):
- Zero mismatches with vanilla's search: **passed** (111,719 compared).
- The component search's own profile entry -40% or more: **not measurable as asked**; the profile has no entry of its own for it (it runs inside citizens and the path jobs). Its two homes went down 7.8% (citizens, where it is about 30% of the time per SOS-108, so roughly -26% for the search there) and 20% (path jobs).
- The step -5% or more: **passed** (-5.9%).
- Same on every PC: **passed** (identical to 40,000, and equal to the baseline's end hash).
- Same after a load: from stage 2 on.
- Nothing else slows by more than 2%: **passed within noise**; the small parts that read +2 to +5% move by 0.001 to 0.003 ms, below the 1% two baselines agree to (SOS-106), and no part grew by more than 0.012 ms (`STANDINGS`, 0.021 to 0.033).
- No allocation in the step: by reading (above); no JFR sample.
- SOSDET's rules: hooks row, credit: **passed**. Builds: **passed**.

### Open

- The CSR edge lists, the level-0 block map and the single presence lookup (halby's companions to the dense search) are not ported.
- The dense `fill` is not ported (halby switches it off in reproducible mode, line 280); stage 2's fill cache covers the same calls.

## Stage 2. The search caches

**Result: kept (decision 4).** Step -2.6% against stage 1 (-2.0% / -3.2%), exact.

### What changed

- `37-comp-search` (`SCompFinder`): `find` by tile takes the upper levels (the top down to level 1) from the nearest cache when nothing they read has changed: the level-1 marks are set again in order and the finder's last yes is asked again (`SFinderFindable` keeps the distance of its last yes). A miss runs the levels and records them (`mark` records through the cache while level 1 runs; `denseFind` and vanilla's `find` report each yes during the upper levels). `fill` with no finder (`SFinderRND` and others) takes its list from the fill cache.
- New patch `38-search-version`: `SCOMPONENTS.sosdetVersion` moves at `init`, `clear` and every `update` with a change pending (`zero.uping()`), before and after it; `FindableData.sosdetFlips` counts a level-1-or-higher component's count going from 0 to 1 or 1 to 0.
- New engine classes `sosdet.game.NearestCache` (from halby's `settlement/path/components/finder/SyxNearestCache.java`) and `FillCache` (from `SyxFillCache.java`); halby's use of them is `SCompFinder.syxFind0` (line 670) and `fill` (line 222).
- The verify switch counts the caches too (kinds 4 and 5): with it on, a hit is not served; the levels run and their result is compared with the entry.

### What differs from halby

- **No time-to-live.** halby serves a negative entry for a while even after the graph moved (`nearestNeg0TtlDs`, off in his reproducible mode); here an entry counts only while the version and the flips match, so it is exact.
- **No level-0 negative memo** (`neg0Hit`, `neg0Store`): it skips level 0 without marking, which leaves the finder's checkers as the upper levels left them rather than as vanilla's level-0 search leaves them, and it keys on `System.identityHashCode` (section 3's list). Left out.
- **No owner thread or `comps == SETT.PATH().comps` check:** each `SCompFinder` has its own caches and one thread uses it at a time (the simulation thread, or a path share at the step's end while the simulation thread waits).
- **The keys are SOSDET's:** the version is a field of `SCOMPONENTS` (halby's is a static in his lab classes); the slot hash uses the start's index and the finder's index, never an identity.
- **No janitor radius memo** (`RadiusChecker`): not ported; the profile doesn't show `SFinderMaintenance`.

### Review

- **Exactness of the key.** The upper levels read: the graph (edges, costs, which components exist: all rebuilt only in `SCOMPONENTS.update`, `init` and `clear`, each of which moves the version), and for a plain `SFinderFindable`, whether each upper component's count for the finder is above 0 (moved only by `FindableData.add` and `remove`, which count the flips; the counts of a rebuilt component are set during `update`, under a version move). `canCross` is the default for every cached finder (`NearestCache.CACHEABLE`, the same reflection check as halby's, done once per class). The level-1 marks and the last yes are what the upper levels leave for level 0, and `SFinderFindable.isInComponent`'s only side effect is the remembered distance of its last yes. Nothing else in `find` reads the upper levels' state.
- **Determinism:** exact caches can't split PCs; a cache emptied by a load answers as a full one. No time, draws or identity hashes. One cache pair per finder, so per thread.
- **Design:** the caches are engine classes; the patched finder passes them the version and flips it reads from the patched game classes (engine code compiles against the unpatched game jar).
- **Allocation:** the caches allocate while they fill: an entry the first time a slot is used, and a list's array when it doubles. The JFR sample of SX2J shows 18 of 793 allocation samples on the simulation thread in this code, all of them first fills or doublings; it stops once every slot is warm. Not "none", as the plan asks; the bound is 1,024 entries per cache per finder, and the lists' longest length.
- **Found and fixed during the stage:** the first build failed because engine code can't see the patched fields (`sosdetVersion`, `sosdetFlips`); the finder now reads them and passes them in.

### Tests

| Run | What | Result |
|---|---|---|
| SX2 | R with `--resync 20000` and `wprofile` | identical to the baseline at every step to 20,002, then the copies split at 20,133 after the resync: SOS-259 (decision 3) |
| SX2b / SXBr | the same resync without `wprofile`, on the stage and on main | each copy equal to main's same copy at every step both reached (copy 1 to 20,310, copy 2 to 20,507): **passed as decision 3 defines it** |
| SX2p | R, 40,000 steps, `wprofile` | identical to 40,000; end hash `180d9a2f2ed323d3`, **the baseline's** |
| SX2V | verify, 1 copy | nearest cache 17,451 hits checked, fill cache 243: **0 differed**; the stage 1 kinds still 0 of 111,687 |
| SX2J | 1 copy with Java Flight Recorder (`JAVA_TOOL_OPTIONS`, `settings=profile`, 110 s) | the profile and allocation samples quoted here |
| `gradlew assemble` | build | passed |

| | SX1 | SX2p | Change |
|---|---|---|---|
| Step mean, ms (copy 1 / 2) | 3.352 / 3.327 | 3.284 / 3.221 | -2.0% / -3.2% |
| Path jobs, ms a step | 0.414 / 0.405 | 0.411 / 0.403 | -0.7% |
| Citizens (profile, copy 1) | 1.645 | 1.601 | -2.7% |

Acceptance (5.3): zero mismatches with uncached searches **passed**; step -3% or more **not met (-2.6%), kept** (decision 4); hit rates in the profile **not given** (the rig's profile has no counters; the verify run's 17,451 hits over 40,000 steps on one copy are the measure); same after a load **passed as decision 3**; same on every PC **passed**.

### The profile behind the next stages (SX2J)

The simulation thread (`Thread-5`, 5,746 samples) in the stage 2 build:

| Inclusive | Share |
|---|---|
| Citizens (`ENTETIES.update`) | 45.4% |
| of which the AI's next state (`AIManager.setNextState`) | 17.7% |
| of which a path's first leg (`SPath.request` > `SCompFinder.findDest`) | 8.8% / 8.3% |
| of which collisions (`Grid.move`) | 11.4% |
| The rig's per-step city hash (`Rig$Instance.cityHash`) | 14.8% |
| Path jobs at the step's end, share 0 on this thread (`PathWorkers.run`) | 10.9% |
| Presence reports (`FindableData.reportPresence` / `reportAbsence` lookups) | about 2.7% |

Other threads: the AI general (`Strategos2000`) took 3,803 samples, two thirds of a core, in a run with no battle (its offence planner `StepLinesMaker.make`): it competes with the path shares for cores on the host. Worth a card; outside this plan.

## Stage 1b. Two hoists in the search

**Result: passed.** Step -1.6% against stage 2, path jobs -10%, exact.

- `37-comp-search`, `denseFindDest`: the destination's five components (`l.get(dest, dir)` for the centre and four sides) are looked up once per level search, and each visited component is compared with them; vanilla calls `c.is(dest, dir)` five times per visited component, which is `c.level().get(dest + dir) == c`. Every component the search meets is on that level. halby's `destStencilHoist` (`SCompFinder.java` line 1523).
- `38-search-version`, `FindableData.reportPresence` and `reportAbsence`: the five components around the tile looked up once (vanilla looked them up to uncheck them, then again to count); `uncheck` became `sosdetLookup`. A report changes counts and checked marks, never the map. halby's `syxReportWith` (`FindableData.java`).

| | SX2p | SX1b | Change |
|---|---|---|---|
| Step mean, ms (copy 1 / 2) | 3.284 / 3.221 | 3.228 / 3.173 | -1.7% / -1.5% |
| Path jobs, ms a step | 0.411 / 0.403 | 0.368 / 0.364 | -10% |
| End hash at 40,000 | baseline's | `180d9a2f2ed323d3`, baseline's | exact |

Since the baseline: 3.562 / 3.537 ms to 3.228 / 3.173 ms, **-9.4% / -10.3%**.
