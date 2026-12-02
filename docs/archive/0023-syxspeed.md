# SyxSpeed's techniques in SOSDET: the work plan

Status: started 2026-12-02 02:01 (owner's order of 2026-12-01), run overnight with every decision delegated (see `syxspeed-report.md`, "Decisions"). Moved here from SOSGSGMP `docs/plan/syxspeed.md`; the report of the work is `syxspeed-report.md` next to this file.

SyxSpeed and our mods never run together (owner, 2026-12-01). We take halby's techniques, not his mod: each one is rebuilt inside SOSDET's patches so that every PC computes the same result.

## 1. Sources

- halby's `developer_pitches.md` and `bugs_in_vanilla.md` (`C:\ClaudeFolder\SYXSPEED`, copies of 2026-10-26).
- halby's roadmap (halbystarcraft.github.io/syxspeed-roadmap, 117 cards with measured gains, data of 2026-10-20).
- The Workshop page and change notes to 2026-11-25.
- **The jar of 2026-11-25, decompiled** with Vineflower 1.12.0 into `C:\ClaudeFolder\SYXSPEED\decompiled-2026-11-25\` (482 classes, none failed, not obfuscated). File and line references below are into that folder. halby's code is free to reuse; the parts copied from the game fall under Gamatron's licence.
- The owner's analysis of 2026-10-26 (`syxspeed-analysis.pdf`), SOSDET plan 0015 (SOS-106) and the SOS-108 spike report (branch `SOS-108-citizen-spike`).

## 2. Where we start

- **The step (Mogus-72, own-city mode, 3.34 ms):** citizens (`ENTETIES`) 59%, path jobs at the step's end 18%, the rest of the city 7%, scripts 4%, the world 4%, battle threads, events, hash and reports 8% (SOS-106).
- **Inside citizens (SOS-108):** searches are half their time; the component search (`SCompFinder`, its flooder and heap) about 30%; `SPath.request`'s first leg 39%; `SFinderFindable.reserve` 15%.
- **Already in SOSDET:** path jobs on 3 fixed shares at the step's end (SOS-37, patch 35); the path heap with vanilla's tie order (patch 36); random streams per part of the step (patch 20); a fixed step (patch 10); a world hash in 14 parts; the rig's two-copy runs and `wprofile`.
- **The rule:** a port must give the same result on every PC, after any load (resync, hot-join, view thaw, resume) too. It need not match vanilla, but where it doesn't, the owner approves the change, since SOSDET's patches also run in single player.

## 3. halby's reproducible mode, and what we take from it

`speedup.lab.Determinism` is halby's bench mode, switched on from his lab config or autopilot (`passes=N`, `seed=N`). Players never see it. In it:
- each frame runs a fixed number of simulation passes, so the result doesn't depend on frame timing;
- `RND` is reseeded at every load and at the first pass;
- on worker threads, each citizen draws from its own `Random`, seeded before its update by `SyxParTick.detSeedOf(slot)`, a mix of the pass number and the citizen's slot (`SyxParTick.java` lines 2704, 2736; `RND.java` line 54). Which worker runs a citizen doesn't matter;
- draws made on the main thread outside the simulation go to a separate stream (`RND.rDetSide`, line 136), and a tracer prints the call stack of any draw from outside the simulation or from another thread (`RND.traceSite`);
- every 960 passes it logs a hash of every entity's position and speed; it can also hash each block of 1,024 entities and dump positions, to find where two runs part;
- 26 places switch a feature off (`Determinism.on()`): halby's own list of what isn't reproducible.

**What it gives us:**
1. **The per-citizen random seed** for the parallel tick (stage 6). In SOSDET the pass number becomes the step and the mix starts from SOSDET's seed, so every PC, and a PC that just loaded a resync, draws the same.
2. **The list of what to leave out**, used as the checklist for every stage:
   - worker count by free CPUs, team auto-tune, contention priorities;
   - the two-half pipeline's overlap (`SyxPipe`), the order-free merge (`orderFree`, `SyxParTick.java` line 3181), stealing without the owner's wait (`SpinTeam.java` line 189);
   - "keep walking while the next leg is being searched" (`pathContWait`, `SPath.java` line 493), render overlap, the async patrol map;
   - memos with a time-to-live (law boost, build points, the failed-seat memo, the nearest-cache TTL, plan memo age);
   - collision pair triage on workers (`Grid.java` lines 481, 545), the idle "meet" resume, the child roll, the periodic stat update on workers;
   - path workers above 1;
   - a slot picked by `System.identityHashCode` (`SFinderHome.java` line 146), which differs per JVM.
3. **A first check before stage 6, for free:** halby's mode hashes only entity positions and speeds, and compares runs on one PC. It's evidence, not proof. Stage 0 uses it to see whether his parallel tick gives the same hash with 1, 4 and 8 workers before we build ours.
4. **The draw tracer and the per-block hash** are ideas for SOSDET's own tools: a draw from a worker thread outside a citizen's seeded stream should be caught in a test run, not found as a desync.

What we don't take: the mode itself. SOSDET already has a fixed step, its own random streams and a fuller hash.

## 4. The work

Every stage ends with the same checks (section 5). Stages 1 to 5 need no threads and no ADR; stage 6 needs the ADR.

### Stage 0. Evidence from halby's own build (spike, no SOSDET code)

- On this PC, single player, SyxSpeed alone (no SOSDET, no SOS GSG MP), Mogus-72 or halby's 12k city: reproducible mode (`passes=8`, fixed seed), mode B, with 1, 4 and 8 workers, 9,600 passes each, then compare the hash lines.
- Same hashes: his parallel tick is thread-count-independent in practice, and stage 6 copies his design. Different: the per-block hashes and dumps show where it parts, and stage 6 must close that first.
- Also measure, on the same save, mode V against mode B with only the exact parts on (dense search, caches), for an expected gain without threads.
- Report: `docs/plan/spikes/syxspeed-reproducible.md` in SOSDET.

### Stage 1. The flat-array component search

- **What:** `SCompFinder`'s searches (`find`, `findDest`, `exists`, the room search) on flat arrays: per-node `int`/`float` arrays reset by an epoch stamp, a 4-ary heap keyed by the value's bits then an insertion sequence, so ties pop in insertion order, the rule patch 36 already uses. `SCompFinder.DenseScratch` (line 2154), `denseFind` (1357), `denseFindDest` (1508), `denseFindRoom` (1628), `existsDense` (409).
- **With it:** the components' edges as flat lists (`SyxEdgeCsr`), the level-0 component map in 4×4-tile blocks (`SComp0Map`, `comp0-layout`), one presence lookup instead of two (`FindableData`).
- **Lockstep:** each of SOSDET's 3 path shares gets its own scratch. halby switches his dense *fill* off in reproducible mode (line 280): port `find`/`findDest`/`exists` first, and the fill only after a check that it returns the same components in the same order.
- **halby's gain:** +14 to 16% alone, -16.8% when removed; the biggest exact gain. On our step it speeds up the 30% of citizen time the component search takes, plus the path jobs.
- **Tests:** halby's verify mode (`denseDijkstraVerify`: every 8th search compared with vanilla's) ported as a rig switch, run once with zero mismatches.

### Stage 2. The search caches

- **Nearest found and not found** (`SyxNearestCache`, `nearest-neg`): "nearest X from component C within N", and "nothing within N" (68 to 76% of service searches in saturated cities). Valid while the graph version and the finder's empty/non-empty flips are unchanged (`SyxNearestCache.key`, line 68; `SyxFindableEpoch`). Without halby's time-to-live.
- **Fill cache** for random-walk picks (`SyxFillCache`, `SFinderRND`), same key.
- **Radius memo** for janitors (`RadiusChecker`, `radius-memo`), keyed by centre, radius, graph version.
- **Lockstep:** exact, so a cache emptied by a load gives the same answers as a full one. Filled only inside the step, never by the UI (SOSDET's cache audit). A cache used on the path shares is per share. The graph version must be a counter of the simulation, the same on every PC and saved or rebuilt identically at a load.
- **halby's gain:** +6 to 12% in saturated cities.

### Stage 3. Collision and the small exact caches

- **Collision broadphase** on an int mirror of hitboxes (`Grid`, `EPHYSICS`, `ResolverTile`, `collide-broadphase`): same visiting order, bit-identical.
- **Small exact caches, as one batch:** `Humanoid.division()` per slot, invalidated by `StatDivision.set` (`humDivCache`); no hostility lookups while nobody is hostile (`hostile-none`); `hType` memo; child-meet memo; availability bit mask; `SubmergedMap`'s double lookup; int bounds check; no-op stat writes skipped; raid power once per refresh; the battle AI's offence states skipped with no enemy division (`strategos-idle-gate`, if it proves exact in a battle run).
- **halby's gain:** each under 1 to 5%; citizens being 59% of our step, worth it together.

### Stage 4. Memos that change behaviour slightly (owner's approval)

- Failed bench and seat searches remembered for 10 game seconds (`nearest-neg0`); law boost per class and race for 8 steps; realm build points every 16 steps (SOSDET patches `RDBuildPoints`); "closer home?" 1 time in 4; the crime and student rolls before the boost lookup.
- **Lockstep:** halby switches every one of these off in reproducible mode. Ours count steps, never wall time, and are cleared on every PC at every load (resync, hot-join, view thaw, resume), so all PCs start them from the same step. The 1-in-4 choice uses the citizen's id, never an identity hash.
- **halby's gain:** +2.4%, 0.7 points, 1.6 points, up to +9.6% on one city.

### Stage 5. Hitches

In lockstep one PC's freeze stalls every PC.
- **Load prewarm** (`speedup/feat/LoadPrewarm.java`): raid, power, defence and grid caches and the first fog-of-war flood (about 220 ms on 12k) filled on the load screen. We load often: views, resyncs, battles. Only fills that the step would compute the same way anyway.
- **Saves:** the save's file write on a background thread to a temporary file renamed when done; the old save kept until then; the buffer sized from the last save (vanilla bugs #21 to #23; `game/save/SyxSaveHooks`). Shared with the mod's campaign, battle and resync saves, so the mod's save code changes in the same batch.
- **The GC flag:** a README line telling players to remove `-XX:+UseSerialGC` from the launcher's settings (a 0.5 s freeze after loads). SOSDET doesn't change the launcher itself.

### Stage 6. Citizens on threads (ADR first)

The ADR records the second exception to "no multithreaded updates" (path jobs are the first) and the design below.

**6a. Searches as step-end jobs** (SOS-108): the first path leg (`SPath.request`), then `SFinderFindable.reserve` and the other plan searches, queued during the step, run on the path shares at its end against the state then, answered next step. The citizen waits one step, the same on every PC. halby tried an async first leg and dropped it (no gain); his was timed, ours is at a fixed point, so measure it alone first.

**6b. The parallel citizen tick** (halby's design, `SyxParTick`, `SpinTeam`, `SyxHum`, `SyxTransWorker`):
- **Keying:** each citizen to a chunk of 16 tiles, chunks in 4 colours, so neighbouring chunks never run at once.
- **Parallel phase:** a fixed team of workers runs each citizen's own-state work (movement, the AI state tick, the plan searches); the world is read-only. Everything that touches shared state goes to the worker's log (`SyxParTick.Log`): presence reports, division position reports, tears, collision pairs, deferred citizens.
- **Serial phase** (`serialPhase`, line 3016): presence, division reports, tears and collision pairs applied, then every deferred citizen resumed in ascending slot order, at the statement where the worker stopped.
- **Per-worker scratch:** vanilla's shared static scratch objects become per-worker (`TransScratch`); snake2d's lists share one iterator per list (vanilla bug #6), so workers iterate with their own.
- **Random draws:** each citizen's own stream, seeded from the step and its slot (section 3).
- **Lockstep:** every apply order is a function of the state (task order, slot order), never of which worker finished first. A fixed worker count for the session, or proof that the result doesn't depend on it (stage 0). Everything on section 3's list stays out. halby's widening of what may run on a worker (walking states, divisions, the whole-second block, animals, transitions) comes over one group at a time, each with its own two-copy run.
- **halby's gain:** +28% of his +126% total; +107% to +279% over vanilla 0.71.73 with the whole stack. His first complete version lost 21 to 23%: the gain comes from widening the parallel part. About 14,800 lines in his build.

### Stage 7. The frame

The rig doesn't draw, so this stage starts with a GUI measurement method (steps a second in a drawn game at 25× and at max speed, from the engine's status line). In play the session runs at the slowest PC's pace.
- **GL frame hand-off** with park/unpark instead of 1 ms sleeps (`snake2d/CORE`, SOSDET patch 80): +6 to 9%.
- **Thread priorities** (game thread up, background workers down) and the **1 ms Windows timer** (`timeBeginPeriod(1)`), for steadier pacing.
- **Render savers:** no `glGetError` poll while GL debug is off; the zoomed-out entity loop stops at the last live slot with int bounds; light traces cached; terrain codes at max zoom-out built on workers (5.4% of the main thread at that zoom). Each checked to write no simulation state (SOSDET found drawing that does, patch 67).
- **Not the frame budget:** halby took his 50 ms frames out (no gain with the parallel tick; the game's author asked for 25 ms). SOSDET paces its own steps.

### Stage 8. Path shares by cost

SOSDET's shares split jobs by index (every third job). If the profile shows one share finishing late, split by an estimated cost, still a fixed rule; halby's heavy-first order (`sortHeavy`), not his work stealing. SyxSpeed's other path-worker fixes don't apply: SOSDET's step jobs have no per-job lock (`FinderThread.java` line 1072), don't use vanilla's stop-and-spin or queue (lines 297, 1012), and `WorkStealingPathPool` is dead code in his jar.

## 5. Tests and acceptance criteria

### 5.1 The standard run (R)

Rig, Mogus-72, own-city mode, two copies at 25×, 40,000 steps (about 42 minutes of game time), `wprofile` every minute. One run gives both the profile and the hash comparison. About 4 minutes now (at 3.34 ms a step a copy can't keep up with 25×'s 400 steps a second); shorter as the step gets faster, down to 100 s at the 25× cap.

A baseline R is taken once, on the day the work starts (main has changed since SOS-106). Each stage's R is the next stage's "before".

### 5.2 Every stage

A stage isn't done without all of these:
1. **Same on every PC:** R's two copies keep identical hashes to 40,000 steps.
2. **Same after a load** (from stage 2 on): R with `--resync 20000` stays identical to 40,000.
3. **It pays:** the step's mean improves by at least the stage's figure in 5.3, or the stage isn't merged and the report says why. Two baselines agreed to 1% in SOS-106; less is noise.
4. **Nothing else slows:** no part of the step's profile grows by more than 2%.
5. **No allocation in the step:** a Java Flight Recorder allocation sample on the game thread shows none from the new code.
6. **SOSDET's rules:** a line in SOSDET's `docs/hooks.md` per new patch; halby credited in THIRD-PARTY-NOTICES.md (the release audit's open item for patch 36 is fixed in stage 1); the menu safety check passes (`AIManager` and `Induvidual` can't be shipped: SOS-108's finding).
7. **Builds:** SOSDET's build and tests, and the mod's fast check against the new engine jar.

### 5.3 Per stage

| Stage | Runs | Passes when | Time |
|---|---|---|---|
| 0. Evidence | halby's build alone, single player, reproducible mode, 3 runs at 1, 4 and 8 workers, 9,600 passes | Either result: same hashes, or a report of where the runs part. It shapes stage 6. | ~15 min |
| 1. Component search | R; one copy with the verify switch on, 40,000 steps (kept apart: it skews the profile) | Zero mismatches with vanilla's search; the component search's own profile entry -40% or more; the step -5% or more | ~8 min |
| 2. Search caches | R with `--resync 20000`; the verify run | Zero mismatches with uncached searches; step -3% or more; hit rates in the profile | ~8 min |
| 3. Collision and small caches | R | Bit-identical to the run without them; step -2% or more for the batch | ~4 min |
| 4. Memos | R with `--resync 20000` | Identical through the resync; every behaviour change listed and approved by the owner; step -2% or more | ~4 min |
| 5. Hitches | R; a `--stall-profile` run across loads; a script that kills the game mid-save | No main-thread stall over 250 ms in the 30 s after a load; the autosave holds the game thread only while the buffer fills; a save killed mid-write leaves the old save loadable | ~15 min |
| 6. Parallel citizens | Per group moved to the workers (about 6 to 8): R with 3 copies at 1, 3 and 8 workers and `--resync 20000`. At the stage's end: `--remote` with the laptop (another core count). | Identical hashes across worker counts, through the resync, and across the two PCs; no worker draws outside its citizen's stream (a draw tracer, run once); step -30% or more against stage 5's | ~40 min |
| 7. Frame | A drawn game at 1080p; a two-copy run with one copy drawn | Steps a second at max speed +10% or more; the drawn and undrawn copies stay identical | ~15 min |
| 8. Path shares | R, only if stage 6's profile shows the slowest share over 20% behind the average | Path jobs -10% or more | ~4 min |

### 5.4 At the end of the plan

| Test | What | Passes when | Time |
|---|---|---|---|
| Long run | Rig, Mogus-72, two copies, 200,000 steps (about 11 game days), `--resync 100000` | Identical hashes throughout | ~12 min now |
| Raider attack | `tools\raid3.py run` (SOSGSGMP): three games on this PC; the raiders invade the host's capital, the host sallies, the joiner watches the battle and leaves, the host wins and takes the spoils | raid3's own pass: same hashes in all three games, every loading window opened and closed | ~10 min |
| Save 94 | `tools\twopc.py --here` on campaign `6a3dfa272df0eaf1:94`: the three-player campaign with every pair in an agreement and two armies on the world map, played with stationing and a battle | Same hashes in all three games; stationing and the battle work as before | ~15 min |
| Two PCs | Twopc with the mod, this PC and the laptop | Same hashes, no desync, no crash | ~15 min |
| Playtest | The next playtest's logs (recorder, desync reports) | No new hitch or desync traced to this work | — |

### 5.5 Targets for the whole plan

- **The step:** Mogus-72 at least 40% faster than the starting baseline (about 2.0 ms from 3.34). A target, not a gate: if missed, the final report shows where the time went.
- **Spec §13:** a 10,000-person city at 1× is required today. After the work, the same city holds 5× in a two-PC session.
- **Single player:** stages 1 to 3 and 5 to 8 leave single-player results unchanged; only stage 4 changes them, as approved.

### 5.6 What the tests need built

- A rig switch per verify mode (stages 1 and 2), ported from halby's (`denseDijkstraVerify`).
- Per-copy settings in the rig (stage 6's worker counts per copy).
- A drawn copy in the rig (stage 7).
- A draw tracer for worker threads (stage 6).
- A kill-mid-save script (stage 5).

About 3 hours of runs over the whole work, plus reruns when something fails.

### 5.7 Tests with the laptop

Two tests use the laptop as the second PC: stage 6's `--remote` run and the end-of-plan twopc between the two PCs.
- **What the session expects:** Radmin VPN running and connected on both this PC and the laptop, each reachable from the other through it.
  - The rig reaches the laptop over SSH through Radmin; the address goes only in the `SOSDET_RIG_REMOTE` environment variable, never in a tracked file, since SOSDET is public.
  - The laptop's game folder is set up for the rig as for earlier remote runs.
- **Checks before the first laptop test:**
  - the laptop answers a ping over Radmin;
  - an SSH login works;
  - the laptop's game folder is there;
  - the rig relay's port is open from Radmin's range.
- **If any check fails:** the session doesn't wait or stop. It runs everything else, marks the laptop tests "not run" in the report with the failed check, and lists them for the owner to run once Radmin is back.

## 6. Reviews and the report (owner, 2026-12-01)

**One report file for the whole work:** `docs/plan/syxspeed-report.md` in SOSDET, plain text (Markdown), started with the baseline run and added to at every stage. Nothing is written elsewhere and nothing is left for the end.

**At every stage, in this order:**
1. **Build** the stage.
2. **Run** its tests (5.3).
3. **Review** the stage's diff before it counts as done. The review checks:
   - correctness;
   - SOSDET's determinism rules (`.claude/rules/determinism.md`);
   - section 3's checklist: nothing timing- or per-PC-dependent, no `identityHashCode`, no draws outside the step's streams, caches filled by the step only;
   - AGENTS.md's design review (KISS, DRY, SRP, cohesion, coupling);
   - allocation in hot paths;
   - a line-by-line comparison with halby's code and with the game's source.
   
   Every finding is fixed, or written down with the reason it stays. A fix that touches the step reruns the stage's tests.
4. **Write the stage's section** in the report file.

**Each stage's section holds:**
- **What changed:** patches and game classes touched, and the halby classes it came from (with file and line in `decompiled-2026-11-25`).
- **What differs from halby,** and why: the lockstep changes.
- **Review:** each finding, and what was done about it.
- **Tests:** every command run, its result, the hashes (identical or not, to which step), the profile before and after (each part's ms and the step's), and the stage's acceptance criteria, each marked passed or failed.
- **Behaviour changes,** if any (stage 4), for the owner.
- **Problems met** and how they were solved; what was verified only by reasoning; what's left open.

**At the end:**
- The end-of-plan tests (5.4) and the targets (5.5) get their section.
- A summary goes at the top: the step's time from the baseline through every stage, what passed, what didn't, and what's left.
- The file is then compiled into one presentable PDF, `docs/plan/syxspeed-report.pdf` in SOSDET (not committed):
  - a title page and the summary first;
  - a chart of the step's time across stages, and one of each part's share before and after;
  - a section per stage with its tables.
  
  It's built from an HTML page printed to PDF with Chrome (`--print-to-pdf`), as the earlier reports were.

**After every test has passed:**
1. Finish the work: a review of the whole diff in both repositories, the docs brought up to date (SOSDET's architecture and hooks, this repository's HANDOFF), and the PRs (SOSDET's first).
2. Then assemble a playtest pack from merged main, with its changelog and the Workshop changelog entry.

## 7. Not taken, and why

- DirectX 12 renderer (opt-in in SyxSpeed, no gain once warm); corridor cache, render decimation, JVM flag tuning (halby measured no gain); region-parallel commit (halby: under 5%); the AI-decision prototype `jake-planintent` (level with his B).
- halby's mod loader, Java agent, hook framework and save migration: they exist to coexist with other mods; SOSDET ships its classes.
- halby's "outside a mod" list (a dense live-entity list, typed entity ids, struct-of-arrays entities) is possible for SOSDET, but large. One part comes in anyway: per-worker list iteration in stage 6.
- The game's 0.71.73 beta has its own async paths, path heap and half the citizens per tick; moving off 0.71.44 is out of scope (spec §2).

## 8. Owner decisions

The work starts when the owner says "start". These are asked at the stage they belong to:

1. **Stage 0:** run SyxSpeed alone on this PC for the evidence?
2. **Stage 4:** approve the small behaviour changes (single player too)?
3. **Stage 5's saves** change the mod's save code too: in this work, or a mod batch of its own?

## 9. Not read yet

Read in the decompiled code: the dense search's scratch and heap key, the nearest-cache key, `RND`'s streams and `detSeedOf`, the reproducible mode and its 26 switches, the path-worker lock and stop, `WorkStealingPathPool`, the outline of `SyxParTick` and its serial phase. Each stage reads its classes in full before porting: the dense search loops and `SyxEdgeCsr`; the fill and radius caches; the small caches; `SyxParTick`'s keying, colour phases and resume, `SyxHum`, `SyxTransWorker`, `SpinTeam`; `LoadPrewarm` and `SyxSaveHooks`. Decompiled code has no comments and no local names, and halby's `// SYXSPEED-PATCH` markers are gone: compare each changed class with the game's source to find his edits.
