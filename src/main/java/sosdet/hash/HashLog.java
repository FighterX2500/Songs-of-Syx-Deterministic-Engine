package sosdet.hash;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import sosdet.report.ReportParts;

/**
 * The state hash (hook B13): every {@link #interval()} steps, at the end of the step, a hash of the battle state in
 * named sections, kept for the last {@link #RING} hashes. Other PCs' hashes come in as bytes and are compared at the
 * same steps; the first difference is kept as a {@link Desync}.
 *
 * <p>The hashes as bytes: a header (magic, format version, interval, sections, divisions), then one record per hash:
 * step, epoch, the PC's capacity (steps a second it could run, -1 unknown; SOS-94), total, the sections, the world
 * section's {@link #WORLD_PARTS} running hashes (SOS-250), the report section's {@link #REPORT_PARTS} part hashes
 * (N9), the city section's {@link #interval()} x {@link #CITY_SLOTS} part hashes, one hash per division's soldiers.
 * The epoch counts resyncs: hashes taken before the last resync are never compared with those taken after it. After a
 * desync a PC also sends one detail record ({@link #detailOut}): the marker {@link #DETAIL} in place of a step, the
 * epoch, the desync's step, a length and the bytes the engine gave, so the other PCs can show both PCs' values.
 *
 * <p>The city section (a shared city, co-op; engine ADR 0005): the city's save data is cut into parts, and at the end
 * of every step the source hashes the parts whose number is the step's remainder by the interval ({@link #cityStep}),
 * so every record covers the whole city once. A record carries each step's parts since the record before, up to
 * {@link #CITY_SLOTS} a step (the last slot holds the rest of that step's parts), 0 for a step this PC didn't hash in
 * this epoch; the first slot that differs names the part ({@link Desync#cityStep}, {@link Desync#citySlot}).
 *
 * <p>Taking a hash ({@link #take}) and a city step run in the step: no allocation, except once for the ring and on a
 * desync.
 */
public final class HashLog {

    /** Steps between hashes by default: 0.5 s. */
    public static final int DEFAULT_INTERVAL = 30;
    /** Hashes kept for comparing with late ones: 32 s at the default interval. */
    public static final int RING = 64;
    /** The clock section's counters, kept for a desync report: world draws, AI log entries applied, the commanders. */
    public static final int CLOCK_PARTS = 3;

    public static final int CLOCK = 0;
    public static final int SOLDIERS = 1;
    public static final int DIVISIONS = 2;
    public static final int PROJECTILES = 3;
    public static final int ENTITIES = 4;
    /** The world map: armies, region owners, faction credits, stances and overlords (SOS-35, SOS-46), the raiders (SOS-38). */
    public static final int WORLD = 5;
    /** The city report the world part reads (ADR 0005 §2, SOS-38). */
    public static final int REPORT = 6;
    /** A shared city's save data, one part a step (engine ADR 0005); 0 in own-city mode. */
    public static final int CITY = 7;
    public static final int SECTIONS = 8;
    /** City parts a step carried one by one in a record; a step's parts past the last slot share it. */
    public static final int CITY_SLOTS = 4;
    static final String[] SECTION_NAMES = {"clock", "soldiers", "divisions", "projectiles", "entities", "world",
            "report", "city"};
    /**
     * The world section's parts, in the order it hashes them (SOS-250). Each record carries the running hash after
     * each, so the first that differs is where the world first went differently; every later part differs with it.
     */
    public static final List<String> WORLD_PART_NAMES = List.of("armies", "entities", "region owners",
            "factions and stances", "NPC relations per human", "raiders", "events per human",
            "deals and tariffs between humans", "NPC production boosts", "NPC stocks", "region populations", "NPC courts",
            "global events", "calendar");
    public static final int WORLD_PARTS = WORLD_PART_NAMES.size();
    /** The report section's parts ({@link ReportParts}, N9): each record carries each part's own hash. */
    public static final int REPORT_PARTS = ReportParts.COUNT;
    private static final long[] NO_REPORT_PARTS = new long[REPORT_PARTS];
    /** In place of a step: a detail record (N9). */
    static final long DETAIL = Long.MIN_VALUE;

