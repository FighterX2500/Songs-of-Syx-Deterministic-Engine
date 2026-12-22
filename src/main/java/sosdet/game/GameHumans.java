package sosdet.game;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

import game.GAME;
import game.boosting.BOOSTING;
import game.boosting.Boostable;
import game.boosting.Booster;
import game.faction.FACTIONS;
import game.faction.Faction;
import game.faction.npc.FactionNPC;
import game.faction.player.Player;
import game.save.Savable;
import init.value.GVALUES;
import init.value.GValueCat;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import snake2d.util.misc.ACTION;
import snake2d.util.sets.ArrayList;
import snake2d.util.sets.ArrayListGrower;
import snake2d.util.sets.LIST;
import snake2d.util.sets.KeyMap;
import snake2d.util.sets.LinkedList;

/**
 * The human factions of one game (ADR 0004): each human is a {@link Player} in its own slot of {@code FACTIONS}, the
 * same slot on every PC. Slot 0 is always a human, as in vanilla. A game has {@link #SPARES} spare Players, built with
 * {@code FACTIONS}; a slot becomes a human by taking a spare, and the NPC that was there leaves the game.
 *
 * <p>The save names the human slots in a section of the "before" list ({@link #KEY}), which loads ahead of
 * {@code FACTIONS}: its load puts a spare in each slot, and {@code FACTIONS} then loads each human slot in
 * {@code Player}'s layout. A save without the section (any vanilla or single-player one) has one human, in slot 0.
 */
public final class GameHumans extends Savable {

    /** Spare Players, so a game holds at most this many humans plus the one in slot 0 (spec: 2 to 16 humans). */
    public static final int SPARES = 15;
    static final String KEY = "SOSDET_HUMANS";
    /**
     * 2: each slot's retired flag. A version 1 section is read too: none of its humans is retired. 4: the same
     * fields, written once {@link #add} clears a new human's race edicts (plan 0025); an older section's humans may hold
     * their NPC's, which {@link GameEdicts#repairCapitals} clears at its load. Until it has, a save writes 3 again.
     */
    private static final int VERSION = 4;
    private static final String GAME_VERSION = " (SOSDET supports Songs of Syx V71, build 71.96)";

    private static final Field SELF = field(FACTIONS.class, "self");
    private static final Field HUMANS = field(FACTIONS.class, "sosdetHumans");
    private static final Field DIRTY = field(FACTIONS.class, "dirty");
    private static final Field INDEX = field(Faction.class, "index");
    private static final Field WAS_ACTIVE = field(Faction.class, "wasActive");
    private static final Field LISTENERS = field(Faction.FactionActivityListener.class, "all");
    private static final Field CONNECTERS = field(BOOSTING.class, "connecters");
    private static final Field LOCKS = field(GValueCat.Locks.class, "map");
    private static final Field LOCK_INITS = field(GValueCat.Locks.class, "inits");
    private static final Field BOOSTERS = field(Boostable.class, "all");
    /** {@code RAIDING.sosdetRetire(int)}, added by patch 16 (SOS-66). */
    private static final java.lang.reflect.Method RAID_RETIRE = GameRelations.method(game.raiding.RAIDING.class,
            "sosdetRetire", int.class);

