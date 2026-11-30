package sosdet.game;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.BufferOverflowException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import game.GAME;
import game.faction.player.Player;
import game.save.GameSaver;
import game.save.Savable;
import settlement.entity.ENTETIES;
import settlement.entity.ENTITY;
import settlement.entity.animal.Animal;
import settlement.main.SETT;
import settlement.room.main.ROOMS;
import settlement.room.main.RoomBlueprint;
import settlement.stats.STATS;
import settlement.stats.stat.DataRaces;
import settlement.tilemap.TileMap;
import snake2d.util.file.FilePutter;
import snake2d.util.file.SAVABLE;
import snake2d.util.sets.KeyMap;
import snake2d.util.sets.LIST;
import sosdet.hash.HashLog;

/**
 * A shared city's save data for the state hash's city section (co-op, engine ADR 0006), cut into parts: each step hashes
 * the parts whose number is the step's remainder by the hash interval, so the steps between two hashes cover the whole
 * city once, and the parts of one step are an interval apart in the list (never two neighbours, such as two of the
 * rooms' maps). Which parts a step hashes depends only on the step and the city, never on what this PC did before, so a
 * PC that has just loaded hashes the same parts as every other.
 *
 * <p>A part is the game's own {@code save} of a few things, so no field list is copied (AGENTS.md "Adapter Boundary"):
 * the city's resources ({@code SETT.SettResource}) one by one, the tile map's layers one by one, the rooms' maps one by
 * one and the room types {@link #ROOM_TYPES_PER_PART} at a time, the stats tables in {@link #STATS_PARTS} parts, the
 * player's own data (goods, credits, technology, levels, races, trade, bonuses), and the people and animals
 * {@link #ENTITY_BLOCK} slots at a time.
 *
 * <p>Left out, each for a reason (docs/hooks.md, "The city section"): the projectiles, their own section; the rooms'
 * "finished" and "broken" notification queues ({@code RoomStats}), which only this PC's clicks empty and the step never
 * reads; the particles and point lights, which save nothing; the player's titles, whose "new" badge this PC's hover
 * clears (their strength is in the world section); the player's name, banner and colours (the world section's identity).
 *
 * <p>The parts are resolved again whenever the game is a new one (every load). Hashing a part allocates nothing once the
 * buffer has grown to the largest part.
 */
public final class GameCity {

    /**
     * People and animals per part, by slot: a person's save is about 320 bytes, so a full block is about 650 KB and
     * 0.85 ms; an empty slot is 4 bytes.
     */
    static final int ENTITY_BLOCK = 2048;
    /** Room types per part: most save a few hundred bytes. */
    static final int ROOM_TYPES_PER_PART = 16;
    /** Parts the stats tables are cut into: together the largest resource (2.7 MB on the Jamtopia city). */
    static final int STATS_PARTS = 8;
    /** Steps whose part is kept for naming it in a desync report: longer than the hash ring (64 x 30 steps). */
    private static final int KEPT_STEPS = 4096;
    /** Room for one part's bytes: the largest on Jamtopia is 2.5 MB (768 x 768 tiles); grows, once, for a part that needs more. */
    private static final int START_BYTES = 1 << 23;

    private static final MethodHandle RESOURCE_SAVE = virtual(SETT.SettResource.class, "save");
    private static final MethodHandle LAYER_SAVE = virtual(TileMap.Resource.class, "save");
    private static final MethodHandle ROOMTYPE_SAVE = virtual(ROOMS.RoomResource.class, "save");
    private static final MethodHandle ENTITY_SAVE = virtual(ENTITY.class, "save");
    private static final MethodHandle GAME_SAVABLE_SAVE = virtual(Savable.class, "save");
    private static final MethodHandle SAVABLE_SAVE = savableSave();
    private static final MethodHandle DAY_CURRENT_SAVE = dayCurrentSave();
    private static final Field RESOURCES = field(SETT.SettResource.class, "resources");
    private static final Field RESOURCE_KEY = field(SETT.SettResource.class, "key");
    private static final Field LAYERS = field(TileMap.Resource.class, "resources");
    private static final Field ROOM_TYPES = field(RoomBlueprint.class, "ALL");
    private static final Field ROOMS_DATA = field(ROOMS.class, "pData");
    private static final Field ROOMS_UPDATER = field(ROOMS.class, "updater");
    private static final Field ROOMS_EXP = field(ROOMS.class, "exp");
    private static final Field STATS_SAVABLES = field(STATS.class, "savables");
    private static final Field ENTS = field(ENTETIES.class, "ents");
    private static final Field ENT_LAST = field(ENTETIES.class, "eLastIndex");
    /** The save's first sections: keyed maps and data tables write their key tables there and keep the writer. */
    private static final Field BEFORE = field(GameSaver.class, "before");

