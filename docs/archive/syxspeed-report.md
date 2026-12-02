# SyxSpeed's techniques in SOSDET: the report

The plan is [0023-syxspeed.md](0023-syxspeed.md). Started 2026-12-02 02:01, overnight, the owner away; branch `syxspeed` (worktree `SOSDET-wt\syxspeed`). halby's code is read in `C:\ClaudeFolder\SYXSPEED\decompiled-2026-11-25\`; file and line references below are into that folder.

## Summary

**The step: 3.562 / 3.537 ms to 3.228 / 3.173 ms on Mogus-72 (copies 1 / 2), -9.4% / -10.3%, bit-identical to the baseline** (the same end hash at 40,000 steps, and 200,000 steps with no desync). The plan's target, -40% (about 2.0 ms), is not met: the big part of it, citizens on threads (stage 6), was not started in the night run (decision 11).

**Stage 6, added the next day on its own branch (`syxspeed-6`): 3.132 / 3.067 ms to 2.930 / 2.856 ms, -6.4% / -6.9% against stage 5**, measured on a quiet PC; identical across 1, 3 and 8 step workers. Against the plan's baseline the step is about 18% faster in all (the baseline and stage 6 were measured on different days, so the overall figure is approximate).

| | Result |
|---|---|
| Stage 1, the flat-array component search (patch 37) | merged: -5.9%, 0 mismatches in 111,719 verified searches |
| Stage 2, exact search caches (patches 37, 38) | merged below its 3% gate: -2.6% (decision 4), 0 mismatches in 17,694 verified hits |
| Stage 1b, two hoists from the profile | merged: -1.6%, path jobs -10% |
| Stage 3, collision and small caches | nothing ported: no exact item over 1% (decision 7) |
| Stage 4, behaviour-changing memos | not ported: its resync gate can't be checked while SOS-259 is open (decision 8) |
| Stage 5, hitches (patch 39, the minimap at load) | merged: no stall over 250 ms after a load (was 378 ms), saves 1.6 s to 1.0 s, a save stopped midway leaves no broken file |
| Stage 6, citizens on threads (patches 41, 42; ADR 0005) | done on `syxspeed-6`: -6.4% / -6.9%, identical across 1, 3 and 8 workers, 84,381 verified first legs, 0 wrong (decision 11) |
| Stage 7, the frame | built, no gain measured, not merged (decision 12) |
| Stage 8, path shares by cost | built on `syxspeed-8`, not merged: the cost estimate predicts nothing, path time +7 to 10% (decision 13) |

