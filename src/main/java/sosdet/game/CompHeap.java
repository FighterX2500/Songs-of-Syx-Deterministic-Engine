package sosdet.game;

import java.util.Arrays;

/**
 * The open list of a component search on flat arrays (SyxSpeed plan, stage 1), patch 37's replacement for the game's
 * tile flooder in {@code SCompFinder}. Ported from SyxSpeed's {@code SCompFinder.DenseScratch} (halby, 2026-11-25
 * build, lines 2154 to 2373 of the decompiled class).
 *
 * <p>Nodes are a level's component indices. Each node's value, second value, parent and component live in arrays
 * that a new search resets by bumping an epoch, not by clearing. The open list is a 4-ary heap keyed by the value's
 * bits, then by a sequence number given at every push, so it pops exactly as the flooder's queue does (patch 36): by
 * value, and among equal values in the order they were pushed; a node pushed again with a smaller value counts as
 * pushed last. Values are stored as floats, as the flooder's tiles store them, and compared as the flooder compares
 * them (a float against the new double).
 *
 * <p>One per {@code SCompFinder}, so one per thread that searches: the simulation thread's finder and each path
 * share's. No allocation once the arrays have grown to the level's size.
 */
public final class CompHeap {

    private int[] stamp = new int[0];
    private int[] closed = new int[0];
    private int[] parent = new int[0];
    private int[] pos = new int[0];
    private int[] heap = new int[0];
    private float[] val = new float[0];
    private float[] val2 = new float[0];
    private long[] hkey = new long[0];
    private Object[] comp = new Object[0];
    private int epoch;
    private int size;
    private int seqNext;

    private void grow(int n) {
        int m = Math.max(n + 64, stamp.length + (stamp.length >> 1));
        stamp = Arrays.copyOf(stamp, m);
        closed = Arrays.copyOf(closed, m);
        parent = Arrays.copyOf(parent, m);
        pos = Arrays.copyOf(pos, m);
        heap = Arrays.copyOf(heap, m);
        hkey = Arrays.copyOf(hkey, m);
        val = Arrays.copyOf(val, m);
        val2 = Arrays.copyOf(val2, m);
        comp = Arrays.copyOf(comp, m);
    }

    /** The heap key: the float's bits turned so that they sort as the floats do (-0 as 0), then the push's number. */
    static long key(float v, int seq) {
        int b = Float.floatToRawIntBits(v);
        if (b == Integer.MIN_VALUE)
            b = 0;
        b ^= (b >> 31) & Integer.MAX_VALUE;
        return ((long) b << 32) | (seq & 0xFFFFFFFFL);
    }

    /**
     * Starts a search of a level with {@code n} components from node {@code si}, which is closed at once with value 0,
     * as the flooder's {@code pushSloppy} closes the start. False when the start has no index: the caller searches
     * the vanilla way.
     */
    public boolean begin(int n, int si, Object start) {
        if (si < 0)
            return false;
        if (n <= si)
            n = si + 1;
        if (stamp.length < n)
            grow(n);
        if (++epoch == Integer.MAX_VALUE) {
            Arrays.fill(stamp, 0);
            Arrays.fill(closed, 0);
            epoch = 1;
        }
        stamp[si] = epoch;
        closed[si] = epoch;
        val[si] = 0f;
        val2[si] = 0f;
        parent[si] = -1;
        comp[si] = start;
        heap[0] = si;
        hkey[0] = key(0f, 0);
        seqNext = 1;
        pos[si] = 0;
        size = 1;
        return true;
    }

    /**
     * The flooder's {@code pushSmaller}: pushes node {@code i} with {@code value}, unless it was pushed in this search
     * with a value no greater, or is closed. True when pushed; the caller then sets its second value.
     */
    public boolean pushSmaller(Object to, int i, double value, int par) {
        if (i >= stamp.length)
            grow(i + 1);
        if (stamp[i] == epoch) {
            if (val[i] <= value)
                return false;
            if (closed[i] == epoch)
                return false;
            float fv = (float) value;
            val[i] = fv;
            parent[i] = par;
            int k = pos[i];
            hkey[k] = key(fv, seqNext++);
            siftUp(k);
            siftDown(pos[i]);
            return true;
        }
        stamp[i] = epoch;
        float fv = (float) value;
        val[i] = fv;
        parent[i] = par;
        comp[i] = to;
        int k = size++;
        heap[k] = i;
        hkey[k] = key(fv, seqNext++);
        pos[i] = k;
        siftUp(k);
        return true;
    }

    /** Removes and closes the smallest node, and returns it. Only while {@link #size()} is above 0. */
    public int poll() {
        int[] h = heap;
        int top = h[0];
        int n = --size;
        if (n > 0) {
            h[0] = h[n];
            hkey[0] = hkey[n];
            pos[h[0]] = 0;
            siftDown(0);
        }
        closed[top] = epoch;
        return top;
    }

    public int size() {
        return size;
    }

    public float val(int i) {
        return val[i];
    }

    public float val2(int i) {
        return val2[i];
    }

    /** Sets the node's second value as the flooder's {@code setValue2} does: rounded to a float. */
    public void val2(int i, double v) {
        val2[i] = (float) v;
    }

    /** The node the search reached this one from; -1 for the start. */
    public int parent(int i) {
        return parent[i];
    }

    public Object comp(int i) {
        return comp[i];
    }

    private void siftUp(int k) {
        int[] h = heap;
        long[] hk = hkey;
        int[] ps = pos;
        int x = h[k];
        long xk = hk[k];
        while (k > 0) {
            int p = (k - 1) >> 2;
            long pk = hk[p];
            if (xk >= pk)
                break;
            int y = h[p];
            h[k] = y;
            hk[k] = pk;
            ps[y] = k;
            k = p;
        }
        h[k] = x;
        hk[k] = xk;
        ps[x] = k;
    }

    private void siftDown(int k) {
        int[] h = heap;
        long[] hk = hkey;
        int[] ps = pos;
        int n = size;
        int x = h[k];
        long xk = hk[k];
        while (true) {
            int c = (k << 2) + 1;
            if (c >= n)
                break;
            int b = c;
            long bk = hk[c];
            int end = Math.min(c + 4, n);
            for (int j = c + 1; j < end; j++) {
                long kj = hk[j];
                if (kj < bk) {
                    b = j;
                    bk = kj;
                }
            }
            if (bk >= xk)
                break;
            int y = h[b];
            h[k] = y;
            hk[k] = bk;
            ps[y] = k;
            k = b;
        }
        h[k] = x;
        hk[k] = xk;
        ps[x] = k;
    }
}