    private GameCodec codec = new GameCodec(START_BYTES);
    /** The game the parts were resolved for: {@code SETT.CITY()}, new at every load. */
    private Object resolvedFor;
    /** The parts but the people: each a name and its items. */
    private final List<Part> fixed = new ArrayList<>();
    private Part[] parts = new Part[0];
    private ENTITY[] ents;
    /** The parts there were at a step, at step % KEPT_STEPS, with that step and the interval: name a desync's part. */
    private final int[] keptParts = new int[KEPT_STEPS];
    private final long[] keptStep = new long[KEPT_STEPS];
    private int keptInterval = 1;

    /** One part: what it is called and the saves of its items, each of type (FilePutter)void. */
    private static final class Part {
        final String name;
        final String[] items;
        final MethodHandle[] saves;

        Part(String name, List<String> items, List<MethodHandle> saves) {
            this.name = name;
            this.items = items.toArray(new String[0]);
            this.saves = saves.toArray(new MethodHandle[0]);
        }
    }

    /** Public for the rig's probe (rig/java); the engine's own is {@link GameHash}'s. */
    public GameCity() {
        Arrays.fill(keptStep, -1);
    }

    private static MethodHandle virtual(Class<?> owner, String name) {
        try {
            Method m = owner.getDeclaredMethod(name, FilePutter.class);
            m.setAccessible(true);
            return MethodHandles.lookup().unreflect(m);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("SOSDET: no method " + owner.getName() + "." + name
                    + "(FilePutter) in this game build (SOSDET supports Songs of Syx V71, build 71.44)", e);
        }
    }

    private static MethodHandle savableSave() {
        try {
            return MethodHandles.publicLookup().findVirtual(SAVABLE.class, "save",
                    MethodType.methodType(void.class, FilePutter.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET: no SAVABLE.save(FilePutter) in this game build", e);
        }
    }

    private static MethodHandle dayCurrentSave() {
        try {
            return MethodHandles.lookup().findStatic(GameCity.class, "saveDayCurrent",
                    MethodType.methodType(void.class, DataRaces.class, FilePutter.class));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("SOSDET: GameCity.saveDayCurrent is missing", e);
        }
    }

    /**
     * A stats table brought to today, then saved. A table moves its days along only when something reads or writes it
     * (DataRaces.init), so a read by this PC's UI alone (a tooltip, a panel) changes its saved bytes (the day it was
     * last moved, the days' values) before the other PCs': the same table, a step later or sooner, but different bytes.
     * Each PC brings it to today here, at the same step, as its own next read would: the step reads the same values
     * either way, and the bytes agree.
     */
    private static void saveDayCurrent(DataRaces table, FilePutter file) {
        table.get(null, 0);
        table.save(file);
    }

    private static Field field(Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("SOSDET: no field " + owner.getName() + "." + name
                    + " in this game build (SOSDET supports Songs of Syx V71, build 71.44)", e);
        }
    }

    private static Object get(Field f, Object o) {
        try {
            return f.get(o);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + f, e);
        }
    }

    // ------------------------------------------------------------ in the step

    /**
     * The parts for {@code step}, hashed into {@code out} (zeroed): parts {@code step % interval}, then each
     * {@code interval} later, one a slot, the last slot mixing the rest. At the end of a step of a shared city; no
     * allocation, but once per load (the parts) and once per larger part (the buffer).
     */
    void hash(long step, int interval, long[] out) {
        int n = parts();
        int k = (int) (step % KEPT_STEPS);
        keptParts[k] = n;
        keptStep[k] = step;
        keptInterval = interval;
        int last = out.length - 1;
        int slot = 0;
        for (int part = (int) (step % interval); part < n; part += interval, slot++) {
            long h = HashLog.mix(hashPart(part), part);
            out[Math.min(slot, last)] = slot < last ? h : HashLog.mix(out[last], h);
        }
    }

    /** How many parts the city has now: the fixed ones and a block per {@link #ENTITY_BLOCK} slots of people in use. */
    int parts() {
        if (resolvedFor != SETT.CITY()) {
            resolve();
        }
        return fixed.size() + entityBlocks();
    }

    private int entityBlocks() {
        return (lastEntity() + ENTITY_BLOCK) / ENTITY_BLOCK;
    }

    private static int lastEntity() {
        try {
            return ENT_LAST.getInt(SETT.ENTITIES());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read " + ENT_LAST, e);
        }
    }

