package sosdet.game;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import game.faction.FACTIONS;
import game.save.Savable;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import sosdet.ext.CrossingBook;
import sosdet.ext.ModCrossing;
import sosdet.ext.ModRegistry;
import sosdet.ext.Mods;
import sosdet.ext.SectionFrame;
import sosdet.report.CityReport;

/**
 * Other mods' state in one game (engine ADR 0006): a save section for each mod section, which the world save carries
 * too; with any crossing, the totals this game's city sent (a city section) and the totals the world applied for each
 * human (a world section, hashed). Made with the game ({@link GameHumans}); making the first game closes the mods'
 * registry. With no mod registered it adds no section, so a save is as before.
 */
public final class GameMods {

    private final ModRegistry registry = Mods.registry();
    private final List<Savable> world = new ArrayList<>();
    private final List<Savable> city = new ArrayList<>();
    /** The crossing totals this game's city sent (one row); null with no crossing. */
    private final CrossingBook sent;
    /** The crossing totals the world applied, one row per faction slot; null with no crossing. */
    private final CrossingBook applied;
    /** A report's mod values, read into this as each report applies, so the world part allocates nothing. */
    private final double[] reportMods;

    GameMods() {
        registry.close();
        reportMods = new double[registry.reportSize()];
        registry.resetSections(); // a new game, or a load about to read them: a save without one keeps this
        for (int k = 0; k < registry.sections(); k++) {
            world.add(new Section(registry, k));
        }
        if (registry.crossings().length == 0) {
            sent = null;
            applied = null;
            return;
        }
        sent = new CrossingBook(registry, 1);
        applied = new CrossingBook(registry, FACTIONS.MAX());
        world.add(new Book(ModRegistry.APPLIED_KEY, applied));
        city.add(new Book(ModRegistry.SENT_KEY, sent));
    }

    /** The sections the world save carries, in key order. */
    List<Savable> worldSections() {
        return world;
    }

    /** The sections only the city's save holds. */
    List<Savable> citySections() {
        return city;
    }

    /** A world-only load is about to replace the world: what it lacks starts empty, as in a whole load. */
    void beforeWorldLoad() {
        registry.resetSections();
        if (applied != null) {
            applied.clear();
        }
    }

    /** Other mods' values for this city's report: each report-values block from its source (engine ADR 0006). */
    void fillReport(double[] mods) {
        registry.fillReport(mods, sent);
    }

    /**
     * In the world part, as the report of the human in its faction slot applies (that human current): each crossing
     * total in it that passed what the world applied goes to its applier, once (engine ADR 0006).
     */
    void applyReport(CityReport r) {
        if (applied != null) {
            r.modsInto(reportMods);
            registry.applyReport(r.faction, reportMods, applied);
        }
    }

    /**
     * A new own city is made from the loaded save (setup, hot-join: {@link GameOwnCity#make}): the save's city sent its
     * crossings, this one nothing yet, and the world's totals for its human start at none; keeping the save's would
     * apply the host's deliveries again for the new human.
     */
    void newCity() {
        if (sent != null) {
            sent.clear();
        }
    }

    /**
     * This game's city sends {@code amount} of counter {@code i}: with a session it waits for the city's next report;
     * without one the world applies it at once, for the human {@code slot}, and both totals move together, so a later
     * session's report of them changes nothing.
     */
    public void cross(ModCrossing c, int i, long amount, boolean now, int slot) {
        registry.send(c, i, amount, sent, now ? applied : null, slot);
    }

    /** The mods' world state into the world hash, in key order; with none, {@code h}. No allocation. */
    static long hash(long h) {
        ModRegistry r = Mods.registry();
        if (r.sections() == 0 && r.reportSize() == 0) {
            return h;
        }
        CrossingBook a = GameHumans.get().mods().applied;
        return r.hashSections(a == null ? h : a.hash(h));
    }

    /** A book of crossing totals, saved as its bytes and an end marker. */
    private static final class Book extends Savable {

        private static final int END = 0x53444d42; // "SDMB"
        private final CrossingBook book;

        Book(String key, CrossingBook book) {
            super(key);
            this.book = book;
        }

        @Override
        protected void save(FilePutter file) {
            byte[] v = book.toBytes();
            file.i(v.length);
            file.bs(v);
            file.i(END);
        }

        @Override
        protected void load(FileGetter file) throws IOException {
            int n = file.i();
            if (n < 0 || n > 4 * file.remainingInts()) {
                throw new IOException("SOSDET: " + key + " of " + n + " bytes");
            }
            byte[] v = new byte[n];
            file.bs(v);
            if (file.i() != END) {
                throw new IOException("SOSDET: " + key + " without its end marker");
            }
            book.fromBytes(v);
        }

        @Override
        protected void loadFail() {
            throw new IllegalStateException("SOSDET: " + key + " could not be loaded: other mods' crossings would be lost"
                    + " or counted twice");
        }
    }

    /** A mod's section, by its place in key order: the mod's newest object at each save and load. */
    private static final class Section extends Savable {

        private final ModRegistry registry;
        private final int k;

        Section(ModRegistry registry, int k) {
            super(registry.sectionKey(k));
            this.registry = registry;
            this.k = k;
        }

        @Override
        protected void save(FilePutter file) {
            SectionFrame.save(key, registry.section(k), file);
        }

        @Override
        protected void load(FileGetter file) throws IOException {
            SectionFrame.load(key, registry.section(k), file);
        }

        @Override
        protected void loadFail() {
            throw new IllegalStateException("SOSDET: mod section " + key + " could not be loaded: the game would run with"
                    + " part of a mod's world state");
        }
    }
}
