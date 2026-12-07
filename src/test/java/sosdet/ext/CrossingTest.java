package sosdet.ext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A city's amounts to the world through cumulative totals (engine ADR 0006): each applied exactly once, through
 * repeats, saves and resyncs.
 */
class CrossingTest {

    private static final int SLOTS = 4;

    /** One mod's registry with one crossing of 3 counters, and what its applier got. */
    private static final class World {
        final ModRegistry registry = new ModRegistry();
        final List<String> got = new ArrayList<>();
        final ModCrossing goods = registry.crossing("mymod.goods", 3, (slot, i, amount) -> got.add(slot + ":" + i + ":"
                + amount));

        World() {
            registry.close();
        }

        /** A report's mod values carrying the city's totals. */
        double[] report(CrossingBook sent) {
            double[] mods = new double[registry.reportSize()];
            registry.fillReport(mods, sent);
            return mods;
        }
    }

    @Test
    void aTotalAppliesItsGrowthOnceAndARepeatedReportChangesNothing() {
        World w = new World();
        CrossingBook sent = new CrossingBook(w.registry, 1);
        CrossingBook applied = new CrossingBook(w.registry, SLOTS);
        w.registry.send(w.goods, 1, 5, sent, null, -1);
        w.registry.send(w.goods, 1, 2, sent, null, -1);
        w.registry.send(w.goods, 2, 9, sent, null, -1);
        assertEquals(List.of(), w.got, "a session: nothing until the report applies");
        double[] r1 = w.report(sent);
        w.registry.applyReport(2, r1, applied);
        assertEquals(List.of("2:1:7", "2:2:9"), w.got);
        w.registry.applyReport(2, r1, applied); // the same report again
        w.registry.applyReport(2, r1.clone(), applied);
        assertEquals(2, w.got.size(), "a repeat changes nothing");
        w.registry.send(w.goods, 1, 1, sent, null, -1);
        w.registry.applyReport(2, w.report(sent), applied);
        assertEquals(List.of("2:1:7", "2:2:9", "2:1:1"), w.got);
        assertEquals(8, applied.get(2, 0, 1));
        assertEquals(0, applied.get(3, 0, 1), "per human");
    }

    @Test
    void anOlderCityAppliesNothingUntilItPassesWhatTheWorldApplied() {
        World w = new World();
        CrossingBook applied = new CrossingBook(w.registry, SLOTS);
        CrossingBook older = new CrossingBook(w.registry, 1);
        older.set(0, 0, 0, 3);
        applied.set(1, 0, 0, 10); // the world took 10 from a city that came back from an older save
        w.registry.applyReport(1, w.report(older), applied);
        assertEquals(List.of(), w.got);
        older.set(0, 0, 0, 12);
        w.registry.applyReport(1, w.report(older), applied);
        assertEquals(List.of("1:0:2"), w.got, "only past the world's total, never twice");
    }

    @Test
    void nothingIsLostOrCountedTwiceThroughASaveAndAWorldResync() throws IOException {
        World w = new World();
        CrossingBook sent = new CrossingBook(w.registry, 1);
        CrossingBook applied = new CrossingBook(w.registry, SLOTS);
        w.registry.send(w.goods, 0, 4, sent, null, -1);
        w.registry.applyReport(0, w.report(sent), applied); // 4 applied
        w.registry.send(w.goods, 0, 6, sent, null, -1); // sent, its report not applied yet
        byte[] citySave = sent.toBytes();
        byte[] worldSave = applied.toBytes();
        // every PC loads (a resume, or a resync from the host's world): the pending report is gone with the load
        CrossingBook sentBack = new CrossingBook(w.registry, 1);
        CrossingBook appliedBack = new CrossingBook(w.registry, SLOTS);
        sentBack.fromBytes(citySave);
        appliedBack.fromBytes(worldSave);
        assertEquals(applied.hash(1), appliedBack.hash(1));
        w.registry.applyReport(0, w.report(sentBack), appliedBack); // the load report
        assertEquals(List.of("0:0:4", "0:0:6"), w.got, "the 6 in flight arrives once");
        w.registry.applyReport(0, w.report(sentBack), appliedBack);
        assertEquals(2, w.got.size());
    }

    @Test
    void withoutASessionTheWorldTakesItAtOnceAndALaterReportChangesNothing() {
        World w = new World();
        CrossingBook sent = new CrossingBook(w.registry, 1);
        CrossingBook applied = new CrossingBook(w.registry, SLOTS);
        w.registry.send(w.goods, 2, 5, sent, applied, 0);
        assertEquals(List.of("0:2:5"), w.got);
        w.registry.applyReport(0, w.report(sent), applied); // the save goes on in a session
        assertEquals(1, w.got.size());
    }

    @Test
    void aBookLoadsTotalsOfTheCrossingsItKnowsByKey() throws IOException {
        ModRegistry before = new ModRegistry();
        ModCrossing old = before.crossing("mymod.old", 2, (s, i, a) -> { });
        ModCrossing kept = before.crossing("mymod.kept", 2, (s, i, a) -> { });
        before.close();
        CrossingBook b = new CrossingBook(before, SLOTS);
        b.set(3, old.place, 1, 77);
        b.set(3, kept.place, 1, 55);
        ModRegistry after = new ModRegistry();
        ModCrossing keptNow = after.crossing("mymod.kept", 3, (s, i, a) -> { });
        ModCrossing added = after.crossing("mymod.new", 1, (s, i, a) -> { });
        after.close();
        CrossingBook c = new CrossingBook(after, SLOTS);
        c.fromBytes(b.toBytes());
        assertEquals(55, c.get(3, keptNow.place, 1));
        assertEquals(0, c.get(3, keptNow.place, 2), "a counter the save lacks starts at 0");
        assertEquals(0, c.get(3, added.place, 0), "a crossing the save lacks starts at 0");
        assertThrows(IOException.class, () -> new CrossingBook(after, SLOTS + 1).fromBytes(b.toBytes()), "other rows");
        CrossingBook empty = new CrossingBook(after, SLOTS);
        assertNotEquals(empty.hash(1), c.hash(1));
    }

    @Test
    void aCounterCountsUpOnlyAndOnlyInTheStepsCityCode() {
        World w = new World();
        assertThrows(IllegalArgumentException.class, () -> w.goods.add(0, -1));
        assertThrows(IllegalArgumentException.class, () -> w.goods.add(3, 1));
        CrossingBook sent = new CrossingBook(w.registry, 1);
        sent.set(0, 0, 0, ModRegistry.MAX_TOTAL);
        assertThrows(IllegalStateException.class, () -> w.registry.send(w.goods, 0, 1, sent, null, -1),
                "past what a report carries");
    }
}
