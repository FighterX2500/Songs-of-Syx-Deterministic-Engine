package sosdet.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class CompHeapTest {

    /**
     * The flooder's queue as patch 36 keeps it: smallest value first, and among equal values the one pushed first; a
     * node pushed again with a smaller value counts as pushed last. A plain list, searched in full at every poll.
     */
    private static final class Reference {
        final float[] val;
        final long[] seq;
        final boolean[] pushed;
        final boolean[] closed;
        final List<Integer> open = new ArrayList<>();
        long next;

        Reference(int n, int start) {
            val = new float[n];
            seq = new long[n];
            pushed = new boolean[n];
            closed = new boolean[n];
            pushed[start] = true;
            closed[start] = true;
            seq[start] = next++;
            open.add(start);
        }

        boolean push(int i, double value) {
            if (pushed[i]) {
                if (val[i] <= value || closed[i])
                    return false;
                open.remove(Integer.valueOf(i));
            }
            pushed[i] = true;
            val[i] = (float) value;
            seq[i] = next++;
            open.add(i);
            return true;
        }

        int poll() {
            int best = -1;
            for (int i : open)
                if (best < 0 || val[i] < val[best] || (val[i] == val[best] && seq[i] < seq[best]))
                    best = i;
            open.remove(Integer.valueOf(best));
            closed[best] = true;
            return best;
        }
    }

    @Test
    void popsAsTheFloodersQueueOnRandomSearches() {
        Random r = new Random(7);
        CompHeap h = new CompHeap();
        for (int search = 0; search < 300; search++) {
            int n = 1 + r.nextInt(200);
            int start = r.nextInt(n);
            Reference ref = new Reference(n, start);
            assertTrue(h.begin(n, start, "s"));
            while (h.size() > 0) {
                int got = h.poll();
                assertEquals(ref.poll(), got, "search " + search);
                double base = h.val(got);
                for (int e = r.nextInt(6); e > 0; e--) {
                    int to = r.nextInt(n);
                    // few distinct costs, so equal values (the tie order) come up often
                    double v = base + r.nextInt(4) * 0.5;
                    assertEquals(ref.push(to, v), h.pushSmaller("c", to, v, got), "search " + search + " push " + to);
                }
            }
            assertTrue(ref.open.isEmpty());
        }
    }

    @Test
    void theStartIsClosedAndANewSearchForgetsTheOldOne() {
        CompHeap h = new CompHeap();
        assertTrue(h.begin(10, 3, "start"));
        assertFalse(h.pushSmaller("x", 3, -1, -1), "the start is closed, as pushSloppy leaves it");
        assertTrue(h.pushSmaller("a", 5, 2.5, 3));
        assertEquals(3, h.poll());
        assertEquals(-1, h.parent(3));
        assertEquals(5, h.poll());
        assertEquals(3, h.parent(5));
        assertEquals("a", h.comp(5));
        assertTrue(h.begin(10, 5, "start2"));
        assertTrue(h.pushSmaller("b", 3, 1, 5), "node 3 is fresh in the new search");
        assertFalse(h.begin(10, -1, "none"), "a start with no index searches the vanilla way");
    }

    @Test
    void negativeZeroTiesWithZeroAsFloatsDo() {
        assertEquals(CompHeap.key(0f, 1), CompHeap.key(-0f, 1));
        assertTrue(CompHeap.key(-1f, 9) < CompHeap.key(0f, 0));
        assertTrue(CompHeap.key(1f, 0) < CompHeap.key(1.5f, 0));
        assertTrue(CompHeap.key(2f, 1) < CompHeap.key(2f, 2));
    }
}
