package sosdet.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** N9: the report section's parts and a report desync's values. */
class ReportPartsTest {

    private static final ReportLayout LAYOUT = new ReportLayout(5, 4, 3, 2, 4, 3, 2, 6, 5, 4);

    private static double[] values() {
        double[] v = new double[LAYOUT.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = i;
        }
        return v;
    }

    @Test
    void everyFieldIsInOnePartAndThePartsRunInFieldOrder() {
        int last = 1;
        for (Field f : Field.values()) {
            int p = ReportParts.of(f);
            assertTrue(p >= last && p <= last + 1 && p < ReportParts.COUNT, f + " in part " + p);
            last = p;
        }
        assertEquals(ReportParts.COUNT - 1, last);
        assertEquals("trade settings", ReportParts.NAMES.get(ReportParts.of(Field.BUY_LIMIT)));
        assertEquals("trade settings", ReportParts.NAMES.get(ReportParts.of(Field.SELL_LIMIT)));
    }

    @Test
    void aChangedValueChangesOnlyItsPartsHash() {
        CityReport a = new CityReport(LAYOUT, 0, 300, 330, values());
        double[] v = values();
        v[LAYOUT.slot(Field.SELL_LIMIT, 2)] = 99;
        CityReport b = new CityReport(LAYOUT, 0, 300, 330, v);
        for (int p = 0; p < ReportParts.COUNT; p++) {
            if (p == ReportParts.of(Field.SELL_LIMIT)) {
                assertNotEquals(a.part(p), b.part(p));
            } else {
                assertEquals(a.part(p), b.part(p), ReportParts.NAMES.get(p));
            }
        }
        CityReport later = new CityReport(LAYOUT, 0, 330, 360, values());
        assertNotEquals(a.part(0), later.part(0), "part 0 holds the steps");
        assertEquals(a.part(1), later.part(1));
    }

    @Test
    void theDiffNamesEachFieldItsIndexAndBothValues() {
        double[] v = values();
        v[LAYOUT.slot(Field.BUY_LIMIT, 3)] = 40;
        v[LAYOUT.slot(Field.QUEUED, 1, 0)] = -2.5;
        v[LAYOUT.slot(Field.PHYSICAL, 0, 2)] = 7;
        CityReport ours = new CityReport(LAYOUT, 0, 300, 330, values());
        CityReport theirs = new CityReport(LAYOUT, 0, 300, 330, v);
        CitySource names = new CitySource() {
            @Override
            public ReportLayout layout() {
                return LAYOUT;
            }

            @Override
            public int faction() {
                return 0;
            }

            @Override
            public int[] humans() {
                return new int[] {0};
            }

            @Override
            public void fill(double[] values) {
            }

            @Override
            public int indexOf(Field f, Object key) {
                return -1;
            }

            @Override
            public String name(Count c, int i) {
                return c == Count.TRADABLES ? "RES_" + i : null;
            }
        };
        List<String> lines = ReportDiff.lines(ours, theirs, 1, names);
        int queued = LAYOUT.slot(Field.QUEUED, 1, 0);
        int physical = LAYOUT.slot(Field.PHYSICAL, 0, 2);
        int buy = LAYOUT.slot(Field.BUY_LIMIT, 3);
        assertEquals(List.of("trade on its way: QUEUED[1 RES_1, all]: this PC " + queued + ", PC 1 -2.5",
                "trade settings: BUY_LIMIT[3 RES_3]: this PC " + buy + ", PC 1 40",
                "population: PHYSICAL[all, 1]: this PC " + physical + ", PC 1 7"), lines);
        assertEquals(List.of(), ReportDiff.lines(ours, ours, 1, names));
    }
}
