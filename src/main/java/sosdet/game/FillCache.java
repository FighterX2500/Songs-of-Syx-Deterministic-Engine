package sosdet.game;

import settlement.path.components.SComponent;

/**
 * The components within a distance of a start, remembered (SyxSpeed plan, stage 2; patch 37). Ported from SyxSpeed's
 * {@code SyxFillCache} (halby, 2026-11-25 build), without its statistics.
 *
 * <p>{@code SCompFinder.fill} with no finder (the random-walk picks of {@code SFinderRND} and others) lists every
 * level-0 component within the distance, in the order its search reaches them. That depends only on the start, the
 * distance and the graph, so with the graph's version (patch 38) unchanged the list is the same, and this cache gives
 * it back. Exact; one per {@code SCompFinder}; allocates only while its table and lists grow.
 */
public final class FillCache {

    private static final int SLOTS = 1024;

    private static final class Entry {
        SComponent start;
        int maxD;
        int ver;
        SComponent[] comps = new SComponent[32];
        int n;
    }

    private final Entry[] table = new Entry[SLOTS];
    private Entry found;

    private static int slot(SComponent s, int maxD) {
        int h = s.index() * -1640531535 + maxD * -2048144789;
        h ^= h >>> 15;
        return h & (SLOTS - 1);
    }

    /** True when the list for this start, distance and graph version is cached; then {@link #size}, {@link #get}. */
    public boolean lookup(SComponent start, int maxD, int version) {
        Entry e = table[slot(start, maxD)];
        found = e != null && e.start == start && e.maxD == maxD && e.ver == version ? e : null;
        return found != null;
    }

    public int size() {
        return found.n;
    }

    public SComponent get(int i) {
        return found.comps[i];
    }

    /** Starts storing the list for this key; then {@link #add} each component in order. */
    public void store(SComponent start, int maxD, int version) {
        int s = slot(start, maxD);
        Entry e = table[s];
        if (e == null)
            table[s] = e = new Entry();
        for (int i = 0; i < e.n; i++)
            e.comps[i] = null;
        e.start = start;
        e.maxD = maxD;
        e.ver = version;
        e.n = 0;
        found = e;
    }

    public void add(SComponent c) {
        Entry e = found;
        if (e.n == e.comps.length)
            e.comps = java.util.Arrays.copyOf(e.comps, e.n * 2);
        e.comps[e.n++] = c;
    }

    /** With the verify switch: whether the stored list for the key equals {@code n} components of {@code got}. */
    public boolean same(SComponent start, int maxD, int version, snake2d.util.sets.LIST<SComponent> got) {
        if (!lookup(start, maxD, version) || found.n != got.size())
            return false;
        for (int i = 0; i < found.n; i++)
            if (found.comps[i] != got.get(i))
                return false;
        return true;
    }
}
