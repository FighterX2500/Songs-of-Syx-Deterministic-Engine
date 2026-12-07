package sosdet.game.cmd;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The world state the debug panels' entries made that the game's own save doesn't hold (plan 0024): the boosters the
 * booster entries added, and the light test's time of day. It is saved with the world (section {@code SOSDET_DEBUG}), so
 * a resume, a hot-join, a resync and a view carry it, and every PC that loads it puts the boosters and the time of day
 * back. Plain Java, no game classes; its codec starts with a format version.
 *
 * <p>The city's debug flags ({@code comp debug}, {@code crimes_test_toggle}) are the city's, saved with the city
 * ({@link #cityBytes}).
 */
public final class DebugBook {

    static final int VERSION = 1;
    static final int CITY_VERSION = 1;

    /** The booster's source icon as the entry made it: 0 the admin icon, 1 cancel, 2 expand. */
    static final int ICON_ADMIN = 0;
    static final int ICON_CANCEL = 1;
    static final int ICON_EXPAND = 2;

    /** One booster added: its boostable's key, the human it is worth 1 for, its range, its source's name and icon. */
    record Boost(String boostable, int human, double from, double to, boolean mul, String source, int icon) {

        /** The same booster: the same boostable, human and range. */
        boolean sameAs(Boost o) {
            return boostable.equals(o.boostable) && human == o.human && from == o.from && to == o.to && mul == o.mul;
        }
    }

    /** The light test's time of day, 0 to 300; -1 for the game's own. */
    private int light = -1;
    private final List<Boost> boosts = new ArrayList<>();

    int light() {
        return light;
    }

    void light(int value) {
        if (value < -1 || value > 300) {
            throw new IllegalArgumentException("SOSDET: a light test time of " + value);
        }
        light = value;
    }

    void add(Boost b) {
        boosts.add(b);
    }

    List<Boost> boosts() {
        return Collections.unmodifiableList(boosts);
    }

    /** How many of the boosters up to and including index {@code i} are {@code boosts().get(i)}'s same booster. */
    int sameUpTo(int i) {
        int n = 0;
        for (int j = 0; j <= i; j++) {
            if (boosts.get(j).sameAs(boosts.get(i))) {
                n++;
            }
        }
        return n;
    }

    public byte[] toBytes() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(VERSION);
            out.writeInt(light);
            out.writeInt(boosts.size());
            for (Boost b : boosts) {
                out.writeUTF(b.boostable);
                out.writeInt(b.human);
                out.writeDouble(b.from);
                out.writeDouble(b.to);
                out.writeBoolean(b.mul);
                out.writeUTF(b.source);
                out.writeInt(b.icon);
            }
        } catch (IOException e) {
            throw new IllegalStateException("SOSDET: cannot write the debug book", e);
        }
        return bytes.toByteArray();
    }

    public static DebugBook fromBytes(byte[] v) throws IOException {
        DebugBook book = new DebugBook();
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(v))) {
            int version = in.readInt();
            if (version != VERSION) {
                throw new IOException("SOSDET: a debug book of format " + version + ", not " + VERSION);
            }
            int light = in.readInt();
            if (light < -1 || light > 300) {
                throw new IOException("SOSDET: a debug book with a light test time of " + light);
            }
            book.light(light);
            int n = in.readInt();
            if (n < 0 || n > v.length) {
                throw new IOException("SOSDET: a debug book of " + n + " boosters");
            }
            for (int i = 0; i < n; i++) {
                book.add(new Boost(in.readUTF(), in.readInt(), in.readDouble(), in.readDouble(), in.readBoolean(),
                        in.readUTF(), in.readInt()));
            }
            if (in.available() > 0) {
                throw new IOException("SOSDET: a debug book with " + in.available() + " bytes left over");
            }
        }
        return book;
    }

    /** The city's debug flags: {@code comp debug}'s and {@code crimes_test_toggle}'s, with their format version. */
    public static byte[] cityBytes(boolean compDebug, boolean crimeDebug) {
        return new byte[] {CITY_VERSION, (byte) (compDebug ? 1 : 0), (byte) (crimeDebug ? 1 : 0)};
    }

    /** The flags {@link #cityBytes} wrote: {@code [compDebug, crimeDebug]}. */
    public static boolean[] cityFromBytes(byte[] v) throws IOException {
        if (v.length != 3 || v[0] != CITY_VERSION || (v[1] & ~1) != 0 || (v[2] & ~1) != 0) {
            throw new IOException("SOSDET: city debug flags of " + v.length + " bytes, format " + (v.length > 0 ? v[0] : -1));
        }
        return new boolean[] {v[1] == 1, v[2] == 1};
    }
}
