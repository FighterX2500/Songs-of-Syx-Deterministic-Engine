package sosdet;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

/**
 * Runs a read-only phase of the step on the step workers (SyxSpeed plan stage 6, engine ADR 0005): share 0 on the
 * simulation thread, the others on worker threads, while the simulation thread waits for all of them. The phase's
 * output is per item, never per share, so the team's size changes no result; it comes from the system property
 * {@code sosdet.stepWorkers} or the environment variable {@code SOSDET_STEP_WORKERS} (the default: the free cores, at
 * most 4). A phase of few items runs every share on the simulation thread: waking the workers would cost more.
 */
final class StepTeam {

    /** This process's team size. */
    static final int SIZE = size(setting(System.getProperty("sosdet.stepWorkers"), System.getenv("SOSDET_STEP_WORKERS")),
            Runtime.getRuntime().availableProcessors());
    /** Below this many items a phase stays on the simulation thread. */
    static final int SMALL = 64;

    private final int size;

    private final Object lock = new Object();
    private final AtomicInteger left = new AtomicInteger();
    /** Guarded by {@link #lock}: the phase of the running round, the round number, and the end of the session. */
    private StepShares phase;
    private long round;
    private boolean stopped;
    private Thread[] threads;
    private volatile Thread waiter;
    private volatile Throwable failure;

    StepTeam(int size) {
        if (size < 1 || size > 16) {
            throw new IllegalArgumentException("SOSDET: a step team of " + size);
        }
        this.size = size;
    }

    int size() {
        return size;
    }

    /** The setting from the system property, else the environment (the rig's per-copy count); -1 for none. */
    static int setting(String property, String env) {
        String v = property != null ? property : env;
        if (v == null || v.isBlank()) {
            return -1;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("SOSDET: the step worker count is not a number: " + v, e);
        }
    }

    /** The team's size for a setting ({@code < 1}: none) and a core count: at least 1, at most 16. */
    static int size(int setting, int cores) {
        if (setting >= 1) {
            return Math.min(setting, 16);
        }
        return Math.max(1, Math.min(4, cores - 1));
    }

    /** Runs every share of {@code p}, a phase of {@code items} items, and returns once all are done. */
    void run(StepShares p, int items) {
        int shares = size;
        if (shares == 1 || items < SMALL) {
            for (int share = 0; share < shares; share++) {
                p.run(share, shares);
            }
            return;
        }
        start(shares);
        waiter = Thread.currentThread();
        left.set(shares - 1);
        synchronized (lock) {
            phase = p;
            round++;
            lock.notifyAll();
        }
        RuntimeException own = null;
        try {
            p.run(0, shares);
        } catch (RuntimeException e) {
            own = e;
        } finally {
            while (left.get() > 0) {
                LockSupport.park(this);
            }
            synchronized (lock) {
                phase = null;
            }
        }
        Throwable f = failure;
        failure = null; // never left for the next phase, whichever share failed
        if (own != null) {
            if (f != null) {
                own.addSuppressed(f);
            }
            throw own;
        }
        if (f != null) {
            throw new IllegalStateException("SOSDET: a step phase failed on a step worker", f);
        }
    }

    /** Ends the workers; called when the session ends. */
    void shutdown() {
        synchronized (lock) {
            stopped = true;
            lock.notifyAll();
        }
    }

    private void start(int shares) {
        if (threads != null) {
            return;
        }
        threads = new Thread[shares - 1];
        for (int i = 0; i < threads.length; i++) {
            int share = i + 1;
            Thread t = new Thread(() -> work(share, shares), "SOSDET step #" + share);
            t.setDaemon(true);
            threads[i] = t;
            t.start();
        }
    }

    private void work(int share, int shares) {
        long seen = 0;
        while (true) {
            StepShares p;
            synchronized (lock) {
                while (round == seen && !stopped) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        // nothing interrupts these threads; keep serving rounds, and fail the next one loudly
                        failure = new IllegalStateException("SOSDET: step worker #" + share + " was interrupted", e);
                    }
                }
                if (stopped) {
                    return;
                }
                seen = round;
                p = phase;
            }
            try {
                p.run(share, shares);
            } catch (Throwable t) {
                // this thread's top level: the simulation thread rethrows it once every share is done
                failure = t;
            } finally {
                if (left.decrementAndGet() == 0) {
                    LockSupport.unpark(waiter);
                }
            }
        }
    }
}
