package sosdet.ext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import sosdet.ai.AiApplier;
import sosdet.ai.AiEntry;
import sosdet.ai.AiLog;
import sosdet.ai.CmdReader;

/** Registering other mods' commands, and a command's way from its capture to its one apply (engine ADR 0006). */
class ModRegistryTest {

    private static final ModCommand.Applier NONE = r -> true;

    @Test
    void aKeyIsTheModsNameAndTheThingsNameAndUniqueOverEveryKind() {
        ModRegistry m = new ModRegistry();
        m.command("mymod.build", true, NONE);
        assertThrows(IllegalArgumentException.class, () -> m.command("build", true, NONE), "no mod name");
        assertThrows(IllegalArgumentException.class, () -> m.command("my mod.build", true, NONE), "a space");
        assertThrows(IllegalArgumentException.class, () -> m.command("mymod." + "x".repeat(60), true, NONE), "too long");
        assertThrows(IllegalArgumentException.class, () -> m.section("mymod.build", new Counter()), "a command's key");
        assertThrows(IllegalArgumentException.class, () -> m.command("mymod.build", false, NONE), "the other part");
        assertTrue(m.registered("mymod.build"));
        assertFalse(m.registered("mymod.other"));
    }

    @Test
    void aSizeIsFixedAtRegistration() {
        ModRegistry m = new ModRegistry();
        m.reportValues("mymod.science", 2, v -> { });
        m.crossing("mymod.goods", 3, (slot, i, amount) -> { });
        assertThrows(IllegalArgumentException.class, () -> m.reportValues("mymod.science", 3, v -> { }));
        assertThrows(IllegalArgumentException.class, () -> m.crossing("mymod.goods", 4, (slot, i, amount) -> { }));
        assertThrows(IllegalArgumentException.class, () -> m.crossing("mymod.none", 0, (slot, i, amount) -> { }));
        assertThrows(IllegalArgumentException.class,
                () -> m.reportValues("mymod.big", ModRegistry.MAX_SIZE + 1, v -> { }));
    }

    @Test
    void aScriptConstructedAgainReplacesItsObjectsAndTheNewestApplies() {
        ModRegistry m = new ModRegistry();
        List<String> applied = new ArrayList<>();
        ModCommand first = m.command("mymod.level", true, r -> applied.add("first " + r.i()));
        m.close(); // the first game
        ModCommand again = m.command("mymod.level", true, r -> applied.add("second " + r.i())); // a later scan
        assertSame(first, again, "the same handle");
        assertTrue(m.apply(new CmdReader(again.args().i(4).bytes())));
        assertEquals(List.of("second 4"), applied);
        assertThrows(IllegalStateException.class, () -> m.command("mymod.newer", true, NONE),
                "a new key once the first game was made");
        Counter older = new Counter();
        Counter newer = new Counter();
        ModRegistry s = new ModRegistry();
        s.section("mymod.state", older);
        s.close();
        s.section("mymod.state", newer);
        s.resetSections();
        assertEquals(0, older.resets);
        assertEquals(1, newer.resets);
    }

    @Test
    void aCommandsArgumentsReachItsApplierOnceAndAllMustBeRead() {
        ModRegistry m = new ModRegistry();
        long[] got = new long[3];
        ModCommand c = m.command("mymod.set", true, r -> {
            got[0] = r.i();
            got[1] = r.l();
            got[2] = r.b() ? 1 : 0;
            return true;
        });
        ModCommand skip = m.command("mymod.gone", false, r -> {
            r.i();
            return false;
        });
        m.close();
        byte[] p = c.args().i(7).l(1L << 40).b(true).bytes();
        assertEquals(ModRegistry.WORLD_COMMAND, CmdReader.idOf(p));
        assertTrue(m.apply(new CmdReader(p)));
        assertEquals(7, got[0]);
        assertEquals(1L << 40, got[1]);
        assertEquals(1, got[2]);
        assertFalse(m.apply(new CmdReader(skip.args().i(1).bytes())), "its target was gone: skipped");
        byte[] extra = c.args().i(7).l(1).b(true).i(9).bytes();
        assertThrows(IllegalStateException.class, () -> m.apply(new CmdReader(extra)), "an argument left unread");
    }

