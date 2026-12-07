package sosdet.ext;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import sosdet.report.CityReport;
import sosdet.report.ReportLayout;

/** Other mods' report values (engine ADR 0006): laid out in key order, written by their sources, read back. */
class ModReportValuesTest {

    @Test
    void blocksAreLaidOutInKeyOrderWhateverTheRegistrationOrder() {
        ModRegistry one = new ModRegistry();
        one.reportValues("mymod.b", 2, v -> {
            v[0] = 3;
            v[1] = 4.5;
        });
        one.reportValues("mymod.a", 1, v -> v[0] = 9);
        ModRegistry two = new ModRegistry();
        two.reportValues("mymod.a", 1, v -> v[0] = 9);
        two.reportValues("mymod.b", 2, v -> {
            v[0] = 3;
            v[1] = 4.5;
        });
        one.close();
        two.close();
        assertEquals(3, one.reportSize());
        assertEquals(one.fingerprint(), two.fingerprint(), "the same mods: the same layout on every PC");
        double[] out = new double[3];
        one.fillReport(out, null);
        assertArrayEquals(new double[] {9, 3, 4.5}, out);
        ModRegistry other = new ModRegistry();
        other.reportValues("mymod.a", 2, v -> { });
        other.reportValues("mymod.b", 1, v -> { });
        other.close();
        assertEquals(3, other.reportSize());
        assertNotEquals(one.fingerprint(), other.fingerprint(), "other sizes: another layout");
        ModRegistry none = new ModRegistry();
        none.close();
        assertEquals(0, none.fingerprint());
        assertEquals(0, none.reportSize());
    }

    @Test
    void valuesWrittenIntoAReportReadBackForTheirHuman() {
        ModRegistry m = new ModRegistry();
        ModReportValues science = m.reportValues("mymod.science", 2, v -> {
            v[0] = 12;
            v[1] = 0.5;
        });
        m.close();
        ReportLayout layout = new ReportLayout(1, 1, 1, 1, 1, 1, 1, 1, 1, 1).withMods(m.fingerprint(), m.reportSize());
        double[] mods = new double[m.reportSize()];
        m.fillReport(mods, null);
        CityReport r = CityReport.fromBytes(new CityReport(layout, 2, 30, 60, 90, new double[layout.size()], List.of(),
                mods).toBytes(), layout);
        assertEquals(12, r.mod(science.offset));
        assertEquals(0.5, r.mod(science.offset + 1));
    }

    @Test
    void outsideASessionsWorldPartTheLiveCityIsRead() {
        ModRegistry m = new ModRegistry();
        double[] live = {1};
        ModReportValues v = m.reportValues("mymod.live", 1, out -> out[0] = live[0]);
        m.close();
        assertEquals(1, v.get(0, 0));
        live[0] = 5;
        assertEquals(5, v.getI(3, 0), "single player: this PC's city, whatever the slot");
        assertThrows(IllegalArgumentException.class, () -> v.get(0, 1));
    }
}
