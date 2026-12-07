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
 * panels' entries as each panel was last built (a game's load builds them again), this PC's click counter, the tools
 * the panels armed, and this PC's forced events' popups. The world state the entries make is the game's, saved with it
 * ({@code GameDebug}).
 */
public final class DebugPanels {

    private boolean devTools;
    private int clicks;
    /** By panel. */
    private final List<Map<String, DebugEntry>> entries = new ArrayList<>(DebugEntries.PANELS);
    /** The placement tools the panels armed, on this PC. */
    private final DebugArming arming = new DebugArming();
    /** The last notice shown and when (UI time, this PC): a refusal repeated every frame shows once. */
    private String lastNotice;
    private long lastNoticeNanos;
    /** A point tool's drag: the tile it last sent a placement for. */
    private int dragX = -1;
    private int dragY = -1;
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

    DebugArming arming() {
        return arming;
    }

    void eventInfo(int click, ACTION info) {
        eventInfos.put(click, info);
    }

    /** Every popup kept: a load, a resync or a view's switch builds the game the popups were made for anew. */
    void clearEventInfos() {
        eventInfos.clear();
    }

    /** True when {@code text} wasn't the last notice in the last two seconds: a held control shows it once. */
    boolean noticeDue(String text) {
        long now = System.nanoTime();
        boolean due = !text.equals(lastNotice) || now - lastNoticeNanos > 2_000_000_000L;
        lastNotice = text;
        lastNoticeNanos = now;
        return due;
    }

    /** A point tool reached {@code tx, ty}: true for a click, or a drag's first visit of the tile since its last one. */
    boolean dragTile(int tx, int ty, boolean drag) {
        boolean due = !drag || tx != dragX || ty != dragY;
        dragX = tx;
        dragY = ty;
        return due;
    }

    /** The popup of this PC's click, once; null if none. */
    ACTION takeEventInfo(int click) {
        return eventInfos.remove(click);
    }
}
