package sosdet.ext;

import sosdet.Hooks;

/**
 * Amounts a city sends to the world, each applied exactly once on every PC ({@link Mods#crossing}): goods a city
 * building delivers into world state, for example. The city adds to counters that only count up; each city report
 * carries the totals, and when it applies, the world part hands the applier what the total grew by since the last one
 * it applied. A total the world has applied is world state (saved with the world and hashed), and the city's totals are
 * the city's (saved with the city), so nothing is lost or counted twice through saves, world resyncs and views, and a
 * report seen twice changes nothing.
 *
 * <pre>
 * static final ModCrossing SUPPLIES = Mods.crossing("mymod.supplies", MyMod.MAX_GOODS,
 *         (slot, i, amount) -&gt; MyWorld.deficits(slot).add(i, amount));
 *
 * // city code, when a crate is delivered:
 * SUPPLIES.add(resource.index(), amount);
 * </pre>
 */
public final class ModCrossing {

    /** Applies what a city sent. */
    public interface Applier {
        /**
         * {@code amount} more of counter {@code i} from the city of the human in {@code slot}: in a session in the world
         * part, on every PC, at the step its report applies, with that human current; in single player at once, inside
         * {@link ModCrossing#add}. Follow the determinism rules (docs/modding.md).
         */
        void apply(int slot, int i, long amount);
    }

    private final String key;
    private final int size;
    /** The mod's newest object: a script constructed again replaces it. */
    private Applier applier;
    /** Where the totals sit among the report's mod values; set when the registry closes. */
    int offset = -1;
    /** Its place in key order among the crossings; set when the registry closes. */
    int place = -1;

    ModCrossing(String key, int size, Applier applier) {
        if (size < 1 || size > ModRegistry.MAX_SIZE) {
            throw new IllegalArgumentException("SOSDET: crossing " + key + " of size " + size + " (1 to "
                    + ModRegistry.MAX_SIZE + ")");
        }
        if (applier == null) {
            throw new IllegalArgumentException("SOSDET: crossing " + key + " has no applier");
        }
        this.key = key;
        this.size = size;
        this.applier = applier;
    }

    public String key() {
        return key;
    }

    public int size() {
        return size;
    }

    /**
     * This PC's city sends {@code amount} (0 or more) of counter {@code i} to the world. In a session: inside the step,
     * outside the world part (the city part, or a city command); the world applies it when the city's next report does.
     * In single player the applier runs at once. Throws in a session's world part (world code changes the world
     * directly) and between steps (a player's action is a command).
     */
    public void add(int i, long amount) {
        if (i < 0 || i >= size) {
            throw new IllegalArgumentException("SOSDET: crossing " + key + " has no counter " + i);
        }
        if (amount < 0) {
            throw new IllegalArgumentException("SOSDET: crossing " + key + " counts up only, not by " + amount);
        }
        if (amount == 0) {
            return;
        }
        Hooks.modCrossing(this, i, amount);
    }

    /** A script constructed again registered the same key and shape: its object replaces the old one. */
    void replace(Applier applier) {
        if (applier == null) {
            throw new IllegalArgumentException("SOSDET: " + this + " has no applier");
        }
        this.applier = applier;
    }

    Applier applier() {
        return applier;
    }

    @Override
    public String toString() {
        return "mod crossing " + key + " (" + size + ")";
    }
}