    // 11: the city section and its steps (engine ADR 0005); 10: the report section's parts and detail records (N9);
    // 9: the world section's parts (SOS-250); 8: each record carries its PC's capacity (SOS-94)
    static final int FORMAT_VERSION = 11;
    static final int MAGIC = 0x53444853; // "SDHS"
    static final int HEADER_BYTES = 4 * 5;
    static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;
    private static final long WIDE_PRIME = 0x9e3779b97f4a7c15L;
    private static final long WIDE_B = 0x632be59bd9b4e019L;
    private static final long WIDE_C = 0x85ebca77c2b2ae63L;
    private static final long WIDE_D = 0xc2b2ae3d27d4eb4fL;
    private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private int interval = DEFAULT_INTERVAL;
    private boolean worldOnly;
    private int divisions = -1;
    // the ring, allocated at the first hash
    private long[] steps;
    private long[][] clockParts;
    private long[][] sections;
    private long[][] worldParts;
    private long[][] reportParts;
    /** Per record, each step's city parts since the record before, oldest first, CITY_SLOTS a step (0: not hashed). */
    private long[][] citySteps;
    /** The city parts of the steps since the last record, CITY_SLOTS at (step % interval), with the step they were taken at. */
    private long[] cityWindow;
    private long[] cityWindowStep;
    /** One step's city parts, as the source fills them. */
    private final long[] cityParts = new long[CITY_SLOTS];
    private long cityNanos;
    private long cityMaxNanos;
    private long cityTaken;
    private long[][] divisionHashes;
    private int taken;
    private long lastStep;
    private int epoch;
    /** This PC's capacity, written with each hash (SOS-94). */
    private int capacity = -1;

    private ByteBuffer out;
    private boolean headerWritten;
    /** This PC's detail record until {@link #out} sends it, and whether this epoch's desync has had one (N9). */
    private byte[] detailPending;
    private boolean detailSent;
    private final List<Remote> remotes = new ArrayList<>();
    private Desync desync;

    private long compared;
    private long missed;
    private long totalNanos;
    private long maxNanos;

    /** FNV-1a over the eight bytes of a value. */
    public static long mix(long h, long v) {
        for (int b = 0; b < 8; b++) {
            h ^= (v >>> (8 * b)) & 0xff;
            h *= FNV_PRIME;
        }
        return h;
    }

    /** FNV-1a over bytes. */
    public static long mix(long h, byte[] bytes, int from, int to) {
        for (int i = from; i < to; i++) {
            h ^= bytes[i] & 0xff;
            h *= FNV_PRIME;
        }
        return h;
    }

    /**
     * A fast hash over bytes, for the city's save data (megabytes): four lanes of eight little-endian bytes, each a
     * multiply and a shift, then the tail and the length. Integer arithmetic only, the same on every PC.
     */
    public static long mixWide(long h, byte[] bytes, int from, int to) {
        long a = h;
        long b = h ^ WIDE_B;
        long c = h ^ WIDE_C;
        long d = h ^ WIDE_D;
        int i = from;
        for (; i + 32 <= to; i += 32) {
            a = wide(a, (long) LONGS.get(bytes, i));
            b = wide(b, (long) LONGS.get(bytes, i + 8));
            c = wide(c, (long) LONGS.get(bytes, i + 16));
            d = wide(d, (long) LONGS.get(bytes, i + 24));
        }
        for (; i + 8 <= to; i += 8) {
            a = wide(a, (long) LONGS.get(bytes, i));
        }
        long t = 0;
        for (int s = 0; i < to; i++, s += 8) {
            t |= (bytes[i] & 0xffL) << s;
        }
        return mix(mix(mix(mix(mix(mix(FNV_OFFSET, a), b), c), d), t), to - from);
    }

    private static long wide(long h, long v) {
        h = (h ^ v) * WIDE_PRIME;
        return h ^ (h >>> 31);
    }

    public static long start() {
        return FNV_OFFSET;
    }

    // ------------------------------------------------------------ taking hashes (simulation thread)

    /** Hash every this many steps; before the first hash only. */
    public void every(int steps) {
        if (steps < 1) {
            throw new IllegalArgumentException("SOSDET: hash interval " + steps);
        }
        if (taken > 0) {
            throw new IllegalStateException("SOSDET: the hash interval is set before the first hash (" + taken + " taken)");
        }
        interval = steps;
    }

    public int interval() {
        return interval;
    }

