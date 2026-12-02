package sosdet.game;

import settlement.path.components.SComponent;
import settlement.path.components.SComponentChecker;
import settlement.path.components.SComponentEdge;
import settlement.path.components.finder.SCompFinder.SCompPatherFinder;
import settlement.path.finders.SFinderFindable;

/**
 * The upper levels of a nearest search, remembered (SyxSpeed plan, stage 2; patch 37). Ported from SyxSpeed's
 * {@code SyxNearestCache} (halby, 2026-11-25 build), without its time-to-live and statistics.
 *
 * <p>{@code SCompFinder.find} searches from the top level of the component graph down to level 1, marking at each
 * level the components the next one may cross, and then searches level 0. For a plain {@link SFinderFindable} the
 * upper levels depend only on: the start's level-1 component, the finder, the distance, the graph (its version,
 * patch 38, bumped by every graph update) and which upper-level components hold the finder's findables (its flip
 * count, patch 38: a level-1-or-higher component's count going between 0 and 1). With all of those equal, the upper
 * levels give the same level-1 marks and the same last component found, so this cache gives them back instead: the
 * marks set again in order, and the finder's last {@code isInComponent} that answered yes asked again, so its
 * remembered distance is the one the search would have left. A search whose upper levels found nothing is remembered
 * too (a negative entry).
 *
 * <p>Exact, so a cache emptied by a load answers as a full one does: every PC gives the same answers whatever it
 * cached before. One per {@code SCompFinder}, so one per thread that searches. Allocates only while its table and
 * mark arrays grow.
 */
public final class NearestCache {

