package sosdet.game.cmd;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A session's developer debug panels (plan 0024): whether developer tools are on (the mod's test switch), the three
 * panels' entries as each panel was last built (a game's load builds them again), and this PC's click counter.
 */
public final class DebugPanels {

    private boolean devTools;
    private int clicks;
    /**
     * The {@code diplomacy + 10000} boosters added in this session, by human slot: world state no save holds, the same
     * on every PC, put back after a load ({@link Debug#afterLoad}).
     */
    private final int[] diplomacyBoosts = new int[256]; // by faction slot: more than FACTIONS.MAX()
    /** By panel. */
    private final List<Map<String, DebugEntry>> entries = new ArrayList<>(DebugEntries.PANELS);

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

    /** A {@code diplomacy + 10000} booster was added for the human in {@code slot}. */
    void diplomacyBoost(int slot) {
        diplomacyBoosts[slot]++;
    }

    /** How many {@code diplomacy + 10000} boosters the human in {@code slot} has in this session. */
    int diplomacyBoosts(int slot) {
        return diplomacyBoosts[slot];
    }

    /** The next click's number on this PC. */
    int nextClick() {
        return ++clicks;
    }
}