    private long hashPart(int part) {
        for (;;) {
            try {
                FilePutter p = codec.hashBegin();
                if (part < parts.length) {
                    MethodHandle[] saves = parts[part].saves;
                    for (int i = 0; i < saves.length; i++) {
                        saves[i].invokeExact(p);
                    }
                } else {
                    int from = (part - parts.length) * ENTITY_BLOCK;
                    int to = Math.min(from + ENTITY_BLOCK, lastEntity() + 1);
                    for (int i = from; i < to; i++) {
                        entity(p, i);
                    }
                }
                return codec.hashEndWide(HashLog.start());
            } catch (BufferOverflowException e) {
                codec = new GameCodec(codec.capacity() * 2); // once per size, the first time a part needs it
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) { // invokeExact's checked Throwable: no game save declares one
                throw new IllegalStateException("SOSDET: the city part " + name(part) + " could not be saved", e);
            }
        }
    }

    /** A person or animal as ENTETIES.save writes it: its kind, then its own save. */
    private void entity(FilePutter p, int i) throws Throwable {
        ENTITY e = ents[i];
        if (e == null) {
            p.i(0);
            return;
        }
        p.i(e instanceof Animal ? 1 : 2);
        ENTITY_SAVE.invokeExact(e, p);
    }

    // ------------------------------------------------------------ the parts (once per load)

    private void resolve() {
        fixed.clear();
        primeKeyTables();
        @SuppressWarnings("unchecked") // SETT.SettResource.resources is a LinkedList<SettResource>
        LIST<SETT.SettResource> resources = (LIST<SETT.SettResource>) get(RESOURCES, null);
        for (int i = 0; i < resources.size(); i++) {
            SETT.SettResource r = resources.get(i);
            if (r == SETT.TILE_MAP()) {
                layers();
            } else if (r instanceof STATS) {
                stats((STATS) r);
            } else if (r != SETT.ENTITIES() && r != SETT.PROJS() && r != SETT.PARTICLES() && r != SETT.LIGHTS()) {
                one((String) get(RESOURCE_KEY, r), RESOURCE_SAVE.bindTo(r));
            }
        }
        player();
        parts = fixed.toArray(new Part[0]);
        ents = (ENTITY[]) get(ENTS, SETT.ENTITIES());
        resolvedFor = SETT.CITY();
    }

    /**
     * Keyed maps ({@code RMAPS}) and data tables ({@code DataO}) write an index through a writer that only the game's own
     * save makes, in the save's first sections ({@code GameSaver.before}). Each writer is made here as that save makes
     * it, into a scratch buffer: it holds nothing but its key table, the same on every PC. No other section is called.
     */
    private void primeKeyTables() {
        @SuppressWarnings("unchecked") // GameSaver.before is an ArrayListGrower<Savable>
        LIST<Savable> before = (LIST<Savable>) get(BEFORE, GAME.saver());
        FilePutter p = codec.hashBegin();
        for (int i = 0; i < before.size(); i++) {
            Savable s = before.get(i);
            Class<?> owner = s.getClass().getEnclosingClass();
            if (owner == null || !(util.keymap.RMAPS.class.isAssignableFrom(owner)
                    || util.data.DataO.class.isAssignableFrom(owner))) {
                continue;
            }
            try {
                GAME_SAVABLE_SAVE.invoke(s, p);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) { // invoke's checked Throwable
                throw new IllegalStateException("SOSDET: the game's saver " + s.key + " failed", e);
            }
        }
    }

    private void layers() {
        @SuppressWarnings("unchecked") // TileMap.Resource.resources is an ArrayList<Resource>
        LIST<TileMap.Resource> layers = (LIST<TileMap.Resource>) get(LAYERS, null);
        for (int i = 0; i < layers.size(); i++) {
            TileMap.Resource l = layers.get(i);
            if (l == SETT.ROOMS()) {
                rooms();
            } else {
                one("tiles " + l.getClass().getSimpleName(), LAYER_SAVE.bindTo(l));
            }
        }
    }

