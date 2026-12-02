package sosdet;

/**
 * Which share runs each path job of a step (SyxSpeed stage 8): the costliest jobs first, each to the share with the
 * least estimated work so far, ties to the lowest share; jobs of equal cost keep the queue's order, so equal costs give
 * job i to share i % shares as before. A rule of the queue alone, so every PC splits a step's jobs alike; and since each
 * job writes only its own path, with its share's scratch, the answers don't depend on the split.
 */
final class PathShares {

    /** A job's fixed part, in tiles of distance: setting up the search and its first chunks, however short the path. */
    static final int JOB_BASE = 32;
    private static final int INDEX_BITS = 20;
    private static final long INDEX_MASK = (1L << INDEX_BITS) - 1;
    private static final long MAX_COST = (1L << 40) - 1;

    private final long[] load;
    private long[] keys = new long[1024];
    private byte[] shareOf = new byte[1024];

    PathShares(int shares) {
        if (shares < 1 || shares > Byte.MAX_VALUE) {
            throw new IllegalArgumentException("SOSDET: " + shares + " path shares");
        }
        load = new long[shares];
    }

    /** Splits the queue's first {@code n} jobs. Call on the simulation thread before the shares start. */
    void assign(PathQueue q, int n) {
        if (n > INDEX_MASK) {
            throw new IllegalArgumentException("SOSDET: " + n + " path jobs in one step");
        }
        if (keys.length < n) {
            keys = new long[Math.max(n, keys.length * 2)];
            shareOf = new byte[keys.length];
        }
        for (int i = 0; i < n; i++) {
            int c = q.cost(i);
            if (c < 0) {
                throw new IllegalArgumentException("SOSDET: path job " + i + " costs " + c);
            }
            keys[i] = (Math.min(c + (long) JOB_BASE, MAX_COST) << INDEX_BITS) | (INDEX_MASK - i);
        }
        heapSort(keys, n);
        java.util.Arrays.fill(load, 0);
        for (int k = n - 1; k >= 0; k--) {
            int job = (int) (INDEX_MASK - (keys[k] & INDEX_MASK));
            int s = 0;
            for (int t = 1; t < load.length; t++) {
                if (load[t] < load[s]) {
                    s = t;
                }
            }
            shareOf[job] = (byte) s;
            load[s] += keys[k] >>> INDEX_BITS;
        }
    }

    /** The share {@link #assign} gave job {@code job}. */
    int share(int job) {
        return shareOf[job];
    }

    /** Ascending, in place, without allocating (the step's queue can hold a thousand jobs). */
    private static void heapSort(long[] a, int n) {
        for (int i = n / 2 - 1; i >= 0; i--) {
            siftDown(a, i, n);
        }
        for (int end = n - 1; end > 0; end--) {
            long t = a[0];
            a[0] = a[end];
            a[end] = t;
            siftDown(a, 0, end);
        }
    }

    private static void siftDown(long[] a, int i, int n) {
        long v = a[i];
        while (true) {
            int c = 2 * i + 1;
            if (c >= n) {
                break;
            }
            if (c + 1 < n && a[c + 1] > a[c]) {
                c++;
            }
            if (a[c] <= v) {
                break;
            }
            a[i] = a[c];
            i = c;
        }
        a[i] = v;
    }
}