    /** Only finders whose answers come from the findable data alone, as halby's {@code CACHEABLE}. */
    private static final ClassValue<Boolean> CACHEABLE = new ClassValue<Boolean>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            if (!SFinderFindable.class.isAssignableFrom(c))
                return Boolean.FALSE;
            try {
                return c.getMethod("isInComponent", SComponent.class, double.class).getDeclaringClass() == SFinderFindable.class
                        && c.getMethod("canCross", SComponent.class).getDeclaringClass() == SCompPatherFinder.class;
            } catch (NoSuchMethodException e) {
                throw new IllegalStateException("SOSDET: SFinderFindable has no isInComponent/canCross (game V71 expected)", e);
            }
        }
    };

    private static final int SLOTS = 1024;

    private static final class Entry {
        SComponent start;
        SCompPatherFinder finder;
        int maxD;
        int ver;
        int flips;
        SComponent last;
        double lastDist;
        SComponent[] marks = new SComponent[32];
        int n;
        boolean neg;
    }

    private final Entry[] table = new Entry[SLOTS];
    private SComponent kStart;
    private SCompPatherFinder kFinder;
    private int kMaxD;
    private int kVer;
    private int kFlips;
    private Entry found;
    private Entry verifying;
    /** True while the upper levels run: every yes from the finder is noted. */
    private boolean upper;
    private SComponent upLast;
    private double upLastDist;
    private boolean recording;
    private SComponentChecker recChecker;
    private SComponent[] rec = new SComponent[64];
    private int recN;
    private SComponent recLast;
    private double recLastDist;
    private boolean recHasLast;

    private static int slot(SComponent start, SCompPatherFinder f, int maxD) {
        int h = start.index() * -1640531535 + ((SFinderFindable) f).index * -2048144789 + maxD * -1028477387;
        h ^= h >>> 15;
        return h & (SLOTS - 1);
    }

    /** True for finders whose answers come from the findable data alone (the only ones cached). */
    public static boolean cacheable(SCompPatherFinder f) {
        return CACHEABLE.get(f.getClass());
    }

    /**
     * Sets the search's key, for a {@link #cacheable} finder: the start's level-1 component, the distance, the graph's
     * version and the finder's flip count (patch 38, read by the patched finder). False when the start has no index.
     */
    public boolean key(SComponent start1, SCompPatherFinder f, int maxD, int version, int flips) {
        verifying = null;
        found = null;
        recording = false;
        recChecker = null;
        upper = false;
        upLast = null;
        if (start1 == null || start1.index() < 0)
            return false;
        kStart = start1;
        kFinder = f;
        kMaxD = maxD;
        kVer = version;
        kFlips = flips;
        return true;
    }

    /** 0: nothing cached for the key; 1: the upper levels found the way; 2: they found nothing. */
    public int lookup() {
        Entry e = table[slot(kStart, kFinder, kMaxD)];
        if (e == null || e.start != kStart || e.finder != kFinder || e.maxD != kMaxD || e.ver != kVer || e.flips != kFlips)
            return 0;
        found = e;
        return e.neg ? 2 : 1;
    }

    /** Gives back the looked-up entry: the level-1 marks (a found way) and the finder's last yes. */
    public void replay(SCompPatherFinder f, SComponentChecker c1) {
        Entry e = found;
        if (!e.neg) {
            c1.init();
            SComponent[] m = e.marks;
            for (int i = 0; i < e.n; i++)
                c1.isSetAndSet(m[i]);
        }
        if (e.last != null)
            f.isInComponent(e.last, e.lastDist);
    }

    /** The upper levels run; with {@code verify}, their result is compared with the entry looked up (if any). */
    public void startUpper(boolean verify) {
        verifying = verify ? found : null;
        upper = true;
        upLast = null;
    }

    public boolean upper() {
        return upper;
    }

    /** A yes from the finder during the upper levels. */
    public void hit(SComponent c, double dist) {
        upLast = c;
        upLastDist = dist;
        if (recording) {
            recLast = c;
            recLastDist = dist;
            recHasLast = true;
        }
    }

    /** The level-1 search starts: its marks on {@code c1} are recorded from here. */
    public void beginRecord(SComponentChecker c1) {
        recording = true;
        recChecker = c1;
        recN = 0;
        recHasLast = false;
        recLast = null;
    }

    /**
     * A dense search gave up part-way (-2) and vanilla's runs from fresh marks: what the dense try noted is dropped, so
     * the entry holds vanilla's marks once.
     */
    public void restartRecord() {
        if (!recording) {
            return;
        }
        recN = 0;
        recHasLast = false;
        recLast = null;
    }

    /** True when {@code SCompFinder.mark} should mark through {@link #markRec}. */
    public boolean recording(SComponentChecker checker) {
        return recording && checker == recChecker;
    }

    /** {@code SCompFinder.mark} while recording: the same marks, and each newly set one noted in order. */
    public void markRec(SComponent c, SComponentChecker checker) {
        if (!checker.isSetAndSet(c))
            add(c);
        for (SComponentEdge e = c.edgefirst(); e != null; e = e.next()) {
            if (!checker.isSetAndSet(e.to()))
                add(e.to());
        }
    }

    private void add(SComponent c) {
        if (recN == rec.length)
            rec = java.util.Arrays.copyOf(rec, recN * 2);
        rec[recN++] = c;
    }

    /** The level-1 search ended: a found way is stored; nothing found is stored as a negative entry. */
    public void endRecord(boolean ok) {
        recording = false;
        recChecker = null;
        Entry v = verifying;
        verifying = null;
        upper = false;
        if (!ok) {
            failed(v);
            clearRec();
            return;
        }
        if (v != null) {
            boolean same = !v.neg && v.n == recN && v.last == recLast
                    && Double.doubleToLongBits(v.lastDist) == Double.doubleToLongBits(recHasLast ? recLastDist : 0.0);
            for (int i = 0; same && i < recN; i++)
                same = v.marks[i] == rec[i];
            sosdet.Hooks.compVerified(4, same);
        }
        Entry e = entry();
        e.last = recHasLast ? recLast : null;
        e.lastDist = recHasLast ? recLastDist : 0.0;
        if (e.marks.length < recN)
            e.marks = new SComponent[Math.max(recN, e.marks.length * 2)];
        System.arraycopy(rec, 0, e.marks, 0, recN);
        for (int i = recN; i < e.n; i++)
            e.marks[i] = null;
        e.n = recN;
        e.neg = false;
        clearRec();
    }

    /** The upper levels found nothing above level 1 (or the top component was no): a negative entry. */
    public void abort() {
        recording = false;
        recChecker = null;
        Entry v = verifying;
        verifying = null;
        upper = false;
        failed(v);
    }

    private void failed(Entry v) {
        if (v != null)
            sosdet.Hooks.compVerified(4, v.neg && v.last == upLast
                    && (upLast == null || Double.doubleToLongBits(v.lastDist) == Double.doubleToLongBits(upLastDist)));
        Entry e = entry();
        e.last = upLast;
        e.lastDist = upLast != null ? upLastDist : 0.0;
        for (int i = 0; i < e.n; i++)
            e.marks[i] = null;
        e.n = 0;
        e.neg = true;
        upLast = null;
    }

    private Entry entry() {
        int s = slot(kStart, kFinder, kMaxD);
        Entry e = table[s];
        if (e == null)
            table[s] = e = new Entry();
        e.start = kStart;
        e.finder = kFinder;
        e.maxD = kMaxD;
        e.ver = kVer;
        e.flips = kFlips;
        return e;
    }

    private void clearRec() {
        for (int i = 0; i < recN; i++)
            rec[i] = null;
        recN = 0;
        recLast = null;
    }
}