    /** The rooms as ROOMS.save writes them, each map a part and the room types in groups, the notifications left out. */
    private void rooms() {
        ROOMS r = SETT.ROOMS();
        one("rooms data", savable(get(ROOMS_DATA, r)));
        one("rooms furniture", savable(saverOf(r.fData)));
        one("rooms map", savable(saverOf(r.map)));
        one("rooms extra bits", savable(r.extraBit));
        one("rooms updater", savable(get(ROOMS_UPDATER, r)));
        one("rooms underflow", savable(r.resourceUnderflow));
        one("rooms employment", savable(r.employment.saver));
        one("rooms experience", savable(get(ROOMS_EXP, r)));
        @SuppressWarnings("unchecked") // RoomBlueprint.ALL is an ArrayListGrower<RoomBlueprint>
        LIST<RoomBlueprint> types = (LIST<RoomBlueprint>) get(ROOM_TYPES, null);
        for (int from = 0; from < types.size(); from += ROOM_TYPES_PER_PART) {
            int to = Math.min(types.size(), from + ROOM_TYPES_PER_PART);
            List<String> names = new ArrayList<>();
            List<MethodHandle> saves = new ArrayList<>();
            for (int i = from; i < to; i++) {
                names.add("room " + types.get(i).key);
                saves.add(ROOMTYPE_SAVE.bindTo(types.get(i)));
            }
            fixed.add(new Part("room types " + types.get(from).key + " to " + types.get(to - 1).key, names, saves));
        }
    }

    /**
     * The stats tables as STATS.save writes them, by key in order, in {@link #STATS_PARTS} parts; each day-by-day table
     * brought to today first ({@link #saveDayCurrent}).
     */
    private void stats(STATS st) {
        @SuppressWarnings("unchecked") // STATS.savables is a KeyMap<SAVABLE>
        KeyMap<SAVABLE> tables = (KeyMap<SAVABLE>) get(STATS_SAVABLES, st);
        String[] keys = tables.keys().toArray(new String[0]);
        Arrays.sort(keys);
        int per = (keys.length + STATS_PARTS - 1) / STATS_PARTS;
        for (int from = 0; from < keys.length; from += per) {
            int to = Math.min(keys.length, from + per);
            List<String> names = new ArrayList<>();
            List<MethodHandle> saves = new ArrayList<>();
            for (int i = from; i < to; i++) {
                names.add("stats " + keys[i]);
                SAVABLE table = tables.get(keys[i]);
                saves.add(table instanceof DataRaces ? DAY_CURRENT_SAVE.bindTo(table) : savable(table));
            }
            fixed.add(new Part("stats " + keys[from] + " to " + keys[to - 1], names, saves));
        }
    }

    /** The city's player as Player.save writes it, but the titles, the name, the banner and the colours. */
    private void player() {
        if (!(SETT.FACTION() instanceof Player)) {
            return; // a battle map's city
        }
        Player p = (Player) SETT.FACTION();
        List<String> names = List.of("player goods", "player credits", "player technology", "player levels",
                "player races", "player trade", "player bonuses");
        List<MethodHandle> saves = List.of(any(p.res()), any(p.credits()), savable(saverOf(p.tech)),
                savable(saverOf(p.level())), savable(saverOf(p.races)), savable(saverOf(p.trade)), any(p.bonusesCustom));
        fixed.add(new Part("the player", names, saves));
    }

