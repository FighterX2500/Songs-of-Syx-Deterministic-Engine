# Making another mod work with SOSDET

For a modder whose mod changes the game and who wants it to work in SOSDET's lockstep sessions (multiplayer). A mod that only changes the screen (UI, graphics, sounds) needs none of this. To drive the engine itself (a multiplayer mod), read [docs/api.md](api.md); to change the engine, [docs/architecture.md](architecture.md). The decision behind this page: [ADR 0006](decisions/0006-mod-api.md).

## Why a mod needs this

In a session every PC runs the same simulation, step by step, from the same save and the same inputs; only inputs travel between PCs (players' commands), and the state hash catches any difference. Each player's city runs only on that player's PC; the world map runs on every PC. So a mod breaks a session when:

- a player's click changes the game at once: only the clicking PC changes;
- it keeps world state the engine doesn't save with the world: after a resync, a view's end or a hot-join, the PCs that reloaded have lost or kept stale state;
- its world code reads a city: the city is only live on its own PC;
- its city code changes the world: only that city's PC does it.

The package `sosdet.ext` gives a mod one tool for each. You register them once, by key; the engine does the rest, in single player too.

## Compiling and loading

Compile against SOSDET's mod jar and the game's jar, both compile-only, as [docs/api.md](api.md), "Compiling against the jar", shows. Players enable SOSDET ahead of your mod.

**Register from your script's constructor** (`script.SCRIPT`), which the game runs when it scans the mods' jars, before any game. A new key after the first game is made is refused. The game may construct your script again (a later scan): registering the same key with the same kind and size again is fine, and your newest objects replace the old ones. Keep the handles in static fields or fetch them again; they stay the same objects.

**Keys** are your mod's name and the thing's name joined by a dot: `mymod.setLevel`. Letters, digits, `_` and `-`, at most 64 characters, unique over every kind. Sizes are fixed at registration: when a size comes from the game's data (resources, races), register an upper bound as a constant, since the game's data may not be loaded yet.

```java
public final class MyScript implements script.SCRIPT {
    public MyScript() {
        MyMod.register(); // every Mods.* call, here
    }
    ...
}
```

## Player actions: commands

```java
static final ModCommand SET_LEVEL = Mods.worldCommand("mymod.setLevel", r -> {
    Region region = WORLD.REGIONS().getByIndex(r.i());
    int level = r.i();
    if (region == null || region.faction() != FACTIONS.player()) {
        return false; // re-check what the UI checked: skipped on every PC alike
    }
    MyWorld.setLevel(region, level);
    return true;
});

// in the UI, where the click commits:
if (SET_LEVEL.capture(SET_LEVEL.args().i(region.index()).i(level))) {
    return; // a session: every PC applies it at its step
}
MyWorld.setLevel(region, level); // single player: run it now
```

- `Mods.worldCommand` acts on the world: every PC applies it at the start of the world part, with the issuing player's human current (`FACTIONS.player()` is that human). `Mods.cityCommand` acts on a city: it applies at the step's start wherever the issuer's city runs (its own PC, and a PC viewing that city).
- `capture` returns true in a session, outside the step: the action is now a command, and your code must not run it. It returns false in single player, inside the step and while a game loads: run the action yourself. A player who only watches (viewing another city, eliminated) has it dropped, and it still returns true. A command with the very same arguments as one of this PC's not yet applied is dropped too, as the engine's own are: send the value a choice is set to ("level 3"), not a change ("one more"), so a second click changes nothing it shouldn't.
- The arguments: `i` (int), `l` (long), `b` (boolean), `d` (double), `s` (string), read back in the same order. Put everything the action reads from the clicking PC into them: a typed value, a rotation, the current draft. Game objects go as their index.
- The applier returns false when its target is gone; the command is then skipped on every PC alike. Reading fewer or more arguments than were written fails.
- Sounds, windows and camera moves: only where `ModCommand.issuedHere()` is true.
- A button held down sends the same command every frame: the engine keeps one until it applies.

## World state: sections

```java
static final class Levels implements ModSection {
    final int[] level = new int[Humans.MAX]; // per human, by Humans.index

    public void save(FilePutter f) { f.i(1); f.is(level); }        // your format version first
    public void load(FileGetter f) throws IOException {
        int v = f.i();
        if (v != 1) throw new IOException("mymod: levels of version " + v);
        f.is(level);
    }
    public void reset() { java.util.Arrays.fill(level, 0); }      // a new game, or a save without the section
    public long hash(long h) {
        for (int v : level) h = Mods.mix(h, v);
        return h;
    }
}
static final Levels LEVELS = new Levels();
// in the constructor: Mods.section("mymod.levels", LEVELS);
```

- Saved in every game save, single player too; loaded with the game and with every world-only load (a resync, a view's end, a hot-join); hashed with the world, so a difference shows as a desync.
- Every new game and every load calls `reset()` first, then `load` if the save has the section. A save from before your mod (or before this section) only gets `reset()`: that is your migration.
- Write your own format version first and read every version still in circulation. Read exactly what you wrote: the engine checks.
- Only world state belongs here: what every PC holds alike. Keep a value per human by `Humans.index` (slot 0's is index 0), or by faction slot.
- `hash` runs inside the step every 30 steps: mix values in a fixed order (never a `HashMap`'s), and allocate nothing.

## City values the world reads: report values

```java
static final ModReportValues SCIENCE = Mods.reportValues("mymod.science", 1,
        v -> v[0] = MyCity.science()); // this PC's live city

// world code:
double s = SCIENCE.get(FACTIONS.player().index(), 0);
```

- Each city writes the values into its report every 30 steps (`Source.fill`, from the live city, in the city part). In a session's world part, `get(slot, i)` reads that human's report that applies now: the same on every PC. Anywhere else (single player, the city, the UI) `get` reads this PC's live city through the source.
- Whole numbers below 2^52 travel in a few bytes, any other double in 9. Keep blocks small (at most 1,024 values).
- `fill` reads only the city's own state, never this PC's settings or UI.
- A report from before your mod reads 0.

## City to world: crossings

```java
static final ModCrossing SUPPLIES = Mods.crossing("mymod.supplies", MyMod.MAX_GOODS,
        (slot, i, amount) -> MyWorld.deficits(slot).add(i, amount)); // world part, that human current

// city code, in the step (a room's update, a city command):
SUPPLIES.add(resource.index(), amount);
```

- `add` counts up a counter of this city. Each city report carries its totals; when it applies, every PC's world part calls the applier with what the total grew by. Each amount reaches the world exactly once, on every PC: through saves, world resyncs and city views, and a report seen twice changes nothing.
- In a session `add` works in city code inside the step (the city part, a city command); it throws in the world part (change the world directly there) and between steps (a player's action is a command). In single player the applier runs at once.
- Amounts are whole and 0 or more. For something that goes down, use a second counter.
- The applier runs in the world part: follow the rules below.

## Humans

`Humans` answers who plays: `slots()` (or `count()` and `slot(k)`, which allocate nothing), `retired(slot)`, `dormant(slot)` (removed or frozen: run nothing for it), `current()`, `swap(slot)`, `index(faction)` and `index()`, `local()` (this PC's human), `session()`, `inWorldPart()`, `inCityPart()`. Without a session there is one human, slot 0.

Where vanilla does something once for "the player" in the world, a session does it once per human: loop over the slots, skip dormant ones, and make each current around the game calls:

```java
for (int k = 0; k < Humans.count(); k++) {
    int slot = Humans.slot(k);
    if (Humans.dormant(slot)) continue;
    int before = Humans.swap(slot);
    try {
        MyWorld.updateFor(slot);
    } finally {
        Humans.swap(before);
    }
}
```

## The rules for code that runs in the step

Your command appliers, crossing appliers, section hashes and anything your mod runs during the game's update run on every PC and must give the same result on every PC:

- **No clock.** Never read `System.currentTimeMillis()`, `nanoTime()` or frame time; use the game's time.
- **No private randomness.** Draw only from the game's `RND` inside the step; never `Math.random()`, `new Random()` or `ThreadLocalRandom`. Nothing visual draws from `RND`.
- **No per-PC values.** Not this PC's settings, camera, window, screen, language, profile, or which player is local (`Humans.local()` never enters the step). Not what the UI last drew or selected.
- **No identity order.** Never iterate a `HashMap` or `HashSet` keyed by objects without a stable `hashCode`, nor use `IdentityHashMap` or `System.identityHashCode`. Iterate arrays, lists or keys sorted by a stable id.
- **No threads.** Change game state only on the game thread, inside the step.
- **The UI never writes game state.** Every change from a click is a command.
- **World code never reads a live city.** Read report values; send city changes through crossings.
- **Maths:** prefer `StrictMath` over `Math` for `sin`, `cos`, `exp`, `pow` and the like.

The engine's own rules, with the causes found so far: `determinism.md` in the repository's `.claude` folder, under `rules`, and [docs/architecture.md](architecture.md), "What causes desyncs".

## Single player and sessions

Without a session (single player, or a game a multiplayer mod didn't start), `capture` returns false and your code runs the action, report values read the live city, crossings apply at once, and sections save and load as in a session. A save made in single player carries your sections and opens in a session.

## Versions

- Your formats: version your section's data and your command arguments yourself (a new argument layout is a new command key, or a version argument first).
- Every PC needs the same mods and builds: SOSDET doesn't compare them. That is the multiplayer mod's lobby's job. A city report from a PC with other report values or crossings is refused as a report mismatch.
- SOSDET V1 Beta promises no API stability ([docs/api.md](api.md), "No stability promise"); `sosdet.ext` is the part meant for other mods.

## Limits

- Sizes are fixed at registration, at most 1,024 values per report-values block or crossing.
- A split in your section shows as a desync in the world hash's engine-sections part; the desync report doesn't name your key.
- Crossings count up only, in whole numbers below 2^52.
- A city's own state (what only its PC runs) isn't a section: keep it in the city's save (your script's own save data).
- A frozen player's city that comes back from an older campaign save sends nothing until its totals pass what the world already took (no amount twice; what it had sent since that save isn't sent again).
- An example of every call, through the API alone: the test rig's fixture mod, `rig/java/sosdet/rig/act/ModFixture.java` (`rig.py --mod-fixture`).
