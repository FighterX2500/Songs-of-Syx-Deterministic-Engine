package sosdet.game.cmd;

import java.util.List;
import java.util.Map;

/**
 * The class of every vanilla entry of the game's three developer debug panels in a session with developer tools on
 * (plan 0024): how a click on it reaches the game. Plain Java, no game classes. An entry is named by its panel and its
 * key, the lowercased label the panel's map holds it under (vanilla's {@code put}: a second entry with an all-lowercase
 * label gets an {@code i} suffix; a mixed-case one replaces the first). The reasons for each class are in
 * docs/archive/0024-debug-panels.md.
 *
 * <ul>
 * <li>{@link #WORLD}: a command applied in the step's world part, on every PC, as the human who clicked.</li>
 * <li>{@link #CITY}: a command applied at the step's start on the PCs that run the clicker's city: its own PC and a
 * viewer's.</li>
 * <li>{@link #LOCAL}: runs at once, with no command: it changes only this PC's screen or log.</li>
 * <li>{@link #PLACER}: an entry that arms a placement tool; the click runs at once, the placement is the tool's.</li>
 * <li>{@link #OFF}: refused in a session, with a notice: the owner's exclusions, entries that can't be made
 * deterministic, and every key this table doesn't know (another mod's).</li>
 * </ul>
 */
public final class DebugEntries {

    /** The panels: the general one, the world map's and the city's. */
    public static final int GENERAL = 0;
    public static final int WORLD_PANEL = 1;
    public static final int CITY_PANEL = 2;
    public static final int PANELS = 3;

    public static final int OFF = 0;
    public static final int LOCAL = 1;
    public static final int WORLD = 2;
    public static final int CITY = 3;
    public static final int PLACER = 4;

    /** The follow-up controls inside a popup an entry opens (plan 0024 stage 4): entry key, then the control. */
    static final String EVENT_ENGINE = "event engine";
    static final String EXPIRE = "expire";
    static final String FORCE = "force";
    static final String WEATHER = "weather";
    static final String SET = "set";
    static final String LIGHT_TEST = "light test";

    private static final Map<String, Integer> GENERAL_KEYS = Map.ofEntries(
            // the screen, the log, sound
            Map.entry("show stats", LOCAL),
            Map.entry("hideui(cancel with esc)", LOCAL),
            Map.entry("garbage collect", LOCAL),
            Map.entry("profile", LOCAL),
            Map.entry("audion: music shuffle", LOCAL),
            Map.entry("audio: ambience", LOCAL),
            Map.entry("audio: streams", LOCAL),
            Map.entry("battle general debug", LOCAL),
            Map.entry("battle div centres", LOCAL),
            Map.entry("battle status debug", LOCAL),
            Map.entry("battle status map", LOCAL),
            Map.entry(EVENT_ENGINE, LOCAL),
            Map.entry("values", LOCAL),
            Map.entry("production & trade panel", LOCAL),
            Map.entry("send message", LOCAL),
            // the owner's exclusions (2026-12-07)
            Map.entry("crash", OFF),
            Map.entry("reload assets", OFF),
            Map.entry("battle threads pause", OFF),
            Map.entry("battle threads unpause", OFF),
            Map.entry("battle general pause", OFF),
            Map.entry("battle general unpause", OFF),
            Map.entry("video maker", OFF),
            Map.entry("steam achieve", OFF),
            Map.entry("steam achieve_all", OFF),
            Map.entry("steam achieve_clear", OFF),
            // opens a slider; its moves are a world command (every PC's time of day agrees)
            Map.entry("light test", LOCAL),
            // the world: NPCs, trade, diplomacy, raiders
            Map.entry("factions prime", WORLD),
            Map.entry("total war", WORLD),
            Map.entry("faction bonus max test", WORLD),
            Map.entry("trade reset", WORLD),
            Map.entry("trade debug", WORLD),
            Map.entry("trade all", WORLD),
            Map.entry("raider event", WORLD),
            Map.entry("raider spawn", WORLD),
            Map.entry("raider appear", WORLD),
            Map.entry("raider appear cap", WORLD),
            Map.entry("raider clear", WORLD),
            Map.entry("raider mess", WORLD),
            Map.entry("raiders reset", WORLD),
            Map.entry("raider next step", WORLD),
            Map.entry("raider region spawn", WORLD),
            // a booster on diplomacy points for the human who clicked, added on every PC (the world part reads it)
            Map.entry("diplomacy + 10000", WORLD),
            Map.entry("diplomacy + 10000i", WORLD),
            // the city: the treasury, level, technology, nobles and scripted events are the city's in a session
            Map.entry("add credits", CITY),
            Map.entry("add creditsi", CITY),
            Map.entry("add credits+", CITY),
            Map.entry("add credits+i", CITY),
            Map.entry("increase level", CITY),
            Map.entry("unlockrooms", WORLD),
            Map.entry("noble galore", WORLD),
            Map.entry("spawn next event", CITY),
            Map.entry("checkdivisionspotorder", CITY));

