package sosdet.report;

import java.io.ByteArrayOutputStream;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import sosdet.hash.HashLog;

/**
 * One city's report to the world (ADR 0005 §2): the city values the world part reads, taken in the city part at one
 * step and read by the world part from a later one, with the inputs the city part made since its last report. Its
 * bytes carry a protocol version; a whole value is written in a few bytes, any other one in 9, and every value reads
 * back bit for bit.
 */
public final class CityReport {

    static final int MAGIC = 0x53444352; // "SDCR"
    /** 7: global event inputs (SOS-125). 6: the next report's first step ({@link #nextAt}, SOS-90). */
    public static final int PROTOCOL_VERSION = 7;

    /** The faction whose city this is. */
    public final int faction;
    /** The step the city part took it at. */
    public final long takenAt;
    /** The first step whose world part reads it. */
    public final long appliesAt;
    /**
     * Its city's promise: no report taken after it applies before this step, so another PC's world part may run up to
     * the step before without waiting for one (SOS-90).
     */
    public final long nextAt;
    final ReportLayout layout;
    private final double[] values;
    /** What the city part did to the world since its last report, in order (B1, B2). */
    public final List<Input> inputs;
    /**
     * Other mods' values (engine ADR 0006), {@link ReportLayout#modSize} of them: written after the inputs, and only
     * when there are any, so a report without mods has the bytes it had before. A report from before the mods read 0.
     */
    private final double[] mods;

    public CityReport(ReportLayout layout, int faction, long takenAt, long appliesAt, double[] values) {
        this(layout, faction, takenAt, appliesAt, values, Collections.emptyList());
    }

    /** A report whose next applies after the least delay ({@link Reports#lastReadableStep}). */
    public CityReport(ReportLayout layout, int faction, long takenAt, long appliesAt, double[] values,
            List<Input> inputs) {
        this(layout, faction, takenAt, appliesAt, Math.max(Reports.lastReadableStep(takenAt), appliesAt) + 1, values,
                inputs);
    }

    public CityReport(ReportLayout layout, int faction, long takenAt, long appliesAt, long nextAt, double[] values,
            List<Input> inputs) {
        this(layout, faction, takenAt, appliesAt, nextAt, values, inputs, new double[layout.modSize()]);
    }

    /** As above, with other mods' values ({@link ReportLayout#modSize}). */
    public CityReport(ReportLayout layout, int faction, long takenAt, long appliesAt, long nextAt, double[] values,
            List<Input> inputs, double[] mods) {
        if (mods.length != layout.modSize()) {
            throw new IllegalArgumentException(
                    "SOSDET: a report of " + mods.length + " mod values, the layout holds " + layout.modSize());
        }
        if (values.length != layout.size()) {
            throw new IllegalArgumentException(
                    "SOSDET: a report of " + values.length + " values, the layout holds " + layout.size());
        }
        if (appliesAt < takenAt) {
            throw new IllegalArgumentException("SOSDET: a report taken at " + takenAt + " applies at " + appliesAt);
        }
        if (nextAt <= appliesAt) {
            throw new IllegalArgumentException("SOSDET: a report applying at " + appliesAt + " promises the next at " + nextAt);
        }
        this.layout = layout;
        this.faction = faction;
        this.takenAt = takenAt;
        this.appliesAt = appliesAt;
        this.nextAt = nextAt;
        this.values = values.clone();
        this.inputs = Collections.unmodifiableList(new ArrayList<>(inputs));
        this.mods = mods.clone();
    }

    /** Other mods' value {@code i} (engine ADR 0006). No allocation. */
    public double mod(int i) {
        return mods[i];
    }

    /** Every mod value into {@code out} (the layout's mod size); a report with fewer (from before the mods) gives 0. */
    public void modsInto(double[] out) {
        int n = Math.min(mods.length, out.length);
        System.arraycopy(mods, 0, out, 0, n);
        java.util.Arrays.fill(out, n, out.length, 0);
    }

    /** Every mod value, a copy. */
    public double[] mods() {
        return mods.clone();
    }

    public double get(Field f, int i) {
        return values[layout.slot(f, i)];
    }

    public double get(Field f, int i, int j) {
        return values[layout.slot(f, i, j)];
    }