    /**
     * Own-city mode (ADR 0005 §1): each PC's city is its own, so the city's sections (soldiers, divisions,
     * projectiles, entities) are left out, and every PC compares the world, the report and the clock only.
     */
    public void worldOnly(boolean on) {
        worldOnly = on;
    }

    /**
     * A shared city's step (engine ADR 0005): at the end of {@code step}, after its last change and before {@link #take},
     * the source hashes that step's parts of the city. Nothing in own-city mode.
     */
    public void cityStep(long step, StateSource source) {
        if (worldOnly) {
            return;
        }
        long t0 = System.nanoTime();
        if (cityWindow == null) {
            cityWindow = new long[interval * CITY_SLOTS];
            cityWindowStep = new long[interval];
            Arrays.fill(cityWindowStep, -1);
        }
        int i = (int) (step % interval);
        Arrays.fill(cityParts, 0);
        source.city(step, interval, cityParts);
        System.arraycopy(cityParts, 0, cityWindow, i * CITY_SLOTS, CITY_SLOTS);
        cityWindowStep[i] = step;
        long nanos = System.nanoTime() - t0;
        cityNanos += nanos;
        cityMaxNanos = Math.max(cityMaxNanos, nanos);
        cityTaken++;
    }

    public boolean due(long step) {
        return step > 0 && step % interval == 0;
    }

    /**
     * Hashes the state at the end of {@code step}; {@code clock} is the engine's own counters, already mixed, and
     * {@code report} the city report in force.
     */
    public void take(long step, long clock, long[] parts, long report, StateSource source) {
        take(step, clock, parts, report, NO_REPORT_PARTS, source);
    }

    /** As above, with the hash of each part of the report section ({@link ReportParts}, N9). */
    public void take(long step, long clock, long[] parts, long report, long[] reportParts, StateSource source) {
        long t0 = System.nanoTime();
        if (steps == null) {
            allocate(source.divisions());
        }
        int slot = taken % RING;
        long[] sec = sections[slot];
        long[] div = divisionHashes[slot];
        Arrays.fill(div, FNV_OFFSET);
        sec[CLOCK] = clock;
        System.arraycopy(parts, 0, clockParts[slot], 0, parts.length);
        sec[REPORT] = report;
        System.arraycopy(reportParts, 0, this.reportParts[slot], 0, REPORT_PARTS);
        source.hash(sec, div, worldParts[slot]);
        sec[CITY] = cityRecord(step, citySteps[slot]);
        if (worldOnly) {
            Arrays.fill(div, FNV_OFFSET);
            sec[DIVISIONS] = 0;
            sec[PROJECTILES] = 0;
            sec[ENTITIES] = 0;
            Arrays.fill(citySteps[slot], 0);
            sec[CITY] = 0;
        }
        long soldiers = FNV_OFFSET;
        for (long d : div) {
            soldiers = mix(soldiers, d);
        }
        sec[SOLDIERS] = soldiers;
        steps[slot] = step;
        taken++;
        lastStep = step;
        writeRecord(slot);
        for (int i = 0; i < remotes.size(); i++) {
            Remote r = remotes.get(i);
            if (taken == 1) {
                drain(r); // records that came before this PC's first hash, when their size was not known yet
            }
            compareWaiting(r);
        }
        long nanos = System.nanoTime() - t0;
        totalNanos += nanos;
        maxNanos = Math.max(maxNanos, nanos);
    }

    /** Each step's city parts since the last record into {@code out}, oldest first; returns their hash. */
    private long cityRecord(long step, long[] out) {
        long h = FNV_OFFSET;
        for (int k = 0; k < interval; k++) {
            long at = step - interval + 1 + k;
            int i = (int) (at % interval);
            boolean hashed = cityWindow != null && cityWindowStep[i] == at;
            for (int c = 0; c < CITY_SLOTS; c++) {
                out[k * CITY_SLOTS + c] = hashed ? cityWindow[i * CITY_SLOTS + c] : 0;
                h = mix(h, out[k * CITY_SLOTS + c]);
            }
        }
        return h;
    }

    private void allocate(int divs) {
        if (divs < 0) {
            throw new IllegalArgumentException("SOSDET: " + divs + " divisions");
        }
        divisions = divs;
        steps = new long[RING];
        sections = new long[RING][SECTIONS];
        worldParts = new long[RING][WORLD_PARTS];
        reportParts = new long[RING][REPORT_PARTS];
        citySteps = new long[RING][interval * CITY_SLOTS];
        clockParts = new long[RING][CLOCK_PARTS];
        divisionHashes = new long[RING][divs];
        out = ByteBuffer.allocate(HEADER_BYTES + RING * recordBytes());
    }

