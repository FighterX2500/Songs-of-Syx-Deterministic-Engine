package sosdet.report;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Other mods' values in a city report (engine ADR 0006): after the inputs, only when a mod declared any. */
class ModValuesReportTest {

    private static final ReportLayout PLAIN = new ReportLayout(3, 2, 2, 1, 2, 1, 1, 2, 2, 2);
    private static final long KEY = 0x1234_5678_9ABCL;
    private static final ReportLayout MODS = PLAIN.withMods(KEY, 4);
    private static final double[] MOD_VALUES = {7, -0.25, 1L << 51, 1e300};

    private static CityReport report(ReportLayout layout, double[] mods) {
        double[] v = new double[layout.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = i * 2.5;
        }
        return new CityReport(layout, 3, 30, 60, 90, v, List.of(), mods);
    }

    @Test
    void modValuesReadBackBitForBitAndCountInTheHash() {
        CityReport r = report(MODS, MOD_VALUES);
        CityReport back = CityReport.fromBytes(r.toBytes(), MODS);
        assertEquals(r, back);
        assertArrayEquals(MOD_VALUES, back.mods());
        assertEquals(-0.25, back.mod(1));
        CityReport other = report(MODS, new double[] {7, -0.25, 1L << 51, 0});
        assertNotEquals(r.hash(), other.hash(), "a mod value that differs shows in the hash");
    }

    @Test
    void aReportWithoutModsEndsAfterItsInputsAsBefore() {
        byte[] plain = report(PLAIN, new double[0]).toBytes();
        assertEquals(0, plain[plain.length - 1], "the last byte is the inputs' count, 0: no mod block");
        byte[] mods = report(MODS, MOD_VALUES).toBytes();
        assertEquals(plain.length, Arrays.mismatch(plain, mods), "the same bytes up to the mod block");
        assertEquals(PLAIN.size(), MODS.size(), "the fields' layout is the same");
    }

    @Test
    void aReportFromBeforeTheModsReadsZero() {
        byte[] before = report(PLAIN, new double[0]).toBytes();
        CityReport r = CityReport.fromBytes(before, MODS);
        assertArrayEquals(new double[4], r.mods());
    }

    @Test
    void aReportOfOtherModsIsAMismatch() {
        byte[] theirs = report(PLAIN.withMods(KEY + 1, 4), MOD_VALUES).toBytes();
        ReportMismatch m = assertThrows(ReportMismatch.class, () -> CityReport.fromBytes(theirs, MODS));
        assertEquals("mods", m.what);
        byte[] more = report(MODS, MOD_VALUES).toBytes();
        ReportMismatch none = assertThrows(ReportMismatch.class, () -> CityReport.fromBytes(more, PLAIN));
        assertEquals(4, none.theirs);
        assertEquals(0, none.ours);
        assertThrows(IllegalArgumentException.class, () -> report(MODS, new double[3]), "the layout's size");
    }
}
