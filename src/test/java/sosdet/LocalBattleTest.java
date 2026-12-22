package sosdet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import sosdet.game.cmd.PlanStash;
import sosdet.report.CitySource;
import sosdet.report.Field;
import sosdet.report.ReportLayout;

/**
 * A battle against NPC armies on its human's PC only (plan 0016, SOS-93): every PC keeps the record alike, freezes the
 * human at the next report step, applies the result once, runs vanilla's after-battle the step after, and thaws the
 * human at the next report step.
 */
class LocalBattleTest {

    private static final ReportLayout SMALL = new ReportLayout(1, 1, 1, 1, 1, 1, 1, 1, 1, 1);

    /** An own-city session with humans 0 and 3 on PCs 0 and 1; this PC's human {@code local}. */
    private static Session session(int local) {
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
                return local;
            }

            @Override
            public int[] humans() {
                return new int[] {0, 3};
            }

            @Override
            public void fill(double[] values) {
            }

            @Override
            public int indexOf(Field f, Object key) {
                return -1;
            }
        };
        Engine.localPc(local == 0 ? 0 : 1);
        Engine.ownCity();
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        assertEquals(local, s.localHuman);
        return s;
    }

    @AfterEach
    void endSession() {
        Engine.end();
    }

    @Test
    void anEngageFreezesTheHumanAtTheNextReportStepOnEveryPc() {
        for (int local : new int[] {0, 3}) {
            Session s = session(local);
            LocalBattle b = s.localEngage(1234, 3);
            assertEquals(1260, b.freeze, "the first report step after the Engage");
            assertSame(b, Engine.localBattle(3));
            s.localsAt(1259);
            assertFalse(s.frozen(3), "the human's city runs on until the freeze");
            s.localsAt(1260);
            assertTrue(s.frozen(3));
            assertEquals(1260, s.freezeStep(3));
            assertFalse(s.frozen(0), "the other human isn't frozen");
            Engine.end();
        }
    }

    /** A restart of human 3's battle at step 1500, with human 3's removal logged for a later step. */
    private boolean restartsAt1500(boolean removalHeardFirst) {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(1260);
        s.removing[3] = removalHeardFirst;
        s.clock.resetTo(1499);
        s.battleRestart(1500, new BattleKey(BattleKey.LOCAL, 3, 1234));
        assertEquals(removalHeardFirst, s.restartRefusalHost(new BattleKey(BattleKey.LOCAL, 3, 1234)) != null);
        return b.restartAt == 1500;
    }

    @Test
    void aRemovalHeardOfEarlyStopsNoRestartBeforeItsStep() {
        assertTrue(restartsAt1500(false));
        Engine.end();
        assertTrue(restartsAt1500(true), "the same entries were due by its step");
    }

    @Test
    void onlyTheTapeOrdersALocalBattlesDivisionsAndArtillery() {
        Session s = session(0);
        List<Integer> accepted = new ArrayList<>();
        s.ai(sosdet.ai.AiLog.host(10, e -> {
            if (Hooks.divOrderHere(e.pc, e.div)) {
                accepted.add(e.pc);
            }
        }));
        s.localEngage(1234, 0);
        s.localsAt(1260);
        assertTrue(s.localRuns());
        sosdet.ai.AiLog peer = sosdet.ai.AiLog.peer(10, e -> { });
        peer.localPc(1);
        peer.captureOrder(sosdet.ai.AiEntry.MUSTER, 4, sosdet.ai.AiEntry.ints(1)); // in human 3's own city
        s.ai().ordersIn(1, peer.ordersOut());
        for (long step = 1261; step <= 1291; step++) {
            s.ai().stepBegin(step);
        }
        assertFalse(Hooks.divOrderHere(1, -1), "another city's artillery");
        assertFalse(Hooks.divOrderHere(sosdet.ai.AiEntry.AI, 4), "the host's general runs no local battle");
        s.ai().applyTaped(sosdet.ai.AiEntry.order(sosdet.ai.AiEntry.MUSTER, 4, 0, sosdet.ai.AiEntry.ints(1)));
        assertEquals(List.of(0), accepted);
    }

    @Test
    void twoCommandersReadyInOneStepStartTheBattle() {
        Session s = session(3);
        List<Integer> starts = new ArrayList<>();
        s.ai(sosdet.ai.AiLog.host(42, e -> starts.add(e.pc)));
        Engine.localPc(1);
        LocalBattle b = withAlly(s);
        View v = s.views[0];
        s.viewsAt(v.freeze);
        s.localsAt(v.freeze + 1);
        byte[] ready = new sosdet.ai.CmdWriter(7960).bytes();
        s.currentHuman = 0;
        s.localAllyOrder(sosdet.ai.AiEntry.COMMAND, -1, ready);
        s.tape.add(sosdet.ai.AiEntry.COMMAND, -1, b.pc, ready);
        s.tape.add(sosdet.ai.AiEntry.COMMAND, -1, b.pc, ready); // pressed twice: once
        assertEquals(2, s.tape.queued().size());
        s.localOrders(v.freeze + 2);
        assertEquals(1, starts.size(), "the last Ready starts it, once");
    }

    @Test
    void onlyTheBattlePcRunsTheBattle() {
        Session battlePc = session(3);
        LocalBattle b = battlePc.localEngage(1234, 3);
        assertNull(battlePc.localHere(), "nothing runs before the freeze");
        battlePc.localsAt(1260);
        assertSame(b, battlePc.localHere());
        Engine.end();

        Session other = session(0);
        other.localEngage(1234, 3);
        other.localsAt(1260);
        assertNull(other.localHere(), "another PC runs its own city");
    }

    @Test
    void vanillasEngageHandsTheBattleItsPartsOnTheBattlePcOnly() {
        Session s = session(3);
        LocalBattle b = s.localEngage(1234, 3);
        List<Object> results = new ArrayList<>();
        Runnable generate = () -> { };
        s.engaging = b;
        assertTrue(Hooks.localEngaged(results::add));
        assertTrue(Hooks.localBattleMine());
        Hooks.localGenerateLater(generate);
        s.engaging = null;
        assertNotNull(b.after);
        assertSame(generate, b.generate);
        assertFalse(Hooks.localEngaged(results::add), "outside a local battle's Engage vanilla's own runs");
    }

    @Test
    void theResultAppliesOnceAndThawsAtTheNextReportStep() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        assertFalse(s.localResult(1250, 3, "early"), "no result before the battle runs");
        assertFalse(b.resultSent(), "only the battle PC's exit sends it");
        assertEquals(-1, b.resultStep());
        assertEquals(-1, b.thaw());
        s.localsAt(1260);
        Object result = new Object[0];
        assertTrue(s.localResult(1400, 3, result));
        assertFalse(s.localResult(1401, 3, "again"), "a repeated result changes nothing");
        assertFalse(s.localResult(1401, 0, "other"), "no battle of that human");
        assertEquals(1400, b.resultStep);
        assertSame(result, b.result);
        assertEquals(1410, b.thaw);
        assertEquals(1400, b.resultStep(), "what the mod reads (SOS-158)");
        assertEquals(1410, b.thaw());
        s.localsAt(1409);
        assertTrue(s.frozen(3));
        s.localsAt(1410);
        assertFalse(s.frozen(3), "thawed: its reports are read again");
        assertNull(Engine.localBattle(3));
    }

    @Test
    void theWorldIsHeldAt1xFromTheFirstEngageUntilTheLastBattleThaws() {
        Session s = session(0);
        s.clock.agreedSpeed(25);
        assertEquals(0, s.localCap(25), "no battle: no cap");
        LocalBattle one = s.localEngage(1234, 3);
        assertEquals(1, s.localCap(25));
        assertEquals(0, s.localCap(25), "once");
        LocalBattle two = s.localEngage(1235, 0);
        s.localsAt(1260);
        s.localResult(1300, 3, "r");
        s.localsAt(one.thaw);
        assertEquals(0, s.localCap(25), "the other battle still runs");
        s.localResult(1400, 0, "r");
        s.localsAt(two.thaw);
        assertEquals(5, s.localCap(5), "the speed the host set meanwhile");
    }

    @Test
    void theBattlePcsFramesKeepTheWorldsPaceWhateverTheBattlesSpeed() {
        Session s = session(3);
        s.clock.agreedSpeed(1);
        s.localEngage(1234, 3);
        assertEquals(5, Hooks.frameSpeed(5), "before the freeze its city runs on");
        s.localsAt(1260);
        assertEquals(1, Hooks.frameSpeed(5), "the battle at speed 5");
        assertEquals(1, Hooks.frameSpeed(0), "the battle paused");
    }

    @Test
    void theBattlePcKeepsItsMessagesForTheLoadBack() {
        Session s = session(3);
        s.localEngage(1234, 3);
        Runnable back = () -> { };
        Hooks.localMessage(back);
        assertTrue(s.localMessages.isEmpty(), "its city runs on: no load loses it");
        s.localsAt(1260);
        Hooks.localMessage(back);
        assertEquals(List.of(back), s.localMessages);
    }

    @Test
    void anotherPcKeepsNoMessagesOfTheBattle() {
        Session s = session(0);
        s.localEngage(1234, 3);
        s.localsAt(1260);
        Hooks.localMessage(() -> { });
        assertTrue(s.localMessages.isEmpty(), "this PC loads no city back");
    }

    private static View watch(Session s, int viewer, int owner, long freeze) {
        View v = new View(viewer, s.pcOf(viewer), owner, s.pcOf(owner), freeze);
        v.state = View.RUNNING;
        v.battle = true;
        s.views[viewer] = v;
        return v;
    }

    /** A battle of human 3 with human 0 as an ally, two divisions per army: one of each human's, then the enemy's. */
    private static LocalBattle withAlly(Session s) {
        s.allies = new int[] {0};
        s.allyAnswers = new int[] {1};
        LocalBattle b = s.localEngage(1234, 3);
        b.roster.owners = new int[] {3, 0, -1, -1};
        s.localsAt(b.freeze);
        return b;
    }

    /** Rig run S9E: a save's old counter would run a loaded-back city behind the PCs that loaded nothing. */
    @Test
    void aLoadKeepsTheUpdateCounterOnTheStep() {
        Session s = session(0);
        assertEquals(500, s.updateLoaded(500), "before the first step the save's");
        assertEquals(501, s.updateSeen(501, 501));
        assertEquals(500, s.updateLoaded(123), "at step 0, the first step not run yet");
    }

    /**
     * SOS-208: two PCs whose saves held other counters (one came back from a freeze) count alike from the first step,
     * from the number every PC agrees on, and a city loaded between steps (a view) gets that count too.
     */
    @Test
    void everyPcCountsTheSameFromTheFirstStep() {
        Session a = session(0);
        int first = a.updateSeen(70_001, 900_001);
        Engine.end(); // the other PC
        Session b = session(3);
        assertEquals(first, b.updateSeen(4_001, 900_001), "the agreed number, not the save's");
        assertEquals(900_001, first);
        assertEquals(first, b.updateSeen(first, 123), "set once, at the first step");
        assertEquals(a.updateLoaded(55), b.updateLoaded(66_666), "a load between steps: the same count on both");
    }

    /** Mod spec section 8, SOS-119: the ally's PC follows the battle by itself, on every PC alike. */
    @Test
    void anAllysViewStartsByItselfOnEveryPc() {
        for (int local : new int[] {0, 3}) {
            Session s = session(local);
            LocalBattle b = withAlly(s);
            View v = s.views[0];
            assertNotNull(v, "the ally's view");
            assertEquals(3, v.owner);
            assertEquals(b.pc, v.ownerPc);
            assertTrue(v.freeze > b.freeze, "after the battle's own generation");
            s.localsAt(v.freeze);
            s.viewsAt(v.freeze);
            assertTrue(v.frozen());
            s.localsAt(v.freeze + 1);
            assertSame(v, s.views[0], "one view, not a new one each step");
            Engine.end();
        }
    }

    /** A prompt for the ally waits with the fighter's: it would end their view of the battle (spec section 8). */
    @Test
    void anAllysPromptsWaitForTheBattle() {
        Session s = session(0);
        LocalBattle b = withAlly(s);
        assertFalse(s.localBusy(0), "not without a result still to come");
        b.after = r -> { };
        assertTrue(s.localBusy(0));
        assertTrue(s.localBusy(3));
        assertFalse(s.localBusy(1));
    }

    /**
     * Mod spec section 8: each commander gives orders only to their own divisions; NPCs on the side go to the fighter.
     * An ally whose view of the battle doesn't run leaves theirs to the fighter (owner, 2026-11-19).
     */
    @Test
    void theTwoPcsOfABattleWithAnAllyEachCommandTheirOwnDivisions() {
        Session s = session(3);
        withAlly(s);
        assertTrue(s.ai().commanders().allows(1, 1), "the ally's view still to run: the fighter orders their division");
        assertFalse(s.ai().commanders().allows(0, 1), "and the ally, not watching, doesn't");
        View v = s.views[0];
        s.localsAt(v.freeze);
        s.viewsAt(v.freeze);
        s.localsAt(v.freeze + 1);
        assertTrue(s.ai().commanders().allows(1, 0), "the fighter's own");
        assertFalse(s.ai().commanders().allows(0, 0), "not the ally's to order");
        assertTrue(s.ai().commanders().allows(0, 1), "the ally's own");
        assertFalse(s.ai().commanders().allows(1, 1), "not the fighter's to order");
        assertTrue(s.ai().commanders().allows(sosdet.ai.AiEntry.AI, 2), "the enemy is the general's");
    }

    /** The other PCs hold no table, so a battle PC's mustn't reach the hash: S9G desynced on its clock at the freeze. */
    @Test
    void aLocalTableIsInNoHash() {
        Session s = session(3);
        withAlly(s);
        assertTrue(s.ai().commanders().set());
        assertFalse(s.ai().commanders().hashed());
    }

    @Test
    void anotherPcHoldsNoTable() {
        Session s = session(0);
        s.allies = new int[] {0};
        s.allyAnswers = new int[] {0};
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        assertNull(s.views[0], "who didn't answer stays out");
        assertFalse(s.ai().commanders().set());
    }

    /** Mod spec section 8 (SOS-160): every ally who joined fights, in answer order; one who stayed out doesn't. */
    @Test
    void anNpcBattleTakesEveryAllyWhoJoined() {
        Session s = session(3);
        s.allies = new int[] {0, 7, 5};
        s.allyAnswers = new int[] {1, 1, 0};
        LocalBattle b = s.localEngage(1234, 3);
        assertArrayEquals(new int[] {3, 0, 7}, b.roster.commanders);
    }

    /** SOS-160: each ally's PC follows the battle, its view freezing at the battle's next report step. */
    @Test
    void everyAllysPcFollowsTheBattle() {
        Session s = session(3);
        s.allies = new int[] {0, 7};
        s.allyAnswers = new int[] {1, 1};
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        assertNotNull(s.views[0], "the first ally watches");
        assertNotNull(s.views[7], "the second ally watches");
        assertEquals(s.views[0].freeze, s.views[7].freeze, "both views freeze at one step");
        assertEquals(3, s.views[7].owner);
    }

    /** ADR 0009: the ally's order reaches the fighter's PC through the log; its tape carries it from the ally's PC. */
    @Test
    void anAllysOrderGoesOnTheFightersTapeOnlyThere() {
        Session fighter = session(3);
        withAlly(fighter);
        fighter.currentHuman = 0;
        fighter.localAllyOrder(sosdet.ai.AiEntry.PATH, 1, new byte[] {1});
        assertEquals(1, fighter.tape.queued().size());
        assertEquals(0, fighter.tape.queued().get(0).pc, "from the ally's PC");
        fighter.tape.clearQueued();
        fighter.currentHuman = 3;
        fighter.localAllyOrder(sosdet.ai.AiEntry.PATH, 1, new byte[] {1});
        assertEquals(0, fighter.tape.queued().size(), "only an ally's order comes this way");
        Engine.end();

        Session other = session(0);
        withAlly(other);
        other.currentHuman = 0;
        other.localAllyOrder(sosdet.ai.AiEntry.PATH, 1, new byte[] {1});
        assertEquals(0, other.tape.queued().size(), "the ally's own PC applies it from the tape");
    }

    /** Mod spec section 8: the commanders' vote sets the speed; either can pause. */
    @Test
    void theCommandersVoteAndEitherPauses() {
        Session s = session(3);
        LocalBattle b = withAlly(s);
        s.currentHuman = 3;
        s.localVote(5);
        assertEquals(1, b.votedSpeed, "one of two votes changes nothing");
        s.currentHuman = 0;
        s.localVote(5);
        assertEquals(5, b.votedSpeed);
        s.localVote(0);
        assertTrue(b.paused);
        s.currentHuman = 3;
        s.localVote(5);
        assertFalse(b.paused, "a press goes on");
        assertEquals(5, b.votedSpeed);
    }

    /** Scenario A3 (SOS-160): a press is a vote; the buttons show the battle's speed, the voted one once it is chosen. */
    @Test
    void theButtonsShowTheBattlesSpeedUntilAMajorityVotes() {
        Session s = session(3);
        LocalBattle b = withAlly(s);
        s.localShown(b, 1); // what the battle opened at
        assertEquals(-1, s.takeSpeedShown());
        s.localShown(b, 3); // this commander pressed 3x, its vote sent
        assertEquals(1, s.takeSpeedShown(), "one vote of two: the buttons go back to the battle's 1x");
        assertEquals(1, b.seenSpeed, "what the buttons show is no press");
        s.localShown(b, 1);
        assertEquals(-1, s.takeSpeedShown(), "no second vote");
        b.votedSpeed = 3; // the other commander's vote made the majority
        s.localShown(b, 1);
        assertEquals(3, s.takeSpeedShown(), "the battle's new speed");
        s.localShown(b, 3);
        assertEquals(-1, s.takeSpeedShown());
        b.paused = true; // either commander paused: the buttons stay as they are
        s.localShown(b, 3);
        assertEquals(-1, s.takeSpeedShown());
    }

    /** Scenario A3 (SOS-171): the world's speed change the engine sets is no commander's 1x vote. */
    @Test
    void aSpeedFromTheLogIsNoVote() {
        Session s = session(3);
        LocalBattle b = withAlly(s);
        b.seenSpeed = 3; // the commander pressed 3x
        s.speedFollowed(1);
        assertEquals(1, b.seenSpeed, "the game speed the log set is what the battle saw, not a press");
        assertEquals(1, s.seenSpeed);
    }

    @Test
    void aRetreatLeavesTheAllyFighting() {
        Session s = session(3);
        LocalBattle b = withAlly(s);
        assertEquals(0, s.retreatSide(0));
        assertEquals(1, b.roster.leaving, "the ally's army goes; the fighter stays");
    }

    /** The world around a local battle reads every human's own values, on the battle's PC too (SOS-119). */
    @Test
    void theWorldPartReadsNoBattleBonuses() {
        Session s = session(3);
        LocalBattle b = withAlly(s);
        assertSame(b.roster, s.running());
        s.part = sosdet.game.StepParts.WORLD_PART;
        assertNull(s.running());
    }

    @Test
    void theResultTellsEveryPcWhoLeftTheField() {
        Session s = session(0);
        LocalBattle b = withAlly(s);
        s.localGone(3, new int[] {0});
        assertArrayEquals(new int[] {0}, b.roster.goneHumans());
    }

    /** Mod spec section 8: any other player can join a running NPC battle (SOS-109). */
    @Test
    void aBattleCanBeWatchedOnlyWhileItRuns() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        assertEquals("That battle is starting or ending.", s.viewRefusal(0, 3, null));
        s.localsAt(b.freeze);
        assertNull(s.viewRefusal(0, 3, null));
        assertEquals("A battle is running.", s.viewRefusal(3, 0, null), "a fighter watches nobody");
        s.localResult(1400, 3, new Object[0]);
        assertEquals("That battle is starting or ending.", s.viewRefusal(0, 3, null));
    }

    @Test
    void aWatcherRunsTheFightersRoundsStepByStepWheneverItReachesThem() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        long f = b.freeze + 30;
        View v = watch(s, 0, 3, f);
        LocalTape fighter = new LocalTape(Session.SLOTS);
        fighter.watch(0);
        fighter.record(f + 1, 5);
        fighter.record(f + 2, 0);
        assertTrue(s.watchMayRun(f), "the freeze step is the save's");
        assertFalse(s.watchMayRun(f + 1), "no tape yet: the watcher waits, the fighter doesn't");
        s.tape.in(fighter.out(0));
        assertTrue(s.watchMayRun(f + 2));
        assertFalse(s.watchMayRun(f + 3));
        s.localOrders(f + 1);
        assertFalse(s.localPaused());
        assertEquals(4, s.localExtraRounds());
        s.localOrders(f + 2);
        assertTrue(s.localPaused());
        assertEquals(0, s.localExtraRounds());
        assertFalse(s.watchMayRun(f + 3));
        s.removing[3] = true;
        assertTrue(s.watchMayRun(f + 3), "a fighter's PC that has gone sends no more tape");
    }

    @Test
    void theResultEndsTheWatchAndItsAfterBattleWaitsForTheWatchersThaw() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        List<Object> seen = new ArrayList<>();
        s.engaging = b;
        Hooks.localEngaged(seen::add);
        s.engaging = null;
        s.localsAt(b.freeze);
        View v = watch(s, 0, 3, b.freeze + 30);
        s.localResult(1400, 3, new Object[0]);
        assertTrue(v.thaw > 1400);
        assertEquals("The battle is over.", v.reason());
        b.back = true;
        s.localAfter(1401);
        assertTrue(seen.isEmpty(), "the watcher's game is still the battle's");
        v.state = View.ENDED;
        s.localAfter(v.thaw);
        assertEquals(1, seen.size());
    }

    @Test
    void aWatcherLeavesTheFightersTransactionsToTheFighter() {
        Session s = session(0);
        int[] applied = {0};
        s.txnApplier = t -> applied[0]++;
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        watch(s, 0, 3, b.freeze + 30);
        s.ownTxns.accept(credits(3));
        assertEquals(0, applied[0], "it would change the watcher's battle, not the fighter's");
        assertEquals(0, s.heldTxns.size());
        s.ownTxns.accept(credits(0));
        assertEquals(1, s.heldTxns.size(), "the watcher's own city waits for it");
    }

    /** A frozen human's last report before its freeze can still be on its way: the world waits for it (SOS-166). */
    @Test
    void theWorldWaitsForAFrozenHumansLastReportBeforeTheFreeze() {
        Session s = session(0);
        s.reportReceived(new sosdet.report.CityReport(SMALL, 3, 1200, 1230, 1260, new double[SMALL.size()],
                new ArrayList<>()));
        s.reportStepSeen(1230, false); // human 3's PC takes a report at 1230, applying at 1260
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        s.reportStepSeen(b.freeze, false); // frozen: no report
        assertTrue(s.frozen(3));
        assertTrue(s.worldMayRun(1259), "nothing more of human 3's applies before 1260");
        assertFalse(s.worldMayRun(1260), "the report taken at 1230 applies now, wherever it is");
        s.reportReceived(new sosdet.report.CityReport(SMALL, 3, 1230, 1260, 1290, new double[SMALL.size()],
                new ArrayList<>()));
        assertTrue(s.worldMayRun(1260));
        assertTrue(s.worldMayRun(1400), "no report is taken while frozen: none to wait for");
    }

    /** Mod spec section 8: an auto-resolve counts the asked human and the allies who joined, no one else (SOS-168). */
    @Test
    void anAutoResolveCountsOnlyTheHumansInTheBattle() {
        Session s = session(0);
        assertTrue(s.autoResolveCounts(0, 0), "the asked human");
        assertFalse(s.autoResolveCounts(0, 3), "a human not asked");
        s.allies = new int[] {3, 5};
        s.allyAnswers = new int[] {1, 0};
        assertTrue(s.autoResolveCounts(0, 3), "an ally who answered Join");
        assertFalse(s.autoResolveCounts(0, 5), "one who hasn't answered");
        s.allyAnswers = new int[] {2, 0};
        assertFalse(s.autoResolveCounts(0, 3), "one who stayed out");
    }

    /** A freeze right after the load: the human took no report this PC waits for (SOS-166). */
    @Test
    void aFrozenHumanWithNoReportTakenSinceTheLoadIsNotWaitedFor() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        assertTrue(s.worldMayRun(b.freeze + 100));
    }

    /** A PC ahead of this one has thawed already: its first report mustn't be lost (W3, and SOS-95's symptom). */
    @Test
    void aThawReportFromAPcAheadIsKeptWhileThisPcStillSeesItsHumanFrozen() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        assertTrue(s.frozen(3));
        s.reportReceived(new sosdet.report.CityReport(SMALL, 3, 1500, 1530, 1560, new double[SMALL.size()],
                new ArrayList<>()));
        assertTrue(s.reports(3).pending(), "the thaw report waits for its step");
    }

    /** A watcher needs each order at a step, so the fighter's orders wait for the next step (SOS-109). */
    @Test
    void aFightersOrdersGoOnTheTapeNotInTheLog() {
        Session s = session(3);
        s.localHuman = 3;
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        Hooks.orderCapture(sosdet.ai.AiEntry.GUARD, 7, new byte[4]);
        assertEquals(1, s.tape.queued().size());
        assertEquals(b.pc, s.tape.queued().get(0).pc);
    }

    /** Mod spec section 8: the fighter's city receives what the world sent it meanwhile (SOS-112). */
    @Test
    void aFrozenFightersTransactionsWaitForItsReturn() {
        Session s = session(3);
        s.localHuman = 3;
        int[] applied = {0};
        s.txnApplier = t -> applied[0]++;
        LocalBattle b = s.localEngage(1234, 3);
        s.ownTxns.accept(credits(3));
        assertEquals(1, applied[0], "before the freeze the city still runs");
        s.localsAt(b.freeze);
        s.ownTxns.accept(credits(3));
        assertEquals(1, applied[0], "the battle game would lose it");
        assertEquals(1, s.heldTxns.size());
        s.ownTxns.accept(credits(1));
        assertEquals(1, applied[0], "another human's city isn't this PC's");
        assertEquals(1, s.heldTxns.size());
    }

    /**
     * The sally's result (SOS-149): vanilla's after-battle runs the step after the fighter's city is back and sends that
     * city its result, while the battle stays on until its thaw. It applies there at once, not held for a return that
     * has already happened.
     */
    @Test
    void theFightersTransactionsApplyOnceItsCityIsBack() {
        Session s = session(3);
        s.localHuman = 3;
        int[] applied = {0};
        s.txnApplier = t -> applied[0]++;
        LocalBattle b = s.localEngage(1234, 3);
        b.after = r -> s.ownTxns.accept(sally(3)); // as the sally's after-battle sends SALLY_RESULT to the city
        s.localsAt(b.freeze);
        s.localResult(1400, 3, new Object[0]);
        b.back = true;
        s.localBackLoading = true;
        s.ownTxns.accept(sally(3));
        assertEquals(0, applied[0], "while the city loads back it isn't there yet");
        assertEquals(1, s.heldTxns.size());
        s.heldTxns.clear(); // localBackWorld applies them as the load ends
        s.localBackLoading = false;
        s.localAfter(1401);
        assertEquals(1, applied[0], "the after-battle's transaction reaches the city");
        assertEquals(0, s.heldTxns.size());
        assertTrue(s.frozen(3), "the world still reads the human frozen until the thaw");
        s.ownTxns.accept(sally(0));
        assertEquals(1, applied[0], "another human's city isn't this PC's");
    }

    /** The thaw applies what a fighter's city still holds: nothing waits for a return that has happened (SOS-149). */
    @Test
    void theThawAppliesWhatTheFightersCityStillHolds() {
        Session s = session(3);
        s.localHuman = 3;
        int[] applied = {0};
        s.txnApplier = t -> applied[0]++;
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        s.ownTxns.accept(sally(3));
        assertEquals(1, s.heldTxns.size());
        s.localResult(1400, 3, new Object[0]);
        s.localsAt(b.thaw);
        assertNull(s.locals[3]);
        assertEquals(1, applied[0]);
        assertEquals(0, s.heldTxns.size());
    }

    /** Hooks route the general's thread's changes: to the batch while its fighter's battle runs, dropped after. */
    @Test
    void theFightersGeneralCapturesOnlyWhileItsBattleRuns() {
        Session s = session(3);
        s.localHuman = 3;
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(b.freeze);
        s.localGeneral.threadIs(Thread.currentThread());
        assertTrue(Hooks.aiCapturing());
        Hooks.aiCapture(sosdet.ai.AiEntry.PATH, 2, new byte[] {7});
        assertEquals(1, s.localGeneral.pending());
        s.localResult(1400, 3, new Object[0]);
        b.back = true;
        Hooks.aiCapture(sosdet.ai.AiEntry.PATH, 3, new byte[] {8});
        assertEquals(1, s.localGeneral.pending(), "past the battle's end: dropped, never applied to the city");
        assertTrue(Hooks.aiCapturing(), "and still not applied at once");
    }

    private static sosdet.txn.Txn sally(int human) {
        sosdet.txn.Txn t = new sosdet.txn.Txn();
        t.kind = sosdet.txn.TxnKind.SALLY_RESULT;
        t.human = human;
        return t;
    }

    private static sosdet.txn.Txn credits(int human) {
        sosdet.txn.Txn t = new sosdet.txn.Txn();
        t.kind = sosdet.txn.TxnKind.CREDITS;
        t.human = human;
        return t;
    }

    @Test
    void stormWaitsUntilTheLastLocalBattleHasEnded() {
        Session s = session(0);
        assertNull(s.assaultRefusal());
        LocalBattle b = s.localEngage(1234, 3);
        String why = "A player is fighting a battle: the assault starts once it ends.";
        assertEquals(why, s.assaultRefusal(), "from the Engage: that human can't view the assault");
        s.localsAt(1260);
        assertEquals(why, s.assaultRefusal());
        s.localResult(1400, 3, "r");
        assertEquals(why, s.assaultRefusal(), "until its human has thawed");
        s.localsAt(b.thaw);
        assertNull(s.assaultRefusal());
    }

    @Test
    void termsWithoutATakenThroneChangeNothing() {
        Session s = session(0);
        assertFalse(s.assaultTerms(0, sosdet.game.siege.AssaultTerms.SACK, 50, new int[] {1, 0, 0}), "a repeat finds no throne");
        assertNull(s.assaultTermsOutcome);
    }

    @Test
    void aHumanRemovedInItsBattleEndsTheBattle() {
        Session s = session(0);
        s.remover = slot -> { };
        s.localEngage(1234, 3);
        s.localsAt(1260);
        s.localCap(5);
        s.removeDue[3] = true;
        s.retireDue();
        assertNull(Engine.localBattle(3));
        assertFalse(Engine.localBattleRunning(), "campaign saves go on");
        assertFalse(s.frozen(3));
        assertEquals(5, s.localCap(5), "the world's speed comes back");
    }

    @Test
    void theHostsFramesHoldTheCapWhileAPeerFights() {
        Session s = session(0);
        s.clock.agreedSpeed(5);
        LocalBattle b = s.localEngage(1234, 3);
        s.localCap(5);
        assertEquals(5, Hooks.frameSpeed(5), "the 1x isn't agreed yet");
        s.clock.agreedSpeed(1);
        s.localsAt(b.freeze);
        assertEquals(1, Hooks.frameSpeed(5), "no PC's pace holds the host while the peer generates");
        assertEquals(0, Hooks.frameSpeed(0), "the host's pause stays");
        s.localResult(1400, 3, "r");
        s.localsAt(b.thaw);
        s.localCap(5);
        assertEquals(5, Hooks.frameSpeed(5), "the cap is off");
    }

    @Test
    void anotherPcsFramesKeepTheirOwnSpeed() {
        Session s = session(0);
        s.clock.agreedSpeed(1);
        s.localEngage(1234, 3);
        s.localsAt(1260);
        assertEquals(5, Hooks.frameSpeed(5));
    }

    @Test
    void aSlowBattlePcLowersItsRoundsNotTheWorld() {
        assertEquals(4, Session.roundsFor(5, 5, 60, 60), "can't hold the rate");
        assertEquals(1, Session.roundsFor(1, 5, 30, 60), "one round is the least");
        assertEquals(5, Session.roundsFor(5, 5, 300, 60), "holds it");
        assertEquals(3, Session.roundsFor(2, 5, 300, 60), "room for one more");
        assertEquals(2, Session.roundsFor(2, 5, 120, 60), "three rounds wouldn't fit");
        assertEquals(3, Session.roundsFor(3, 3, 900, 60), "no more than the human's speed");
        assertEquals(3, Session.roundsFor(3, 5, -1, 60), "nothing measured yet");
    }

    @Test
    void aHumansPromptsWaitUntilItsBattlesResultHasBeenAsked() {
        Session s = session(0);
        assertFalse(s.localBusy(3), "no battle");
        LocalBattle b = s.localEngage(1234, 3);
        s.engaging = b;
        Hooks.localEngaged(r -> { });
        s.engaging = null;
        assertTrue(s.localBusy(3));
        assertFalse(s.localBusy(0), "the other human is asked as usual");
        assertFalse(s.localBusy(60), "an NPC has no prompts");
        s.localsAt(1260);
        s.localResult(1400, 3, new Object[0]);
        assertTrue(s.localBusy(3), "its own result comes first");
        b.back = true;
        s.localAfter(1401);
        assertFalse(s.localBusy(3));
    }

    @Test
    void theResultWaitsForAnotherHumansOpenPrompt() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        List<Object> seen = new ArrayList<>();
        s.engaging = b;
        Hooks.localEngaged(seen::add);
        s.engaging = null;
        s.localsAt(1260);
        s.localResult(1400, 3, new Object[0]);
        assertTrue(s.localBackDue(b));
        s.worldPrompt = new Object();
        assertFalse(s.localBackDue(b), "the battle PC's load would drop the prompt, every other PC keep it");
        s.localAfter(1401);
        assertTrue(seen.isEmpty(), "vanilla's panel holds one prompt");
        long thaw = b.thaw;
        s.localsAt(thaw);
        assertSame(b, Engine.localBattle(3), "the after-battle is still to run");
        assertTrue(b.thaw > thaw);
        s.worldPrompt = null;
        assertTrue(s.localBackDue(b));
        s.localAfter(1405);
        assertTrue(seen.isEmpty(), "only once the PCs are back");
        b.back = true;
        assertFalse(s.localBackDue(b), "once");
        s.localAfter(1406);
        assertEquals(1, seen.size());
    }

    @Test
    void aHumanInALocalBattleIsNotViewedAndViewsNobody() {
        Session s = session(0);
        s.localEngage(1234, 3);
        assertEquals("That battle is starting or ending.", s.viewRefusal(0, 3, null));
        assertEquals("A battle is running.", s.viewRefusal(3, 0, null));
    }

    @Test
    void aResultAtAReportStepThawsAtTheNextOne() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        s.localsAt(1260);
        s.localResult(1379, 3, "r");
        assertEquals(1410, b.thaw, "after the step that runs the after-battle (1380)");
    }

    @Test
    void theAfterBattleRunsOnceTheStepAfterTheResultWithTheResult() {
        Session s = session(0);
        LocalBattle b = s.localEngage(1234, 3);
        List<Object> seen = new ArrayList<>();
        s.engaging = b;
        Hooks.localEngaged(seen::add);
        s.engaging = null;
        s.localsAt(1260);
        Object result = new Object[0];
        s.localResult(1400, 3, result);
        s.localAfter(1400);
        assertTrue(seen.isEmpty(), "not in the result's own step");
        b.back = true;
        s.localAfter(1401);
        assertEquals(List.of(result), seen);
        assertEquals(0, b.armies.length, "the armies move again");
        s.localAfter(1401);
        assertEquals(1, seen.size(), "once");
    }
}