    private static final Map<String, Integer> WORLD_KEYS = Map.ofEntries(
            Map.entry("rebellion", WORLD),
            Map.entry("conscripts 1000", WORLD),
            Map.entry("mercs randomize", WORLD),
            Map.entry("init_regions", WORLD),
            Map.entry("path test", WORLD),
            Map.entry("toggle fow", LOCAL),
            Map.entry("path overlay", LOCAL),
            Map.entry("region visuals", LOCAL),
            Map.entry("rd check pop", LOCAL),
            // rebuilds the world's path graph; the engine then puts the carved city-states' links back
            Map.entry("generate paths", WORLD),
            // the owner's exclusions: the six world battle tests (placers)
            Map.entry("battle create", OFF),
            Map.entry("battle assist", OFF),
            Map.entry("battle laststand", OFF),
            Map.entry("battle sally", OFF),
            Map.entry("battle siege", OFF),
            Map.entry("battle conquer", OFF));

    private static final Map<String, Integer> CITY_KEYS = Map.ofEntries(
            Map.entry("event: emmigration2", CITY),
            Map.entry("event: emmigration", CITY),
            Map.entry("event: race war", CITY),
            Map.entry("event: riot", CITY),
            Map.entry("event: strike", CITY),
            Map.entry("event disease", CITY),
            Map.entry("event: temp", CITY),
            Map.entry("event serial killer", CITY),
            Map.entry("slave uprising", CITY),
            Map.entry("tourist_review", CITY),
            Map.entry("tourist_spawn", CITY),
            Map.entry("invade small", CITY),
            Map.entry("invade medium", CITY),
            Map.entry("invade huge", CITY),
            Map.entry("invasion finish", CITY),
            Map.entry("crimes_test_toggle", CITY),
            Map.entry("spawn immigrants", CITY),
            Map.entry("blocked_job perform", CITY),
            Map.entry("maintenance ana", CITY),
            Map.entry("comp debug", CITY),
            Map.entry("find safety", CITY),
            Map.entry("unreserve everything", CITY),
            // developer only (SFINDERS makes it only with the launcher's Developer setting): 1,000 path searches with
            // random ends, each reservation undone, and timing logs; run here, outside the step, it changes no state
            Map.entry("path per test", LOCAL),
            Map.entry("cure insanity", CITY),
            Map.entry("disease: epidemic", CITY),
            Map.entry("disease: cure all", CITY),
            Map.entry("happiness++", CITY),
            // the slaves' standing registers it again: the city panel's put doubles a repeated key, then adds an i
            Map.entry("happiness++happiness++i", CITY),
            Map.entry("growth test", CITY),
            Map.entry("generate road", CITY),
            Map.entry("weather drought", CITY),
            Map.entry("yearly finansials", LOCAL),
            Map.entry("prort", LOCAL),
            Map.entry("availability", LOCAL),
            Map.entry("2100 paths/s", LOCAL),
            Map.entry("path comps show", LOCAL),
            Map.entry("show patrols", LOCAL),
            Map.entry("terrain test", LOCAL),
            Map.entry("ground: set color", LOCAL),
            Map.entry(WEATHER, LOCAL),
            Map.entry("portraits", LOCAL),
            Map.entry("show roomjobs", LOCAL),
            // arms a two-click tool that only finds and draws a path between its two tiles
            Map.entry("path comp", LOCAL),
            // developer only: arms tools that compare and draw paths
            Map.entry("path compare astar", LOCAL),
            // the owner's exclusions
            Map.entry("regenerate settlement", OFF),
            Map.entry("place division", OFF),
            Map.entry("place division enemy", OFF));