    /** The total hash at a step still in the ring. */
    public long total(long step) {
        int slot = slotOf(step);
        if (slot < 0) {
            throw new IllegalArgumentException("SOSDET: no hash for step " + step + " (hashed every " + interval
                    + " steps, the last " + RING + " kept; last " + lastStep + ")");
        }
        return total(sections[slot]);
    }

    private static long total(long[] sec) {
        long h = FNV_OFFSET;
        for (long s : sec) {
            h = mix(h, s);
        }
        return h;
    }

    private int slotOf(long step) {
        if (steps == null || !due(step) || step > lastStep) {
            return -1;
        }
        long back = (lastStep - step) / interval;
        if (back >= Math.min(taken, RING)) {
            return -1;
        }
        int slot = (int) ((taken - 1 - back) % RING);
        return steps[slot] == step ? slot : -1;
    }

    // ------------------------------------------------------------ the hashes as bytes

    private int recordBytes() {
        return 8 + 4 + 4 + 8 + 8 * SECTIONS + 8 * WORLD_PARTS + 8 * REPORT_PARTS + 8 * interval * CITY_SLOTS
                + 8 * divisions;
    }

    /** The hashes taken since the last call (the header first); empty before the first hash. */
    public byte[] out() {
        if (steps == null) {
            return new byte[0];
        }
        byte[] bytes = Arrays.copyOf(out.array(), out.position());
        out.clear();
        if (detailPending != null) {
            byte[] both = Arrays.copyOf(bytes, bytes.length + detailPending.length);
            System.arraycopy(detailPending, 0, both, bytes.length, detailPending.length);
            detailPending = null;
            return both;
        }
        return bytes;
    }

    /**
     * True once this PC has found a desync whose report section differs and has not sent its detail yet: the engine
     * then hands over the city reports it hashed at the desync's step ({@link #detailOut}). Between steps.
     */
    public boolean detailDue() {
        return desync != null && !detailSent && desync.reportDiffers();
    }

    /** This PC's detail of its desync, sent with the next {@link #out} (N9). Between steps. */
    public void detailOut(byte[] bytes) {
        if (desync == null) {
            throw new IllegalStateException("SOSDET: a desync detail with no desync");
        }
        ByteBuffer b = ByteBuffer.allocate(8 + 4 + 8 + 4 + bytes.length);
        b.putLong(DETAIL).putInt(epoch).putLong(desync.step).putInt(bytes.length).put(bytes);
        detailPending = b.array();
        detailSent = true;
    }

    /** Another PC's detail of its desync at {@code step} in this epoch (N9), or null until it comes. */
    public byte[] detailFrom(int pc, long step) {
        for (int i = 0; i < remotes.size(); i++) {
            Remote r = remotes.get(i);
            if (r.pc == pc) {
                return r.detail != null && r.detailStep == step && r.detailEpoch == epoch ? r.detail : null;
            }
        }
        return null;
    }

    private void writeRecord(int slot) {
        if (!headerWritten) {
            out.putInt(MAGIC).putInt(FORMAT_VERSION).putInt(interval).putInt(SECTIONS).putInt(divisions);
            headerWritten = true;
        }
        if (out.remaining() < recordBytes()) {
            return; // nobody has read this PC's hashes for a whole ring (single player): they count as missed there
        }
        out.putLong(steps[slot]).putInt(epoch).putInt(capacity).putLong(total(sections[slot]));
        for (long s : sections[slot]) {
            out.putLong(s);
        }
        for (long p : worldParts[slot]) {
            out.putLong(p);
        }
        for (long p : reportParts[slot]) {
            out.putLong(p);
        }
        for (long c : citySteps[slot]) {
            out.putLong(c);
        }
        for (long d : divisionHashes[slot]) {
            out.putLong(d);
        }
    }

    /** Another PC's hashes, in any pieces; each is compared as soon as this PC has the same step. */
    public void in(int pc, byte[] bytes) {
        Remote r = remote(pc);
        r.add(bytes);
        drain(r);
    }

