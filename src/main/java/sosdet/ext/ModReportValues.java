package sosdet.ext;

import sosdet.Hooks;

/**
 * City values a mod's world code reads per human ({@link Mods#reportValues}), such as a city's technology or its
 * government points. In a session the world part never reads a live city: each city's PC writes the values into its
 * city report ({@link Source}), and the world part reads the human's last report that applies, the same on every PC.
 *
 * <pre>
 * static final ModReportValues SCIENCE = Mods.reportValues("mymod.science", 1,
 *         v -&gt; v[0] = MyCity.science()); // this PC's live city
 *
 * // world code, with any human current:
 * double science = SCIENCE.get(FACTIONS.player().index(), 0);
 * </pre>
 */
public final class ModReportValues {

    /** Writes this PC's city's values. */
    public interface Source {
        /**
         * Fills {@code values} (zeroed, one per value) from this PC's live city: in a session in the city part, when
         * the city takes a report (every 30 steps). Read only the city's own state, never this PC's settings or UI.
         * Whole numbers below 2^52 travel in a few bytes; any other double in 9.
         */
        void fill(double[] values);
    }

    private final String key;
    private final int size;
    /** The mod's newest object: a script constructed again replaces it. */
    private Source source;
    /** Where the values sit among the report's mod values; set when the registry closes. */
    int offset = -1;
    /** The live values, outside a session's world part. */
    private final double[] live;

    ModReportValues(String key, int size, Source source) {
        if (size < 1 || size > ModRegistry.MAX_SIZE) {
            throw new IllegalArgumentException("SOSDET: report values " + key + " of size " + size + " (1 to "
                    + ModRegistry.MAX_SIZE + ")");
        }
        if (source == null) {
            throw new IllegalArgumentException("SOSDET: report values " + key + " have no source");
        }
        this.key = key;
        this.size = size;
        this.source = source;
        this.live = new double[size];
    }

    public String key() {
        return key;
    }

    public int size() {
        return size;
    }

    /**
     * Value {@code i} of the human in {@code slot}. In a session's world part: from that human's city report that
     * applies now, the same on every PC (0 in a report from before the mod). Anywhere else (single player, the city
     * part, the UI): this PC's live city, through the {@link Source} (every value is filled again on each call), and
     * {@code slot} is not read.
     */
    public double get(int slot, int i) {
        if (i < 0 || i >= size) {
            throw new IllegalArgumentException("SOSDET: report values " + key + " have no value " + i);
        }
        if (Hooks.reportRead()) {
            return Hooks.modReport(slot, offset + i);
        }
        java.util.Arrays.fill(live, 0);
        source().fill(live);
        return live[i];
    }

    /** {@link #get} as an int. */
    public int getI(int slot, int i) {
        return (int) get(slot, i);
    }

    /** A script constructed again registered the same key and shape: its object replaces the old one. */
    void replace(Source source) {
        if (source == null) {
            throw new IllegalArgumentException("SOSDET: " + this + " has no source");
        }
        this.source = source;
    }

    Source source() {
        return source;
    }

    @Override
    public String toString() {
        return "mod report values " + key + " (" + size + ")";
    }
}
