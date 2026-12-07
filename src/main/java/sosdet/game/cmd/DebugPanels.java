package sosdet.game.cmd;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import snake2d.util.misc.ACTION;

/**
 * A session's developer debug panels (plan 0024): whether developer tools are on (the mod's test switch), the three
 * panels' entries as each panel was last built (a game's load builds them again), this PC's click counter, and the
 * world state the debug entries made that no save holds (their boosters, the light's time of day), which every PC
 * keeps alike and puts back after a load.
 */
public final class DebugPanels {

    private boolean devTools;
    private int clicks;
    /** By panel. */
    private final List<Map<String, DebugEntry>> entries = new ArrayList<>(DebugEntries.PANELS);
    /** The boosters the debug entries added in this session, in order, on every PC alike. */
    private final List<DebugBoosts.Added> boosts = new ArrayList<>();
    /** The light test's time of day, 0 to 300; -1 for the game's own. Every PC alike. */
    private int light = -1;
    /** The placement tools the panels armed, on this PC. */
    private final DebugArming arming = new DebugArming();
    /** This PC's forced events' popups, by click, shown when the command applies here (UI only). */
    private final Map<Integer, ACTION> eventInfos = new HashMap<>();

    public DebugPanels() {
        for (int p = 0; p < DebugEntries.PANELS; p++) {
            entries.add(Collections.emptyMap());
        }
    }

    public boolean devTools() {
        return devTools;
    }

    public void devTools(boolean on) {
        devTools = on;
    }

    /** The panel was built with these entries, in key order. */
    void keep(int panel, TreeMap<String, DebugEntry> built) {
        entries.set(panel, Collections.unmodifiableMap(built));
    }

    /** The panel's entries in key order; empty before the panel was built. */
    Map<String, DebugEntry> entries(int panel) {
        return entries.get(panel);
    }

    /** The next click's number on this PC. */
    int nextClick() {
        return ++clicks;
    }

    void boostAdded(DebugBoosts.Added b) {
        boosts.add(b);
    }

    List<DebugBoosts.Added> boosts() {
        return boosts;
    }

    void light(int value) {
        light = value;
    }

    int light() {
        return light;
    }

    DebugArming arming() {
        return arming;
    }

    void eventInfo(int click, ACTION info) {
        eventInfos.put(click, info);
    }

    /** The popup of this PC's click, once; null if none. */
    ACTION takeEventInfo(int click) {
        return eventInfos.remove(click);
    }
}