    /** Compares (or keeps for later) every whole record of this PC's that has arrived. */
    private void drain(Remote r) {
        long[] rec;
        while ((rec = r.next()) != null) {
            r.reached = Math.max(r.reached, rec[0]);
            if (rec[1] < epoch) {
                continue; // taken before the last resync
            }
            if (rec[0] > lastStep || rec[1] > epoch) {
                r.waiting.add(rec); // this PC hasn't got there yet (or hasn't loaded the resync yet)
            } else {
                compare(r.pc, rec);
            }
        }
    }

    /** This PC's capacity, in steps a second (-1 unknown), for the hashes it takes from now on (SOS-94). */
    public void ownCapacity(int stepsPerSecond) {
        capacity = stepsPerSecond;
    }

    /** Another PC's capacity from its last record, or -1 before the first (SOS-94). */
    public long capacityOf(int pc) {
        for (int i = 0; i < remotes.size(); i++) {
            if (remotes.get(i).pc == pc) {
                return remotes.get(i).capacity;
            }
        }
        return -1;
    }

    /** The last step another PC's hashes have reached, or -1 before its first or before this PC's own first hash. */
    public long reached(int pc) {
        for (int i = 0; i < remotes.size(); i++) {
            if (remotes.get(i).pc == pc) {
                return remotes.get(i).reached;
            }
        }
        return -1;
    }

    private Remote remote(int pc) {
        for (Remote r : remotes) {
            if (r.pc == pc) {
                return r;
            }
        }
        Remote r = new Remote(pc);
        remotes.add(r);
        return r;
    }

    private void compareWaiting(Remote r) {
        while (!r.waiting.isEmpty()) {
            long[] rec = r.waiting.peekFirst();
            if (rec[1] < epoch) {
                r.waiting.pollFirst();
            } else if (rec[1] == epoch && rec[0] <= lastStep) {
                compare(r.pc, r.waiting.pollFirst());
            } else {
                return;
            }
        }
    }

    private void compare(int pc, long[] rec) {
        int slot = slotOf(rec[0]);
        if (slot < 0) {
            missed++; // older than the ring, or a step this PC never hashed
            return;
        }
        compared++;
        if (desync != null || rec[2] == total(sections[slot])) {
            return;
        }
        long[] remoteSections = Arrays.copyOfRange(rec, 3, 3 + SECTIONS);
        long[] remoteParts = Arrays.copyOfRange(rec, 3 + SECTIONS, 3 + SECTIONS + WORLD_PARTS);
        int at = 3 + SECTIONS + WORLD_PARTS;
        long[] remoteReport = Arrays.copyOfRange(rec, at, at + REPORT_PARTS);
        at += REPORT_PARTS;
        long cityStep = -1;
        int citySlot = -1;
        for (int k = 0; k < interval * CITY_SLOTS && cityStep < 0; k++) {
            if (citySteps[slot][k] != rec[at + k]) {
                cityStep = rec[0] - interval + 1 + k / CITY_SLOTS;
                citySlot = k % CITY_SLOTS;
            }
        }
        at += interval * CITY_SLOTS;
        int[] diff = new int[divisions];
        int n = 0;
        for (int d = 0; d < divisions; d++) {
            if (divisionHashes[slot][d] != rec[at + d]) {
                diff[n++] = d;
            }
        }
        desync = new Desync(rec[0], pc, lastStep, sections[slot], remoteSections, Arrays.copyOf(diff, n), clockParts[slot],
                worldParts[slot], remoteParts, reportParts[slot], remoteReport, cityStep, citySlot);
    }

    /** One other PC's incoming hashes: bytes not yet read, and records for steps this PC has not reached. */
    private final class Remote {
        final int pc;
        ByteBuffer in = ByteBuffer.allocate(1 << 12);
        boolean headerRead;
        int theirDivisions;
        final ArrayDeque<long[]> waiting = new ArrayDeque<>();
        long reached = -1;
        int capacity = -1;
        /** Its latest detail record (N9): the bytes, its desync's step and its epoch. */
        byte[] detail;
        long detailStep = -1;
        int detailEpoch = -1;

        Remote(int pc) {
            this.pc = pc;
        }

        void add(byte[] bytes) {
            if (in.remaining() < bytes.length) {
                ByteBuffer bigger = ByteBuffer.allocate(Math.max(in.capacity() * 2, in.position() + bytes.length));
                in.flip();
                bigger.put(in);
                in = bigger;
            }
            in.put(bytes);
        }

