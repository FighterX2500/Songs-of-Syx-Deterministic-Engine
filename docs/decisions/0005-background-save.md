# 0005: A game save's file is compressed and written on a thread of its own

Status: Accepted (Stonefletcher fork, 2026-11-29: Alex's direction to take the best solution in our forks) · Issue: N5 of the co-op playtest of 2026-11-29

## Context

- **What a save cost.** In the co-op playtest of 2026-11-29 every campaign autosave froze both PCs for 1.0 to 1.2 s (a frame of 1022 to 1237 ms on the host, 1088 to 1179 ms on the joiner), every 3 minutes, and the host then waited up to 2.6 s more for a slower joiner's report.
- **What vanilla's save does** (`GameSaver.save(Path, String, boolean)`), all on the game thread: shows the save screen, writes the game's state into a `FilePutter` (a heap buffer of 120 bytes a tile), compresses that buffer on a "zipper" thread of its own while the game thread spins waiting for it, then runs `System.gc()` twice.
- **What must happen at the save step.** Only taking the state: every PC saves the same step. Compressing and writing a finished byte array touches no game state; vanilla already does it on another thread, only it waits.
- **Rules.** AGENTS.md: "Do not start other threads without explicit approval." Simulation state is touched only by the simulation thread; the host's AI general is the one exception.

## Decision

**`Engine.saveGameInBackground(file)` takes the state on the game thread and hands the bytes to a writer thread that never reads the game.**
- The state goes through the game's own pipeline, `GameSaver.save(FilePutter)` (reflected once, as the resync save already does), so its before- and after-save actions run (the room plan lifted out, ADR 0003). No save screen, no `System.gc()`.
- `SaveWrite` writes those bytes in vanilla's format (`FilePutter.zip`: the length as 4 bytes, then the bytes, deflated with a flush after each) to `<file>.part` and moves it to `file` once complete, so a save cut short never takes the name. One thread a save, named "SOSDET save writer", a priority below the game's.
- The caller learns the outcome from `done()` and `failure()`, and waits with `await` where a session ends.
- Approved exception to the thread rule, like the general's: the writer only compresses and writes a byte array the game thread no longer holds.

## Options rejected

- **Vanilla's save, as before:** the freeze above, twice the GC work, and a save screen in a session.
- **Saving at another step than the one every PC saves:** every PC's save must be the same world at the same step.
- **Taking the state on another thread too:** that reads the game while the step runs; the state is only consistent between steps.
- **Reusing the 120-bytes-a-tile buffer between saves:** `FilePutter` allocates its own; a reused buffer would need a patch to that game class. To measure first.

## Consequences

- A save's cost on the game thread is the state's serialisation and the world hash the mod takes beside it; the compression and the disk run beside the game.
- A file is complete only once its `SaveWrite` is done: anything that reads it, or records it, waits for that (SOSGSGMP writes its campaign record and sends a joining PC's report only then).
- The rejoin and resync saves keep `GameResync.save`, which waits: their files are read right after.
