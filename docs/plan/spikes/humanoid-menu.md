# Spike: can SOSDET ship a patched `Humanoid`?

2026-12-02, owner's request after stage 6 of the SyxSpeed plan. Code: branch `spike-humanoid-menu` (`spikes/humanoid-menu/`: the edits, both patches, the control's crash file). Not for merging as is.

## The question

SOS-108 found that the citizen's own update can't be shipped patched: `AIManager` and `Induvidual` extend `Humanoid.HumanoidResource`, and `Humanoid` reads `TIME` in its static initializer, which the main menu runs before `TIME` exists. ADR 0005 built stage 6 around that limit. Does it hold, and can it be lifted?

## How the menu loads the jar (read in the game's source)

- The launcher puts the mods' script jars before `SongsOfSyx.jar` on the classpath (`init/Main.java`, `snake2d/util/process/Proccesser.java`), so a class in SOSDET's jar shadows the game's.
- At the main menu, `ScriptLoad.processJarEntry` calls `Class.forName` on **every** class in every script jar (`script/ScriptLoad.java:186`), which runs its static initializer. It catches `Exception` (that is how shadowing works: the "already exists" error is swallowed), but an `ExceptionInInitializerError` is an `Error` and ends the menu.
- `Config` is built before that scan (`init/INIT.java`); `TIME` is not.
- The unsafe statics: `Humanoid.WORK_TICKS = 16*TIME.workHours()/TIME.hoursPerDay()` (and `WORK_PER_DAY`, `WORK_PER_DAYI` from it), and `HumanoidResource.updateDelta = TIME.secondsPerHour()*TIME.hoursPerDay()/updatesPerDay`. Every other static in the four classes is a constant or menu-safe. Seven reads in five game files use them at run time (`getstatic`), so the fields must keep their names and types.

## What was run

| Run | Shipped | Result |
|---|---|---|
| Control (SPC) | `AIManager`, `Induvidual` (a line moved, so their bytes differ), `Humanoid` unpatched | **The menu crashed:** `ExceptionInInitializerError` at `ScriptLoad.processJarEntry(ScriptLoad.java:186)`, caused by `NullPointerException: ... 'game.time.TIME.t' is null` at `TIME.secondsPerHour`. The build's `menuSafetyCheck` passed (0 findings): it checks a shipped class's own initializer, not its superclasses' |
| Route 1 (SPR) | the same, plus `Humanoid` with `WORK_TICKS` and `updateDelta` computed from `Config.sett()` as `TIME` computes them (`workHours = hoursPerDay*8/16`) | **The menu opened, the save loaded, two copies identical to step 40,000, end hash `4715a68cba39d79a`: stage 6's own.** No crash file. All four classes in the jar (`Humanoid`, `Humanoid$HumanoidResource`, `AIManager`, `Induvidual`) |

The equal end hash shows the values are the same as `TIME`'s: any difference in work ticks or the update delta would change every citizen.

## Result

**SOS-108's limit can be lifted.** A patch that computes `Humanoid`'s two `TIME` statics from `Config` (two lines, the same names, types and values) makes `Humanoid`, `AIManager` and `Induvidual` shippable. Every PC loads the same `Config` from the same launch's mods before the menu, as `TIME` later does.

What it opens: the citizen's own update (plan choice is about 17% of the simulation thread) can be patched, so a "6c" could move parts of it to the step workers under ADR 0005's rule (read-only phases, writes in entity order). That is a design of its own: plan choice reserves services and homes anywhere in the city (ADR 0005, "Options rejected"), so it needs its own ADR.

## Found on the way

- **`menuSafetyCheck` misses superclasses.** The control shipped two classes whose superclass's initializer crashes the menu, and the check reported 0. It should walk each shipped class's superclass chain. (A follow-up card.)
- **Another mod shipping `Humanoid`** would clash by classpath order; SyxSpeed patches these classes by a Java agent instead and turns its own hooks off when it finds a foreign copy.