        /**
         * The next whole record (step, epoch, total, sections, world parts, report parts, city parts, divisions), or
         * null. A detail record before it is kept as this PC's {@link #detail}.
         */
        long[] next() {
            in.flip();
            try {
                if (!headerRead) {
                    if (in.remaining() < HEADER_BYTES) {
                        return null;
                    }
                    readHeader();
                }
                if (divisions < 0) {
                    return null; // records are compared once this PC took its own first hash
                }
                if (theirDivisions != divisions) {
                    throw new IllegalStateException("SOSDET: PC " + pc + " has " + theirDivisions + " divisions, this PC "
                            + divisions);
                }
                while (in.remaining() >= 8 && in.getLong(in.position()) == DETAIL) {
                    if (in.remaining() < 24 || in.remaining() < 24 + in.getInt(in.position() + 20)) {
                        return null;
                    }
                    in.getLong();
                    detailEpoch = in.getInt();
                    detailStep = in.getLong();
                    detail = new byte[in.getInt()];
                    in.get(detail);
                }
                if (in.remaining() < recordBytes()) {
                    return null;
                }
                long[] rec = new long[3 + SECTIONS + WORLD_PARTS + REPORT_PARTS + interval * CITY_SLOTS + divisions];
                rec[0] = in.getLong();
                rec[1] = in.getInt();
                capacity = in.getInt();
                for (int i = 2; i < rec.length; i++) {
                    rec[i] = in.getLong();
                }
                return rec;
            } finally {
                in.compact();
            }
        }

        private void readHeader() {
            int magic = in.getInt();
            int version = in.getInt();
            int theirInterval = in.getInt();
            int theirSections = in.getInt();
            theirDivisions = in.getInt();
            if (magic != MAGIC || version != FORMAT_VERSION) {
                throw new IllegalStateException("SOSDET: PC " + pc + " sent hashes not of format " + FORMAT_VERSION
                        + " (magic " + Integer.toHexString(magic) + ", version " + version + ")");
            }
            if (theirInterval != interval || theirSections != SECTIONS) {
                throw new IllegalStateException("SOSDET: PC " + pc + " hashes every " + theirInterval + " steps in "
                        + theirSections + " sections; this PC every " + interval + " in " + SECTIONS);
            }
            headerRead = true;
        }
    }

    // ------------------------------------------------------------ resync (B14)

    /**
     * A resync at {@code step}: this PC's hashes after it are dropped (a peer that had run ahead hashes those steps
     * again), the desync is forgotten, and from now on only hashes of the new epoch are compared.
     */
    public void rewind(long step, int newEpoch) {
        if (newEpoch <= epoch) {
            throw new IllegalArgumentException("SOSDET: resync epoch " + newEpoch + " after epoch " + epoch);
        }
        while (taken > 0 && steps[(taken - 1) % RING] > step) {
            taken--;
        }
        lastStep = step;
        epoch = newEpoch;
        desync = null;
        detailPending = null;
        detailSent = false;
        if (cityWindowStep != null) {
            Arrays.fill(cityWindowStep, -1); // the steps up to the resync ran before its load: hashed again from it on
        }
        for (int i = 0; i < remotes.size(); i++) {
            compareWaiting(remotes.get(i)); // drops what is older than the new epoch
        }
    }

    public int epoch() {
        return epoch;
    }

    // ------------------------------------------------------------ results and counts

    /** The first step that differed from another PC, or null. */
    public Desync desync() {
        return desync;
    }

    public long taken() {
        return taken;
    }

    /** Other PCs' hashes compared with this PC's. */
    public long compared() {
        return compared;
    }

    /** Other PCs' hashes that came too late to compare (older than the ring). */
    public long missed() {
        return missed;
    }

    public double meanMs() {
        return taken == 0 ? 0 : totalNanos / 1e6 / taken;
    }

    public double maxMs() {
        return maxNanos / 1e6;
    }

    /** Steps whose city parts were hashed ({@link #cityStep}). */
    public long cityTaken() {
        return cityTaken;
    }

    public double cityMeanMs() {
        return cityTaken == 0 ? 0 : cityNanos / 1e6 / cityTaken;
    }

    public double cityMaxMs() {
        return cityMaxNanos / 1e6;
    }
}
