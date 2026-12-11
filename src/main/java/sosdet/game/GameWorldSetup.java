package sosdet.game;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import game.GAME;
import game.faction.FACTIONS;
import game.faction.FBanner;
import game.faction.Faction;
import game.faction.npc.FactionNPC;
import game.faction.player.Player;
import init.race.RACES;
import init.race.Race;
import snake2d.util.datatypes.DIR;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import snake2d.util.misc.ACTION;
import sosdet.HumanStart;
import world.WORLD;
import world.map.regions.centre.WorldCentrePlacablity;
import world.map.road.WTRAV;

/**
 * World setup with several humans (SOS-55, plan 0005): the confirmed terrain becomes a world with a capital at each
 * human's location, as vanilla's location and finish stages make it for one player ({@code StageCapitol.generate},
 * {@code StageFinish}). Patch 17 gives the generator the other humans' locations; their realms take NPC slots 1 to N-1,
 * and {@link GameHumans#add} turns each into its human. Setup only: never inside a step, never with a session running.
 */
public final class GameWorldSetup {

    private static final String GAME_VERSION = " (SOSDET supports Songs of Syx V71, build 71.94)";
    private static final Field HUMANS_X = field(world.WorldGen.class, "sosdetX");
    private static final Field HUMANS_Y = field(world.WorldGen.class, "sosdetY");
    private static final Method BANNER_SAVE = method(FBanner.class, "save", FilePutter.class);
    private static final Method BANNER_LOAD = method(FBanner.class, "load", FileGetter.class);
    private static final ACTION NO_PRINT = () -> {
    };

    private GameWorldSetup() {
    }

    /**
     * Why a human can't start at {@code tx, ty}: the terrain, as vanilla's location stage checks it, and a land way out
     * of the capital's square ({@link #landExit}); or null.
     */
    public static String terrainProblem(int tx, int ty) {
        CharSequence p = WorldCentrePlacablity.terrain(tx - 1, ty - 1); // vanilla checks the square from (playerX-1, playerY-1)
        if (p != null) {
            return p.toString();
        }
        return landExit(tx, ty) ? null : "No road could leave a city here: it needs land beyond its square.";
    }