**Where the time was before stage 6** (SX1b, copy 1, 3.139 ms of profiled step): citizens 1.569 ms (50%), the rig's own scripts 0.473 ms (15%: its per-step city hash, which players don't run, decision 6), path jobs 0.368 ms (12%), the rest of the city 0.285 ms, world and the rest 0.44 ms. Inside the citizens: the AI's next state, a path's first leg and collisions (SX2J's profile, below). What is left to take is what stage 6 is for.

**Left open:** the citizen's own update on workers (the menu-safety spike, `docs/archive/spikes/humanoid-menu.md`, shows `Humanoid`, `AIManager` and `Induvidual` can be shipped with a two-line patch; using that needs its own ADR); path jobs claimed as they run (stage 8's 3%, after proving the jobs independent of their share's scratch);  stage 4 once a full resync no longer splits the city report; a collision broadphase proven exact; the battle AI general's CPU use with no battle; a real playtest of this build (5.4's last row).

## Progress

Kept current so that a restart (after a usage limit) knows where the work stopped.

| Stage | State |
|---|---|
| Baseline | done: SXB, 3.56 ms |
| 0. Evidence | written up from the code; no run (see stage 0) |
| 1. Component search | done, passed (commit on `syxspeed`) |
| 2. Search caches | done, kept below its step gate (decision 4); stage 1b added after it |
| 3. Collision and small caches | nothing ported: no exact item over 1% (decision 7) |
| 4. Memos | not ported: its resync gate can't be checked while SOS-259 is open (decision 8) |
| 5. Hitches | done: no stall over 250 ms after a load, saves 37% shorter and safe if stopped; the background write and the GC line not done (decisions 9, 10) |
| 6. Parallel citizens | done on branch `syxspeed-6`: ADR 0005, 6a and 6b; gate runs passed (section "Stage 6") |
| 7. Frame | built and measured, not merged: no gain (decision 12) |
| 8. Path shares | built and measured, not merged (decision 13) |
| End tests | done: long run, raid3, save 94 and two PCs passed (section "End of the plan") |
| PRs and pack | PRs open: SOSDET #129, SOSGSGMP #150; the pack waits for the merge (decision 14) |

## Decisions

The owner delegated every decision for this run (2026-12-01 20:11: "I give you rights to decide whatever happens there"). Each is listed here with its reason.

1. **Run R is plain city mode, not own-city mode.** The plan's R says "own-city mode" (SOS-106's `--follow`). In that mode the copies compare only the world hash, since each follower's city differs from the host's at once, and the rig refuses `--resync` there, which 5.2's second check needs. A change to citizens and path search shows only in the city. So R is `rig.py city --save Mogus-72-19f86f1e048-47002c-0-121c.save --no-invade --copies 2 --speeds 25,25 --steps 40000`, with `wprofile` on both copies every minute (`build/syx/prof.txt`): the copies run the same city and compare it every step. The step's mean is therefore not SOS-106's 3.34 ms; the baseline below is the reference for every stage.
2. **Stage 0 (owner decision 1): not run.** SyxSpeed alone has no way to load a save without clicks (no autoload in his lab or autopilot: `speedup/lab/Autopilot.java` reads its plan, speed and `deterministic=`, but starts nothing), and SOSDET's rig autoload (`patches/90-autoload.patch`) needs SOSDET, which the stage excludes. Stage 6's own gate (copies at 1, 3 and 8 workers compared every 30 steps, then the laptop) is the stronger proof the stage 0 run was meant to preview. Stage 0 is written up from halby's code instead.
3. **"Same after a load" is checked against main, not copy against copy.** A full resync in plain city mode splits main itself (SXBr: the copies differ from step 20,133 after `--resync 20000`; filed as SOS-259, outside this plan). `--run-on` doesn't help: the engine holds every copy at its own desync, so a run can't go past it. So for each stage the same resync run goes on main and on the stage, and each copy is compared with the same copy on main at every step both reached (to the engine's hold, about 300 steps past the load). Equal on both copies means the stage's caches, emptied by the load on copy 1 and full from 200 steps later on copy 2, changed nothing. The copies' own split stays SOS-259's.
4. **Stage 2 is kept although its step figure is 2.6%, not 3%.** It measured -2.0% (copy 1) and -3.2% (copy 2) against stage 1; two runs of the same code agree to about 1% (SOS-106). It is exact (equal to the baseline's end hash, 17,451 cache hits verified), slows nothing, and the plan's targets are cumulative. The plan's rule ("or the stage isn't merged") is for a stage that buys nothing; this one buys about its figure within noise.
5. **Stage 1b: two exact hoists found by profiling, added after stage 2.** A JFR profile of stage 2 (below) showed the destination test in `findDest` and the presence reports' lookups as hot. Both are halby's (`destStencilHoist`, `presenceLookupOnce`) and belong to stage 1's search; they went in as their own commit with their own run.
6. **The rig's own hash is 15% of the measured step.** The JFR profile shows `sosdet.rig.Rig$Instance.cityHash` (the rig's per-step city hash, under `ScriptEngine`) at 14.8% of the simulation thread. Players don't run it. The step times in this report include it, as SOS-106's did, so a game-side gain shows about 15% smaller here than in play.
7. **Stage 3 ports nothing.** Each small cache is under 1% of the step in the profile and the batch under the stage's 2%; the collision broadphase, the one big item, isn't exact by construction (halby's own mirror needs a fallback when it disagrees with the real hitboxes). Patching eleven game classes for about 1.5% within noise isn't worth the risk; the report lists each item for later.
8. **Stage 4 is not ported, though the owner's approval was delegated.** Its gate is "identical through the resync", which can't be checked for a behaviour change while SOS-259 splits main's copies after a resync, and memos that outlive a step are the state a load treats differently. Its gain is about 3% at most. The stateless parts (the crime pre-roll, the student check order) are safe in lockstep and are noted for a later batch with SOS-259.
9. **Stage 5's save is not written on a background thread.** Every PC holds at a campaign save's step until it has saved (the mod's `MpSaves`), and the mod reads, copies and records the file once `saveGame` returns. A background write would let the step go on while the file is still being written, so every reader of it in the mod would need to wait for it first: a change across the mod's saves and recorder, for what is left of the save's time once the two collections are gone. Owner decision 3 (§8) is answered by keeping the mod's save code unchanged: patch 39 keeps `GameSaver.save`'s contract (the file is complete when it returns).
10. **No README line about `-XX:+UseSerialGC`.** The game's `jvmargs-launcher.txt` has it, and the plan asks for a line telling players to remove it (halby measured a 0.5 s freeze after loads). Nothing in this work measured it: the rig starts its copies with the game's own settings and the stage's runs show no stall over 250 ms after a load with it. Advice to edit a game file needs our own measurement first; left for a playtest note.
11. **Stage 6 was not started in the night run; it was done the next day.** That night's reason: the stage needs the ADR the plan asks for, and an ADR for a design nobody had built seemed to decide too much overnight. The owner disagreed: the delegation covered ADRs, and the stage should not have been skipped. On 2026-12-02 the owner approved ADR 0005 and asked for the whole stage. Its design differs from halby's: the citizen's own update can't be patched (SOS-108), so the stage moves a path's first leg to the step's end (6a) and the grid's collisions and presence lookups to the step workers (6b), every write on the simulation thread in entity order. 6a doesn't change the 52 callers: a request still answers at once, from the component test, and the walker waits for its leg.
12. **Stage 7's hand-off is not merged.** halby's park/unpark hand-off between the update and GL threads (patch 80 extended) was built and measured: the same end hash, and no gain, neither in R (copy 1 139.0 s against 141.1 s, -1.5%, within noise) nor in a drawn 1280x720 game (57.6 s against 57.8 s for 20,000 steps). The plan's gate is +10% steps a second. The extended patch is kept in `build/syx/80-gl-jobs.stage7.patch` (not committed). Thread priorities, the 1 ms timer and the render savers were not tried: the measurement shows the frame isn't what limits the step rate at 25x.
13. **Stage 8 is built and measured, not merged.** In the night run it wasn't run: there was no stage 6 profile to judge its condition by. After stage 6 the condition held (the slowest share 50% behind the mean), so the plan's rule was built: jobs by estimated cost. The only estimate a job carries, its distance, doesn't predict its time (correlation about 0.01), and the split made path time 7 to 10% worse. The 3% a perfect split would buy needs a split made as the jobs run, which the plan rules out until the jobs are proven independent of their share's scratch (a follow-up card).
14. **No playtest pack yet.** Plan §6 and the pack routine both build a pack from merged main, and only the owner merges. Main has nothing for players since the 2026-11-29 pack, so a pack now would repeat it, and one from the unmerged branches could reach players before the owner has read the PRs. Both changelog entries are drafted in `C:\ClaudeFolder\modpack\DRAFT-2026-12-02-syxspeed.txt`, so the pack is one run of the routine after the merge.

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

## Stage 3. Collision and the small exact caches

**Result: nothing ported; gate not met (decision 7).** No item is both exact by construction and worth 1% of the step.

What the SX2J profile (stage 2's build, the simulation thread) shows for each item:

| Item | Share of the thread | Why not ported |
|---|---|---|
| Collision broadphase (`Grid.move`, halby's int mirror) | 11.4% for all of collisions | Not exact by construction: the mirror copies the hitboxes into ints, but the hitboxes (`Rec`) are mutable and are moved in places the mirror doesn't see; halby keeps a verify latch that falls back to the real boxes when they differ. Proving it bit-identical needs the whole list of the boxes' writers, which his build doesn't give, and the narrow phase (most of the 11%) stays either way. Left for a card. |
| `Humanoid.division()` per slot (`humDivCache`) | under 0.2% | Pays only inside halby's parallel tick, where `division()` goes through his worker's lookup; ours is one field read. |
| No hostility lookups while nobody is hostile (`hostile-none`) | 0.3% | Under 1%. |
| `hType` memo, child-meet memo, availability bit mask, `SubmergedMap`'s double lookup, the int bounds check, no-op stat writes, raid power per refresh | each under 0.5% | Under 1% each; together about 1.5% at best, against the stage's 2% gate, with eleven game classes patched. |
| The battle AI's offence states skipped with no enemy (`strategos-idle-gate`) | 0 on the simulation thread | `Strategos2000` runs on its own thread (two thirds of a core in SX2J); the step doesn't wait for it in host mode. Worth a card for the host's cores, outside this plan. |

Nothing changed in the code for this stage, so there is no run of its own; stage 1b's R is the "before" for stage 4.

## Stage 4. Memos that change behaviour

**Result: not ported (decision 8).** The owner's approval was delegated; it was not used, because the stage's own gate can't be checked and its gain is small.

- **The gate can't be checked.** Stage 4 must stay identical through `--resync 20000`. A behaviour change can't be compared with main (decision 3's method), and its two copies can't be compared with each other after a resync while SOS-259 splits main's own copies there. A memo that is stale for 8 or 16 steps is exactly the kind of state a load treats differently on the loading PC, so it is the one stage where the resync check matters most.
- **The gain is small.** In SX2J: law boosts about 1.5% of the thread, the crime roll 1.0%, `RDBuildPoints.calc` 0.5%; the "closer home?" check doesn't show. About 3% at most, before the memos' own cost.
- **What each would need, for when SOS-259 is fixed:** the law boost memo (halby's `SyxMemoHooks.lawVGet`, keyed on `updateI >> 3`) and the build points memo (`buildPointsCalc`, 16 steps) keep values the save doesn't hold, so every PC must clear them at the same step at every load; SOSDET already loads on every PC at every resync and battle (architecture, "an in-place load is not transparent"), so clearing at load is enough there, but the mod's views and hot-join must be checked too. The crime pre-roll (`SyxCrimeHooks`: a 1-in-16 roll before the lawfulness boost, then 16 in r) and the student check order hold no state and change only the draws, so they are safe in lockstep and need only the owner's yes for single player.

## Stage 5. Hitches

**Result: passed for loads and saves; the background write and the GC line not done (decisions 9 and 10).**

### What was measured first (stage 1b's build)

| Run | What | Found |
|---|---|---|
| SX5s | R, 8,000 steps, `--resync 4000 --stall-profile` | After the first load: step 1 took 271 to 378 ms, the world minimap's repaint (`WorldMinimap.prepaint`, which a load asks for), in a fresh process; steps 2, 7 and 135 about 100 ms. After the resync's load (step 4,000): no step over 110 ms. The resync's own save: 1,099 ms. The copies then split at step 4,020 (SOS-259, decision 3) |
| SX5g2 | 1 copy, three `game-save` (the menu's quick save) | a save 1,583 to 1,621 ms; one `System.gc()` alone after it 245 ms, and vanilla's save calls it twice |

### What changed

- **The minimap on the load screen** (`Hooks.loadEnd`, engine code): `WORLD.MINIMAP().update()` once the load is set, so the repaint a load asks for runs while every PC is still loading, not in the first step. It only draws (pixels and its own chunk marks); nothing it writes is simulation state. halby's `LoadPrewarm` fills more (raid, power, defence, the first fog flood); none of those showed in our runs after a load, so only the minimap came over.
- **New patch `39-save-safe`** (`GameSaver.save`): the save goes to `<name>.save.sosdet-tmp` and is moved over its place once complete (the game lists only `.save` files, so a left-over temporary file isn't offered as a save); vanilla deleted the old file first and left a half-written one if the game stopped. The two `System.gc()` calls after the save are gone. `FilePutter.zip` stops waiting after 10 s while its writer may still be writing; on Windows the move then fails, so it is tried again for up to a minute.
- **The rig's `game-save`** now notes how long the save took (test tool only; the one-off probe that also timed a `System.gc()` alone was taken out again after the review).

### Tests

| Run | What | Result |
|---|---|---|
| SX5g2 | 1 copy, `--stall-profile`, the minimap change | no step over 250 ms after the load (the longest 126 ms, step 7); end hash `2c94f0d7bbfba50` at 6,000, the same as SX5g before the change |
| SX5h | the same with patch 39 | a save **994 to 1,027 ms** (was 1,583 to 1,621: **-37%**); the saves written whole (3.4 MB each, the sizes before the change); end hash `2c94f0d7bbfba50`, unchanged |
| SX5k | kill mid-save (`build/syx/killsave.sh`): the copy saves, and is killed as soon as the temporary file appears | the copy stopped with 2.5 MB of the save written: only `...121d.save.sosdet-tmp` was left, no `.save` of the new name; the folder's other save untouched. Vanilla would have left a half-written `.save` in the list |
| `gradlew assemble` | build | passed |

Acceptance (5.3): no main-thread stall over 250 ms in the 30 s after a load **passed** (126 ms at most); the autosave holds the game thread only while the buffer fills **not met** (decision 9: it holds it for the capture and the write, 37% shorter); a save killed mid-write leaves the old save loadable **passed** (the old saves are never touched until the new one is complete). Vanilla's quick save and autosave still delete their oldest save of the same name before saving (`saveNamed`), so a stopped autosave leaves one save fewer, never a broken one.

Lockstep: neither change runs in the step or writes simulation state; the end hashes are the same with and without them.

### Review

- **Determinism:** the minimap's update writes its texture and its own chunk marks, nothing hashed or saved; it is the call step 1 made anyway, a few frames earlier. Patch 39 runs outside the step (a save holds the step) and changes only files.
- **Where `loadEnd` runs:** on the thread that loads; the minimap's pixel uploads are GL jobs, done at once on the GL thread or handed to it from the simulation thread, as at step 1 before.
- **The move on Windows:** a file just written can be held for a moment by a virus scanner (this PC runs Avast) as well as by a writer `zip` stopped waiting for; the move is tried again every 50 ms for up to a minute, then fails as vanilla's save fails (`null`, and the mod's `saveGame` throws). A temporary file left by a failed or stopped save is replaced by the next save of that name and never listed.
- **Memory without the two collections:** the save's buffer (120 bytes a tile) stays until the next collection; the heap is 4 GB (`jvmargs-launcher.txt`), and the engine's resync saves already allocate the same buffer without collecting.
- **Design:** the minimap call sits in `Hooks.loadEnd` with the other "the new game is set" work rather than in a class of its own (one line); patch 39 keeps `GameSaver.save`'s contract, so no caller changed.
- **Compared with halby:** his `LoadPrewarm` fills many caches, none of which showed after a load here; his `SyxSaveHooks` adds the background write (decision 9), the kept old save (`saveKeepOld`, the same idea as the move) and the buffer sized from the last save (not taken).
- **Problems met:** the rig's `game-save` runs between steps, so the stall sampler didn't see the save; the rig now notes the save's time itself. The kill test's first try matched no process (a doubled backslash in the match string).

## Stage 6. Citizens on threads

**Result: built and passed on its own branch (`syxspeed-6`, stacked on `syxspeed`): -6.4% / -6.9% against stage 5, identical across 1, 3 and 8 workers.** The owner approved the design's ADR on 2026-12-02 and asked for the stage to be finished whole ([engine ADR 0005](../decisions/0005-citizens-on-threads.md)). Decision 11 says why it wasn't done in the night run.

### What changed

The citizen's own update (`AIManager`, `Induvidual`, `Humanoid`) can't be shipped patched (SOS-108; the menu-safety spike below), so the stage changes what is around it:

- **6a, a path's first leg at the step's end** (patch 41; helpers in 35, 37, 50). A request with a known destination answers at once from the start's top component (the first test of vanilla's `findDest`) and queues the first leg as a path job, the same job as every later leg; the walker stands on the start tile until the step's end has found it. Callers that read the path at once (`PlanEscape`, `PlanPatrol`, caravans, `TransportEntity`) opt out with `sosdetNow()`.
- **6b, the grid phase** (patch 42, and 38 for the presence counts). The entity loop moves each entity between tile lists as vanilla does, but leaves its collision scan and its presence reports to a phase after the loop. The step workers (`StepTeam`, its size from `sosdet.stepWorkers`, entity k on share k % size) list each moved entity's overlapping neighbours and look up the components around the tiles it left and entered. The simulation thread then counts presence and resolves collisions in entity order. An entity that leaves the grid, moves again or reports itself first has its held reports made at once (`sosdetFlush`).
- **The rules:** the grid phase is the third threaded exception in `.claude/rules/determinism.md`. The measuring runs used switches (`sosdet.firstLegNow`, `sosdet.gridNow`, `sosdet.presenceNow`); the final review took them out, since a switch left on one PC would part it from the others.

### Tests (clean: the owner's game closed)

| Run | Build | ms a step (copy 1 / 2) | End hash | Result |
|---|---|---|---|---|
| S6B6 | stage 5 (`syxspeed`) | 3.131 / 3.066 | `180d9a2f2ed323d3` | identical to 40,000 |
| S6P3 | stage 6 | 2.932 / 2.851 | `4715a68cba39d79a` | identical to 40,000 |
| S6B7 | stage 5 | 3.133 / 3.068 | `180d9a2f2ed323d3` | identical to 40,000 |
| S6P4 | stage 6 | 2.928 / 2.861 | `4715a68cba39d79a` | identical to 40,000 |
| S6N3 | stage 6, presence lookups off | 2.998 / 2.943 | `d990e0609ffd90a4` | identical to 40,000 |
| S6W2 | stage 6, 3 copies at 1, 3 and 8 workers | 3.535 / 3.376 / 3.317 | `4715a68cba39d79a` | **identical to 40,000 across the worker counts** |
| S6V2 | stage 6, verify switch (`wcompverify`), 1 copy | 2.616 (one copy alone) | `4715a68cba39d79a` | **first leg 84,381/0 wrong** against vanilla's whole search; find 22,917, room 1,983, dest 94,952, exists 1,377, nearest cache 17,067, fill cache 254, all 0 wrong |
| S6L | stage 6, copy 2 on the laptop (`--remote 2`; Ryzen 3 4300U, 4 threads, so 3 step workers against this PC's 4) | 2.502 / 4.348 | `4715a68cba39d79a` | **identical to 40,000 across the two PCs**, 1,332 / 1,333 engine hashes compared, none missed |
| S6R | stage 6, `--resync 20000` | 3.067 / 3.055 | (held at the split) | **the same split as main's SXBr:** engine desync at step 20,010 in the report section only; clock, soldiers, divisions, projectiles, entities and world equal (SOS-259) |

- **The gain:** stage 5 3.132 / 3.067 ms, stage 6 2.930 / 2.856 ms: **-6.4% / -6.9%**. The plan's gate for the stage was -30%; it is not met, because the part that costs, the citizen's plan choice, stays on the simulation thread (ADR 0005, "Options rejected").
- **Attribution** (runs X, Y, J taken while the owner played, so only their ratios count): 6a alone about -3.5%, 6b's collisions alone about -4%, both -6%; the presence lookups add 2.2% / 2.8% on the clean PC (S6N3 against S6P3/P4).
- **Same on every PC:** every run kept its copies identical; the end hash is the same for 1, 2 (default 4 workers), 3 and 8 workers. Runs repeat: S6P1 to S6P4 all end on `4715a68cba39d79a`.
- **Single player:** without a session every hook gives vanilla (the review's first finding fixed that for `resumeThreaded`).
- **Same after a load:** nothing a phase computes outlives the step. Decision 3's check (each copy against main's same copy) can't apply to a stage that changes behaviour, since its hashes differ from main's from the first step. S6R shows the next best: after the load the two copies keep every simulated section equal, and split only where main's own resync run splits (SOS-259, the report section at step 20,010).
- **Another PC:** S6L ran copy 2 on the laptop (another CPU, another worker count): the same end hash as every run on this PC.

### Review

An independent review of the stage's diff found, and the stage fixed:
- `resumeThreaded` waited for a queued leg outside a session too, so in plain single player a walker could stand until vanilla's own path thread reached its job: now only in a session step.
- `Animal` and `Induvidual` report presence straight through `SFinderEntity.report` (a hunt reserved, a pasture, a type change); with a move's reports held, a count could drift. `report` now makes the held ones first.
- The verify switch compared the 6a answer with vanilla's component search only; it now compares with vanilla's whole search.
- Kept, by reasoning: an entity moved into "the unknown" by another's handler before the phase still has its collisions resolved (vanilla had resolved them at its move).

The finishing review (`code-review`, high) then found, and the stage fixed:
- a first leg to the start's own tile (or the next one) could be answered yes where vanilla's search says no, when `setNear` fails: such requests now keep vanilla's search;
- the measuring switches were per-PC settings that change the game: taken out;
- a step worker's failure could be rethrown by the next phase when share 0 failed too: cleared every phase;
- a phase of a few items woke every worker: under 64 items the simulation thread runs every share itself (the same per-share slots);
- the team's size was the process's, so the unit tests couldn't choose it: a constructor argument, tested at 1, 3 and 8.

Kept and named as gaps: the grid's logic lives in the patched `Grid`, where it can't be unit-tested (as stage 1's search loops); `StepTeam` repeats `PathWorkers`' barrier; 6a's callers opt out one by one, so a new game version's caller needs a review. Re-run on the fixed build: S6F5 (R, 2.913 / 2.903 ms, identical, end hash `4715a68cba39d79a`, unchanged), S6W3 (1, 3 and 8 workers, identical), S6V3 (first leg 84,154/0 wrong), raid3 (**PASS**: the same hashes in three games to step 17,900, all 12 loading windows opened and closed).

Stage 8 depends on stage 6's profile (the slowest share over 20% behind), so it is judged from the current one below.

## Stage 7. The frame

**Result: built, measured, not merged (decision 12).**

The rig's copies are 10x10 windows moved off the screen, so a drawn measurement used the rig's `--window` (1280x720, on the screen, muted for the run; the plan's 1080p isn't a rig option) on one copy at 25x for 20,000 steps.

| Run | Build | Wall seconds | End hash |
|---|---|---|---|
| SX7 (R, copy 1, 40,000 steps) | stage 5 + the hand-off | 139.0 | `180d9a2f2ed323d3` (the baseline's) |
| SX1b (R, copy 1) | stage 1b | 141.1 | `180d9a2f2ed323d3` |
| SX7w (drawn, 20,000 steps) | stage 5 + the hand-off | 57.6 | `113ab869dde9b8d7` |
| SX6w (drawn, 20,000 steps) | stage 5 | 57.8 | `113ab869dde9b8d7` |

What was built (halby's `glHandoffPark`, in patch 80's `CORE`): the updater parks in `swapAndPoll` and unparks the GL thread; the GL thread parks instead of sleeping 1 ms between checks and unparks the updater once the swap's synchronous part is done; a GL job handed over unparks the GL thread.

## Stage 8. Path shares by cost

**Result: built and measured, not merged (decision 13).** The code is kept on branch `syxspeed-8` (commit `d3d163c`, stacked on stage 6).

### The condition

Stage 6's build with per-share timing added (S8M): over the rounds of more than one job, the slowest share took 0.336 ms a step and the mean share 0.223 ms, **50% behind**; the plan's condition is 20%. A step queues 4.8 jobs on average.

### What was built

`PathShares` (engine): the jobs by estimated cost, the costliest first, each to the share with the least estimated work so far; equal costs keep job i on share i % 3. The game's step queue (patch 35) gives each job's cost (the tiles between its start and destination, the only estimate a job carries) and runs the job the engine names. Unit tests for the rule (`PathSharesTest`) and the workers.

### Tests

| Run | Split | ms a step (copy 1 / 2) | Path ms a step | Slowest share / mean | End hash |
|---|---|---|---|---|---|
| S8A1 | by cost | 2.940 / 2.912 | 0.407 | 0.366 / 0.225 | `4715a68cba39d79a` |
| S6P5 | index (stage 6) | 2.940 / 2.855 | 0.379 | | `4715a68cba39d79a` |
| S8A2 | by cost | 2.936 / 2.885 | 0.411 | 0.371 / 0.226 | `4715a68cba39d79a` |
| S6P6 | index (stage 6) | 2.928 / 2.907 | 0.369 | | `4715a68cba39d79a` |
| S8D1 | by cost, with per-job timing | 2.948 / 2.884 | 0.407 | 0.364 / 0.225; best possible 0.248 | `4715a68cba39d79a` |
| S8D2 | index, with per-job timing | 2.921 / 2.861 | 0.373 | 0.341 / 0.226; best possible 0.248 | `4715a68cba39d79a` |

- **The estimate predicts nothing:** the correlation of a job's distance with its time is 0.002 to 0.023 over about 190,000 jobs a run. The split by it makes path time 7 to 10% worse than the index rule, which spreads consecutive jobs (often the same kind) over the three shares.
- **What a perfect split would buy:** per round, max(longest job, mean share), summed: 0.248 ms a step against the index rule's 0.341, about 0.09 ms, 3% of the step. Only a split that balances as the jobs run (a shared job counter) could take it, and the plan keeps job-to-share fixed on purpose: if any job's answer depended on what its share's scratch held from earlier jobs, two PCs would part.
- **Evidence for a later card:** under a completely different assignment of jobs to shares (S8A, S8D1) the end hash at step 40,000 is stage 6's own. The jobs' answers don't seem to depend on their share. Proving it (a verify mode that runs each job on two scratches and compares) would allow the shared counter.

## End of the plan: the tests in 5.4

Every run on the final build (stage 5's commit and the docs after it; stage 7's hand-off taken out again). The mod: SOSGSGMP main (`a5406f2`) built against this engine jar (`compileJava compileTestJava`, then `build`: passed), plus one test-tool fix (below).

| Test | Command | Result |
|---|---|---|
| Long run | `rig.py city`, Mogus-72, two copies at 25x, 200,000 steps (SXL) | **PASS:** identical to step 200,000, 6,666 engine hashes compared, none missed |
| Long run through a resync | the same with `--resync 100000` on this branch (SXLr) and on main (SXBLr) | **PASS as decision 3 defines it:** each copy equal to main's same copy at every step both reached (copy 1 to 100,320, copy 2 to 100,455). The copies split from each other at step 100,003 on both builds (SOS-259) |
| Raider attack | `tools\raid3.py prep`, then `run` (SOSGSGMP), scratch data folder with both mods installed | **PASS:** the same hashes in all three games to step 16,200, no desync; BATTLE_START, VIEW_START, VIEW_END and BATTLE_END opened and closed on every game (loading windows 10.8 to 12.4 s) |
| Save 94 | `tools\twopc.py --here --mods-from <SOSDET-wt\syxspeed> --campaign 6a3dfa272df0eaf1:94 --battles auto --speed 25 --steps 9000` | **PASS:** three games resumed the three-player campaign and kept the same hashes to step 9,000 (45 hash lines), no desync, no crash. No battle prompt came up in those steps, and stationing needs a player: both are for the owner's session |
| Two PCs | `tools\twopc.py --mods-from <SOSDET-wt\syxspeed> --steps 9000 --speed 10`, the joiner on the laptop | **PASS:** a new two-player game, the joiner on the laptop: 15 common hash steps to step 9,000, 0 differ, no desync, no crash file |
| Playtest | the next playtest's logs | not yet |

**Again on stage 6's build** (2026-12-02, `syxspeed-6`; the mod, SOSGSGMP `syxspeed-tests` at `92ee1c6`, built against this engine jar and installed with it in a scratch data folder; every game's `SOSDET.jar` checked equal to the build's):

| Test | Result |
|---|---|
| Raider attack (`raid3.py prep`, then `run`) | **PASS:** the same hashes in all three games to step 17,700; the sally's melee ran through the grid phase; BATTLE_START, VIEW_START, VIEW_END and BATTLE_END opened and closed on every game (10.9 to 12.8 s); victory and spoils taken |
| Save 94 (`twopc.py --here --campaign 6a3dfa272df0eaf1:94 --battles auto --speed 25 --steps 9000`) | **PASS:** three games, the same hashes to step 9,000 (45 hash lines), no desync, no crash file |
| Two PCs (`twopc.py --steps 9000 --speed 10`, the joiner on the laptop) | **PASS:** 15 common hash steps, 0 differ, no crash file on either PC |
| Rig across PCs (S6L, copy 2 on the laptop) | **PASS:** identical to step 40,000, the same end hash as on this PC |
| Long run (S6LONG, two copies, 200,000 steps) | **PASS:** identical to step 200,000, 6,666 engine hashes compared on each copy, none missed; 2.728 / 2.691 ms a step |

**A test-tool fix found on the way:** `twopc.py --campaign` looked for a joining player's record next to its saves, in `reports\<campaign>\<player>\`; since the data folders' layout 2 (SOSGSGMP #131) the records are in `logs\<campaign>\<player>\`. It now looks in both (SOSGSGMP, `tools/twopc.py`).

**Targets (5.5):** the step -40% is **not met** (-9.4% / -10.3%); the summary says where the time is. Spec §13's 5x for a 10,000-person city in a two-PC session was not measured (Mogus-72 has 4,200 people). Single player: stages 1, 2, 1b and 5 leave it unchanged (the same end hashes as the baseline); stage 4, the only one that would change it, wasn't ported.

## The final review (sos-finish-work)

An independent review (`code-review`, high) of the whole branch found ten points. Each, and what was done:

| Finding | Done |
|---|---|
| Patch 39's move retried every `IOException` for a minute on the game thread, so a lasting refusal froze every PC for 60 s before the save failed anyway | **Fixed:** only a `FileSystemException` other than a missing file is retried, every 50 ms for up to 10 s; a file system without atomic moves gets a plain move |
| A failed save left its `.sosdet-tmp` file | **Fixed:** the save's `IOException` path removes it |
| Save listeners get the temporary path (`a.exe(f.path)`) | **Stays:** the only listeners are SOSDET's own and the rig's, and neither reads the path; the mod registers none. Noted for any mod that would |
| When a dense search gives up part-way (-2), the nearest cache's record kept the dense try's marks and vanilla's again | **Fixed:** `NearestCache.restartRecord` drops them before vanilla's search (patch 37, `lvFind`) |
| The same fallback asks the finder again about components the dense try already asked; a finder that draws (`SFinderEntity.findSafety`) would draw twice where vanilla draws once | **Stays, noted:** it happens only when a search meets a retired component, which the step's graph never offers (searches run on the simulation thread or at the step's end, never during a graph update); the same on every PC; the 200,000-step run kept the baseline's hashes |
| The dense searches check `retired()` and the index where vanilla checks a component against the level's map (`to != l.get(centre)`, its "filthy threads" guard) | **Stays, by reasoning:** the two differ only for a graph changed under a running search, which SOSDET's step doesn't allow; 111,719 verified searches showed no difference. Adding vanilla's lookup per edge would give back much of stage 1's gain |
| With `wcompverify` on, the dense pass asks the finders too, so the game isn't the same as without it | **Fixed in the docs:** the rig README says to run it on one copy alone, never compared with others (as every verify run here was) |
| The search logic lives in the patched `SCompFinder` (about 350 lines), not in engine code | **Stays, a gap against AGENTS.md's "logic in the engine":** the searches read the finder's private state and vanilla's search beside them; `CompHeap`, `NearestCache` and `FillCache` are engine classes with the testable parts. A later step could move the loops behind a narrow interface |
| `lvFind`, `lvFindRoom` and `lvFindDest` repeat one verify-and-fallback scaffold | **Stays, a DRY gap:** each calls a different vanilla search with different arguments; one helper would need lambdas (allocation in the step) or a kind switch with every argument |
| The verify flag is read and poll counters kept in the shipped path | **Stays:** a volatile read per level search and an int increment per poll, small against the search; measured within the stage's figures |
| THIRD-PARTY-NOTICES named only patch 36 and `CompHeap` | **Fixed:** the caches, patches 38 and 39 added. **Open for the owner:** halby's own classes (not game code) that the caches come from carry no stated license; the notice credits them, but publishing SOSDET's code needs halby's permission or a license |
| The rig's `game-save` kept a measuring `System.gc()` | **Fixed:** taken out |

After the fixes:

| Run | Result |
|---|---|
| `gradlew build` | passed, 481 tests, 0 failures |
| SXF: R, two copies, 40,000 steps | **all copies identical to step 40000**; end hash `180d9a2f2ed323d3`, the baseline's |
| SXFs: 1 copy, three `game-save` | saves of 1,028, 1,023 and 1,055 ms, each written whole; no temporary file left; identical to step 6,000 |