    private final ArrayList<Faction> all;
    private final ArrayList<FactionNPC> npcs;
    /** Built with the game: a Player's titles compose their icons, which works only while the game is created. */
    private final Player[] spares = new Player[SPARES];
    private int sparesUsed;
    /** Each slot's id for the mod (its player), 0 until the mod sets one; saved with the slots. */
    private final long[] ids = new long[FACTIONS.MAX()];
    /**
     * Each slot's removed human (SOS-66): it keeps its slot, so every other human keeps its place and its slices, but
     * it owns nothing and nothing runs for it. Saved with the slots; a slot is never used again once retired.
     */
    private final boolean[] retired = new boolean[FACTIONS.MAX()];
    /** Slots whose human left by elimination, a subset of {@link #retired} (SOS-111). */
    private final boolean[] eliminated = new boolean[FACTIONS.MAX()];
    private final GameDeals deals = new GameDeals();
    private final GameTariffs tariffs = new GameTariffs();
    private final GameSieges sieges = new GameSieges();
    private final GameTraded traded = new GameTraded();
    private final GamePassed passed = new GamePassed();
    private final GameCarves carves = new GameCarves();
    private final GameFrozen frozen = new GameFrozen();
    private final GameBreaks breaks = new GameBreaks();
    private final GameStations stations = new GameStations();
    private final GameTitles titles = new GameTitles();
    private final GameDebug debug = new GameDebug();
    private final GameDebugCity debugCity = new GameDebugCity();
    private final GameInFlight inFlight = new GameInFlight();
    private final GameStationedDivs stationedDivs = new GameStationedDivs();
    /** Other mods' sections (engine ADR 0006); made last, as the first game closes the mods' registry. */
    private final GameMods mods;
    /** Setup by carving: NPC slots 1 to this - 1 wait for the humans ({@link #reserve}); 0 when none do. */
    private int reservedTo;
    /** Hot-join: the slot a new human takes, out of {@link #freeNpc}'s reach while its city-state is carved; -1: none. */
    private int heldSlot = -1;
    /**
     * The loaded section was written before {@link #add} cleared a new human's race edicts (version 3 or older), and
     * {@link GameEdicts#repairCapitals} hasn't run on it yet. A world-only load doesn't read this section, so it keeps it.
     */
    private boolean edictsInherited;

    /** {@code FACTIONS}'s constructor, at its end: {@code all} and {@code npcs} are its own lists. */
    public GameHumans(ArrayList<Faction> all, ArrayList<FactionNPC> npcs) throws IOException {
        super(KEY);
        this.all = all;
        this.npcs = npcs;
        for (int i = 0; i < SPARES; i++) {
            spares[i] = spare();
        }
        GAME.saver().addSpecialSaver(this);
        world(new GameCityDivs(this)); // after AD's and FACTIONS's sections: the world is built first (SOS-46)
        world(new GameRelations(this)); // the other humans' relations, after FACTIONS's and the world's (SOS-46 M3)
        world(new GameEvents(this)); // the other humans' event timers and raids, after EVENTS's and RAIDING's (SOS-46 M4)
        world(deals); // the deals between humans (SOS-72)
        world(tariffs); // the tariffs between humans (SOS-77)
        world(sieges); // the sieges of the humans' capitals (SOS-92)
        world(traded); // the market trade between humans (SOS-135)
        world(passed); // the stances passed to the humans' vassals (SOS-140)
        world(carves); // the carved city-states' undo log (SOS-186)
        world(frozen); // the frozen humans, their last reports and what waits for them (SOS-193)
        world(breaks); // who made the last stance change between each human and each NPC (SOS-227)
        world(stations); // the armies stationed at another human's capital (SOS-233)
        world(titles); // each human's titles' strength (mod spec §5 Titles)
        world(debug); // the debug panels' boosters and light test (plan 0024)
        world(new GameReserved()); // the regional divisions' reserved conscripts (game 71.94)
        cityFirst(stationedDivs); // this city's divisions that hold a stationed ally's soldiers (SOS-234)
        cityFirst(debugCity); // the city's debug flags (plan 0024)
        cityFirst(inFlight); // what this city sent that no world has applied yet
        mods = new GameMods(); // other mods' sections, after the engine's own (engine ADR 0006)
        for (Savable s : mods.worldSections()) {
            world(s);
        }
        for (Savable s : mods.citySections()) {
            cityFirst(s);
        }
    }

    /**
     * Adds an engine section that the world save carries too: views, resyncs and the load back after a battle keep it
     * (SOS-137). A section missing from {@link GameWorldLoad#KEYS} would fall back on one PC there and desync.
     */
    private static void world(Savable s) {
        if (!GameWorldLoad.worldKey(s.key)) {
            throw new IllegalStateException("SOSDET: save section " + s.key + " isn't in the world save (GameWorldLoad.KEYS)");
        }
        GAME.saver().add(s);
    }

