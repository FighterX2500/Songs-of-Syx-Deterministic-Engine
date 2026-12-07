package sosdet.ext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import sosdet.hash.HashLog;

/**
 * The mods' crossing totals ({@link ModCrossing}) of one game, per row: a city's totals sent (one row, the city's state)
 * or the totals the world applied for each human slot (one row per slot, world state). Plain Java; the game adapter
 * saves its bytes.
 *
 * <p>The bytes name each crossing by its key, so a save made with other crossings loads: a key this game lacks is
 * dropped, a key the save lacks starts at 0, and a counter past either size is dropped or starts at 0.
 */
public final class CrossingBook {

    /** 1: the first. */
    static final int VERSION = 1;
    private static final int MAGIC = 0x53444d43; // "SDMC"

    private final ModCrossing[] crossings;
    /** Where each crossing's counters start in a row. */
    private final int[] start;
    private final long[][] totals;

    /** A book of {@code rows} rows for the registry's crossings, all 0; the registry must be closed. */
    public CrossingBook(ModRegistry registry, int rows) {
        crossings = registry.crossings();
        start = new int[crossings.length];
        int width = 0;
        for (int k = 0; k < crossings.length; k++) {
            start[k] = width;
            width += crossings[k].size();
        }
        totals = new long[rows][width];
    }

    public int rows() {
        return totals.length;
    }

    /** Counter {@code i} of the crossing at {@code place} (key order) in {@code row}. */
    public long get(int row, int place, int i) {
        return totals[row][at(place, i)];
    }

    public void set(int row, int place, int i, long total) {
        totals[row][at(place, i)] = total;
    }

    /** Adds to a counter; fails past {@link ModRegistry#MAX_TOTAL}, which no report could carry. */
    public long add(int row, int place, int i, long amount) {
        int k = at(place, i);
        long v = totals[row][k] + amount;
        if (v > ModRegistry.MAX_TOTAL || v < totals[row][k]) {
            throw new IllegalStateException("SOSDET: crossing " + crossings[place].key() + " counter " + i
                    + " would pass " + ModRegistry.MAX_TOTAL);
        }
        totals[row][k] = v;
        return v;
    }

    private int at(int place, int i) {
        return start[place] + i;
    }

    /** Mixes every total into {@code h}, row by row. No allocation. */
    public long hash(long h) {
        for (long[] row : totals) {
            for (long v : row) {
                h = HashLog.mix(h, v);
            }
        }
        return h;
    }

    public void clear() {
        for (long[] row : totals) {
            java.util.Arrays.fill(row, 0);
        }
    }

    /** Its version, its rows, then each crossing's key and size and the rows that hold anything. */
    public byte[] toBytes() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(totals.length);
            out.writeInt(crossings.length);
            for (int k = 0; k < crossings.length; k++) {
                out.writeUTF(crossings[k].key());
                out.writeInt(crossings[k].size());
                int used = 0;
                for (long[] row : totals) {
                    used += any(row, k) ? 1 : 0;
                }
                out.writeInt(used);
                for (int r = 0; r < totals.length; r++) {
                    if (!any(totals[r], k)) {
                        continue;
                    }
                    out.writeInt(r);
                    for (int i = 0; i < crossings[k].size(); i++) {
                        out.writeLong(totals[r][at(k, i)]);
                    }
                }
            }
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("SOSDET: cannot write the crossing totals", e);
        }
    }

    private boolean any(long[] row, int place) {
        for (int i = 0; i < crossings[place].size(); i++) {
            if (row[at(place, i)] != 0) {
                return true;
            }
        }
        return false;
    }

    /** Replaces every total with what {@link #toBytes} wrote; throws on any other bytes. */
    public void fromBytes(byte[] b) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(b));
        if (in.readInt() != MAGIC) {
            throw new IOException("SOSDET: not the mods' crossing totals");
        }
        int version = in.readInt();
        if (version != VERSION) {
            throw new IOException("SOSDET: crossing totals of version " + version + ", this engine reads " + VERSION);
        }
        int rows = in.readInt();
        if (rows != totals.length) {
            throw new IOException("SOSDET: crossing totals of " + rows + " rows, this game keeps " + totals.length);
        }
        clear();
        int n = in.readInt();
        for (int k = 0; k < n; k++) {
            String key = in.readUTF();
            int size = in.readInt();
            int used = in.readInt();
            int place = place(key);
            for (int u = 0; u < used; u++) {
                int r = in.readInt();
                if (r < 0 || r >= rows) {
                    throw new IOException("SOSDET: crossing " + key + " totals for row " + r);
                }
                for (int i = 0; i < size; i++) {
                    long v = in.readLong();
                    if (place >= 0 && i < crossings[place].size()) {
                        totals[r][at(place, i)] = v;
                    }
                }
            }
        }
        if (in.available() > 0) {
            throw new IOException("SOSDET: " + in.available() + " bytes after the crossing totals");
        }
    }

    private int place(String key) {
        for (int k = 0; k < crossings.length; k++) {
            if (crossings[k].key().equals(key)) {
                return k;
            }
        }
        return -1;
    }
}
