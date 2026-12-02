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
    private static final class Squares implements StepShares {
        final int[] out;
        final int failing;

        Squares(int n, int failing) {
            out = new int[n];
            this.failing = failing;
        }

        @Override
        public void run(int share, int shares) {
            for (int i = share; i < out.length; i += shares) {
                if (i == failing) {
                    throw new IllegalArgumentException("item " + i);
                }
                out[i] = i * i;
            }
        }
    }

    @Test
    void everyItemRunsOnceAndRoundsRepeat() {
        StepTeam team = new StepTeam();
        try {
            int[] want = new int[1000];
            for (int i = 0; i < want.length; i++) {
                want[i] = i * i;
            }
            for (int round = 0; round < 50; round++) {
                Squares p = new Squares(1000, -1);
                team.run(p);
                assertArrayEquals(want, p.out);
            }
        } finally {
            team.shutdown();
        }
    }

    @Test
    void aFailureOnAnyShareReachesTheCaller() {
        StepTeam team = new StepTeam();
        try {
            // item 1 runs on share 1 when there are workers, on share 0 with one; either way the caller sees it
            assertThrows(RuntimeException.class, () -> team.run(new Squares(10, 1)));
            Squares next = new Squares(10, -1);
            team.run(next);
            assertEquals(81, next.out[9]);
        } finally {
            team.shutdown();
        }
    }
}