    /**
     * Adds an engine section of the city only, in the "before" list: the world save leaves it out, so a world load or
     * resync keeps it, and it loads ahead of the settlement, so the people's load reads it (the stationed soldiers'
     * population count, owner 2026-11-19).
     */
    private static void cityFirst(Savable s) {
        if (GameWorldLoad.worldKey(s.key)) {
            throw new IllegalStateException("SOSDET: save section " + s.key + " is the city's, not the world save's");
        }
        GAME.saver().addSpecialSaver(s);
    }


    /** This game's humans: the {@code GameHumans} its {@code FACTIONS} holds. */
    public static GameHumans get() {
        try {
            return (GameHumans) HUMANS.get(SELF.get(null));
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read FACTIONS.sosdetHumans" + GAME_VERSION, e);
        }
    }

    /** The deals between this game's humans (SOS-72). */
    public GameDeals deals() {
        return deals;
    }

    /** The tariffs between this game's humans (SOS-77). */
    public GameTariffs tariffs() {
        return tariffs;
    }

    /** The market trade between this game's humans (SOS-135). */
    public GameTraded traded() {
        return traded;
    }

    /** The stances passed to this game's humans' NPC vassals (SOS-140). */
    public GamePassed passed() {
        return passed;
    }

    /** What this PC's city had sent and no world had applied in the loaded save. */
    public GameInFlight inFlight() {
        return inFlight;
    }

    /** Who made the last stance change between each human and each NPC (SOS-227). */
    public GameBreaks breaks() {
        return breaks;
    }

    /** The carved city-states' undo log (SOS-186). */
    public GameCarves carves() {
        return carves;
    }

    /** The sieges of this game's humans' capitals (SOS-92). */
    public GameSieges sieges() {
        return sieges;
    }

    /** True for a human faction: every Player in the game is one (the spares are in no slot). */
    public static boolean isHuman(Object f) {
        return f instanceof Player;
    }

    /** The human slots, in slot order. */
    public int[] slots() {
        int n = 0;
        for (int i = 0; i < all.size(); i++) {
            n += isHuman(all.get(i)) ? 1 : 0;
        }
        int[] s = new int[n];
        n = 0;
        for (int i = 0; i < all.size(); i++) {
            if (isHuman(all.get(i))) {
                s[n++] = i;
            }
        }
        return s;
    }

    public long id(int slot) {
        human(slot);
        return ids[slot];
    }

    public void id(int slot, long id) {
        human(slot);
        ids[slot] = id;
    }

    /** The slot of the faction of the world army {@code index}, or -1 for none or a gone army (SOS-66). */
    public static int armyOwner(int index) {
        world.entity.army.WArmy a = world.WORLD.ENTITIES().armies.tryGet(index);
        Faction f = a == null ? null : a.faction();
        return f == null ? -1 : f.index();
    }

    /** True for the slot of a human that was removed ({@link #retire}); false for any other slot. */
    /** Whether the human in {@code slot} left by elimination: its player may come back to watch (SOS-111). */
    /** A whole game loaded from before the human in {@code slot} left: its world is gone already, only the flags aren't. */
    public void retiredAgain(int slot, boolean eliminatedToo) {
        retired[slot] = true;
        eliminated[slot] |= eliminatedToo;
    }

    public boolean eliminated(int slot) {
        return eliminated[slot];
    }

    public boolean retired(int slot) {
        return retired[slot];
    }

    /** This city's divisions that hold a stationed ally's soldiers during a fight (SOS-234). */
    /** True when the loaded save's humans may hold their NPC's race edicts: written before plan 0025, not repaired yet. */
    boolean edictsInherited() {
        return edictsInherited;
    }

    /** {@link GameEdicts#repairCapitals} ran: saves from here are version {@link #VERSION}. */
    void edictsRepaired() {
        edictsInherited = false;
    }

    public GameStationedDivs stationedDivs() {
        return stationedDivs;
    }

    /** The armies stationed at another human's capital (SOS-233). */
    public GameStations stations() {
        return stations;
    }

