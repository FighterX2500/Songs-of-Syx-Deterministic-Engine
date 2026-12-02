package sosdet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;

import org.junit.jupiter.api.Test;

class PathSharesTest {

    private static PathQueue costs(int... cost) {
        return new PathQueue() {
            @Override
            public int queued() {
                return cost.length;
            }

            @Override
            public int cost(int job) {
                return cost[job];
            }

            @Override
            public void run(int job, int share) {
                throw new AssertionError("not run here");
            }

            @Override
            public void clear() {
            }
        };
    }

    private static int[] split(int shares, int... cost) {
        PathShares p = new PathShares(shares);
        p.assign(costs(cost), cost.length);
        int[] out = new int[cost.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = p.share(i);
        }
        return out;
    }

    @Test
    void equalCostsKeepTheOldRule() {
        assertArrayEquals(new int[] {0, 1, 2, 0, 1, 2, 0}, split(3, 7, 7, 7, 7, 7, 7, 7));
    }

    @Test
    void theCostliestJobsGoFirstEachToTheLeastLoadedShare() {
        // with the 32-tile base: 1032, 532, 432, 132, 132 -> 1032 to 0, 532 to 1, 432 to 2, 132 to 2 (564), 132 to 1 (664)
        assertArrayEquals(new int[] {1, 0, 2, 2, 1}, split(3, 500, 1000, 400, 100, 100));
    }

    @Test
    void theSplitDependsOnlyOnTheCostsAndIsTheSameEveryTime() {
        Random r = new Random(7);
        int[] cost = new int[600];
        for (int i = 0; i < cost.length; i++) {
            cost[i] = r.nextInt(400);
        }
        PathShares p = new PathShares(3);
        p.assign(costs(cost), cost.length);
        int[] first = new int[cost.length];
        long[] load = new long[3];
        for (int i = 0; i < cost.length; i++) {
            first[i] = p.share(i);
            load[first[i]] += cost[i] + PathShares.JOB_BASE;
        }
        p.assign(costs(new int[] {9, 9}), 2); // another round in between
        p.assign(costs(cost), cost.length);
        for (int i = 0; i < cost.length; i++) {
            assertEquals(first[i], p.share(i), "job " + i);
        }
        long max = Math.max(load[0], Math.max(load[1], load[2]));
        long min = Math.min(load[0], Math.min(load[1], load[2]));
        assertEquals(true, max - min <= 400 + PathShares.JOB_BASE, "loads " + load[0] + " " + load[1] + " " + load[2]);
    }

    @Test
    void aNegativeCostFailsNamingTheJob() {
        assertThrows(IllegalArgumentException.class, () -> split(3, 1, -2));
    }
}
