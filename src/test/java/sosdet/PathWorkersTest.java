package sosdet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class PathWorkersTest {

    /** Records which share ran each job; job {@code failing} throws. */
    private static final class Jobs implements PathQueue {
        final int[] cost;
        final int[] share;
        final int[] runs;
        final int failing;
        int queued;

        Jobs(int[] cost, int failing) {
            this.cost = cost;
            share = new int[cost.length];
            runs = new int[cost.length];
            this.failing = failing;
            queued = cost.length;
        }

        Jobs(int n, int failing) {
            this(new int[n], failing);
        }

        @Override
        public int queued() {
            return queued;
        }

        @Override
        public int cost(int job) {
            return cost[job];
        }

        @Override
        public void run(int job, int s) {
            share[job] = s;
            runs[job]++;
            if (job == failing) {
                throw new IllegalArgumentException("job " + job);
            }
        }

        @Override
        public void clear() {
            queued = 0;
        }
    }

    @Test
    void jobsOfEqualCostRunOnceEachOnShareIndexModSharesRoundAfterRound() {
        PathWorkers w = new PathWorkers();
        try {
            for (int round = 0; round < 50; round++) {
                Jobs jobs = new Jobs(1 + round % 11, -1);
                int n = jobs.queued;
                assertEquals(n, w.run(jobs));
                assertEquals(0, jobs.queued);
                for (int i = 0; i < n; i++) {
                    assertEquals(1, jobs.runs[i]);
                    assertEquals(i % PathWorkers.SHARES, jobs.share[i]);
                }
            }
        } finally {
            w.shutdown();
        }
    }

    @Test
    void aCostlyJobGetsAShareToItself() {
        PathWorkers w = new PathWorkers();
        try {
            Jobs jobs = new Jobs(new int[] {0, 0, 0, 5000, 0, 0}, -1);
            assertEquals(6, w.run(jobs));
            int big = jobs.share[3];
            for (int i = 0; i < 6; i++) {
                assertEquals(1, jobs.runs[i]);
                if (i != 3) {
                    assertEquals(false, jobs.share[i] == big, "job " + i + " shares job 3's share");
                }
            }
        } finally {
            w.shutdown();
        }
    }

    @Test
    void aJobFailingOnAPathThreadFailsTheStepAndTheNextRoundStillRuns() {
        PathWorkers w = new PathWorkers();
        try {
            Jobs bad = new Jobs(7, 4); // share 1, a path thread
            assertThrows(IllegalStateException.class, () -> w.run(bad));
            assertEquals(0, bad.queued);
            Jobs good = new Jobs(7, -1);
            assertEquals(7, w.run(good));
        } finally {
            w.shutdown();
        }
    }
}