    /** Families of keys made from game data: a label prefix, then a data key (a race's king file, a religion). */
    private static final List<Family> FAMILIES = List.of(
            new Family(GENERAL, "king message test: ", WORLD),
            new Family(CITY_PANEL, "convert to: ", CITY));

    private record Family(int panel, String prefix, int cls) {
    }

    private DebugEntries() {
    }

    /**
     * The class of the entry under {@code key} in {@code panel}; {@code placer} when the entry arms a placement tool,
     * which is a {@link #PLACER} unless the table turns it off. A key the table doesn't know is {@link #OFF}.
     */
    public static int classOf(int panel, String key, boolean placer) {
        Integer c = keys(panel).get(key);
        if (c != null) {
            return c;
        }
        if (placer) {
            return PLACER;
        }
        for (Family f : FAMILIES) {
            if (f.panel == panel && key.startsWith(f.prefix) && key.length() > f.prefix.length()) {
                return f.cls;
            }
        }
        return OFF;
    }

    /** True when the table knows the key (by itself or by its family), or it is a placer: the rig's check. */
    public static boolean known(int panel, String key, boolean placer) {
        return placer || keys(panel).containsKey(key) || classOf(panel, key, false) != OFF;
    }

    /** The class of a follow-up control: {@code control} inside the popup the entry {@code key} opens; OFF if unknown. */
    public static int followUpClass(int panel, String key, String control) {
        if (panel == GENERAL && EVENT_ENGINE.equals(key) && (EXPIRE.equals(control) || FORCE.equals(control))) {
            return CITY; // scripted events are the city's (EVENT_HANDLER)
        }
        if (panel == CITY_PANEL && WEATHER.equals(key) && SET.equals(control)) {
            return CITY;
        }
        if (panel == GENERAL && LIGHT_TEST.equals(key) && SET.equals(control)) {
            return WORLD; // the time of day every city's AI reads: every PC's alike
        }
        return OFF;
    }

    /**
     * The class of a placement with the tool a placer entry armed: a world map placer's a world command, a city placer's
     * a city command; off when the entry is.
     */
    public static int placeClass(int panel, String key) {
        if (classOf(panel, key, true) != PLACER) {
            return OFF;
        }
        return panel == WORLD_PANEL ? WORLD : panel == CITY_PANEL ? CITY : OFF;
    }

    /** The class's name, for notices and the rig. */
    public static String className(int cls) {
        switch (cls) {
        case OFF:
            return "off";
        case LOCAL:
            return "local";
        case WORLD:
            return "world";
        case CITY:
            return "city";
        case PLACER:
            return "placer";
        default:
            throw new IllegalArgumentException("SOSDET: no debug entry class " + cls);
        }
    }

    /** The panel's name, for notices and the rig. */
    public static String panelName(int panel) {
        switch (panel) {
        case GENERAL:
            return "general";
        case WORLD_PANEL:
            return "world";
        case CITY_PANEL:
            return "city";
        default:
            throw new IllegalArgumentException("SOSDET: no debug panel " + panel);
        }
    }

    /** Every key the table lists by name for {@code panel}: the tests check the table's invariants on them. */
    static Map<String, Integer> listed(int panel) {
        return keys(panel);
    }

    private static Map<String, Integer> keys(int panel) {
        switch (panel) {
        case GENERAL:
            return GENERAL_KEYS;
        case WORLD_PANEL:
            return WORLD_KEYS;
        case CITY_PANEL:
            return CITY_KEYS;
        default:
            throw new IllegalArgumentException("SOSDET: no debug panel " + panel);
        }
    }
}
