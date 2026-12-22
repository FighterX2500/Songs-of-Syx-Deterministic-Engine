package sosdet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import sosdet.ai.AiEntry;
import sosdet.ai.AiLog;
import sosdet.game.cmd.PlanStash;
import sosdet.report.CityReport;
import sosdet.report.CitySource;
import sosdet.report.Field;
import sosdet.report.ReportLayout;

/** A campaign resumed by another player's PC: the host is any PC, and slot 0's player a player like the others. */
class HostChangeTest {

    private static final ReportLayout SMALL = new ReportLayout(1, 1, 1, 1, 1, 1, 1, 1, 1, 1);

    private final boolean[] frozen = new boolean[Session.SLOTS];

    @AfterEach
    void endSession() {
        Engine.end();
    }

    /** The host's session: humans 0, 2 and 5 on the PCs of their slots; this PC, the host, is {@code host}'s. */
    private Session host(int host, sosdet.ai.AiApplier applier) {
        Engine.begin();
        Engine.aiInStep();
        Session s = Engine.session();
        s.plans = PlanStash.off();
        s.city = new CitySource() {
            @Override
            public ReportLayout layout() {
                return SMALL;
            }

            @Override
            public int faction() {
                return host;
            }

            @Override
            public int[] humans() {
                return new int[] {0, 2, 5};
            }

            @Override
            public boolean frozen(int slot) {
                return frozen[slot];
            }

            @Override
            public void fill(double[] values) {
            }

            @Override
            public int indexOf(Field f, Object key) {
                return -1;
            }
        };
        s.remover = slot -> { };
        s.freezer = slot -> frozen[slot] = true;
        s.ai(AiLog.host(5, applier));
        Engine.localPc(host);
        Engine.ownCity();
        for (int slot : new int[] {0, 2, 5}) {
            Engine.pcHuman(slot, slot);
        }
        return s;
    }

    private static void steps(Session s, int from, int to) {
        for (int i = from; i <= to; i++) {
            s.ai().stepBegin(i);
        }
    }

    @Test
    void theHostsOrdersAreItsOwnPcs() {
        List<Integer> issuers = new ArrayList<>();
        Session s = host(2, e -> issuers.add(e.pc));
        s.ai().captureOrder(AiEntry.MUSTER, 4, AiEntry.ints(1));
        steps(s, 1, 31);
        assertEquals(List.of(2), issuers);
    }

    @Test
    void slotZerosPlayerGivesOrdersAsAPeer() {
        List<Integer> issuers = new ArrayList<>();
        Session s = host(2, e -> issuers.add(e.pc));
        AiLog peer = AiLog.peer(5, e -> { });
        peer.localPc(0);
        peer.captureOrder(AiEntry.MUSTER, 4, AiEntry.ints(1));
        Engine.ordersIn(0, peer.ordersOut());
        steps(s, 1, 31);
        assertEquals(List.of(0), issuers);
        assertThrows(IllegalArgumentException.class, () -> Engine.ordersIn(2, new byte[0]), "the host's own PC");
    }

    @Test
    void theSameCommandGivenAgainAppliesAgain() {
        for (int slot : new int[] {0, 2}) {
            List<Integer> applied = new ArrayList<>();
            Session s = host(slot, e -> applied.add(e.pc));
            byte[] c = new sosdet.ai.CmdWriter(4321).bytes();
            s.ai().captureOrder(AiEntry.COMMAND, -1, c);
            s.ai().captureOrder(AiEntry.COMMAND, -1, c); // a held button: once until it applies
            steps(s, 1, 40);
            s.ai().captureOrder(AiEntry.COMMAND, -1, c);
            steps(s, 41, 80);
            assertEquals(List.of(slot, slot), applied);
            Engine.end();
        }
    }

    @Test
    void slotZeroIsRemovedAndTheWorldWorksOnTheNextHuman() {
        Session s = host(2, e -> { });
        assertNotNull(Engine.removeRefusal(2, false), "the host's own player");
        assertNull(Engine.removeRefusal(0, false));
        assertEquals(0, s.living);
        s.currentHuman = 0;
        s.humanRemoved(0);
        s.reports(0).restore(new CityReport(SMALL, 0, 0, 0, new double[SMALL.size()]));
        s.retireDue();
        assertTrue(s.retired(0));
        assertEquals(2, s.living);
        assertEquals(2, s.reportedHuman(0), "slot 0 has no report left, and the game's strength scale reads its bonuses");
        assertEquals(5, s.reportedHuman(5));
        assertEquals(2, s.currentHuman);
    }

    @Test
    void slotZeroIsFrozenAndTheWorldWorksOnAPlayerUntilItIsBack() {
        Session s = host(2, e -> { });
        s.reports(0).restore(new CityReport(SMALL, 0, 0, 0, new double[SMALL.size()]));
        assertNull(Engine.freezeRefusal(0));
        assertNotNull(Engine.freezeRefusal(2), "the host's own player");
        s.humanRemoved(0, true);
        s.retireDue();
        assertTrue(s.iced(0));
        assertEquals(2, s.living);
        assertEquals(2, s.currentHuman);
        frozen[0] = false;
        s.humansChanged();
        s.humans();
        assertEquals(0, s.living);
    }

    @Test
    void slotZeroMissingAtAResumeStartsRemovedOrFrozen() {
        host(2, e -> { });
        Engine.removeHumanAtStart(0);
        assertNotNull(Engine.removeRefusal(0, true), "already removed");
        assertThrows(IllegalArgumentException.class, () -> Engine.removeHumanAtStart(2), "this PC's own player");
    }
}
