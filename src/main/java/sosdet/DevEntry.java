package sosdet;

/**
 * One entry of the game's developer debug panels as a session sees it (plan 0024), for a mod's test tooling: which
 * panel, its key, what kind of button it is and how a click on it reaches the game. {@link Engine#devEntries} lists
 * them; {@link Engine#devPress} presses one.
 *
 * @param panel {@link #GENERAL}, {@link #WORLD_PANEL} or {@link #CITY_PANEL}
 * @param key   the entry's key: its label in lower case, as the panel's map holds it
 * @param kind  {@link #ACTION}, {@link #TOGGLE} or {@link #PLACER}
 * @param cls   {@link #OFF}, {@link #LOCAL}, {@link #WORLD}, {@link #CITY} or {@link #ARMS_TOOL}
 */
public record DevEntry(int panel, String key, int kind, int cls) {

    /** The general panel (the top bar's cog). */
    public static final int GENERAL = 0;
    /** The world map's panel. */
    public static final int WORLD_PANEL = 1;
    /** The city's panel. */
    public static final int CITY_PANEL = 2;

    /** A button that runs an action. */
    public static final int ACTION = 0;
    /** A checkbox that sets a value. */
    public static final int TOGGLE = 1;
    /** A button that arms a placement tool. */
    public static final int PLACER = 2;

    /** Refused in a session, with a notice on this PC. */
    public static final int OFF = 0;
    /** Runs at once on this PC only: it changes the screen or the log. */
    public static final int LOCAL = 1;
    /** A command applied in the world part on every PC, as the human who pressed it. */
    public static final int WORLD = 2;
    /** A command applied in the presser's own city, on its PC and on a viewer's. */
    public static final int CITY = 3;
    /** Arms a placement tool at once; the placement is the tool's. */
    public static final int ARMS_TOOL = 4;

    /** {@link Engine#devPress}: the press became a command, applied at a later step. */
    public static final int SENT = 0;
    /** {@link Engine#devPress}: the entry ran at once on this PC (local, or a tool armed). */
    public static final int RAN = 1;
    /** {@link Engine#devPress}: refused, with a notice on this PC (off, developer tools off, watching, not now). */
    public static final int REFUSED = 2;
    /** {@link Engine#devPress}: no such entry in the panel as last built. */
    public static final int UNKNOWN = 3;
}