    @Test
    void anUnknownKeyOrAKeyOfTheOtherPartFailsAsAnUnknownCommandId() {
        ModRegistry here = new ModRegistry();
        here.command("mymod.city", false, NONE);
        here.close();
        ModRegistry there = new ModRegistry();
        ModCommand unknown = there.command("othermod.thing", true, NONE);
        ModCommand otherPart = there.command("mymod.city", true, NONE);
        there.close();
        assertThrows(IllegalStateException.class, () -> here.apply(new CmdReader(unknown.args().bytes())));
        assertThrows(IllegalStateException.class, () -> here.apply(new CmdReader(otherPart.args().bytes())));
    }

    @Test
    void theLogNamesACommandByItsKeyInKeyOrder() {
        ModRegistry m = new ModRegistry();
        ModCommand b = m.command("mymod.b", true, NONE);
        ModCommand a = m.command("mymod.a", false, NONE);
        m.close();
        byte[] pb = b.args().i(1).bytes();
        int idB = m.logId(ModRegistry.WORLD_COMMAND, pb);
        assertEquals(ModRegistry.LOG_ID_BASE + 1, idB, "b comes after a, whatever the registration order");
        assertEquals("mod world command mymod.b", m.logName(idB));
        assertEquals("mod city command mymod.a", m.logName(m.logId(ModRegistry.CITY_COMMAND, a.args().bytes())));
        assertEquals(ModRegistry.WORLD_COMMAND, new ModRegistry().logId(ModRegistry.WORLD_COMMAND, pb), "unknown here");
        assertNull(m.logName(4000));
    }

    @Test
    void theArgumentsMustComeFromTheCommandsOwnArgs() {
        ModRegistry m = new ModRegistry();
        ModCommand a = m.command("mymod.a", true, NONE);
        ModCommand b = m.command("mymod.b", true, NONE);
        assertThrows(IllegalArgumentException.class, () -> a.capture(b.args()));
        assertFalse(a.capture(a.args().i(3)), "no session: the mod runs it itself");
    }

    /** A host and a peer: a mod command given on the peer applies once on each, at the step the host stamped. */
    @Test
    void aModCommandFromAPeerAppliesOnceOnEveryPcAtItsStep() {
        ModRegistry m = new ModRegistry();
        List<String> lines = new ArrayList<>();
        ModCommand c = m.command("mymod.gift", true, r -> lines.add("gift " + r.i()));
        m.close();
        final class Applier implements AiApplier {
            final String pc;
            AiLog log;

            Applier(String pc) {
                this.pc = pc;
            }

            @Override
            public void apply(AiEntry e) {
                lines.add(pc + " step " + e.step + " from PC " + e.pc);
                m.apply(new CmdReader(e.payload()));
            }
        }
        Applier onHost = new Applier("host");
        Applier onPeer = new Applier("peer");
        AiLog host = AiLog.host(1, onHost);
        AiLog peer = AiLog.peer(1, onPeer);
        peer.localPc(1);
        byte[] gift = c.args().i(25).bytes();
        peer.captureOrder(AiEntry.COMMAND, -1, gift);
        peer.captureOrder(AiEntry.COMMAND, -1, gift.clone()); // a button held: captured once
        host.ordersIn(1, peer.ordersOut());
        for (long s = 1; s <= 40; s++) {
            host.stepBegin(s);
        }
        peer.logIn(host.logOut());
        for (long s = 1; s <= 40; s++) {
            peer.stepBegin(s);
        }
        assertEquals(List.of("host step 31 from PC 1", "gift 25", "peer step 31 from PC 1", "gift 25"), lines);
    }

    /** A section that counts its resets. */
    static final class Counter implements ModSection {
        int resets;
        long value;

        @Override
        public void save(snake2d.util.file.FilePutter file) {
            file.i(1);
            file.l(value);
        }

        @Override
        public void load(snake2d.util.file.FileGetter file) throws java.io.IOException {
            if (file.i() != 1) {
                throw new java.io.IOException("not version 1");
            }
            value = file.l();
        }

        @Override
        public void reset() {
            resets++;
            value = 0;
        }

        @Override
        public long hash(long h) {
            return Mods.mix(h, value);
        }
    }
}
