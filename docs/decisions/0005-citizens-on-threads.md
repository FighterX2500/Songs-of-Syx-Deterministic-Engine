# 0005: Citizens on threads: read-only phases on workers, every write in order on the simulation thread

Status: Accepted (owner, 2026-12-02: "ADR approved", the design decided by the agent under the owner's delegation) · Plan: [0023, stage 6](../archive/0023-syxspeed.md) · Report: [SyxSpeed report](../archive/syxspeed-report.md)

## Context

- **The rule.** `.claude/rules/determinism.md`: no multithreaded updates of simulation state; work split across threads reads a fixed state, and its results are applied at a fixed point. Path jobs are the first exception (SOS-37): queued in the step, run at its end on three fixed shares while the simulation thread waits, each writing only its own path.
- **Where the time is** (SX2J, the simulation thread, stage 2's build): citizens 45%, made of
  - the AI's next state 17.7%, half of it plan choice, mostly searches: a path's first leg (`SPath.request`, 8.8%), a service to reserve (`SFinderFindable.reserve`, 3.2%), homes and goods;
  - the grid's moves and collisions (`Grid.move`) 11.4%: the 3-by-3 tile scan 4.8%, the presence reports' component lookups about 3%;
  - boosts read at each citizen's one-second edge 3.5%, and small parts.
- **What can't be patched.** `AIManager` and `Induvidual` extend `Humanoid.HumanoidResource`, and `Humanoid` reads `TIME` in its static initializer: a shipped patched copy runs that initializer at the main menu, where `TIME` is null. So the citizen's own update, and the AI inside it, can only be changed from around it: the entity loop (`ENTETIES`), the grid (`Grid`) and the path classes. (Later the same day the menu-safety spike, [docs/archive/spikes/humanoid-menu.md](../archive/spikes/humanoid-menu.md), found a way: computing `Humanoid`'s two `TIME` statics from `Config` makes the three classes shippable. This ADR's design doesn't use it; a later step that patches the citizen's update needs its own ADR.)
- **halby's parallel tick** (SyxSpeed: `SyxParTick`, `SyxHum`, `SyxTransWorker`, about 14,800 lines) runs each citizen's update on a worker up to the first statement that might touch shared state, defers the rest, and widens what runs on workers through hand-made lists of AI states and transitions, checked at run time. It patches `AIManager` and `Humanoid`, its lists are proved by testing rather than by construction, and its reproducible mode doesn't claim independence of the worker count.

## Decision

**Work moves to other threads only in phases that read a state no one writes during the phase, and write only their own output slots. Every change to shared state is applied on the simulation thread, in entity (or job) order, at a fixed point of the step.** Results then depend only on the state and the order of entities, never on threads, timing or the worker count.

1. **A path's first leg at the step's end (6a).** In a session step, a path request with a known destination more than one tile away (`SPath.request` with coordinates, `requestFull`, and `resume`'s re-requests):
   - answers yes or no at once. The answer is the one vanilla gives: the start's top component holds one of the tiles at the destination (the test vanilla's `SCompFinder.findDest` makes first). A rig verify switch compares it with the full search;
   - on yes, holds the start tile only and queues the first leg as a path job. That is the same job and the same finder as every later leg (SOS-37), run at the step's end on the path shares;
   - the walker, asking for the next tile while the job waits, stays at the start tile (`SPath.setNext` doesn't compute the leg on the simulation thread). On its next update it takes the leg as it takes every later one (`resumeThreaded`). A later leg queued in the same step is waited for the same way, where vanilla's step would have found it at once.
   Requests that find their destination (`request(SFINDER)`, reservations) stay on the simulation thread: their answer is the destination, which the caller needs at once.
2. **The grid's phase of the entity loop (6b).** `ENTETIES.update` updates every entity of the step's half first, as vanilla does. Then it runs the grid's part for all of them at once, where vanilla ran it after each one:
   - *serial, in entity order:* each entity that changed tile leaves its old tile's list and joins the new one; its presence reports are held for the phase. An entity that leaves the grid, moves again or reports itself (a hunt reserved, a type changed) before the phase has its held reports made first, so every count goes out where it came in;
   - *parallel, fixed partition:* for each entity, the entities whose bodies overlap it in the 3-by-3 tiles around it, in vanilla's scan order. For a tile change it also gets the presence reports' component lookups. Each worker writes only the slots of its own entities;
   - *serial, in entity order:* the presence reports, then each collision in the scan's order. Each pair is checked again first, since resolutions run handlers.
3. **Workers.** One team per session, its size from `sosdet.stepWorkers` (default: free cores, at most 4). Entity k's part goes to worker k mod size. The output is per entity, so any size gives the same result. Tested with 1, 3 and 8 workers.
4. **Same after a load.** Nothing a phase computes outlives the step: path jobs run before the hash, and the grid phase's buffers are emptied at its end. A first leg waiting across a save is a job that already ran. Every PC loads together (architecture, "an in-place load is not transparent, so every PC loads"), so every PC drops the same answers.

These are behaviour changes in a session, the same on every PC (without a session, as in plain single player, the game runs as vanilla): a citizen starts walking one update later; a path's first leg is a 13-chunk leg found at the step's end; collisions and presence reports see every entity of the half after its move rather than as the loop reaches it, and a search during the loop counts the people and animals in a component as they stood before the half's moves. They need no change to saves.

## Options rejected

- **halby's tick** (citizens' own updates on workers, deferred at the first shared write). It needs patched `AIManager` and `Humanoid` (impossible here), and its safety rests on lists of states and transitions audited by hand and checked at run time. The cheap parts of a citizen's update it moves (movement, state timers) are under 2% of our step. What costs, plan choice, writes shared state.
- **Plan choice on workers, keyed by chunk colours.** A plan reserves services and homes anywhere in the city, so neighbouring chunks don't keep two plans apart.
- **Searches that find their destination answered a step later** (reservations, goods). In saturated cities most of these searches find nothing (halby: 68 to 76%), and a failure is how a citizen moves on to its next choice in the same step. Answered later, a citizen would retry one failed choice per step.
- **Speculating searches before the step and validating them.** Which searches a step makes is known only by running the AI.
- **Running collisions on workers.** A collision calls both citizens' handlers, which change AI state and deal battle damage.

## Consequences

- New patches: `SPath` (6a); `ENTETIES`, `Grid` and `SFinderEntity` (6b). `FinderThread` (patch 35) gives the walker the "job waiting" answer; `SCompFinder` (37) the top-component test; `FindableData` (38) the lookup and apply halves of a presence report.
- The determinism rules gain a third exception, described in `.claude/rules/determinism.md`: the grid phase's parallel part.
- Stage 6's tests: R against stage 5's, the verify switch for 6a's answer, R at 1, 3 and 8 workers, R with `--resync`, and the laptop as a second PC.
- Battles run on the same entity loop: their collisions (melee) move to the grid phase too.

## Amendment: game 71.94 (2026-12-11)

Game 71.94 took in much of this work as vanilla code, and the engine takes vanilla's algorithms but never its thread timing (the owner's "overwrite" rule):
- **6a** is vanilla's now: `SPath.request` answers from `SCOMPONENTS.isReachable` and hands the first leg to the path workers, and `PathWalker` waits for it. Patch `41` is gone, the `sosdetNow()` exceptions with it (the caravans, escapes and patrols take the deferred leg, as vanilla). Vanilla's workers hand results over whenever they finish, so patch `35` still queues every leg for the step's end on fixed shares.
- **6b** stays: vanilla has no grid phase. Its `Grid` became one array, and an entity that stays on its tile now resolves only its first overlap; the phase does the same.
- Vanilla's new "big jobs" on its path workers (the guards' patrol map, which draws `RND`) run at once on the step's thread in a session (patch `35`).

