package sosdet.rig.act;

import java.io.IOException;

import game.faction.FACTIONS;
import snake2d.util.file.FileGetter;
import snake2d.util.file.FilePutter;
import sosdet.ext.Humans;
import sosdet.ext.ModCommand;
import sosdet.ext.ModCrossing;
import sosdet.ext.ModReportValues;
import sosdet.ext.ModSection;
import sosdet.ext.Mods;
import sosdet.rig.Rig;

/**
 * A tiny outside mod inside the rig (engine ADR 0006), registered only when the runner asks
 * ({@code --mod-fixture}, the variable {@code SOSDET_RIG_MOD_FIXTURE}): one world command, one world section, one
 * report value and one crossing, through the public API alone, as another mod would use it. The section keeps, per
 * human slot, the amounts its command gave, what the crossing delivered and the report value the crossing last read;
 * it is in the world hash, so a split shows as a desync.
 *
 * <p>{@code modgive N}: this copy's player gives N through the command. Every 60 steps the city part sends 1 of
 * counter 0 and, every 90 steps, 1 to 7 of counter 1 (the crossing). {@code modfixture}: notes the section and this
 * city's report value, the same on every copy past the same step.
 */
public final class ModFixture {

    private static final int SLOTS = 64;
    private static final int VERSION = 1;

    /** Test tooling: one per process, as the rig's own instance (engine rule: no mutable static). */
    private static final Book BOOK = new Book();
    private static ModCommand give;
    private static ModReportValues treasury;
    private static ModCrossing delivered;

    private ModFixture() {
    }

    /** From the rig script's constructor: registers when the runner asked, again for each script made (same shape). */
    public static void registerIfAsked() {
        if (!"1".equals(System.getenv("SOSDET_RIG_MOD_FIXTURE"))) {
            return;
        }
        give = Mods.worldCommand("rigfix.give", r -> {
            int amount = r.i();
            if (amount <= 0) {
                return false;
            }
            BOOK.given[Humans.current()] += amount; // the issuing human, current in the world part
            return true;
        });
        Mods.section("rigfix.book", BOOK);
        // the city's treasury in whole denari: in own-city mode only its own PC has the live value
        treasury = Mods.reportValues("rigfix.treasury", 1, v -> v[0] = Math.floor(FACTIONS.player().credits().getD()));
        delivered = Mods.crossing("rigfix.delivered", 2, (slot, i, amount) -> {
            BOOK.delivered[slot] += amount * (i + 1);
            BOOK.treasury[slot] = treasury.getI(slot, 0); // the human's report, the same on every PC
        });
    }

    /** The rig's script update, in the city part of each step: the city sends now and then. */
    public static void cityStep(long step) {
        if (delivered == null || step <= 0) {
            return;
        }
        if (step % 60 == 0) {
            delivered.add(0, 1);
        }
        if (step % 90 == 0) {
            delivered.add(1, step % 7 + 1);
        }
    }

    public static boolean run(String[] a) {
        switch (a[0]) {
        case "modgive": {
            int amount = Integer.parseInt(a[1]);
            Rig.later(() -> {
                if (give == null) {
                    throw new IllegalStateException("the mod fixture is off (--mod-fixture)");
                }
                boolean captured = give.capture(give.args().i(amount));
                Rig.note("modgive " + amount + (captured ? " captured" : " not captured"));
            });
            return true;
        }
        case "modfixture":
            Rig.later(() -> Rig.note("modfixture " + probe()));
            return true;
        default:
            return false;
        }
    }

    private static String probe() {
        StringBuilder b = new StringBuilder();
        for (int slot : Humans.slots()) {
            b.append("slot ").append(slot).append(": given ").append(BOOK.given[slot]).append(", delivered ")
                    .append(BOOK.delivered[slot]).append(", treasury read ").append(BOOK.treasury[slot]).append("; ");
        }
        return b.append("this city's treasury ").append(treasury == null ? -1 : treasury.getI(Humans.local(), 0))
                .append(", local human ").append(Humans.local()).toString();
    }

    /** The fixture's world state, per faction slot. */
    private static final class Book implements ModSection {
        final long[] given = new long[SLOTS];
        final long[] delivered = new long[SLOTS];
        final long[] treasury = new long[SLOTS];

        @Override
        public void save(FilePutter file) {
            file.i(VERSION);
            file.ls(given);
            file.ls(delivered);
            file.ls(treasury);
        }

        @Override
        public void load(FileGetter file) throws IOException {
            int v = file.i();
            if (v != VERSION) {
                throw new IOException("rig fixture book of version " + v);
            }
            file.ls(given);
            file.ls(delivered);
            file.ls(treasury);
        }

        @Override
        public void reset() {
            java.util.Arrays.fill(given, 0);
            java.util.Arrays.fill(delivered, 0);
            java.util.Arrays.fill(treasury, 0);
        }

        @Override
        public long hash(long h) {
            for (int i = 0; i < SLOTS; i++) {
                h = Mods.mix(Mods.mix(Mods.mix(h, given[i]), delivered[i]), treasury[i]);
            }
            return h;
        }
    }
}
