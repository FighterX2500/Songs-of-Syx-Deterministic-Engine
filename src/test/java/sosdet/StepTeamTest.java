package sosdet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class StepTeamTest {

    @Test
    void sizeComesFromTheSettingOrTheFreeCores() {
        assertEquals(3, StepTeam.size(3, 2));
        assertEquals(16, StepTeam.size(40, 8));
        assertEquals(1, StepTeam.size(-1, 1));
        assertEquals(1, StepTeam.size(-1, 2));
        assertEquals(3, StepTeam.size(-1, 4));
        assertEquals(4, StepTeam.size(0, 32));
    }

    @Test
    void settingPrefersThePropertyToTheEnvironment() {
        assertEquals(8, StepTeam.setting("8", "3"));
        assertEquals(3, StepTeam.setting(null, " 3 "));
        assertEquals(-1, StepTeam.setting(null, null));
        assertEquals(-1, StepTeam.setting(null, ""));
        assertThrows(IllegalArgumentException.class, () -> StepTeam.setting("x", null));
    }

    /** A phase whose output is per item: item i gets i * i, from whichever share runs it. */
    private static class Squares implements StepShares {
        final int[] out;
        final int failing;
        final Thread[] ranOn;

        Squares(int n, int failing) {
            out = new int[n];
            ranOn = new Thread[n];
            this.failing = failing;
        }

        @Override
        public void run(int share, int shares) {
            for (int i = share; i < out.length; i += shares) {
                if (i == failing) {
                    throw new IllegalArgumentException("item " + i);
                }
                out[i] = i * i;
                ranOn[i] = Thread.currentThread();
            }
        }
    }

    private static int[] squares(int n) {
        int[] want = new int[n];
        for (int i = 0; i < n; i++) {
            want[i] = i * i;
        }
        return want;
    }

    @Test
    void everyItemRunsOnceAndRoundsRepeatAtAnySize() {
        for (int size : new int[] {1, 3, 8}) {
            StepTeam team = new StepTeam(size);
            try {
                for (int round = 0; round < 50; round++) {
                    Squares p = new Squares(1000, -1);
                    team.run(p, 1000);
                    assertArrayEquals(squares(1000), p.out, "size " + size);
                }
            } finally {
                team.shutdown();
            }
        }
    }

    @Test
    void aSmallPhaseRunsEveryShareOnTheCaller() {
        StepTeam team = new StepTeam(8);
        try {
            Squares p = new Squares(StepTeam.SMALL - 1, -1);
            team.run(p, StepTeam.SMALL - 1);
            assertArrayEquals(squares(StepTeam.SMALL - 1), p.out);
            for (Thread t : p.ranOn) {
                assertEquals(Thread.currentThread(), t);
            }
        } finally {
            team.shutdown();
        }
    }

    @Test
    void aFailureOnAWorkerReachesTheCallerAndIsNotLeftForTheNextPhase() {
        StepTeam team = new StepTeam(3);
        try {
            assertThrows(IllegalStateException.class, () -> team.run(new Squares(200, 1), 200)); // share 1, a worker
            Squares next = new Squares(200, -1);
            team.run(next, 200);
            assertArrayEquals(squares(200), next.out);
        } finally {
            team.shutdown();
        }
    }

    @Test
    void aFailureOnTheCallersShareComesFirstAndClearsAWorkersToo() {
        StepTeam team = new StepTeam(3);
        try {
            Squares both = new Squares(200, 0) {
                @Override
                public void run(int share, int shares) {
                    if (share == 2) {
                        throw new IllegalArgumentException("worker");
                    }
                    super.run(share, shares);
                }
            };
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> team.run(both, 200));
            assertEquals("item 0", e.getMessage());
            assertEquals(1, e.getSuppressed().length);
            Squares next = new Squares(200, -1);
            team.run(next, 200);
            assertArrayEquals(squares(200), next.out);
        } finally {
            team.shutdown();
        }
    }

    @Test
    void aTeamOfNoOrTooManyWorkersIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new StepTeam(0));
        assertThrows(IllegalArgumentException.class, () -> new StepTeam(17));
    }
}