    /**
     * Whether the capital whose centre is {@code tx, ty} has a land way out (mod SOS-75): a good land tile on its 3x3
     * square's edge whose neighbour straight out is good land too. Vanilla's road generator ({@code GeneratorRoads})
     * opens only the city map's exits that the world's path network leaves by. Around a capital with only water beyond
     * its square, that network changes with each world built and sometimes leaves none, and the city gets no roads
     * (mod twopc run R75B3, 2026-10-26). Terrain only: the network doesn't exist yet when a location is picked.
     */
    static boolean landExit(int tx, int ty) {
        for (int y = ty - 1; y <= ty + 1; y++) {
            for (int x = tx - 1; x <= tx + 1; x++) {
                if (!WTRAV.isGoodLandTile(x, y)) {
                    continue;
                }
                for (DIR d : DIR.ORTHO) {
                    int ox = x + d.x();
                    int oy = y + d.y();
                    boolean outside = Math.abs(ox - tx) == 2 || Math.abs(oy - ty) == 2;
                    if (outside && WTRAV.isGoodLandTile(ox, oy)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Builds the world around {@code humans} on the confirmed terrain; {@code humans[0]} is slot 0's (this PC's, the
     * host's). The caller then saves, and every PC loads that save before step 0.
     */
    public static void build(HumanStart[] humans) {
        if (!WORLD.GEN().hasGeneratedTerrain) {
            throw new IllegalStateException("SOSDET: the world is built on a confirmed terrain; none is generated");
        }
        if (GameHumans.get().slots().length != 1) {
            throw new IllegalStateException("SOSDET: the world is built once, with no humans but slot 0's (humans "
                    + java.util.Arrays.toString(GameHumans.get().slots()) + ")");
        }
        int n = humans.length;
        Race[] races = new Race[n];
        for (int i = 0; i < n; i++) {
            races[i] = race(humans[i].race);
            String p = terrainProblem(humans[i].tx, humans[i].ty);
            if (p != null) {
                throw new IllegalArgumentException("SOSDET: human " + i + " can't start at " + humans[i].tx + ","
                        + humans[i].ty + ": " + p);
            }
        }
        Player host = FACTIONS.player();
        set(host, humans[0], races[0]);
        int[] xs = new int[n - 1];
        int[] ys = new int[n - 1];
        for (int i = 1; i < n; i++) {
            xs[i - 1] = humans[i].tx;
            ys[i - 1] = humans[i].ty;
        }
        // the game's "other faction" (invaders' banner) can't be a human: it moves past the humans' slots
        FACTIONS.otherFactionSet((FactionNPC) FACTIONS.getByIndex(n));
        try {
            HUMANS_X.set(WORLD.GEN(), xs);
            HUMANS_Y.set(WORLD.GEN(), ys);
            generate(humans[0].tx, humans[0].ty);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot set WorldGen.sosdetX/Y" + GAME_VERSION, e);
        } finally {
            try {
                HUMANS_X.set(WORLD.GEN(), new int[0]);
                HUMANS_Y.set(WORLD.GEN(), new int[0]);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("SOSDET: cannot clear WorldGen.sosdetX/Y" + GAME_VERSION, e);
            }
        }
        for (int slot = 1; slot < n; slot++) {
            Faction f = FACTIONS.getByIndex(slot);
            if (!(f instanceof FactionNPC) || f.capitolRegion() == null
                    || f.capitolRegion() != WORLD.REGIONS().getByIndex(slot)) {
                throw new IllegalStateException("SOSDET: human " + slot + "'s realm is not at its location (slot " + slot
                        + ": " + f + ")");
            }
            Player p = GameHumans.get().add(slot);
            set(p, humans[slot], races[slot]);
            p.credits().set(host.credits().getD()); // every player starts with the same (mod spec §5)
        }
        finish(humans[0].tx, humans[0].ty);
    }

    /**
     * Every human's capital square gets its region info (climate, terrain shares, moisture) if a world built before
     * patch 17 gave it to region 0's only (SOS-185): a campaign's save carries the zeros, so every PC fixes them at
     * load, the same way from the same save. Returns how many it fixed.
     */
    public static int repairCapitalInfo() {
        int fixed = 0;
        for (int slot : GameHumans.get().slots()) {
            world.map.regions.Region r = FACTIONS.getByIndex(slot).capitolRegion();
            if (r == null || r.info.area() != world.map.regions.centre.WCentre.TILE_DIM * world.map.regions.centre.WCentre.TILE_DIM
                    || hasTerrain(r)) {
                continue;
            }
            snake2d.util.datatypes.RECTANGLE b = r.info.bounds();
            if (!r.info.init(b.x1(), b.y1(), new snake2d.util.datatypes.Rec(b))) {
                throw new IllegalStateException("SOSDET: human " + slot + "'s capital region " + r.index()
                        + " gets no region info at " + b.x1() + "," + b.y1());
            }
            fixed++;
        }
        return fixed;
    }

    private static boolean hasTerrain(world.map.regions.Region r) {
        for (init.type.TERRAIN t : init.type.TERRAINS.ALL()) {
            if (r.info.terrain(t) > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Setup by carving (SOS-187, SOSGSGMP docs/archive/hot-join.md §4), step 1, on the PC that builds the world: the whole
     * world as vanilla makes it for one player, with NPC slots 1 to {@code humans} - 1 left free for the other humans.
     * The host has no spot yet (SOS-214): the world is built around a stand-in capital for them, where vanilla's generator
     * places one itself ({@code GenPlayer} with no location), and the host carves their city-state in step 2 like every
     * other human. {@code host}'s race and name are used; its spot must be none (negative). The caller saves; every PC
     * loads it, and each player picks a spot on its real map ({@link GameCarve#problem}). Then {@link #carveHumans}.
     */
    public static void buildForCarving(HumanStart host, int humans) {
        if (!WORLD.GEN().hasGeneratedTerrain) {
            throw new IllegalStateException("SOSDET: the world is built on a confirmed terrain; none is generated");
        }
        if (GameHumans.get().slots().length != 1) {
            throw new IllegalStateException("SOSDET: the world is built once, with no humans but slot 0's (humans "
                    + java.util.Arrays.toString(GameHumans.get().slots()) + ")");
        }
        if (humans < 1 || humans > (GameHumans.SPARES + 1)) {
            throw new IllegalArgumentException("SOSDET: " + humans + " humans; 1 to " + (GameHumans.SPARES + 1));
        }
        if (host.tx >= 0 || host.ty >= 0) {
            throw new IllegalArgumentException("SOSDET: the host carves their spot after the build (SOS-214); a spot "
                    + host.tx + "," + host.ty + " was given");
        }
        Race race = race(host.race);
        Player h = FACTIONS.player();
        set(h, host, race);
        // the game's "other faction" (invaders' banner) can't be a human: it moves past the humans' slots
        FactionNPC other = (FactionNPC) FACTIONS.getByIndex(humans);
        FACTIONS.otherFactionSet(other);
        GameHumans.get().reserve(humans);
        try {
            generate(-1, -1); // GenPlayer picks the stand-in's spot
        } finally {
            GameHumans.get().release();
        }
        world.map.regions.Region standIn = h.capitolRegion();
        if (standIn == null) {
            throw new IllegalStateException("SOSDET: the generator placed no stand-in capital for the host");
        }
        set(h, host, race);
        finish(standIn.cx(), standIn.cy());
    }

    /**
     * Setup by carving, step 2, on the PC that built the world in step 1, before step 0: each human, in slot order, gets a
     * city-state carved at its picked spot ({@link GameCarve#carve}: links, the split rule), the host's (slot 0) first
     * (SOS-214), then slots 1 to N - 1. The host's capital moves from the stand-in to their city-state, the stand-in
     * becomes a new neutral NPC state (unowned land with no free slot), and the host's city is generated at their
     * capital. The caller then saves, and every PC loads that save before step 0 as after {@link #build}; each other PC
     * then makes its city with {@code Engine.ownCityAt}.
     */
    public static String carveHumans(HumanStart[] humans) {
        int n = humans.length;
        if (GameHumans.get().slots().length != 1) {
            throw new IllegalStateException("SOSDET: the humans are carved once, with no humans but slot 0's (humans "
                    + java.util.Arrays.toString(GameHumans.get().slots()) + ")");
        }
        for (int k = 1; k < n; k++) {
            Faction f = FACTIONS.getByIndex(k);
            if (!(f instanceof FactionNPC) || f.isActive() || f == FACTIONS.otherFaction()) {
                throw new IllegalStateException("SOSDET: slot " + k + " isn't free for human " + k
                        + " (a world from buildForCarving keeps slots 1 to N - 1 free)");
            }
        }
        Player host = FACTIONS.player();
        StringBuilder done = new StringBuilder();
        GameHumans.get().reserve(n);
        try {
            for (int k = 0; k < n; k++) {
                HumanStart h = humans[k];
                Race race = race(h.race);
                int[] at = nearestFit(h.tx, h.ty);
                if (at == null) {
                    throw new IllegalArgumentException("SOSDET: human " + k + " can't settle at " + h.tx + "," + h.ty + ": "
                            + GameCarve.problem(h.tx, h.ty));
                }
                GameCarve.Result r = GameCarve.carve(at[0], at[1], h.name);
                world.map.regions.Region reg = WORLD.REGIONS().getByIndex(r.record.region);
                String standIn = "";
                if (k == 0) {
                    standIn = moveHost(host, reg);
                    GameTitles.apply(host, h); // the build's start for the host came before the picks were final
                } else {
                    GameHumans.get().activateNpc(reg, false, k);
                    reg.setCapitol();
                    Player pl = GameHumans.get().add(k);
                    set(pl, h, race);
                    pl.credits().set(host.credits().getD()); // every player starts with the same (mod spec §5)
                }
                done.append(k == 0 ? "" : "; ").append("human ").append(k).append(at[0] == h.tx && at[1] == h.ty ? "" : " moved to "
                        + at[0] + "," + at[1]).append(": ").append(r).append(standIn);
            }
        } finally {
            GameHumans.get().release();
        }
        world.map.regions.Region capital = host.capitolRegion();
        GAME.s().CreateFromWorldMap(capital.cx() - 1, capital.cy() - 1, false); // as finish() did at the stand-in
        return done.toString();
    }

    /**
     * The host's capital moves from the stand-in to {@code reg}, their carved city-state; the stand-in goes to a new
     * neutral NPC state (protected as the carve rule's new states are), or to nobody with no free slot. Returns a note
     * for the log.
     */
    private static String moveHost(Player host, world.map.regions.Region reg) {
        world.map.regions.Region standIn = host.capitolRegion();
        if (standIn == null || standIn == reg) {
            throw new IllegalStateException("SOSDET: the host has no stand-in capital to leave (" + standIn + ")");
        }
        reg.fationSet(host, false);
        reg.setCapitol();
        if (host.realm().regions() != 2 || host.capitolRegion() != reg) {
            throw new IllegalStateException("SOSDET: the host's realm after the carve: " + host.realm().regions()
                    + " regions, capital " + host.capitolRegion());
        }
        standIn.fationSet(null, false);
        FactionNPC npc = GameHumans.get().activateNpc(standIn, true);
        return npc == null ? " (the stand-in, region " + standIn.index() + ", left unowned: no free slot)"
                : " (the stand-in, region " + standIn.index() + ", to NPC " + npc.index() + ")";
    }

    /**
     * Hot-join (SOSGSGMP docs/archive/hot-join.md §5): on a loaded world with its humans, outside any session, {@code h} gets
     * a city-state carved at its spot (or the nearest that fits, {@link #MOVE_AT_MOST} tiles at most) in the slot
     * {@link GameHumans#joinSlot} names, starting with {@code credits}. The game is then saved and loaded before a session
     * runs it, as after {@link #carveHumans}: other objects may still hold the slot's NPC. Returns a line for the log.
     */
    public static String addHuman(HumanStart h, double credits) {
        GameHumans humans = GameHumans.get();
        int slot = humans.joinSlot();
        if (slot < 0) {
            throw new IllegalStateException("SOSDET: no free NPC slot above the last human for a new human");
        }
        Race race = race(h.race);
        int[] at = nearestFit(h.tx, h.ty);
        if (at == null) {
            throw new IllegalArgumentException("SOSDET: a new human can't settle at " + h.tx + "," + h.ty + ": "
                    + GameCarve.problem(h.tx, h.ty));
        }
        humans.hold(slot);
        try {
            GameCarve.Result r = GameCarve.carve(at[0], at[1], h.name);
            world.map.regions.Region reg = WORLD.REGIONS().getByIndex(r.record.region);
            humans.activateNpc(reg, false, slot);
            reg.setCapitol();
            Player pl = humans.add(slot);
            set(pl, h, race);
            pl.credits().set(credits);
            return "human " + slot + (at[0] == h.tx && at[1] == h.ty ? "" : " moved to " + at[0] + "," + at[1]) + ": " + r;
        } finally {
            humans.hold(-1);
        }
    }

    /**
     * Rejoin after a hot-join (SOS-204), on the returning PC between its freeze save's load and the world's: the human
     * slots of {@code hostSlots} this game lacks (players who joined after this city froze) become humans, in slot order,
     * so the host's world loads into the same slots. Each is a stand-in, which the host's world replaces whole: the
     * slot's NPC as it is when it still has a realm, else that NPC given a free region as its capitol (any NPC's region
     * that is no capitol when the map has none free). Returns a line for the log, empty when no slot was missing.
     */
    public static String addMissingHumans(int[] hostSlots) {
        GameHumans humans = GameHumans.get();
        int[] sorted = hostSlots.clone();
        java.util.Arrays.sort(sorted);
        StringBuilder line = new StringBuilder();
        for (int slot : sorted) {
            if (GameHumans.isHuman(FACTIONS.getByIndex(slot))) {
                continue;
            }
            Faction npc = FACTIONS.getByIndex(slot);
            if (!npc.isActive() || npc.capitolRegion() == null) {
                world.map.regions.Region reg = standInRegion();
                humans.activateNpc(reg, false, slot);
                reg.setCapitol();
            }
            humans.add(slot);
            line.append(line.length() == 0 ? "stand-in humans for the joins since the freeze:" : "").append(' ').append(slot);
        }
        return line.toString();
    }

    /** A free region, or else an NPC's region that is no capitol, freed: a stand-in human's capitol (SOS-204). */
    private static world.map.regions.Region standInRegion() {
        world.map.regions.Region owned = null;
        for (world.map.regions.Region r : WORLD.REGIONS().active()) {
            if (r.realm() == null) {
                return r;
            }
            if (owned == null && !r.capitol() && !GameHumans.isHuman(r.faction())) {
                owned = r;
            }
        }
        if (owned == null) {
            throw new IllegalStateException("SOSDET: no region to stand in for a human who joined since this city froze");
        }
        owned.fationSet(null, false);
        return owned;
    }

    /** Tiles a picked spot may move when an earlier human's carve made it unfit (a new road beside it). */
    static final int MOVE_AT_MOST = 3;

    /**
     * {@code tx, ty} if a city-state fits there, else the nearest spot that fits within {@link #MOVE_AT_MOST} tiles (ring
     * by ring, row by row), else null. Each player picks before the others are carved, so an earlier carve's road can
     * pass beside a later pick.
     */
    private static int[] nearestFit(int tx, int ty) {
        for (int r = 0; r <= MOVE_AT_MOST; r++) {
            for (int y = ty - r; y <= ty + r; y++) {
                for (int x = tx - r; x <= tx + r; x++) {
                    if (Math.max(Math.abs(x - tx), Math.abs(y - ty)) == r && GameCarve.problem(x, y) == null) {
                        return new int[] {x, y};
                    }
                }
            }
        }
        return null;
    }

    /** This PC's player's banner in the game's save layout, for the mod to send to the PC that builds the world. */
    public static byte[] bannerBytes() {
        GameCodec codec = new GameCodec();
        FilePutter out = codec.hashBegin();
        invoke(BANNER_SAVE, FACTIONS.player().banner(), out);
        return codec.written();
    }

    /** {@code StageCapitol.clear} and {@code StageCapitol.generate}, without the rendering progress. */
    private static void generate(int tx, int ty) {
        WORLD.BUILDINGS().saver().clear();
        WORLD.ROADS().saver().clear();
        WORLD.PATH().saver().clear();
        WORLD.ENTITIES().saver().clear();
        WORLD.REGIONS().saver().clear();
        WORLD.RD().saver().clear();
        WORLD.GEN().playerX = tx;
        WORLD.GEN().playerY = ty;
        WORLD.OVERLAY().regSymbols.active.set(false);
        WORLD.BUILDINGS().saver().generate(NO_PRINT);
        WORLD.REGIONS().saver().generate(NO_PRINT);
        WORLD.ROADS().saver().generate(NO_PRINT);
        WORLD.PATH().saver().generate(NO_PRINT);
        WORLD.ENTITIES().saver().generate(NO_PRINT);
        WORLD.RD().saver().generate(NO_PRINT);
        WORLD.MINIMAP().repaint();
        WORLD.initBeforePlay();
        WORLD.OVERLAY().regSymbols.active.set(true);
    }

    /** {@code StageFinish}'s start: the NPCs primed, the armies, the host's city at its capital. */
    private static void finish(int tx, int ty) {
        GAME.factions().prime();
        WORLD.ARMIES().saver().generate(NO_PRINT);
        WORLD.GEN().isDone = true;
        GAME.s().CreateFromWorldMap(tx - 1, ty - 1, false);
    }

    private static void set(Player p, HumanStart h, Race race) {
        p.setRace(race);
        p.name.clear().add(h.name);
        if (h.ruler != null) {
            p.rulerName.clear().add(h.ruler); // SOS-98: a joining player's ruler name, typed in its own setup
        }
        byte[] banner = h.banner();
        if (banner != null) {
            loadBanner(banner, p.banner());
        }
        if (p.capitolRegion() != null) {
            p.capitolRegion().info.name().clear().add(h.name);
        }
        GameTitles.apply(p, h);
    }

    /** A banner as {@link #bannerBytes} writes it, into {@code into}. */
    public static void loadBanner(byte[] banner, FBanner into) {
        GameCodec codec = new GameCodec();
        invoke(BANNER_LOAD, into, codec.reader(padded(banner)));
    }

    /** Vanilla's FileGetter.d refuses a buffer's last 8 bytes; zeros after the banner keep its last double readable. */
    private static byte[] padded(byte[] b) {
        return java.util.Arrays.copyOf(b, b.length + 8);
    }

    private static Race race(String key) {
        for (int i = 0; i < RACES.all().size(); i++) {
            if (RACES.all().get(i).key.equals(key)) {
                return RACES.all().get(i);
            }
        }
        throw new IllegalArgumentException("SOSDET: no race " + key);
    }

    private static void invoke(Method m, Object target, Object arg) {
        try {
            m.invoke(target, arg);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot call FBanner." + m.getName() + GAME_VERSION, e);
        } catch (InvocationTargetException e) {
            Throwable t = e.getCause();
            if (t instanceof IOException) {
                throw new IllegalArgumentException("SOSDET: not a banner", t);
            }
            throw new IllegalStateException("SOSDET: FBanner." + m.getName(), t);
        }
    }

    private static Field field(Class<?> owner, String name) {
        try {
            return owner.getField(name); // patch-added and public (patch 17); the engine compiles against the vanilla jar
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("SOSDET: no field " + owner.getSimpleName() + "." + name + " in this game build"
                    + GAME_VERSION, e);
        }
    }

    private static Method method(Class<?> owner, String name, Class<?> param) {
        try {
            Method m = owner.getDeclaredMethod(name, param);
            m.setAccessible(true);
            return m;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("SOSDET: no method " + owner.getSimpleName() + "." + name + GAME_VERSION, e);
        }
    }
}
