package sosdet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import sosdet.game.StepParts;
import sosdet.game.cmd.PlanStash;
import sosdet.hash.HashLog;
import sosdet.hash.StateSource;
import sosdet.report.CityReport;
import sosdet.report.CitySource;
import sosdet.report.Field;
import sosdet.report.ReportFeed;
import sosdet.report.ReportLayout;
import sosdet.txn.Txn;

/** The engine through the hooks the game calls: vanilla without a session, deterministic with one. */
class EngineTest {

    private final Random simulation = new Random(7);

    /** The state hash needs a battle; this one has two divisions and never changes. */
    private static final StateSource NO_BATTLE = new StateSource() {
        @Override
        public int divisions() {
            return 2;
        }

        @Override
        public void hash(long[] sections, long[] divisions, long[] worldParts) {
        }

        @Override
        public String divisionName(int index) {
            return "division " + index;
        }

        @Override
        public String describeDivisions(long step) {
            return "";
        }

        @Override
        public String describeEntities(long step) {
            return "";
        }

        @Override
        public String describeWorld(long step, boolean[] differs) {
            return "";
        }
    };

    /**
     * A session as these tests need it: the AI general in-step, since the default (on the host's thread) needs a
     * running game for its adapter, and no room plan stash, which needs one too.
     */
    private static void begin() {
        Engine.begin();
        Engine.aiInStep();
        Engine.session().plans = PlanStash.off();
    }

    /** One player faction, a small report layout, values that never change. */
    private static final ReportLayout SMALL = new ReportLayout(1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
    private static final CitySource CITY = new CitySource() {
        @Override
        public ReportLayout layout() {
            return SMALL;
        }

        @Override
        public int faction() {
            return 0;
        }

        @Override
        public int[] humans() {
            return new int[] { 0 };
        }

        @Override
        public void fill(double[] values) {
        }

        @Override
        public int indexOf(Field f, Object key) {
            return -1;
        }
    };

    /** An own-city session as PC {@code pc}: the world reads the reports through the fakes, nothing crosses. */
    private static Session ownCity(int pc) {
        begin();
        Session s = Engine.session();
        s.source = NO_BATTLE;
        s.city = CITY;
        s.inputApplier = r -> { };
        s.txnApplier = t -> { };
        Engine.localPc(pc);
        Engine.ownCity();
        Engine.seed(5);
        return s;
    }

    /** Runs whole steps, the city part drawing {@code cityDraws} times and the world part once; returns steps run. */
    private int steps(int max, int cityDraws) {
        int run = 0;
        while (run < max && Hooks.stepBegin()) {
            Hooks.stepPart(StepParts.CITY);
            for (int d = 0; d < cityDraws; d++) {
                Hooks.random(simulation).nextInt();
            }
            Hooks.stepPart(StepParts.WORLD_PART);
            Hooks.random(simulation).nextInt();
            Hooks.stepEnd();
            run++;
        }
        return run;
    }

    private static byte[] reportRecord(long takenAt, long appliesAt) {
        return reportRecord(0, takenAt, appliesAt);
    }

    private static byte[] reportRecord(int faction, long takenAt, long appliesAt) {
        ReportFeed f = new ReportFeed();
        f.write(new CityReport(SMALL, faction, takenAt, appliesAt, new double[SMALL.size()]).toBytes());
        return f.drain();
    }

    /** CITY with these human slots. */
    private static CitySource humans(int... slots) {
        return humansAt(slots[0], slots);
    }

    /** CITY with these human slots, this PC's city {@code own}'s. */
    private static CitySource humansAt(int own, int... slots) {
        return new CitySource() {
            @Override
            public ReportLayout layout() {
                return SMALL;
            }

            @Override
            public int faction() {
                return own;
            }

            @Override
            public int[] humans() {
                return slots;
            }

            @Override
            public void fill(double[] values) {
            }

            @Override
            public int indexOf(Field f, Object key) {
                return -1;
            }
        };
    }

    /**
     * ADR 0004: with several humans the world part waits for every other human's report, keeps each human's apart, and
     * the city tail applies only this PC's human's transactions.
     */
    @Test
    void theWorldWaitsForEveryOtherHumansReportAndKeepsEachApart() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.runFreely();
        assertEquals(0, steps(10, 1), "no load report of the human in slot 3 yet");
        assertTrue(Engine.reportsOut().length > 0, "this PC's load report went out before it waits for slot 3's");
        Engine.reportsIn(1, reportRecord(3, 1, 1));
        assertEquals(59, steps(100, 1), "slot 3's report taken at 30 is read from 60");
        Engine.reportsIn(1, reportRecord(3, 30, 60));
        Engine.reportsIn(1, reportRecord(3, 30, 60)); // a repeat changes nothing
        assertEquals(30, steps(100, 1));
        assertEquals(30, s.reports(3).current().takenAt);
        assertEquals(30, s.reports(0).current().takenAt, "this PC's own, taken here");
        assertEquals(2, Engine.stats().reportsReceived);
        assertThrows(IllegalArgumentException.class, () -> Engine.reportsIn(1, reportRecord(5, 60, 90)), "not PC 1's");
        assertThrows(IllegalArgumentException.class, () -> Engine.reportsIn(2, reportRecord(0, 60, 90)), "this PC's");
        assertThrows(IllegalArgumentException.class, () -> Engine.reportsIn(0, reportRecord(3, 60, 90)), "this PC");

        java.util.List<Txn> applied = new java.util.ArrayList<>();
        s.txnApplier = applied::add;
        Txn mine = new Txn();
        Txn theirs = new Txn();
        theirs.human = 3;
        s.ownTxns.accept(mine);
        s.ownTxns.accept(theirs);
        assertEquals(java.util.List.of(mine), applied, "slot 3's city is its own PC's");
    }