    /** Each human's titles' strength (mod spec §5 Titles). */
    public GameTitles titles() {
        return titles;
    }

    /** Other mods' state in this game (engine ADR 0006). */
    public GameMods mods() {
        return mods;
    }

    /** This game's debug panels' world state (plan 0024). */
    public GameDebug debug() {
        return debug;
    }

    /** The frozen humans (SOS-193). */
    public GameFrozen frozen() {
        return frozen;
    }

    /**
     * Inside the step's world part, on every PC (SOS-193, mod spec §11 Freezing a player): the human in {@code slot}
     * leaves and may rejoin. It keeps its slot and its capital; its open deals and the siege of its capital end, and the
     * stances passed to it go. Owner, 2026-11-12: every stance with it but a trade or a pact becomes neutral at once, no
     * truce, so its wars end and its vassals go free (and it leaves an overlord or an alliance it can't keep); every
     * region it holds but its capital becomes free land, and its armies go home to stand there, as they are, until it
     * rejoins (vanilla's upkeep, training and desertion skip them: patch 15).
     */
    public void freeze(int slot) {
        human(slot);
        if (slot == 0) {
            throw new IllegalArgumentException("SOSDET: slot 0 is the host's human, which is never frozen");
        }
        if (retired[slot]) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is retired, not to freeze");
        }
        deals.book().dropHuman(slot); // their open deals close as dropped (SOS-72)
        sieges.book().dropHuman(slot); // and the siege of their capital (SOS-92)
        passed.book().drop(slot); // and the stances passed to them (SOS-140)
        Faction f = all.get(slot);
        int before = sosdet.Hooks.currentHumanSwap(f); // DIP.set reads the player for its war timer
        try {
            for (Faction o : all) {
                if (o == f || !o.isActive()) {
                    continue;
                }
                game.faction.diplomacy.DipStance s = game.faction.diplomacy.DIP.get(f, o);
                if (s != game.faction.diplomacy.DIP.NEUTRAL() && s != game.faction.diplomacy.DIP.TRADE()
                        && s != game.faction.diplomacy.DIP.PACT()) {
                    game.faction.diplomacy.DIP.NEUTRAL().set(f, o);
                }
            }
        } finally {
            sosdet.Hooks.currentHumanSwap(before);
        }
        world.map.regions.Region capital = f.capitolRegion();
        for (int i = f.realm().regions() - 1; i >= 0; i--) {
            world.map.regions.Region r = f.realm().region(i);
            if (r != capital) {
                world.region.RD.setFaction(r, null, true);
            }
        }
        for (int i = 0; i < f.armies().all().size(); i++) {
            sendHome(f.armies().all().get(i), capital);
        }
        frozen.freeze(slot);
    }

    /** A frozen human's army goes to the first open tile next to its capital, nearest first (SOS-193). */
    private static void sendHome(world.entity.army.WArmy a, world.map.regions.Region capital) {
        for (int r = 1; r <= 4; r++) {
            for (int dy = -r; dy <= r; dy++) {
                for (int dx = -r; dx <= r; dx++) {
                    int tx = capital.cx() + dx;
                    int ty = capital.cy() + dy;
                    if ((Math.abs(dx) == r || Math.abs(dy) == r) && world.WORLD.PATH().map.is.is(tx, ty)) {
                        a.teleport(tx, ty);
                        return;
                    }
                }
            }
        }
        a.teleport(capital.cx(), capital.cy());
    }

    /**
     * Inside the step's world part, on every PC (SOS-66): the human in {@code slot} leaves the game as vanilla destroys
     * a faction. Its armies are disbanded and every region it held is freed. It stays in its slot, retired.
     */
    public void retire(int slot) {
        human(slot);
        if (slot == 0 && !sosdet.Hooks.spectator(0)) {
            throw new IllegalArgumentException("SOSDET: slot 0 is the host's human, removed only by elimination");
        }
        retired[slot] = true;
        eliminated[slot] = sosdet.Hooks.spectator(slot);
        if (frozen.frozen(slot)) {
            frozen.thaw(slot); // a frozen human removed for good: what waited for its city goes with it (SOS-193)
        }
        deals.book().dropHuman(slot); // their open deals close as dropped (SOS-72)
        tariffs.book().dropHuman(slot); // and their tariffs go, both ways (SOS-77)
        sieges.book().dropHuman(slot); // and the siege of their capital (SOS-92)
        traded.tally().dropHuman(slot); // and their trade figures, both ways (SOS-135)
        passed.book().drop(slot); // and the stances passed to them; what they hold stays as it is (SOS-140)
        Faction f = all.get(slot);
        try {
            RAID_RETIRE.invoke(GAME.raiders(), sosdet.Hooks.humanIndex(f)); // its raider leaves; its other slices stand still
        } catch (IllegalAccessException | java.lang.reflect.InvocationTargetException e) {
            throw new IllegalStateException("SOSDET: cannot end the raid of slot " + slot + GAME_VERSION, e);
        }
        while (f.realm().regions() > 0) {
            world.region.RD.setFaction(f.realm().region(0), null, true);
        }
        // after the regions: an army disbanded near its capital would ship its supplies home, a city that is gone
        f.armies().disbandAll();
        try {
            DIRTY.setBoolean(SELF.get(null), true); // FACTIONS.active() leaves it out from now
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot mark the factions changed" + GAME_VERSION, e);
        }
    }

    /**
     * Setup, before a session: the NPC in {@code slot} becomes a human with its name, race, credits and realm. Other
     * game objects may still hold the NPC, so the game is saved and loaded before the session starts, the way every
     * PC then loads it. Humans join in slot order: a slot below an existing human's is refused.
     */
    public Player add(int slot) {
        if (slot <= 0 || slot >= all.size()) {
            throw new IllegalArgumentException("SOSDET: no NPC slot " + slot + " (slots 1 to " + (all.size() - 1) + ")");
        }
        Faction old = all.get(slot);
        if (!(old instanceof FactionNPC)) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is already a human");
        }
        FactionNPC npc = (FactionNPC) old;
        if (!npc.isActive() || npc.capitolRegion() == null) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " has no realm; a human starts with a capitol");
        }
        int[] humans = slots();
        if (humans[humans.length - 1] > slot) {
            // each human's own data (relations, events) is kept by its place among the humans; a human added below
            // another would take that one's place before the setup's save
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is below human slot " + humans[humans.length - 1]
                    + "; humans join in slot order");
        }
        Player p = put(slot);
        GameEdicts.clear(p); // the NPC king's edicts stay with the NPC: its regions change hands with no owner change (plan 0025)
        if (npc == FACTIONS.otherFaction()) {
            // this PC's own value (its city's invasions set it, plan 0026): a Player never is it, as a save would write
            // its slot and the load cast it to an NPC
            FACTIONS.otherFactionSet(npcs.get(0));
        }
        p.name.clear().add(npc.name);
        p.setRace(npc.race());
        p.credits().set(npc.credits().getD());
        try {
            WAS_ACTIVE.setBoolean(p, npc.isActive());
            @SuppressWarnings("unchecked") // Faction.FactionActivityListener.all is a LinkedList of them
            LinkedList<Faction.FactionActivityListener> listeners = (LinkedList<Faction.FactionActivityListener>) LISTENERS
                    .get(null);
            for (Faction.FactionActivityListener li : listeners) {
                li.remove(npc);
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot read a faction's activity" + GAME_VERSION, e);
        }
        return p;
    }

    /**
     * A free NPC slot takes {@code reg} as its whole realm, as vanilla's {@code FACTIONS.activateNext} does. The slot never
     * depends on the game's "other faction" (the invaders' banner), which each PC's city sets (plan 0026). The new NPC
     * is neutral to every faction (vanilla's activation clears its stances) and, with {@code sanctified}, has vanilla's
     * start-neighbour protection: no NPC wars on it, no expansion, no collapse. No world log line: the mod tells the
     * players. Null when no slot is free. Outside the step, on the PC that saves the world (SOS-186).
     */
    public FactionNPC activateNpc(world.map.regions.Region reg, boolean sanctified) {
        return activateNpc(reg, sanctified, -1);
    }

    /** {@link #activateNpc(world.map.regions.Region, boolean)} in slot {@code slot}, which must be a free NPC; -1: any. */
    public FactionNPC activateNpc(world.map.regions.Region reg, boolean sanctified, int slot) {
        if (reg.realm() != null) {
            throw new IllegalArgumentException("SOSDET: region " + reg.index() + " has an owner already");
        }
        FactionNPC ff;
        if (slot < 0) {
            ff = freeNpc();
        } else {
            Faction f = slot < all.size() ? all.get(slot) : null;
            if (!(f instanceof FactionNPC) || f.isActive()) {
                throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a free NPC slot (" + f + ")");
            }
            ff = (FactionNPC) f;
        }
        if (ff == null) {
            return null;
        }
        ff.clear();
        reg.fationSet(ff, false);
        reg.info.name().clear().add(ff.name);
        ff.generate(null, true);
        ff.sanctified = sanctified;
        try {
            @SuppressWarnings("unchecked") // Faction.FactionActivityListener.all is a LinkedList of them
            LinkedList<Faction.FactionActivityListener> listeners = (LinkedList<Faction.FactionActivityListener>) LISTENERS
                    .get(null);
            for (Faction.FactionActivityListener li : listeners) {
                li.add(ff);
            }
            WAS_ACTIVE.setBoolean(ff, true);
            DIRTY.setBoolean(SELF.get(null), true);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot activate an NPC" + GAME_VERSION, e);
        }
        return ff;
    }

    /**
     * Hot-join (SOSGSGMP docs/archive/hot-join.md §5.1): the slot a new human takes, the first free NPC slot above the last
     * human's (humans join in slot order, {@link #add}), whichever is this PC's "other faction" (plan 0026); -1 when none
     * is free, on a crowded map.
     */
    public int joinSlot() {
        int[] humans = slots();
        for (int i = humans[humans.length - 1] + 1; i < all.size(); i++) {
            Faction f = all.get(i);
            if (f instanceof FactionNPC && !f.isActive()) {
                return i;
            }
        }
        return -1;
    }

    /** Hot-join: {@code slot} stays free while a carve may activate an NPC (its break-away state); -1 ends it. */
    public void hold(int slot) {
        heldSlot = slot;
    }

    /** True when {@link #activateNpc} has a slot to take. */
    public boolean npcSlotFree() {
        return freeNpc() != null;
    }

    /**
     * Setup by carving (SOS-187): slots 1 to {@code humans} - 1 wait for the humans. They leave vanilla's NPC list, so
     * the world generator's {@code FACTIONS.activateNext} doesn't take them, and {@link #activateNpc} skips them unless
     * asked for one. {@link #release} ends it. Setup only; nothing of it is saved.
     */
    public void reserve(int humans) {
        reservedTo = humans;
        npcs.clear();
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i) instanceof FactionNPC && (i == 0 || i >= humans)) {
                npcs.add((FactionNPC) all.get(i));
            }
        }
        dirty();
    }

    /** Ends {@link #reserve}: every NPC slot is vanilla's again. */
    public void release() {
        reservedTo = 0;
        npcs.clear();
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i) instanceof FactionNPC) {
                npcs.add((FactionNPC) all.get(i));
            }
        }
        dirty();
    }

    private void dirty() {
        try {
            DIRTY.setBoolean(SELF.get(null), true);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot mark the faction lists changed" + GAME_VERSION, e);
        }
    }

    private FactionNPC freeNpc() {
        for (int i = Math.max(1, reservedTo); i < all.size(); i++) {
            Faction f = all.get(i);
            if (i != heldSlot && f instanceof FactionNPC && !f.isActive()) { // never the other faction's test: per PC (plan 0026)
                return (FactionNPC) f;
            }
        }
        return null;
    }

    /** A spare takes slot {@code slot}, and the NPC there leaves the slots and the NPC list. */
    private Player put(int slot) {
        if (sparesUsed == SPARES) {
            throw new IllegalStateException("SOSDET: no spare Player left for slot " + slot + " (a game holds at most "
                    + (SPARES + 1) + " humans)");
        }
        Player p = spares[sparesUsed];
        spares[sparesUsed++] = null;
        try {
            INDEX.setInt(p, slot);
            all.replace(slot, p);
            npcs.clear();
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i) instanceof FactionNPC) {
                    npcs.add((FactionNPC) all.get(i));
                }
            }
            DIRTY.setBoolean(SELF.get(null), true);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot put a human in slot " + slot + GAME_VERSION, e);
        }
        return p;
    }

    private void human(int slot) {
        if (slot < 0 || slot >= all.size() || !isHuman(all.get(slot))) {
            throw new IllegalArgumentException("SOSDET: slot " + slot + " is not a human");
        }
    }

    @Override
    protected void save(FilePutter file) {
        int[] s = slots();
        file.i(edictsInherited ? 3 : VERSION); // the same fields; 3 while the humans' inherited edicts wait for the repair
        file.i(s.length);
        for (int slot : s) {
            file.i(slot);
            file.l(ids[slot]);
            file.bool(retired[slot]);
            file.bool(eliminated[slot]);
        }
    }

    @Override
    protected void load(FileGetter file) throws IOException {
        int version = file.i();
        if (version < 1 || version > VERSION) {
            throw new IOException("SOSDET: a humans section of version " + version + ", this engine reads 1 to " + VERSION);
        }
        int n = file.i();
        int last = -1;
        for (int i = 0; i < n; i++) {
            int slot = file.i();
            if (slot <= last || slot >= all.size()) {
                throw new IOException("SOSDET: human slot " + slot + " after " + last);
            }
            if (slot != 0) {
                put(slot); // a fresh game: FACTIONS loads the slot into the Player next
            }
            ids[slot] = file.l();
            retired[slot] = version >= 2 && file.bool();
            eliminated[slot] = version >= 3 && file.bool();
            last = slot;
        }
        edictsInherited = version < 4;
    }

    @Override
    protected void loadFail() {
        throw new IllegalStateException("SOSDET: the save's human slots did not load");
    }

    /**
     * A Player that registers nothing game-wide. Its parts push values and locks under fixed keys, where a second push
     * crashes ({@code PCredits}, {@code PBonusSetting}, {@code PLevels}, {@code PTitles}), and connect boosters to the
     * boostables ({@code BoostCompound}). The registries are set aside while it is built and put back after, so only
     * slot 0's Player is registered; its values and boosters read the Player they are asked about. Its unlocks
     * ({@code Lockers}: a level's or a title's) are dropped too: each would add a lock to what it unlocks, and the game
     * passes a lockable only when every lock does, so an unused spare's title would lock its unlocks for everyone
     * (SOS-46); slot 0's read the human asked. So are the boosters it adds to a boostable itself ({@code Emissaries}):
     * each would count once more for every human.
     */
    private static Player spare() throws IOException {
        try {
            @SuppressWarnings("unchecked") // BOOSTING.connecters is a LinkedList<ACTION>
            LinkedList<ACTION> connecters = (LinkedList<ACTION>) CONNECTERS.get(null);
            java.util.ArrayList<ACTION> keptConnecters = new java.util.ArrayList<>();
            for (ACTION a : connecters) {
                keptConnecters.add(a);
            }
            java.util.ArrayList<KeyMap<Object>> maps = registries();
            java.util.ArrayList<Map<String, Object>> kept = new java.util.ArrayList<>();
            for (KeyMap<Object> m : maps) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (String k : new java.util.ArrayList<>(m.keys())) {
                    copy.put(k, m.get(k));
                }
                kept.add(copy);
                m.clear();
            }
            java.util.ArrayList<java.util.Set<ACTION>> lockInits = new java.util.ArrayList<>();
            for (GValueCat<?> c : CATEGORIES) {
                java.util.Set<ACTION> before = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                for (ACTION a : lockInits(c)) {
                    before.add(a);
                }
                lockInits.add(before);
            }
            LIST<Boostable> boostables = BOOSTING.ALL();
            int[] boosters = new int[boostables.size()];
            int[] globals = new int[boostables.size()];
            for (int i = 0; i < boostables.size(); i++) {
                boosters[i] = boosters(boostables.get(i)).size();
                globals[i] = boostables.get(i).fGlobal.size();
            }
            Player p = new Player(new ArrayList<Faction>(1));
            for (int i = 0; i < boostables.size(); i++) {
                dropFrom(boosters(boostables.get(i)), boosters[i]);
                dropFrom(boostables.get(i).fGlobal, globals[i]);
            }
            for (int i = 0; i < CATEGORIES.length; i++) {
                LinkedList<ACTION> l = lockInits(CATEGORIES[i]);
                java.util.ArrayList<ACTION> unlocks = new java.util.ArrayList<>();
                for (ACTION a : l) {
                    if (!lockInits.get(i).contains(a) && a.getClass().getName().equals(UNLOCK_PROMISE)) {
                        unlocks.add(a);
                    }
                }
                for (ACTION a : unlocks) {
                    l.remove(a);
                }
            }
            for (int i = 0; i < maps.size(); i++) {
                maps.get(i).clear();
                for (Map.Entry<String, Object> e : kept.get(i).entrySet()) {
                    maps.get(i).putReplace(e.getKey(), e.getValue());
                }
            }
            connecters.clear();
            for (ACTION a : keptConnecters) {
                connecters.add(a);
            }
            return p;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SOSDET: cannot set the game's registries aside" + GAME_VERSION, e);
        }
    }

    private static final GValueCat<?>[] CATEGORIES = { GVALUES.INDU, GVALUES.REGION, GVALUES.FACTION, GVALUES.ROYALTY };
    /** The promise a {@code Lockers} entry queues: an unlock, resolved into a lock when the values are set up. */
    private static final String UNLOCK_PROMISE = "init.value.Lockers$LPromise";

    /** A boostable's boosters ({@code Boostable.all}). */
    private static ArrayListGrower<Booster> boosters(Boostable b) throws IllegalAccessException {
        @SuppressWarnings("unchecked") // Boostable.all is an ArrayListGrower<Booster>
        ArrayListGrower<Booster> l = (ArrayListGrower<Booster>) BOOSTERS.get(b);
        return l;
    }

    /** Removes the boosters added after the first {@code keep}. */
    private static void dropFrom(ArrayListGrower<Booster> l, int keep) {
        java.util.ArrayList<Booster> added = new java.util.ArrayList<>();
        for (int i = keep; i < l.size(); i++) {
            added.add(l.get(i));
        }
        for (Booster b : added) {
            l.remove(b);
        }
    }

    /** A category's queued lock promises ({@code GValueCat.Locks.inits}). */
    private static LinkedList<ACTION> lockInits(GValueCat<?> c) throws IllegalAccessException {
        @SuppressWarnings("unchecked") // GValueCat.Locks.inits is a LinkedList<ACTION>
        LinkedList<ACTION> l = (LinkedList<ACTION>) LOCK_INITS.get(c.LOCK);
        return l;
    }

    /** Every GVALUES category's values and locks, by key. */
    private static java.util.ArrayList<KeyMap<Object>> registries() throws IllegalAccessException {
        java.util.ArrayList<KeyMap<Object>> l = new java.util.ArrayList<>();
        for (GValueCat<?> c : CATEGORIES) {
            @SuppressWarnings("unchecked") // only emptied and refilled with its own entries
            KeyMap<Object> values = (KeyMap<Object>) (KeyMap<?>) c.map();
            @SuppressWarnings("unchecked") // GValueCat.Locks.map is a KeyMap of lockables
            KeyMap<Object> locks = (KeyMap<Object>) LOCKS.get(c.LOCK);
            l.add(values);
            l.add(locks);
        }
        return l;
    }

    private static Field field(Class<?> owner, String name) {
        try {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("SOSDET: no field " + owner.getName() + "." + name + " in this game build"
                    + GAME_VERSION, e);
        }
    }
}
