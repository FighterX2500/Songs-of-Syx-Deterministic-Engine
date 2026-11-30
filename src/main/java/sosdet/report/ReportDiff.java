package sosdet.report;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Two PCs' city reports for the same step, value by value (N9): the lines of a report desync, each a field, its index
 * and both values. Not in the step: a desync report only.
 */
public final class ReportDiff {

    /** Lines listed at most; a count of the rest follows. */
    public static final int MAX_LINES = 40;

    private ReportDiff() {
    }

    /**
     * What differs between this PC's report {@code ours} and PC {@code pc}'s {@code theirs}, part by part in field
     * order: one line per value, at most {@link #MAX_LINES}; {@code names} names a list's entries. Empty when the two
     * are the same.
     */
    public static List<String> lines(CityReport ours, CityReport theirs, int pc, CitySource names) {
        List<String> out = new ArrayList<>();
        int more = 0;
        String other = "PC " + pc;
        if (ours.faction != theirs.faction || ours.takenAt != theirs.takenAt || ours.appliesAt != theirs.appliesAt) {
            out.add(String.format(Locale.ROOT, "%s: faction %d, taken at %d, applies at %d; %s: %d, %d, %d",
                    ReportParts.NAMES.get(0), ours.faction, ours.takenAt, ours.appliesAt, other, theirs.faction,
                    theirs.takenAt, theirs.appliesAt));
        }
        if (!ours.inputs.equals(theirs.inputs)) {
            out.add(ReportParts.NAMES.get(0) + ": inputs, this PC " + ours.inputs.size() + ", " + other + " "
                    + theirs.inputs.size());
        }
        if (!ours.layout.sameSizes(theirs.layout.sizes())) {
            out.add("the layouts differ: this PC " + java.util.Arrays.toString(ours.layout.sizes()) + ", " + other + " "
                    + java.util.Arrays.toString(theirs.layout.sizes()));
            return out;
        }
        ReportLayout l = ours.layout;
        for (Field f : Field.values()) {
            int from = l.offset(f);
            int n = l.count(f.shape);
            int nj = l.rowLength(f.shape);
            for (int k = 0; k < n; k++) {
                double a = ours.value(from + k);
                double b = theirs.value(from + k);
                if (Double.doubleToRawLongBits(a) == Double.doubleToRawLongBits(b)) {
                    continue;
                }
                if (out.size() >= MAX_LINES) {
                    more++;
                    continue;
                }
                out.add(String.format(Locale.ROOT, "%s: %s%s: this PC %s, %s %s", ReportParts.NAMES.get(ReportParts.of(f)),
                        f, index(f.shape, k, nj, names), number(a), other, number(b)));
            }
        }
        if (more > 0) {
            out.add("and " + more + " more values");
        }
        return out;
    }

    private static String index(Shape s, int k, int nj, CitySource names) {
        if (s.first == null) {
            return "";
        }
        if (s.second == null) {
            return "[" + name(s.first, s.firstAll, k, names) + "]";
        }
        return "[" + name(s.first, s.firstAll, k / nj, names) + ", " + name(s.second, s.secondAll, k % nj, names) + "]";
    }

    /** An entry of a list: "all" for its "all" slot, else the source's name for it. */
    private static String name(Count c, boolean all, int i, CitySource names) {
        if (all) {
            if (i == 0) {
                return "all";
            }
            i--;
        }
        String n = names == null ? null : names.name(c, i);
        return n == null ? Integer.toString(i) : i + " " + n;
    }

    private static String number(double v) {
        return v == Math.rint(v) && Math.abs(v) < 1e15 ? Long.toString((long) v) : Double.toString(v);
    }
}