    /**
     * SOS-90: another PC's world runs to the step before a report's promise without the next; at 25x this PC's report
     * applies 200 steps after it is taken and promises the next 200 steps after the next report step.
     */
    @Test
    void aReportsPromiseSetsHowFarTheWorldRunsWithoutTheNext() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.runFreely();
        s.clock.agreedSpeed(25);
        ReportFeed f = new ReportFeed();
        f.write(new CityReport(SMALL, 3, 1, 1, 300, new double[SMALL.size()], java.util.List.of()).toBytes());
        Engine.reportsIn(1, f.drain());
        assertEquals(299, steps(400, 1), "slot 3 promised no report before step 300");
        java.util.List<byte[]> out = new ReportFeed().read(Engine.reportsOut());
        CityReport last = CityReport.fromBytes(out.get(out.size() - 1), SMALL);
        assertEquals(270, last.takenAt);
        assertEquals(470, last.appliesAt);
        assertEquals(500, last.nextAt);
    }

    /**
     * SOS-209: in own-city mode a player's division order (a muster, a guard, a placement) acts in that player's city
     * only, as a city command does; the general's changes apply as before, and in a battle every PC's order does.
     */
    @Test
    void aPlayersDivisionOrderActsInTheirOwnCityOnly() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        assertTrue(Hooks.cityOrderHere(0), "this PC's own order");
        assertFalse(Hooks.cityOrderHere(1), "PC 1's muster is for PC 1's city, not this one");
        assertTrue(Hooks.cityOrderHere(sosdet.ai.AiEntry.AI), "the general's change");
        Engine.runFreely();
        Engine.reportsIn(1, reportRecord(3, 1, 1));
        steps(20, 1);
        s.battle = new OwnBattle(Engine.step(), 3, s.pcOf(3), -1, s.streams.worldDraws());
        s.battle.awaiting = false;
        assertTrue(Hooks.cityOrderHere(1), "the battle is every PC's game");
    }

    /**
     * SOS-234 (and SOS-209's assault): a division order acts on every PC running the city the giver commands in. In an
     * assault an attacker's order for its invaders acts in the defender's city while its view of it runs; elsewhere a
     * player's order acts in their own city only, as before.
     */
    @Test
    void aDivisionOrderActsInTheCityItsGiverCommandsIn() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        assertTrue(Hooks.divOrderHere(0, 5), "the city's own player");
        assertFalse(Hooks.divOrderHere(1, 5), "another PC's order, for its own city");
        assertFalse(Hooks.divOrderHere(1, -1), "another PC's artillery order");
        assertTrue(Hooks.divOrderHere(sosdet.ai.AiEntry.AI, 5), "the general's change");
        s.assault = new Assault(0, 3, 0, -1, null, new int[0], 0, new int[0], new int[] {3}, new int[] {10});
        s.assault.started = true;
        assertFalse(Hooks.divOrderHere(1, 5), "the attacker without a view of the city");
        s.views[3] = new View(3, 1, 0, 0, -1);
        assertTrue(Hooks.divOrderHere(1, 5), "the attacker viewing the defender's city: its invaders (AiLog checks which)");
        assertTrue(Hooks.divOrderHere(1, -1), "and its artillery");
        assertTrue(Hooks.divOrderHere(0, 5), "the defender");
        s.views[3].thaw = 10;
        assertFalse(Hooks.divOrderHere(1, 5), "the attacker's view ended");
    }

    /**
     * Plan 0006: a battle holds every PC at its Engage step until the battle PC's battle is loaded; while it runs, every
     * PC draws the step's seed, acts as the battle's human, takes no reports and keeps the others' for after it.
     */
    @Test
    void anOwnCityBattleHoldsUntilLoadedThenRunsAsOneGame() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.runFreely();
        Engine.reportsIn(1, reportRecord(3, 1, 1));
        steps(20, 1);
        long step = Engine.step();
        s.battle = new OwnBattle(step, 3, s.pcOf(3), -1, s.streams.worldDraws());
        assertEquals(1, s.battle.pc, "slot 3's PC");
        assertEquals(0, steps(10, 1), "every PC holds until the battle is loaded");
        assertNull(Engine.battleOut(), "this PC isn't the battle PC");
        assertEquals(s.localHuman, s.humanNow(), "this PC's human until the battle loads");

        s.battle.awaiting = false; // as the battle's load sets it (Session.battleLoaded)
        assertEquals(s.stepSeed(step + 1), s.citySeed(step + 1), "every PC draws alike in the battle");
        assertEquals(3, s.humanNow(), "FACTIONS.player() is the battle's human on every PC");
        assertTrue(Hooks.cityCommandHere(1), "the battle is every PC's game");
        long reportsTaken = s.reportsTaken;
        assertEquals(100, steps(100, 1), "no report of slot 3 is waited for");
        assertEquals(reportsTaken, s.reportsTaken, "nor any taken");
        Engine.reportsIn(1, reportRecord(3, 200, 230));
        assertEquals(1, s.heldReports.size(), "kept for after the battle");
    }

    /**
     * SOS-83: in a battle between two humans each side's own PC starts and retreats its army; another PC can't. Start
     * waits for both sides. Against an NPC only the battle's human's PC retreats; with no own-city battle it is vanilla's.
     */
    @Test
    void eachSideStartsAndRetreatsOnlyItsOwnArmy() {
        Session s = ownCity(0);
        s.city = humans(0, 3, 5);
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.pcHuman(2, 5);
        assertEquals(0, s.retreatSide(2), "no own-city battle: vanilla's, army 0");
        s.battle = new OwnBattle(Engine.step(), 3, s.pcOf(3), 5, s.streams.worldDraws());
        assertFalse(s.deployReady(1), "army 0's side pressed Start: army 1's hasn't");
        assertFalse(s.deployReady(0), "a PC commanding neither side doesn't count");
        assertTrue(s.deployReady(2), "both sides pressed it");
        assertEquals(-1, s.retreatSide(0), "the host commands neither army");
        assertFalse(s.battle.army1Retreat);
        assertEquals(0, s.retreatSide(1), "slot 3's PC retreats army 0");
        assertFalse(s.battle.army1Retreat);
        assertEquals(1, s.retreatSide(2), "slot 5's PC retreats army 1");
        assertTrue(s.battle.army1Retreat, "army 0 wins, army 1 pays the penalty");

        s.battle = new OwnBattle(Engine.step(), 3, s.pcOf(3), -1, s.streams.worldDraws());
        assertTrue(s.deployReady(1), "against an NPC Start needs one press");
        assertEquals(-1, s.retreatSide(2), "against an NPC another human can't retreat it");
        assertEquals(0, s.retreatSide(1));
    }

    /** SOS-89: a message is shown on the PC of the human FACTIONS.player() is when it is sent, and nowhere else. */
    @Test
    void aMessageShowsOnlyOnItsHumansPc() {
        assertTrue(Hooks.messageHere(), "without a session: every message");
        begin();
        Session s = Engine.session();
        s.city = humans(0, 3);
        s.localHuman = 3;
        assertTrue(Hooks.messageHere(), "outside the step: this PC's player's");
        s.part = StepParts.WORLD_PART;
        s.currentHuman = 0;
        assertFalse(Hooks.messageHere(), "the world part working on slot 0, a raid on the host: not here");
        s.currentHuman = 3;
        assertTrue(Hooks.messageHere(), "the world part working on this PC's human");
        s.part = -1;
        s.viewHuman = 0;
        assertFalse(Hooks.messageHere(), "the viewed city's messages: its owner's");
        s.viewHuman = -1;
        s.loading = true;
        s.part = StepParts.WORLD_PART;
        s.currentHuman = 0;
        assertTrue(Hooks.messageHere(), "while a game loads: every message");
    }

    /** SOS-46 M3 to M5: a per-human slice is the human's ordinal among the human slots, whoever reads. */
    @Test
    void eachHumanReadsItsOwnSlice() {
        assertEquals(16, Hooks.HUMANS_MAX);
        assertEquals(0, Hooks.humanIndex(), "without a session: slot 0's");
        begin();
        Session s = Engine.session();
        s.city = humans(0, 3, 7);
        s.localHuman = 3;
        assertEquals(1, Hooks.humanIndex(), "outside the step: this PC's human");
        s.part = StepParts.WORLD_PART;
        s.currentHuman = 7;
        assertEquals(2, Hooks.humanIndex(), "in the world part: the current human");
        int before = Hooks.currentHumanSwap(0);
        assertEquals(0, Hooks.humanIndex());
        Hooks.currentHumanSwap(before);
        assertEquals(2, Hooks.humanIndex());
        assertThrows(IllegalStateException.class, () -> Engine.asHuman(0), "never in the step");
        s.part = -1;
        assertEquals(-1, Engine.asHuman(7));
        assertEquals(2, Hooks.humanIndex(), "read as slot 7 between steps");
        assertEquals(7, Engine.asHuman(-1));
        assertEquals(1, Hooks.humanIndex(), "this PC's own again");
        assertThrows(IllegalArgumentException.class, () -> Engine.asHuman(5), "slot 5 is no human");
        s.localHuman = 5;
        assertThrows(IllegalStateException.class, () -> Hooks.humanIndex(), "a slot that is no human has no slice");
        s.loading = true;
        assertEquals(0, Hooks.humanIndex(), "while a game loads: slot 0's");
        s.loading = false;
        s.localHuman = 0;
        s.currentHuman = 0;
    }

    /** ADR 0004 (SOS-46): with several humans the run doesn't start until each human has exactly one PC. */
    @Test
    void severalHumansNeedOnePcEach() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        Engine.pcHuman(1, 3);
        Engine.runFreely();
        assertThrows(IllegalStateException.class, () -> steps(1, 1), "slot 0 has no PC");
        assertThrows(IllegalStateException.class, () -> Engine.reportsFrom(1), "each PC runs its own human's city");
    }

    /** ADR 0005 §1: an own city's draws are its own; the hash counts the world part's, so two cities compare equal. */
    @Test
    void anOwnCitysDrawsNeverReachTheHash() {
        ownCity(0);
        Engine.runFreely();
        assertEquals(30, steps(30, 0));
        long quiet = Engine.hash(30);
        Engine.end();
        ownCity(1);
        Engine.runFreely();
        assertEquals(30, steps(30, 3));
        assertEquals(quiet, Engine.hash(30));
        assertThrows(IllegalStateException.class, () -> Engine.resyncSave(null), "a whole-game resync would take the city");
    }

    /** SOS-38's follower: the world part waits at each step for the source's report it reads (ADR 0005 §4). */
    @Test
    void aFollowerRunsTheWorldOnTheSourcesReportsAndWaitsForThem() {
        Session s = ownCity(1);
        Engine.reportsFrom(0);
        Engine.runFreely();
        assertEquals(0, steps(10, 1), "no load report from PC 0 yet");
        byte[] load = reportRecord(1, 1);
        Engine.reportsIn(0, Arrays.copyOf(load, 3)); // in any pieces
        Engine.reportsIn(0, Arrays.copyOfRange(load, 3, load.length));
        assertEquals(59, steps(100, 1), "the report taken at 30 is read from 60");
        Engine.reportsIn(0, reportRecord(30, 60));
        Engine.reportsIn(0, reportRecord(30, 60)); // a repeat changes nothing
        assertEquals(30, steps(100, 1));
        assertEquals(89, Engine.step());
        assertEquals(30, s.reports(0).current().takenAt);
        assertEquals(2, Engine.stats().reportsReceived);
        assertTrue(Engine.reportsOut().length > 0, "the follower's own reports still go out");
        assertThrows(IllegalArgumentException.class, () -> Engine.reportsIn(2, load), "the world reads PC 0's city");
    }

    @Test
    void anUnsavedBoostComesFromTheLoadSeedNotTheDraw() {
        assertEquals(0.7, Hooks.unsavedBoost(3, 0.7), "no session: vanilla's draw");
        Engine.begin();
        assertEquals(0.7, Hooks.unsavedBoost(3, 0.7), "no load seed: vanilla's draw");
        Engine.armLoadSeed(559403157);
        double boost = Hooks.unsavedBoost(3, 0.7);
        assertEquals(boost, Hooks.unsavedBoost(3, 0.9), "whatever this PC drew");
        assertNotEquals(boost, Hooks.unsavedBoost(4, 0.7), "each recipe its own");
        for (int recipe = 0; recipe < 200; recipe++) {
            double b = Hooks.unsavedBoost(recipe, 0.7);
            assertTrue(b >= 0.65 && b < 1.0, "FBoost.randomize's range: " + b);
        }
        Engine.end();
        Engine.begin();
        Engine.armLoadSeed(559403157);
        assertEquals(boost, Hooks.unsavedBoost(3, 0.8), "the same at a later session's load");
    }

    @AfterEach
    void endSession() {
        Engine.end();
    }

    @Test
    void withoutASessionEveryHookIsVanilla() {
        assertFalse(Engine.active());
        assertFalse(Hooks.fixedSteps());
        assertFalse(Hooks.skipPausedFrame());
        assertTrue(Hooks.autoSaveAllowed());
        assertFalse(Hooks.worldHeld());
        assertFalse(Hooks.battleStateInStep());
        assertSame(simulation, Hooks.random(simulation));
        assertFalse(Hooks.battleJobsNow(1.0 / 60));
        assertFalse(Hooks.threadRunsInStep(false));
        assertFalse(Hooks.threadRunsInStep(true));
        assertTrue(Hooks.slaveWorking(true));
        assertFalse(Hooks.slaveWorking(false));
        assertFalse(Hooks.pathsNow());
        assertEquals(3, Hooks.simulationValue(3, 1));
        assertTrue(Hooks.cameraMatters());
        assertTrue(Hooks.localDraft(true));
        assertEquals(7, Hooks.cacheKey(7));
        assertTrue(Hooks.developerFlag(true));
        assertEquals(0.75, Hooks.simulationValue(0.75, 0.0));
        assertFalse(Hooks.sharedStateOnly());
        Hooks.cosmeticBegin(); // no-ops, no failure
        Hooks.cosmeticEnd();
        Hooks.loadBegin();
        Hooks.loadEnd();
        assertThrows(IllegalStateException.class, Engine::step);
    }

    @Test
    void aSessionRunsWholeStepsUpToItsLimit() {
        begin();
        assertTrue(Hooks.fixedSteps());
        Engine.runUntil(2);
        int ran = 0;
        for (int i = Hooks.stepsFor(0.1); i > 0; i--) { // 6 steps of game time
            if (!Hooks.stepBegin()) {
                break;
            }
            assertSame(simulation, Hooks.random(simulation));
            assertTrue(Hooks.battleJobsNow(Engine.STEP_SECONDS));
            Hooks.stepEnd();
            ran++;
        }
        assertEquals(2, ran);
        assertEquals(2, Engine.step());
        assertNotSame(simulation, Hooks.random(simulation));
        Stats stats = Engine.stats();
        assertEquals(2, stats.simulationDraws);
        assertEquals(2, stats.timedSteps);
    }

    @Test
    void battleJobsUseTheSessionStepForTheirBeat() {
        begin();
        Engine.session().source = NO_BATTLE;
        Engine.runFreely();
        int[] status = {0};
        Runnable none = () -> { };
        for (int i = Hooks.stepsFor(1.0); i > 0 && Hooks.stepBegin(); i--) {
            Hooks.runBattleJobs(none, none, none, none, () -> status[0]++);
            Hooks.stepEnd();
        }
        assertEquals(2, status[0]); // steps 30 and 60
    }

    @Test
    void theStateIsHashedEveryThirtyStepsAndAgainFromALoad() {
        begin();
        Engine.session().source = NO_BATTLE;
        Engine.runFreely();
        for (int i = Hooks.stepsFor(1.0); i > 0 && Hooks.stepBegin(); i--) {
            Hooks.random(simulation).nextInt();
            Hooks.stepEnd();
        }
        assertEquals(2, Engine.stats().hashes);
        long at30 = Engine.hash(30);
        assertTrue(at30 != Engine.hash(60), "the clock section moves on");
        assertThrows(IllegalArgumentException.class, () -> Engine.hash(45));
        Engine.resetStats();
        Hooks.loadBegin();
        Hooks.loadEnd();
        Engine.runFreely();
        for (int i = Hooks.stepsFor(0.5); i > 0 && Hooks.stepBegin(); i--) {
            Hooks.random(simulation).nextInt();
            Hooks.stepEnd();
        }
        assertEquals(at30, Engine.hash(30), "draws since the load, not since the stats were reset");
        assertThrows(IllegalStateException.class, () -> Engine.hashEvery(15), "only at step 0");
        assertEquals(HashLog.DEFAULT_INTERVAL, 30);
    }

    /** Runs steps 1 to 5, drawing once per step plus {@code extra} times at step 2; returns step 5's draw. */
    private static int fifthStepDraw(Random generator, int extra) {
        begin();
        Engine.seed(42);
        Engine.runFreely();
        int last = 0;
        for (int i = Hooks.stepsFor(5 * Engine.STEP_SECONDS + 1e-9); i > 0 && Hooks.stepBegin(); i--) {
            last = Hooks.random(generator).nextInt();
            if (Engine.step() == 2) {
                for (int e = 0; e < extra; e++) {
                    Hooks.random(generator).nextInt();
                }
            }
            Hooks.stepEnd();
        }
        assertEquals(5, Engine.step());
        Engine.end();
        return last;
    }

    @Test
    void theStreamIsReseededEveryStepFromTheSeedAndTheStep() {
        int plain = fifthStepDraw(new Random(1), 0);
        assertEquals(plain, fifthStepDraw(new Random(99), 7), "earlier draws and the generator's history don't matter");
        assertThrows(IllegalStateException.class, () -> {
            begin();
            Engine.runFreely();
            Hooks.stepsFor(0.1);
            Hooks.stepBegin();
            Hooks.stepEnd();
            Engine.seed(1);
        }, "the seed is set at step 0");
    }

    @Test
    void theStepLengthFollowsTheAgreedSpeed() {
        begin();
        Engine.runFreely();
        // frames a second apart: longer than a frame may be, so each takes the game time given (SOS-42)
        assertEquals(60, Hooks.stepsFor(1.0, 1, Pacer.SECOND), "1x: 1/60 s steps");
        assertEquals(1.0 / 60, Hooks.stepSeconds());
        assertEquals(16, Hooks.stepsFor(1.0, 5, 2 * Pacer.SECOND),
                "in-step, one PC: 5x is the agreed speed at once, 1/16 s steps");
        assertEquals(1.0 / 16, Hooks.stepSeconds());
        assertEquals(16, Hooks.stepsFor(1.0, 0, 3 * Pacer.SECOND), "paused: the length stays");
        assertEquals(30, Hooks.stepsFor(1.0, 1.5, 4 * Pacer.SECOND), "1.5x: 1/30 s steps (SOS-42)");
        assertEquals(1.0 / 30, Hooks.stepSeconds());
        Engine.end();
        begin();
        Engine.speed(25);
        assertEquals(1.0 / 16, Hooks.stepSeconds(), "the starting speed, set at step 0");
        assertEquals(25.0, Engine.stats().agreedSpeed);
        Engine.runFreely();
        Hooks.stepsFor(0.1, 25);
        Hooks.stepBegin();
        Hooks.stepEnd();
        assertThrows(IllegalStateException.class, () -> Engine.speed(1), "only at step 0");
    }

    @Test
    void stepZeroRunsInsideTheSimulationAndOnlyOnce() {
        begin();
        Random[] drawn = new Random[1];
        Engine.atStepZero(() -> drawn[0] = Hooks.random(simulation));
        assertSame(simulation, drawn[0]);
        assertNotSame(simulation, Hooks.random(simulation));
        Engine.runUntil(1);
        Hooks.stepsFor(Engine.STEP_SECONDS * 1.5);
        assertTrue(Hooks.stepBegin());
        Hooks.stepEnd();
        assertThrows(IllegalStateException.class, () -> Engine.atStepZero(() -> { }));
    }

    @Test
    void aLoadRestartsTheSessionAtStepZero() {
        begin();
        Engine.runFreely();
        Hooks.stepsFor(0.1);
        Hooks.stepBegin();
        Hooks.stepEnd();
        Hooks.loadBegin();
        Hooks.loadEnd();
        assertEquals(0, Engine.step());
        Hooks.stepsFor(1.0);
        assertFalse(Hooks.stepBegin(), "after a load the session holds until told to run");
    }

    @Test
    void localSettingsAndTheCameraStopMattering() {
        begin();
        assertEquals(1, Hooks.simulationValue(3, 1));
        assertFalse(Hooks.cameraMatters());
        assertFalse(Hooks.autoSaveAllowed());
        assertTrue(Hooks.threadRunsInStep(false));
        assertTrue(Hooks.threadRunsInStep(true), "in-step mode: the general's job runs in the step too");
        assertFalse(Hooks.slaveWorking(true), "a battle thread is only working while its job runs in the step");
    }

    @Test
    void theWorldStepReadsNoLocalDraftDeveloperFlagOrProfileValue() {
        begin();
        assertTrue(Hooks.localDraft(true), "between steps the UI still shows this PC's upgrade draft");
        assertFalse(Hooks.localDraft(false));
        assertFalse(Hooks.developerFlag(true));
        assertEquals(0.0, Hooks.simulationValue(0.75, 0.0));
        assertTrue(Hooks.sharedStateOnly());
        Engine.runFreely();
        Hooks.stepsFor(Engine.STEP_SECONDS + 1e-9);
        assertTrue(Hooks.stepBegin());
        assertFalse(Hooks.localDraft(true), "inside the step the real levels count");
        assertFalse(Hooks.outsideStep());
        Hooks.stepEnd();
        assertTrue(Hooks.outsideStep());
    }

    @Test
    void theStepsQuestionsAreKeptByStepAndOrderAndTakenOnce() {
        begin();
        assertFalse(Hooks.stepPromptsKept(), "between steps a question is the game's own");
        Engine.runFreely();
        Hooks.stepsFor(Engine.STEP_SECONDS + 1e-9);
        assertTrue(Hooks.stepBegin());
        assertTrue(Hooks.stepPromptsKept());
        String yes = "yes";
        String no = "no";
        long asked = Engine.step();
        long first = Hooks.stepPromptOpened(yes, no);
        long second = Hooks.stepPromptOpened(yes, null);
        Hooks.stepEnd();
        assertEquals(asked * 64 + 32, first, "the key is the step that asked and the order in it: a city question's 32 on");
        assertEquals(first + 1, second);
        assertEquals(first, Hooks.stepPromptOldest());
        assertSame(no, Hooks.stepPromptTake(first, false));
        assertEquals(null, Hooks.stepPromptTake(first, true), "a second answer finds it gone");
        assertEquals(null, Hooks.stepPromptTake(second, false), "no action for that answer");
        assertEquals(-1, Hooks.stepPromptOldest());
    }

    /** ADR 0004 (SOS-46): a world question asks the current human; only that human's PC shows it, and only its answer applies. */
    @Test
    void aWorldQuestionIsItsHumansOnly() {
        begin();
        Session s = Engine.session();
        Engine.runFreely();
        Hooks.stepsFor(Engine.STEP_SECONDS + 1e-9);
        assertTrue(Hooks.stepBegin());
        s.part = StepParts.WORLD_PART;
        s.currentHuman = 3;
        long asked = Engine.step();
        assertEquals(-1, Hooks.stepPromptOpened("yes", "no"), "slot 3's question doesn't show on slot 0's PC");
        s.currentHuman = 0;
        long mine = Hooks.stepPromptOpened("yes", "no");
        s.part = -1;
        Hooks.stepEnd();
        assertEquals(asked * 64 + 1, mine, "world questions count apart from city ones, from 0");
        assertTrue(Hooks.stepPromptWorld(mine));
        assertEquals(mine, Hooks.stepPromptOldest(), "the rig answers only this PC's human's");
        s.currentHuman = 0;
        assertEquals(null, Hooks.stepPromptTake(asked * 64, true), "slot 0 can't answer slot 3's question");
        s.currentHuman = 3;
        assertEquals("yes", Hooks.stepPromptTake(asked * 64, true), "slot 3's answer applies");
        s.currentHuman = 0;
    }

    /** SOS-46 M2: the world part works on a human for one call and gets the one before back, nested or not. */
    @Test
    void theCurrentHumanSwapsAndComesBack() {
        assertEquals(0, Hooks.currentHumanSwap(5), "without a session nothing changes");
        assertEquals(7, Hooks.worldInvasionRef(7), "without a session an invasion keeps its city's ref");
        begin();
        Session s = Engine.session();
        s.part = StepParts.WORLD_PART;
        s.currentHuman = 2;
        int outer = Hooks.currentHumanSwap(5);
        assertEquals(2, outer);
        assertEquals(5, s.currentHuman);
        int inner = Hooks.currentHumanSwap(1);
        assertEquals(5, inner);
        assertEquals((1 << 24) + 7, Hooks.worldInvasionRef(7), "the world names an invasion by its city's human");
        Hooks.currentHumanSwap(inner);
        assertEquals(5, s.currentHuman, "the inner call gives the outer human back");
        Hooks.currentHumanSwap(outer);
        assertEquals(2, s.currentHuman, "and the outer call the one before");
        s.part = -1;
        assertEquals(7, Hooks.worldInvasionRef(7), "outside the world part a ref is the city's own");
        s.currentHuman = 0;
    }

    @Test
    void aFreezeBeforeThePeersFirstReportAppliesOnce() {
        Session s = ownCity(0);
        boolean[] frozen = new boolean[Session.SLOTS];
        CityReport last = new CityReport(SMALL, 3, 900, 930, new double[SMALL.size()]);
        byte[][] saved = {last.toBytes(), new sosdet.report.Reports().ledgerOut()};
        s.city = savedGame(humans(0, 3), frozen, slot -> slot == 3 ? saved : null);
        java.util.List<Integer> calls = new java.util.ArrayList<>();
        s.freezer = slot -> {
            calls.add(slot);
            frozen[slot] = true;
        };
        s.ai(sosdet.ai.AiLog.host(1, REMOVALS));
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.runFreely();
        assertNull(Engine.freezeRefusal(3));
        Engine.freezeHuman(3);
        assertEquals(40, steps(40, 1));
        assertEquals(java.util.List.of(3), calls);
        assertTrue(s.iced(3));
    }

    @Test
    void aFreezeWithNoReportOfTheCityIsRefused() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        s.ai(sosdet.ai.AiLog.host(1, REMOVALS));
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.runFreely();
        assertEquals("That player's city hasn't reported yet.", Engine.freezeRefusal(3));
        assertThrows(IllegalStateException.class, () -> Engine.freezeHuman(3));
        assertFalse(s.removing[3], "nothing changed");
        assertNull(Engine.removeRefusal(3, false), "a removal needs no report");
    }

    /** Applies the removal entries of a log as the game's applier does (SOS-66); nothing else. */
    private static final sosdet.ai.AiApplier REMOVALS = e -> {
        if (e.kind == sosdet.ai.AiEntry.REMOVE) {
            Hooks.humanRemoved(e.intAt(0), e.ints() > 3 && e.intAt(3) == 1);
        }
    };

    /**
     * SOS-193: the host freezes a human whose player left. It waits for none of that human's reports past the last one it
     * has; from the entry's step that human is frozen, not retired, and every PC reads its last report on. A late report
     * is dropped, nobody waits for it, and the host can still remove it for good.
     */
    @Test
    void theHostFreezesAHumanAndItsLastReportIsReadOn() {
        Session s = ownCity(0);
        boolean[] frozen = new boolean[Session.SLOTS];
        CitySource base = humans(0, 3);
        s.city = new CitySource() {
            @Override
            public ReportLayout layout() {
                return base.layout();
            }

            @Override
            public int faction() {
                return base.faction();
            }

            @Override
            public int[] humans() {
                return base.humans();
            }

            @Override
            public void fill(double[] values) {
                base.fill(values);
            }

            @Override
            public int indexOf(sosdet.report.Field f, Object key) {
                return base.indexOf(f, key);
            }

            @Override
            public boolean frozen(int slot) {
                return frozen[slot];
            }
        };
        java.util.List<Integer> retired = new java.util.ArrayList<>();
        s.remover = retired::add;
        s.freezer = slot -> frozen[slot] = true;
        s.ai(sosdet.ai.AiLog.host(1, REMOVALS));
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.runFreely();
        Engine.reportsIn(1, reportRecord(3, 1, 1));
        assertEquals(59, steps(100, 1), "slot 3's last report, taken at 1, is read to step 59");
        assertThrows(IllegalArgumentException.class, () -> Engine.freezeHuman(0), "the host's own human");
        assertNull(Engine.freezeRefusal(3));

        Engine.freezeHuman(3);
        assertNotNull(Engine.freezeRefusal(3), "once");
        assertEquals(30, steps(30, 1), "no more waiting for slot 3; its entry is stamped for step 90");
        assertFalse(Engine.frozen(3), "nothing freezes before the entry's step");
        assertEquals(1, steps(1, 1));
        assertTrue(Engine.frozen(3), "frozen in step 90's world part");
        assertTrue(retired.isEmpty(), "not retired");
        assertFalse(Engine.retired(3));
        assertEquals(1, s.reports(3).current().takenAt, "its last report is read on");
        Engine.reportsIn(1, reportRecord(3, 60, 90));
        assertEquals(1, s.reports(3).current().takenAt, "a late one is dropped");
        assertEquals("That player is frozen already.", Engine.freezeRefusal(3));
        assertEquals(100, steps(100, 1), "nobody waits for it");
        assertEquals(1, s.reports(3).current().takenAt);

        assertNull(Engine.removeRefusal(3, false), "the host can remove a frozen human for good");
        Engine.removeHuman(3);
        assertEquals(31, steps(31, 1));
        assertEquals(java.util.List.of(3), retired, "retired at the removal entry's step");
    }

    /**
     * SOS-66: the host removes a human whose PC is gone. It waits for none of that human's reports past the last one
     * it has, and at the removal entry's step it retires that human, whose reports it reads no more.
     */
    @Test
    void theHostWaitsNoMoreForARemovedHumanAndRetiresItAtTheEntrysStep() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        java.util.List<Integer> retired = new java.util.ArrayList<>();
        s.remover = retired::add;
        s.ai(sosdet.ai.AiLog.host(1, REMOVALS));
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.runFreely();
        Engine.reportsIn(1, reportRecord(3, 1, 1));
        assertEquals(59, steps(100, 1), "slot 3's last report, taken at 1, is read to step 59");
        assertThrows(IllegalArgumentException.class, () -> Engine.removeHuman(0), "the host's own human");
        assertThrows(IllegalArgumentException.class, () -> Engine.removeHuman(5), "no human");
        assertNotNull(Engine.removeRefusal(0, false), "the host's own player");
        assertNotNull(Engine.removeRefusal(5, false), "no human");
        assertNull(Engine.removeRefusal(3, false));
        assertNotNull(Engine.removeRefusal(3, true), "after the start");

        Engine.removeHuman(3);
        assertThrows(IllegalStateException.class, () -> Engine.removeHuman(3), "once");
        assertEquals("That player is already removed.", Engine.removeRefusal(3, false));
        assertEquals(30, steps(30, 1), "no more waiting for slot 3; its entry is stamped for step 90");
        assertTrue(retired.isEmpty(), "nothing retires before the entry's step");
        assertFalse(Engine.retired(3));
        boolean[] closed = new boolean[1];
        s.armyOwner = army -> army == 7 ? 3 : -1;
        Hooks.worldPromptOpened("a battle of slot 0 against slot 3's army 7", () -> closed[0] = true, () -> { },
                new int[] { 7 });
        assertEquals(1, steps(1, 1));
        assertEquals(java.util.List.of(3), retired, "retired in step 90's world part");
        assertTrue(closed[0], "a prompt holding one of its armies closes, whoever it asks");
        assertNull(Hooks.worldPrompt());
        assertTrue(Engine.retired(3));
        assertNull(s.reports(3).current(), "its reports are read no more");
        Engine.reportsIn(1, reportRecord(3, 60, 90));
        assertNull(s.reports(3).current(), "and a late one is dropped");
        assertEquals(100, steps(100, 1));
    }

    /**
     * SOS-66: a peer held by a removed human's missing report learns the removal from the host's log, reads the same
     * last report as the host, and retires that human at the same step.
     */
    @Test
    void aPeerFindsTheRemovalInTheLogAndRetiresAtTheSameStep() {
        sosdet.ai.AiLog host = sosdet.ai.AiLog.host(1, REMOVALS);
        Session s = ownCity(2);
        s.city = humansAt(5, 0, 3, 5);
        java.util.List<Integer> retired = new java.util.ArrayList<>();
        s.remover = retired::add;
        s.ai(sosdet.ai.AiLog.peer(1, REMOVALS));
        Engine.localPc(2);
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        Engine.pcHuman(2, 5);
        Engine.runFreely();
        for (long taken = 1; taken < 200; taken = taken == 1 ? 30 : taken + 30) {
            Engine.reportsIn(0, reportRecord(0, taken, taken == 1 ? 1 : taken + 30));
        }
        Engine.reportsIn(1, reportRecord(3, 1, 1));
        for (long step = 1; step <= 59; step++) {
            host.stepBegin(step);
        }
        Engine.aiLogIn(host.logOut());
        assertEquals(59, steps(100, 1), "held by slot 3's missing report");

        host.captureRemove(sosdet.ai.AiEntry.ints(3, 0, 1)); // as Engine.removeHuman logs it: slot 3's last report, taken at 1
        host.stepBegin(60);
        Engine.aiLogIn(host.logOut());
        assertEquals(30, steps(30, 1), "the removal in the log: no more waiting for slot 3");
        assertTrue(retired.isEmpty());
        assertEquals(1, steps(1, 1), "step 90, as on the host");
        assertEquals(java.util.List.of(3), retired);
        assertTrue(Engine.retired(3));
    }

    /**
     * Playtest 2026-11-14: only the host sets the world's speed. A press of another speed on a PC that follows it
     * changes nothing there: the buttons go back to the agreed speed and the press is a request, taken once. A press of
     * the agreed speed, or a pause, asks for nothing.
     */
    @Test
    void aPeersSpeedPressOnlyAsksTheHost() {
        begin();
        Session s = Engine.session();
        s.ai(sosdet.ai.AiLog.peer(1, REMOVALS));
        Engine.followAgreedSpeed();
        Engine.runFreely();
        s.speedSeen(1); // the agreed speed: no change
        assertEquals(0.0, Engine.takeSpeedAsked());
        s.speedSeen(25);
        assertEquals(25.0, Engine.takeSpeedAsked(), "a request");
        assertEquals(0.0, Engine.takeSpeedAsked(), "taken once");
        assertEquals(1.0, s.takeSpeedShown(), "the buttons go back to the agreed speed");
        assertEquals(1.0, s.clock.agreedSpeed(), "nothing changed");
        s.speedSeen(1); // the buttons back on the agreed speed: no press
        s.speedSeen(0); // a pause is no request
        assertEquals(0.0, Engine.takeSpeedAsked());
        assertEquals(-1.0, s.takeSpeedShown());
    }

    /** SOS-66: a resumed campaign starts without a missing player's human: no PC waits for its load report. */
    @Test
    void aHumanRemovedAtTheStartSendsNoLoadReport() {
        Session s = ownCity(0);
        s.city = humans(0, 3);
        java.util.List<Integer> retired = new java.util.ArrayList<>();
        s.remover = retired::add;
        Engine.pcHuman(0, 0);
        assertNull(Engine.removeRefusal(3, true));
        Engine.removeHumanAtStart(3);
        Engine.runFreely();
        assertEquals(50, steps(50, 1), "slot 3 has no PC and sends nothing");
        assertEquals(java.util.List.of(3), retired, "retired in the first world part");
        Hooks.stepsFor(0);
        assertThrows(IllegalStateException.class, () -> Engine.removeHumanAtStart(3), "after the start");
    }

    /**
     * SOS-239: a human removed at a resume's start has armies, and disbanding them reads its city. No PC sent a report
     * of it, so every PC reads the save's last report; a save from before the last reports gives an empty one. Before,
     * the read hit no report and the host crashed at step 0.
     */
    @Test
    void aHumanRemovedAtTheStartRetiresOnTheReportTheSaveHolds() {
        Session s = ownCity(0);
        double[] v = new double[SMALL.size()];
        v[SMALL.slot(Field.CREDITS, 0)] = 500;
        CityReport last = new CityReport(SMALL, 3, 900, 930, v);
        byte[][] saved = {last.toBytes(), new sosdet.report.Reports().ledgerOut()};
        s.city = savedGame(humans(0, 3), new boolean[Session.SLOTS], slot -> slot == 3 ? saved : null);
        java.util.List<CityReport> readAtRetire = new java.util.ArrayList<>();
        s.remover = slot -> readAtRetire.add(s.reports(slot).current());
        Engine.pcHuman(0, 0);
        Engine.removeHumanAtStart(3);
        Engine.runFreely();
        assertEquals(50, steps(50, 1));
        assertEquals(java.util.List.of(last), readAtRetire, "its armies disband on the save's last report");
    }

    @Test
    void aHumanRemovedAtTheStartOfAnOlderSaveRetiresOnAnEmptyReport() {
        Session s = ownCity(0);
        s.city = humans(0, 3); // holds no last reports
        java.util.List<Double> creditsAtRetire = new java.util.ArrayList<>();
        s.remover = slot -> creditsAtRetire.add(s.reports(slot).value(Field.CREDITS, 0));
        Engine.pcHuman(0, 0);
        Engine.removeHumanAtStart(3);
        Engine.runFreely();
        assertEquals(50, steps(50, 1));
        assertEquals(java.util.List.of(0.0), creditsAtRetire, "an empty report, the same on every PC");
    }

    @Test
    void aSupplyInFlightAtACampaignSaveReachesTheWorldOnceAfterItsLoad() {
        supplyAcrossALoad(0, false); // waiting for the city's next report
        supplyAcrossALoad(29, false); // in a report that hasn't applied
    }

    @Test
    void aReturningPlayersCitySendsNothingAgainFromItsOldSave() {
        supplyAcrossALoad(29, true);
    }

    private void supplyAcrossALoad(int stepsBeforeTheSave, boolean returning) {
        Session s = ownCity(0);
        Engine.pcHuman(0, 0);
        Engine.runFreely();
        java.util.List<sosdet.report.Input> delivered = new java.util.ArrayList<>();
        s.inputApplier = r -> delivered.addAll(r.inputs);
        assertEquals(1, steps(1, 1));
        sosdet.report.Input supply = new sosdet.report.Input(sosdet.report.InputKind.SUPPLY, 2, new byte[] {7, 1, 5});
        s.cityInputs.add(supply);
        s.sentSupplies.sent(2, 7, 1, 5, 4, 10);
        assertEquals(stepsBeforeTheSave, steps(stepsBeforeTheSave, 1));
        assertTrue(delivered.isEmpty());
        byte[] saved = Hooks.inFlightOut();
        s.afterLoad();
        s.city = savedGame(CITY, new boolean[Session.SLOTS], slot -> null, slot -> slot == 0 ? saved : null);
        assertEquals(0, s.sentSupplies.pending(2, 7, 1));
        if (returning) {
            s.inFlightStays();
        }
        Engine.runFreely();
        assertEquals(1, steps(1, 1));
        assertEquals(returning ? 0 : 5, s.sentSupplies.pending(2, 7, 1), "the city counts it as on its way");
        assertEquals(99, steps(99, 1));
        assertEquals(returning ? java.util.List.of() : java.util.List.of(supply), delivered);
        Engine.end();
    }

    /** {@code base} as a loaded save has it: these frozen humans, and these last reports of the playing ones. */
    private static CitySource savedGame(CitySource base, boolean[] frozen, java.util.function.IntFunction<byte[][]> last) {
        return savedGame(base, frozen, last, slot -> null);
    }

    private static CitySource savedGame(CitySource base, boolean[] frozen, java.util.function.IntFunction<byte[][]> last,
            java.util.function.IntFunction<byte[]> inFlight) {
        return new CitySource() {
            @Override
            public byte[] inFlight(int slot) {
                return inFlight.apply(slot);
            }

            @Override
            public ReportLayout layout() {
                return base.layout();
            }

            @Override
            public int faction() {
                return base.faction();
            }

            @Override
            public int[] humans() {
                return base.humans();
            }

            @Override
            public void fill(double[] values) {
                base.fill(values);
            }

            @Override
            public int indexOf(Field f, Object key) {
                return base.indexOf(f, key);
            }

            @Override
            public boolean frozen(int slot) {
                return frozen[slot];
            }

            @Override
            public byte[][] lastReport(int slot) {
                return frozen[slot] ? null : last.apply(slot);
            }
        };
    }

    /**
     * A resumed campaign starts with a missing player's human frozen: no PC waits for its load report. It freezes in the
     * first world part as in play, and every PC reads its city from the last report the save holds, with the save's open
     * changes to it.
     */
    @Test
    void aHumanFrozenAtTheStartReadsTheReportTheSaveHolds() {
        Session s = ownCity(0);
        boolean[] frozen = new boolean[Session.SLOTS];
        double[] v = new double[SMALL.size()];
        v[SMALL.slot(Field.CREDITS, 0)] = 500;
        CityReport last = new CityReport(SMALL, 3, 900, 930, v);
        sosdet.report.Reports open = new sosdet.report.Reports();
        open.stamp(last);
        open.applyDue(930);
        open.change(931, Field.CREDITS, 0, 40); // the world paid slot 3 after that report was taken
        byte[][] saved = {last.toBytes(), open.ledgerOut()};
        s.city = savedGame(humans(0, 3), frozen, slot -> slot == 3 ? saved : null);
        java.util.List<Integer> retired = new java.util.ArrayList<>();
        s.remover = retired::add;
        s.freezer = slot -> {
            assertNotNull(s.reports(slot).current(), "the freeze has its report, as in play");
            frozen[slot] = true;
        };
        Engine.pcHuman(0, 0);
        assertThrows(IllegalArgumentException.class, () -> Engine.freezeHumanAtStart(0), "the host's own human");
        assertEquals("The player at this PC can't be frozen.", Engine.freezeAtStartRefusal(0));
        assertEquals("Slot 5 doesn't belong to a player.", Engine.freezeAtStartRefusal(5));
        assertNull(Engine.freezeAtStartRefusal(3));

        Engine.freezeHumanAtStart(3);
        assertEquals("That player is frozen already.", Engine.freezeAtStartRefusal(3));
        assertThrows(IllegalStateException.class, () -> Engine.freezeHumanAtStart(3), "once");
        assertNotNull(Engine.removeRefusal(3, true));
        assertFalse(Engine.frozen(3), "it freezes in the first world part");
        Engine.runFreely();
        assertEquals(50, steps(50, 1), "slot 3 has no PC and sends nothing");
        assertTrue(Engine.frozen(3));
        assertTrue(retired.isEmpty(), "frozen, not retired");
        assertEquals(last, s.reports(3).current(), "the save's last report");
        assertEquals(540.0, s.reports(3).value(Field.CREDITS, 0), "with the save's open change to it");
        assertEquals(50, steps(50, 1));
        assertEquals(last, s.reports(3).current(), "and reads it on");
    }

    /**
     * A save from before the last reports holds none to freeze with: the host removes the missing player or waits. After
     * the start it is too late. A human whose PC is there reads that PC's load report, never the save's.
     */
    @Test
    void aFreezeAtTheStartIsRefusedForAnOlderSaveAndAfterTheStart() {
        Session s = ownCity(0);
        CityReport stale = new CityReport(SMALL, 3, 900, 930, new double[SMALL.size()]);
        byte[][] saved = {stale.toBytes(), new sosdet.report.Reports().ledgerOut()};
        boolean[] olderSave = {true};
        s.city = savedGame(humans(0, 3), new boolean[Session.SLOTS], slot -> olderSave[0] ? null : saved);
        Engine.pcHuman(0, 0);
        Engine.pcHuman(1, 3);
        assertTrue(Engine.freezeAtStartRefusal(3).startsWith("This campaign was saved by an older version"));
        assertThrows(IllegalStateException.class, () -> Engine.freezeHumanAtStart(3));
        assertNull(Engine.removeRefusal(3, true), "removing it still works");
        olderSave[0] = false;
        assertNull(Engine.freezeAtStartRefusal(3));

        Engine.runFreely();
        Engine.reportsIn(1, reportRecord(3, 1, 1));
        assertEquals(10, steps(10, 1));
        assertEquals(1, s.reports(3).current().takenAt, "its PC's load report, not the save's");
        assertEquals("The game has already started.", Engine.freezeAtStartRefusal(3));
        assertThrows(IllegalStateException.class, () -> Engine.freezeHumanAtStart(3), "after the start");
    }

    @Test
    void theDialogShowsTheLastQuestionAskedUntilItIsAnswered() {
        begin();
        assertEquals(-1, Hooks.stepPromptShown());
        Engine.runFreely();
        Hooks.stepsFor(Engine.STEP_SECONDS + 1e-9);
        assertTrue(Hooks.stepBegin());
        long first = Hooks.stepPromptOpened("yes", "no");
        long second = Hooks.stepPromptOpened("yes", "no");
        Hooks.stepEnd();
        assertEquals(second, Hooks.stepPromptShown(), "the game's dialog shows the last question asked");
        Hooks.stepPromptHidden(first);
        assertEquals(second, Hooks.stepPromptShown(), "another question's answer leaves it showing");
        Hooks.stepPromptHidden(second);
        assertEquals(-1, Hooks.stepPromptShown());
    }

    @Test
    void oneSessionAtATime() {
        begin();
        assertThrows(IllegalStateException.class, Engine::begin);
    }

    @Test
    void fixedTablesAreTheSameEveryTime() {
        assertEquals(Hooks.tileOrderRandom().nextLong(), Hooks.tileOrderRandom().nextLong());
        assertEquals(0x52414E31L, Hooks.randomTableSeed(1));
        assertEquals(0x52414E32L, Hooks.randomTableSeed(2));
    }
}
