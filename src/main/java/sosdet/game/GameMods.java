package sosdet.game;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import game.save.Savable;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import sosdet.ext.ModRegistry;
import sosdet.ext.Mods;
import sosdet.ext.SectionFrame;

/**
 * Other mods' state in one game (engine ADR 0006): a save section for each mod section, which the world save carries
 * too. Made with the game ({@link GameHumans}); making the first game closes the mods' registry. With no mod
 * registered it adds no section, so a save is as before.
 */
public final class GameMods {

    private final ModRegistry registry = Mods.registry();
    private final List<Savable> world = new ArrayList<>();
    private final List<Savable> city = new ArrayList<>();

    GameMods() {
        registry.close();
        registry.resetSections(); // a new game, or a load about to read them: a save without one keeps this
        for (int k = 0; k < registry.sections(); k++) {
            world.add(new Section(registry, k));
        }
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
    }

    /** Other mods' values for this city's report: each report-values block from its source (engine ADR 0006). */
    void fillReport(double[] mods) {
        registry.fillReport(mods, null);
    }

    /** The mods' world state into the world hash, in key order; with none, {@code h}. No allocation. */
    static long hash(long h) {
        ModRegistry r = Mods.registry();
        if (r.sections() == 0) {
            return h;
        }
        return r.hashSections(h);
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