    /**
     * Debugging (a desync in the report section): every value, one line each with its field and raw bits, then the
     * inputs, so two PCs' dumps differ at the line that split them.
     */
    public String dump() {
        StringBuilder b = new StringBuilder();
        b.append("report of faction ").append(faction).append(" taken at ").append(takenAt).append(", applies at ")
                .append(appliesAt).append(", next at ").append(nextAt).append('\n');
        for (int i = 0; i < values.length; i++) {
            b.append(layout.label(i)).append(' ').append(values[i]).append(' ')
                    .append(Long.toHexString(Double.doubleToRawLongBits(values[i]))).append('\n');
        }
        for (int i = 0; i < mods.length; i++) {
            b.append("MOD[").append(i).append("] ").append(mods[i]).append(' ')
                    .append(Long.toHexString(Double.doubleToRawLongBits(mods[i]))).append('\n');
        }
        for (Input in : inputs) {
            b.append("input ").append(in.kind).append(' ').append(in.arg).append(' ').append(Arrays.toString(in.data()))
                    .append('\n');
        }
        return b.toString();
    }

    public ReportLayout layout() {
        return layout;
    }

    public byte[] toBytes() {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 + values.length * 2);
        int[] sizes = layout.sizes();
        ByteBuffer head = ByteBuffer.allocate(4 + 4 + 4 + 8 + 8 + 8 + 4 + 4 + sizes.length * 4 + 4);
        head.putInt(MAGIC).putInt(PROTOCOL_VERSION).putInt(faction).putLong(takenAt).putLong(appliesAt).putLong(nextAt)
                .putInt(Field.values().length).putInt(sizes.length);
        for (int n : sizes) {
            head.putInt(n);
        }
        head.putInt(values.length);
        out.write(head.array(), 0, head.position());
        for (double v : values) {
            value(out, v);
        }
        varint(out, inputs.size());
        for (Input in : inputs) {
            varint(out, in.kind.ordinal());
            varint(out, ((long) in.arg << 1) ^ (in.arg >> 31));
            varint(out, in.length());
            out.write(in.raw(), 0, in.length());
        }
        if (mods.length > 0) { // other mods' values: what they are laid out by, their count, each value
            long key = layout.modKey();
            for (int s = 56; s >= 0; s -= 8) {
                out.write((int) (key >>> s));
            }
            varint(out, mods.length);
            for (double v : mods) {
                value(out, v);
            }
        }
        return out.toByteArray();
    }

    /** A whole value in a few bytes, any other in 9. */
    private static void value(ByteArrayOutputStream out, double v) {
        long n = (long) v;
        if (Double.doubleToRawLongBits(v) == Double.doubleToRawLongBits(n) && Math.abs(n) < (1L << 52)) {
            varint(out, ((n << 1) ^ (n >> 63)) << 1); // zigzag, low bit 0: a whole number
        } else {
            varint(out, 1);
            long bits = Double.doubleToRawLongBits(v);
            for (int s = 56; s >= 0; s -= 8) {
                out.write((int) (bits >>> s));
            }
        }
    }

    private static double value(ByteBuffer b) {
        long code = varint(b);
        if ((code & 1) == 0) {
            long z = code >>> 1;
            return (z >>> 1) ^ -(z & 1);
        }
        return Double.longBitsToDouble(b.getLong());
    }

    /** Reads a report back; refused when its version, its fields or its sizes are not this layout's. */
    public static CityReport fromBytes(byte[] bytes, ReportLayout layout) {
        ByteBuffer b = ByteBuffer.wrap(bytes);
        try {
            int magic = b.getInt();
            int version = b.getInt();
            if (magic != MAGIC || version != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("SOSDET: not a city report of version " + PROTOCOL_VERSION
                        + " (magic " + Integer.toHexString(magic) + ", version " + version + ")");
            }
            int faction = b.getInt();
            long takenAt = b.getLong();
            long appliesAt = b.getLong();
            long nextAt = b.getLong();
            int fields = b.getInt();
            int[] sizes = new int[b.getInt()];
            for (int i = 0; i < sizes.length; i++) {
                sizes[i] = b.getInt();
            }
            int missing = trailingOnes(fields);
            if (missing < 0 || !layout.sameSizes(sizes)) {
                throw mismatch(fields, sizes, layout.sizes());
            }
            double[] values = new double[b.getInt()];
            for (int i = 0; i < values.length; i++) {
                values[i] = value(b);
            }
            int n = (int) varint(b);
            List<Input> inputs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int kind = (int) varint(b);
                if (kind < 0 || kind >= InputKind.values().length) {
                    throw new IllegalArgumentException("SOSDET: a city report input of kind " + kind);
                }
                long z = varint(b);
                int arg = (int) ((z >>> 1) ^ -(z & 1));
                byte[] data = new byte[(int) varint(b)];
                b.get(data);
                inputs.add(new Input(InputKind.values()[kind], arg, data));
            }
            double[] mods = new double[layout.modSize()]; // a report from before the mods: they read 0
            if (b.hasRemaining()) {
                long key = b.getLong();
                int count = (int) varint(b);
                if (key != layout.modKey() || count != layout.modSize()) {
                    throw new ReportMismatch("mods", count, layout.modSize(), -1, "SOSDET: a city report of " + count
                            + " mod values laid out by " + Long.toHexString(key) + ", this game has " + layout.modSize()
                            + " laid out by " + Long.toHexString(layout.modKey()) + ": the PCs run other mods");
                }
                for (int i = 0; i < count; i++) {
                    mods[i] = value(b);
                }
            }
            if (b.hasRemaining()) {
                throw new IllegalArgumentException("SOSDET: " + b.remaining() + " bytes after the city report");
            }
            if (missing > 0 && values.length + missing == layout.size()) {
                values = Arrays.copyOf(values, layout.size()); // a report from before the last fields: they read 0
            }
            return new CityReport(layout, faction, takenAt, appliesAt, nextAt, values, inputs, mods);
        } catch (BufferUnderflowException | NegativeArraySizeException e) {
            throw new IllegalArgumentException("SOSDET: city report cut short (" + bytes.length + " bytes)", e);
        }
    }

    /**
     * How many fields a report of {@code fields} lacks, when every one it lacks is of one value at the end of
     * {@link Field} (a report saved before they came, such as a frozen human's: they read 0); -1 when it can't be read.
     */
    static int trailingOnes(int fields) {
        Field[] all = Field.values();
        if (fields < 0 || fields > all.length) {
            return -1;
        }
        for (int i = fields; i < all.length; i++) {
            if (all[i].shape != Shape.ONE || i < TRAILING_FROM) {
                return -1;
            }
        }
        return all.length - fields;
    }

    /** The first field a report may lack: those from it on were added after reports were first saved (SOS-193). */
    private static final int TRAILING_FROM = Field.CAPITAL_WALLS.ordinal();

    /** {@code d} in [0, 1] rounded to hundredths, so a value read and drawn alike everywhere stays one of 101. */
    public static double hundredths(double d) {
        return Math.round(Math.max(0, Math.min(1, d)) * 100) / 100.0;
    }

    /** A report of other sizes than {@code ours}: the first that differs names the mismatch (SOS-159). */
    private static ReportMismatch mismatch(int fields, int[] theirs, int[] ours) {
        String message = "SOSDET: a city report of " + fields + " fields and sizes " + Arrays.toString(theirs)
                + ", this game has " + Field.values().length + " and " + Arrays.toString(ours);
        if (fields != Field.values().length || theirs.length != ours.length) {
            return new ReportMismatch("fields", fields, Field.values().length, -1, message);
        }
        int i = 0;
        while (theirs[i] == ours[i]) {
            i++;
        }
        return new ReportMismatch(Count.values()[i].name(), theirs[i], ours[i], -1, message);
    }

    private static void varint(ByteArrayOutputStream out, long v) {
        while ((v & ~0x7FL) != 0) {
            out.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static long varint(ByteBuffer b) {
        long v = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            byte x = b.get();
            v |= (long) (x & 0x7F) << shift;
            if (x >= 0) {
                return v;
            }
        }
        throw new IllegalArgumentException("SOSDET: a city report value of more than 10 bytes");
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof CityReport)) {
            return false;
        }
        CityReport r = (CityReport) o;
        if (r.faction != faction || r.takenAt != takenAt || r.appliesAt != appliesAt || r.nextAt != nextAt
                || r.values.length != values.length
                || !r.layout.sameSizes(layout.sizes()) || !Arrays.equals(r.mods, mods)) {
            return false;
        }
        for (int i = 0; i < values.length; i++) {
            if (Double.doubleToRawLongBits(r.values[i]) != Double.doubleToRawLongBits(values[i])) {
                return false;
            }
        }
        return r.inputs.equals(inputs);
    }

    /** The report's step and every value's bits, for the state hash. */
    public long hash() {
        long h = HashLog.mix(HashLog.mix(HashLog.mix(HashLog.start(), faction), takenAt), appliesAt);
        for (double v : values) {
            h = HashLog.mix(h, Double.doubleToRawLongBits(v));
        }
        for (Input in : inputs) {
            h = HashLog.mix(HashLog.mix(HashLog.mix(h, in.kind.ordinal()), in.arg), in.raw(), 0, in.length());
        }
        for (double v : mods) { // none without other mods: the hash as before
            h = HashLog.mix(h, Double.doubleToRawLongBits(v));
        }
        return h;
    }

    @Override
    public int hashCode() {
        return 31 * Long.hashCode(appliesAt) + Arrays.hashCode(values);
    }
}