    /** An object's private {@code saver} field, the SAVABLE its owner's save calls. */
    private static Object saverOf(Object owner) {
        for (Class<?> c = owner.getClass(); c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField("saver");
                f.setAccessible(true);
                return f.get(owner);
            } catch (NoSuchFieldException e) {
                continue; // the next superclass declares it
            } catch (IllegalAccessException | RuntimeException e) {
                throw new IllegalStateException("SOSDET: cannot read " + c.getName() + ".saver", e);
            }
        }
        throw new IllegalStateException("SOSDET: " + owner.getClass().getName() + " has no saver in this game build");
    }

    /** A SAVABLE's save, or the object's own public or protected save(FilePutter). */
    private static MethodHandle any(Object o) {
        if (o instanceof SAVABLE) {
            return savable(o);
        }
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                return virtual(c, "save").bindTo(o);
            } catch (IllegalStateException e) {
                continue; // the next superclass declares it
            }
        }
        throw new IllegalStateException("SOSDET: " + o.getClass().getName() + " has no save(FilePutter) in this game build");
    }

    private static MethodHandle savable(Object s) {
        return SAVABLE_SAVE.bindTo(s);
    }

    private void one(String name, MethodHandle save) {
        fixed.add(new Part(name, List.of(name), List.of(save)));
    }

    // ------------------------------------------------------------ names and reports (not in the step)

    /** The part's name: a fixed part's own, or a block of people and animals with its slots. */
    String name(int part) {
        parts();
        if (part < parts.length) {
            return parts[part].name;
        }
        int from = (part - parts.length) * ENTITY_BLOCK;
        return "people and animals " + from + " to " + (from + ENTITY_BLOCK - 1);
    }

    /** The parts in {@code slot} at {@code step}: one, or for the last slot every part from it on; empty if not kept. */
    private int[] partsAt(long step, int slot, int slots) {
        int k = (int) (step % KEPT_STEPS);
        if (keptStep[k] != step || slot < 0) {
            return new int[0];
        }
        int first = (int) (step % keptInterval) + slot * keptInterval;
        int to = slot < slots - 1 ? Math.min(first + 1, keptParts[k]) : keptParts[k];
        List<Integer> found = new ArrayList<>();
        for (int part = first; part < to; part += slot < slots - 1 ? 1 : keptInterval) {
            found.add(part);
        }
        return found.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The name of the part in {@code slot} at {@code step} (the last slot's parts joined), if kept. */
    String nameAt(long step, int slot) {
        int[] at = partsAt(step, slot, HashLog.CITY_SLOTS);
        if (at.length == 0) {
            return "(not kept: step " + step + ", slot " + slot + ")";
        }
        StringBuilder b = new StringBuilder();
        for (int part : at) {
            b.append(b.length() == 0 ? "" : " or ").append(name(part));
        }
        return b.toString();
    }

    /** The parts in {@code slot} at {@code step}, item by item now: {@code <item> <hash>}, one line each. */
    String describeAt(long step, int slot) {
        int[] at = partsAt(step, slot, HashLog.CITY_SLOTS);
        if (at.length == 0) {
            return "  (not kept)" + System.lineSeparator();
        }
        StringBuilder b = new StringBuilder();
        for (int part : at) {
            describe(b, part);
        }
        return b.toString();
    }

    private void describe(StringBuilder b, int part) {
        if (part < parts.length) {
            Part p = parts[part];
            for (int i = 0; i < p.saves.length; i++) {
                b.append(String.format(Locale.ROOT, "  %s %016x%n", p.items[i], item(p.saves[i])));
            }
            return;
        }
        int from = (part - parts.length) * ENTITY_BLOCK;
        int to = Math.min(from + ENTITY_BLOCK, lastEntity() + 1);
        for (int i = from; i < to; i++) {
            if (ents[i] != null) {
                b.append(String.format(Locale.ROOT, "  entity %d %s id %d %016x%n", i, ents[i].getClass().getSimpleName(),
                        ents[i].id(), entityHash(i)));
            }
        }
    }

    private long item(MethodHandle save) {
        try {
            save.invokeExact(codec.hashBegin());
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) { // invokeExact's checked Throwable
            throw new IllegalStateException("SOSDET: a city item could not be saved", e);
        }
        return codec.hashEndWide(HashLog.start());
    }

    private long entityHash(int i) {
        try {
            entity(codec.hashBegin(), i);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) { // invokeExact's checked Throwable
            throw new IllegalStateException("SOSDET: entity " + i + " could not be saved", e);
        }
        return codec.hashEndWide(HashLog.start());
    }

    /**
     * The rig's byte dump: the save data of the first part whose name contains {@code name}, now, as hashed; two PCs'
     * dumps compare byte by byte to the field. Null when no part has that name. Not for the step.
     */
    public byte[] dump(String name) {
        int n = parts();
        for (int i = 0; i < n; i++) {
            if (name(i).contains(name)) {
                hashPart(i);
                return codec.written();
            }
        }
        return null;
    }

    /**
     * The rig's probe: every part now, one line each: index, name, bytes, the first hash's and the warm hashes' times in
     * microseconds (min, median, max of {@link #REPEATS}), hash. Not for the step: it allocates and takes long.
     */
    public String probe() {
        StringBuilder b = new StringBuilder("part|name|bytes|first us|min us|median us|max us|hash").append(System.lineSeparator());
        int n = parts();
        long total = 0;
        long bytes = 0;
        long max = 0;
        long[] t = new long[REPEATS];
        for (int i = 0; i < n; i++) {
            long t0 = System.nanoTime();
            long h = hashPart(i);
            long first = System.nanoTime() - t0;
            for (int r = 0; r < REPEATS; r++) {
                long s = System.nanoTime();
                hashPart(i);
                t[r] = System.nanoTime() - s;
            }
            Arrays.sort(t);
            int len = codec.writtenBytes();
            total += t[REPEATS / 2];
            max = Math.max(max, t[REPEATS / 2]);
            bytes += len;
            b.append(String.format(Locale.ROOT, "%d|%s|%d|%d|%d|%d|%d|%016x%n", i, name(i), len, first / 1000,
                    t[0] / 1000, t[REPEATS / 2] / 1000, t[REPEATS - 1] / 1000, h));
        }
        b.append(String.format(Locale.ROOT, "total|%d parts|%d bytes|median sum %d us|largest median %d us|people %d%n", n,
                bytes, total / 1000, max / 1000, lastEntity() + 1));
        return b.toString();
    }

    private static final int REPEATS = 15;
}
