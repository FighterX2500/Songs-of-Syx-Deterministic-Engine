package sosdet;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/**
 * Runs the path jobs a step queued, at the step's end: share 0 on the simulation thread, the others on path threads
 * (owner's approval, 2026-10-23, SOS-37). Each job goes to the share {@link PathShares} gives it from the queue alone
 * (SyxSpeed stage 8; before it, job i went to share i % {@link #SHARES}), whatever the PC's core count, so every PC
 * computes the same answers. The simulation thread waits for every share before the hash; the
 * jobs only read the settlement, and each writes only its own path.
 */
final class PathWorkers {

    static final int SHARES = 3;

    private final Object lock = new Object();
    private final AtomicInteger left = new AtomicInteger();
    /** Written by the simulation thread before a round starts, read by every share in it. */
    private final PathShares split = new PathShares(SHARES);
    /** Guarded by {@link #lock}: the queue of the running round, the round number, and the end of the session. */
    private PathQueue queue;
    private long round;
    private boolean stopped;
    private Thread[] threads;
    private volatile Thread waiter;
    private volatile Throwable failure;
    /** Profiling (SyxSpeed stage 8): each share's time in the running round, written by its own thread. */
    private final long[] shareNanos = new long[SHARES];
    /** Over every round of more than one job: the slowest share's time, and every share's time, summed. */
    long slowestNanos;
    long sharesNanos;
    /** DIAGNOSTIC (stage 8): per round the least any split could take, max(longest job, mean share), summed. */
    long boundNanos;
    private final long[] longestNanos = new long[SHARES];
    /** DIAGNOSTIC: per share, sums for the correlation of a job's cost estimate with its time. */
    private final double[] cn = new double[SHARES], cx = new double[SHARES], cy = new double[SHARES],
            cxy = new double[SHARES], cxx = new double[SHARES], cyy = new double[SHARES];
    private static final boolean INDEX_SPLIT = Boolean.getBoolean("sosdet.pathIndexSplit");

    /** DIAGNOSTIC: the correlation of the jobs' cost estimates with their times, over every timed job. */
    double costCorrelation() {
        double n = 0, x = 0, y = 0, xy = 0, xx = 0, yy = 0;
        for (int s = 0; s < SHARES; s++) {
            n += cn[s]; x += cx[s]; y += cy[s]; xy += cxy[s]; xx += cxx[s]; yy += cyy[s];
        }
        double d = Math.sqrt((n * xx - x * x) * (n * yy - y * y));
        return d == 0 ? 0 : (n * xy - x * y) / d;
    }

    /** Runs every queued job and empties the queue. Returns how many jobs ran. */
    int run(PathQueue q) {
        int n = q.queued();
        if (n == 0) {
            return 0;
        }
        try {
            if (n == 1) {
                q.run(0, 0);
                return 1;
            }
            if (!INDEX_SPLIT) {
                split.assign(q, n);
            }
            start();
            waiter = Thread.currentThread();
            left.set(SHARES - 1);
            synchronized (lock) {
                queue = q;
                round++;
                lock.notifyAll();
            }
            long start = System.nanoTime();
            try {
                runShare(q, 0);
            } finally {
                shareNanos[0] = System.nanoTime() - start;
                while (left.get() > 0) {
                    LockSupport.park(this);
                }
            }
            long slowest = 0;
            long sum = 0;
            long longest = 0;
            for (int s = 0; s < SHARES; s++) {
                slowest = Math.max(slowest, shareNanos[s]);
                sum += shareNanos[s];
                longest = Math.max(longest, longestNanos[s]);
            }
            sharesNanos += sum;
            slowestNanos += slowest;
            boundNanos += Math.max(longest, sum / SHARES);
            Throwable f = failure;
            if (f != null) {
                failure = null;
                throw new IllegalStateException("SOSDET: a path job failed on a path thread", f);
            }
            return n;
        } finally {
            q.clear();
        }
    }

    private void runShare(PathQueue q, int share) {
        int n = q.queued();
        long longest = 0;
        for (int job = 0; job < n; job++) {
            if ((INDEX_SPLIT ? job % SHARES : split.share(job)) == share) {
                double c = q.cost(job);
                long start = System.nanoTime();
                q.run(job, share);
                long t = System.nanoTime() - start;
                longest = Math.max(longest, t);
                cn[share]++; cx[share] += c; cy[share] += t; cxy[share] += c * t; cxx[share] += c * c; cyy[share] += (double) t * t;
            }
        }
        longestNanos[share] = longest;
    }

    /** Ends the path threads; called when the session ends. */
    void shutdown() {
        synchronized (lock) {
            stopped = true;
            lock.notifyAll();
        }
    }

    private void start() {
        if (threads != null) {
            return;
        }
        threads = new Thread[SHARES - 1];
        for (int i = 0; i < threads.length; i++) {
            int share = i + 1;
            Thread t = new Thread(() -> work(share), "SOSDET paths #" + share);
            t.setDaemon(true);
            threads[i] = t;
            t.start();
        }
    }

    private void work(int share) {
        long seen = 0;
        while (true) {
            PathQueue q;
            synchronized (lock) {
                while (round == seen && !stopped) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        // nothing interrupts these threads; keep serving rounds, and fail the next one loudly
                        failure = new IllegalStateException("SOSDET: path thread #" + share + " was interrupted", e);
                    }
                }
                if (stopped) {
                    return;
                }
                seen = round;
                q = queue;
            }
            long start = System.nanoTime();
            try {
                runShare(q, share);
            } catch (Throwable t) {
                // this thread's top level: the simulation thread rethrows it once every share is done
                failure = t;
            } finally {
                shareNanos[share] = System.nanoTime() - start; // read by the simulation thread after the count below
                if (left.decrementAndGet() == 0) {
                    LockSupport.unpark(waiter);
                }
            }
        }
    }
}
