package sosdet.ext;

import java.io.IOException;

import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;

/**
 * A mod's world state in the game's saves ({@link Mods#section}): written in every game save, loaded with the game and
 * with every world-only load, and hashed into the world state hash, so a split in it shows as a desync. The engine
 * keeps the section under the mod's key and frames it (its own format number before, an end marker after); the mod
 * writes its own format version first and reads back exactly what it wrote.
 *
 * <p>The object is the mod's own, and lives as long as the game process: every new game and every load calls
 * {@link #reset} first, then {@link #load} when the save holds the section. A save without it (any save from before
 * the mod, or a new game) leaves the mod with what {@code reset} made: that is the mod's migration.
 *
 * <p>Only world state belongs here: what every PC holds alike. A city's own state stays in the city (the game's own
 * save of the mod's script, for example).
 */
public interface ModSection {

    /** Writes the mod's state, its format version first. Game thread, between steps. */
    void save(FilePutter file);

    /**
     * Reads back what {@link #save} wrote, every version still in circulation; throws on anything else. Game thread,
     * between steps; a world-only load replaces the world part of a running game this way.
     */
    void load(FileGetter file) throws IOException;

    /** The game starts with no data for this section: empty state. Before any load, and for a new game. */
    void reset();

    /**
     * Mixes the state into {@code h} with {@link Mods#mix} and returns it: every value that must be the same on every PC,
     * in a fixed order (never a {@code HashMap}'s). It runs inside the step every 30 steps: no allocation.
     */
    long hash(long h);
}
