package sosdet.report;

/** Where a city report's values come from: the game adapter reads the live city. */
public interface CitySource {

    ReportLayout layout();

    /** The faction whose city it is. */
    int faction();

    /** The game's human slots, in slot order (ADR 0004): the factions with a city report. */
    int[] humans();

    /** True for a human slot whose human was removed (SOS-66): it sends no report and nothing runs for it. */
    default boolean eliminated(int slot) {
        return false;
    }

    default boolean retired(int slot) {
        return false;
    }

    /** True for a human slot whose human is frozen (SOS-193): its player left and may rejoin. */
    default boolean frozen(int slot) {
        return false;
    }

    /** A transaction for a frozen human's city: it waits, in the world save, for the human's return (SOS-193). */
    default void holdFrozen(sosdet.txn.Txn t) {
    }

    /** A frozen human's last report and the world's open changes to it, as the world save holds them; null for none. */
    default byte[][] frozenReport(int slot) {
        return null;
    }

    /**
     * A human's last report and the world's open changes to it, as the world save holds them for a human playing when
     * it was made (a freeze at the start); null for none.
     */
    default byte[][] lastReport(int slot) {
        return null;
    }

    /**
     * What the city of the human in {@code slot} had sent and no world had applied in the loaded save, as the session wrote
     * it; null for none.
     */
    default byte[] inFlight(int slot) {
        return null;
    }

    /** The human in {@code slot} is retired, or eliminated, again in a game loaded from before that. */
    default void retiredAgain(int slot, boolean eliminated) {
    }

    /** Writes every field's values, in the layout's slots. */
    void fill(double[] values);

    /** Writes other mods' values ({@link ReportLayout#modSize}, engine ADR 0006); none by default. */
    default void fillMods(double[] mods) {
    }

    /** The index in a field of a game object's value, such as a boost value's; -1 when the report has none for it. */
    int indexOf(Field f, Object key);
}
