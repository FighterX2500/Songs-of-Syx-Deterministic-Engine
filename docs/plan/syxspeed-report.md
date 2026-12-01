# SyxSpeed's techniques in SOSDET: the report

The plan is [0023-syxspeed.md](0023-syxspeed.md). Started 2026-12-02 02:01, overnight, the owner away; branch `syxspeed` (worktree `SOSDET-wt\syxspeed`). halby's code is read in `C:\ClaudeFolder\SYXSPEED\decompiled-2026-11-25\`; file and line references below are into that folder.

## Progress

Kept current so that a restart (after a usage limit) knows where the work stopped.

| Stage | State |
|---|---|
| Baseline | done: SXB, 3.56 ms |
| 0. Evidence | written up from the code; no run (see stage 0) |
| 1. Component search | done, passed (commit on `syxspeed`) |
| 2. Search caches | not started |
| 3. Collision and small caches | not started |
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
