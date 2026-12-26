package sosdet;

import sosdet.ai.AiEntry;
import sosdet.ai.AiLog;
import sosdet.ai.AiMode;
import sosdet.game.GameAi;
import sosdet.game.GameHash;
import sosdet.game.GameInputs;
import sosdet.game.GameReport;
import sosdet.game.GameTxns;
import sosdet.game.StepParts;
import sosdet.game.SpeedLine;
import sosdet.game.cmd.BannerDraft;
import sosdet.game.cmd.DebugPanels;
import sosdet.game.cmd.PlanStash;
import sosdet.game.siege.AssaultTerms;
import sosdet.hash.Desync;
import sosdet.hash.HashLog;
import sosdet.hash.StateSource;
import sosdet.report.CityReport;
import sosdet.report.CitySource;
import sosdet.report.Input;
import sosdet.report.SentSupplies;
import sosdet.report.Reports;
import sosdet.txn.Txn;
import sosdet.txn.TransferLog;
import sosdet.txn.TxnQueue;

/** The state of one deterministic run: from {@link Engine#begin()} to {@link Engine#end()}. */
final class Session {

    /** Mixed into the world part's seed ("WORL"). */
    private static final long WORLD_STREAM = 0x574F524CL;
    /** Mixed into an own city's seed ("CITY"), with the PC's number. */
    private static final long CITY_STREAM = 0x43495459L;
    /** Mixed into the seed of a map battle's result, drawn after the load that ends the battle (SOS-32). */
    private static final long BATTLE_STREAM = 0x4241544CL;

    final StepClock clock = new StepClock();
    final Streams streams = new Streams();
    final BattleJobs jobs = new BattleJobs();
    final StepTimes times = new StepTimes();
    /**
     * Where the AI general runs: on the host's own thread by default (owner, 2026-10-22: inside the step its planning
     * stalls the simulation); in-step only when chosen. Made at first use, as the game adapter needs a running game.
     */
    private volatile AiLog ai;
    /** The state hash every 30 steps (B13); a new one after every load. */
    HashLog hashes = new HashLog();
    /** What the hash reads: the game, made at the first hash; tests put in their own. */
    StateSource source;
    /**
     * This PC's room plan, lifted out of the simulation around its steps (ADR 0003). Made at first use, as it needs a
     * running game; tests without one put in {@link PlanStash#off()}.
     */
    PlanStash plans;
    /** The game's saver that lifts the plan around its saves ({@link Hooks#frameUpdated}), registered once per game. */
    Object planSaver;
    /** This PC's player's banner edit in the profile, until Accept or Cancel (SOS-32). */
    final BannerDraft bannerDraft = new BannerDraft();
    /** The world-battle prompt open on this PC (and, opened by the step, on every PC): what it decides, and its close. */
    Object worldPrompt;
    Runnable worldPromptClose;
    /** The human it asks: only that human's PC shows it, and only that human's answer applies (SOS-46). */
    int worldPromptHuman;
    /**
     * A battle between two humans' armies (SOS-83): the other human it asks too, or -1; the next prompt's, set just
     * before it opens; which of the two pressed Fight (bit 0 the asked, bit 1 the other); and the step its battle
     * engages at, once both did or the time ran out, or -1. All set inside the step, alike on every PC.
     */
    int worldPromptOther = -1;
    int worldPromptOtherNext = -1;
    /** The open prompt is a sally against this besieging human, asked of the defender only; -1 for none (SOS-83). */
    int worldPromptSally = -1;
    int worldPromptSallyNext = -1;
    /** Test tooling: the last ally question, for a test's log (never in the hash or the state). */
    String alliesSeen = "";
    /** Test tooling: the last sally with allies, its layout and the shares shipped (SOS-232; never in the hash or the state). */
    String sallySeen = "";
    /** The last battle between two humans' outcome, until the mod takes it (SOS-83). */
    BattleOutcome battleOutcome;
    int worldPromptReady;
    long pvpEngageAt = -1;
    /** Its default answer when its time runs out, the time it has waited, and the armies waiting while it is open (SOS-45). */
    Runnable worldPromptTimeout;
    final PromptTimer promptTimer = new PromptTimer();
    /** A battle between two humans' deployment: Start for both when it runs out (SOS-83). */
    final PromptTimer deployTimer = new PromptTimer(PromptTimer.DEPLOY_SECONDS);
    /** Test tooling: the army (0 or 1) of this PC's battle whose morale is held below zero; -1 for none (SOS-162). */
    int moraleArmy = -1;
    int[] worldPromptArmies = NO_ARMIES;
    static final int[] NO_ARMIES = new int[0];
    /**
     * The simulation's yes/no questions not yet answered ({@code cmd.StepPrompts}): key, then the yes and no actions and
     * the human asked.
     */
    final java.util.Map<Long, Object[]> stepPrompts = new java.util.HashMap<>();
    /**
     * The step the last question opened at, and how many world and city questions opened in it: the next question's
     * key. A city question opens on one PC only, so it never shifts a world question's key (SOS-46).
     */
    long stepPromptStep = -1;
    int stepPromptsInStep;
    int stepCityPromptsInStep;
    /** The kept question this PC's yes/no dialog shows, or -1: answered here, or by another PC's answer. */
    long stepPromptShown = -1;

    /** Host: the game speed last seen, so a change goes into the log once (B16). */
    double seenSpeed;
    /** The humans the open prompt asks to join its battle, and their answers: 0 none yet, 1 Join, 2 Stay out (SOS-118). */
    int[] allies = NO_ARMIES;
    int[] allyAnswers = NO_ARMIES;
    int[] alliesNext = NO_ARMIES;
    /** The humans who left the battle the open result is about, so their armies go as it's accepted (SOS-118). */
    int[] resultLeft = NO_ARMIES;
    /** Several humans won the battle: whose share is open (SOS-118). */
    ResultShares shares;
    /** The result a battle's second army won, while its prompt is open (SOS-116). */
    world.battle.spec.WBattleResult army1Result;
    /** Host: the pacing by the slowest PC and the speed governor (SOS-42). */
    /** The clock section's counters at the last hash, for a desync report. */
    final long[] clockParts = new long[HashLog.CLOCK_PARTS];
    final Pacer pacer = new Pacer(pc -> hashes.reached(pc), pc -> hashes.capacityOf(pc));
    /** Every PC's game speed follows the agreed one, and the host's governor runs (SOS-42). */
    boolean followSpeed;
    /** The desync every PC holds for, from the host's hold entry, until a resync loads it (SOS-53); or null. */
    DesyncHold desyncHold;
    /** Host: a hold entry was logged for the desync found now, so a second one isn't (SOS-53). */
    boolean holdLogged;
    /** The speed line the top bar shows (null: none), and when it goes (0: while the speed is held down). */
    volatile String speedNotice;
    volatile long speedNoticeUntil;
    private SpeedLine speedLine;
    /** The random stream is reseeded every step from this and the step (requirements §1); set at step 0. */
    int seed;
    /** A resync load in progress: applied when the load begins, then cleared. */
    Resync resync;
    /** The host's draw count at the resync, set once the load's own draws are over (-1: none pending). */
    long resyncDraws = -1;

    boolean worldHeld;
    /**
     * A map battle has ended and the game saved before it loads next (SOS-32): the steps hold until then, and the load
     * continues at the step the battle ended at.
     */
    boolean battleLeaving;
    /** Own-city mode: the battle on the battle map, from Engage until every PC is back in its city (plan 0006). */
    OwnBattle battle;
    /** Own-city mode, set by the mod: every PC holds before a step whose commands engage a battle (SOS-70). */
    boolean battleHold;
    /** The step an Engage applies at while every PC holds before it, and the last one let through; -1 for none. */
    long battleAhead = -1, battleGo = -1;
    /** In a battle every PC runs, the step the panel's Close in the log applies at, as of this step's start; -1 for none (SOS-169). */
    long battleEndAhead = -1;
    /** Inside the siege poll's sally (patch 15), and whether it found no men on the defender's side (SOS-170). */
    boolean sallyPolling, sallyEmpty;
    /** The engine itself loads a battle save ({@link Engine#battleIn}): the restart hook lets it through. */
    boolean battleLoading;
    /** The mod's actions after each load of a whole game: the new game has none of the old one's (plan 0006). */
    final java.util.List<Runnable> afterLoads = new java.util.ArrayList<>();
    /** Other PCs' report bytes that came in during a battle, by PC, fed after this PC is back in its city. */
    final java.util.List<Object[]> heldReports = new java.util.ArrayList<>();
    /** The first report built on other game data than this PC's, with its PC (SOS-159); or null. No report is read after it. */
    sosdet.report.ReportMismatch reportMismatch;
    /** The open battle's victory or defeat panel's close, kept for the conclude command, or null (SOS-32). */
    Runnable battleConclude;
    /** 0 = loads run as in vanilla; otherwise loads run on the simulation stream seeded with this. */
    int loadSeed;
    /** The last frame's game update time (-1 before the first); read for the timing measurements. */
    volatile long lastFrameUpdateNanos = -1;
    /** Actions to run after the frame's game update, outside the step, as the UI would (the rig's player actions). */
    final java.util.ArrayDeque<Runnable> betweenSteps = new java.util.ArrayDeque<>();
    /** A save is loading: its own resets of the game's state are never a player's commands (ADR 0002). */
    boolean loading;
    /** The engine changes the world itself between steps (a carve, SOS-186): the game's own calls are not a player's. */
    boolean editingWorld;
    /** When the running step started (0 between steps); read by the rig's stall sampler on another thread. */
    volatile long stepStartNanos;
    /** The time this frame's steps took, for this PC's capacity (SOS-94); timing only. */
    long frameStepNanos;
    long pathJobs;
    long pathNanos;
    /** The step profile, while a rig run asks for it (SOS-106); null otherwise. Timing only. */
    sosdet.game.StepProfiler profiler;
    /**
     * The component search check, while a rig run asks for it (SyxSpeed plan, stage 1): every 8th search runs the dense
     * way and the vanilla way, and the result is the vanilla one; null otherwise. Per kind (find, room find, find to a
     * destination, exists; stage 2: the nearest and fill caches): searches compared, then those that differed. Path shares count into it, so atomic.
     */
    volatile java.util.concurrent.atomic.AtomicLongArray compChecks;
    /** Runs the path jobs a step queued, at its end (SOS-37). */
    final PathWorkers paths = new PathWorkers();
    /** Runs the step's read-only phases on the step workers (SyxSpeed stage 6b, engine ADR 0005). */
    final StepTeam team = new StepTeam(StepTeam.SIZE);
    /** The game's queue of path jobs, set by the first job a step queues; null when none is waiting. */
    PathQueue pathQueue;
    /** The part of the step running: 0 the city part, 1 the world part, -1 outside them (ADR 0005). */
    int part = -1;
    /** This PC's human: the slot of its faction (ADR 0004); slot 0 until the mod sets another. */
    int localHuman;
    /**
     * The world part's current human, the one the world is working on: each human in turn for its own world half, the
     * first human (slot 0, always a human) otherwise, for now (plan 0004, M1).
     */
    int currentHuman;
    /** Each PC's human, by PC: the same table on every PC (ADR 0004); slot 0 for a PC the mod hasn't set. */
    final int[] pcHumans = unset(new int[SLOTS]);
    /**
     * Outside the step only: the human this PC reads the game as ({@code Engine.asHuman}, the rig's probes), -1 for its
     * own. Never read in the step (SOS-46).
     */
    int viewHuman = -1;
    /** Humans eliminated in an assault whose PCs stay, watching (SOS-111). The same on every PC. */
    final boolean[] spectators = new boolean[SLOTS];
    /** Spectators whose PC left, by the log's step on every PC: no view is opened for them any more. */
    final boolean[] spectatorGone = new boolean[SLOTS];
    /** The lowest human still playing: the one the game reads as the player when no human acts (slot 0 until it is out). */
    int living;
    /** Game time since the player's own faction update last ran in the city part; 0 after every load. */
    double playerUpdateAcc;
    /** The slots a game has ({@code FACTIONS.MAX()}). */
    static final int SLOTS = 64;
    /** Each human's city reports, by slot, which the world part reads instead of the live city (ADR 0005 §2, ADR 0004). */
    private final Reports[] reports = new Reports[SLOTS];
    /** The game's human slots in slot order, read from the city at first use after a load. */
    private int[] humans;
    /** By slot, read with {@link #humans}: a removed human, retired on every PC from its removal's step (SOS-66). */
    private boolean[] retired;
    /** By slot, read with {@link #humans}: a frozen human (SOS-193); {@link #anyIced} when there is one. */
    private boolean[] icedSlots;
    boolean anyIced;
    /**
     * By slot: a removal in the host's log, not yet applied (SOS-66). This PC waits for no report of that human taken
     * after {@link #removeCutoff}, the last one every PC reads: the host's when it logged the removal (-1: none).
     */
    final boolean[] removing = new boolean[SLOTS];
    final long[] removeCutoff = none();
    /** By slot: a removal that applied, its realm freed at the start of a world part once no battle runs (SOS-66). */
    final boolean[] removeDue = new boolean[SLOTS];
    /** By slot: the removal in the log freezes its human instead of retiring it (SOS-193). */
    final boolean[] freezing = new boolean[SLOTS];
    /** By slot: a load in the session cleared the reports, and none has come in since (SOS-66). */
    private final boolean[] reportsLost = new boolean[SLOTS];
    /** What retires a human in the game: the game, made at first use; tests put in their own. */
    java.util.function.IntConsumer remover;
    /** What freezes a human in the game (SOS-193): the game, made at first use; tests put in their own. */
    java.util.function.IntConsumer freezer;
    /** Where the reports come from: the game, made at the first report; tests put in their own. */
    CitySource city;
    long reportsTaken;
    /** World-part reads of a boost or faction value the report has no slot for: read live instead. */
    long reportMisses;
    long reportNanos;
    int reportBytes;
    int reportMaxBytes;
    /** What the city did to the world since its last report, for the next one (B1, B2). */
    final java.util.ArrayList<Input> cityInputs = new java.util.ArrayList<>();
    /** The supplies among them, which the city reads as sent until the world applies them. */
    final SentSupplies sentSupplies = new SentSupplies();
    /** After a campaign save's load: what its city had in flight goes out with the first report ({@link #inFlightBack}). */
    private boolean inFlightDue;
    /** Inputs the city's reports carried (ADR 0005 §2). */
    long inputsSent;
    /** World marks the city's scripted events set that its reports have yet to apply (B6). */
    final sosdet.report.EventMarks eventMarks = new sosdet.report.EventMarks();
    /** The global events under way (SOS-125): world state, written in the world part, read by the cities. */
    final sosdet.report.GlobalEvents globalEvents = new sosdet.report.GlobalEvents();
    /** The world part's changes to the city, applied in the step's city tail (ADR 0005 §3). */
    final TxnQueue txns = new TxnQueue();
    /** Every money and goods transaction, for the logs only (SOS-81): not saved, not hashed, never read by the step. */
    final TransferLog transfers = new TransferLog();
    /** Every world army order and creation, for the logs only (SOS-249): not saved, not hashed, never read by the step. */
    final sosdet.game.ArmyOrders armyOrders = new sosdet.game.ArmyOrders();
    /** What applies them: the game, made at first use; tests put in their own. */
    java.util.function.Consumer<Txn> txnApplier;

    /**
     * Own-city mode (ADR 0005 §1, §6): this PC's city is its own. Its commands apply on this PC only, its stream is
     * seeded apart from every other PC's, and the hash compares the world only. Off: co-op, every PC runs one city.
     */
    boolean ownCity;
    /** The NPCs' production boosts while a city generates (hook 18), put back after it; null otherwise (SOS-56). */
    double[] keptBoosts;
    /** Whose city the world part reads: -1 this PC's own; otherwise the PC whose reports come in (SOS-38's follower). */
    int reportsFrom = -1;
    /** Own-city mode: this PC's reports going out. */
    final sosdet.report.ReportFeed reportFeed = new sosdet.report.ReportFeed();
    /** Own-city mode: each other PC's reports coming in, by PC. */
    private final java.util.Map<Integer, sosdet.report.ReportFeed> feedsIn = new java.util.HashMap<>();
    /** By human slot: the step the last report from another PC was taken at (-1: none since the load). */
    final long[] receivedTakenAt = none();
    /**
     * By human slot: the first step a report from another PC not yet in may apply at, from the last one's promise
     * (SOS-90); the world part runs to the step before without waiting (-1: none since the load).
     */
    final long[] receivedNextAt = none();
    /**
     * By human slot: the last step its own PC took a report at, by the world part's rule, the same on every PC (-1: none
     * since the load). A frozen human's world waits for that one only (SOS-166).
     */
    final long[] reportTakenAt = none();
    /** The step this PC's last report promised its next would apply at, at the earliest (SOS-90). */
    private long reportPromise;
    /** This frame's steps stopped to wait for another PC's report or the host's log (SOS-90). */
    boolean waited;
    long reportsReceived;
    /** A world resync's load is running: its resets of the world never reach the city (SOS-38). */
    boolean worldLoading;
    /** The world resyncs loaded: a game cache made from the world before one starts again after it (SOS-32). */
    int worldLoads;

    /**
     * The city tail applies the transactions of the city this PC runs only: every other human's city is its own PC's.
     * While this PC views another human's city, its own human's wait until its city is back (SOS-82).
     */
    final java.util.function.Consumer<Txn> ownTxns = t -> {
        if (t.human == localHuman && localCityBack()) { // its after-battle's, as its own city runs again (SOS-149)
            txnApplier().accept(t);
        } else if (t.human == localHuman && frozen(localHuman)) { // first: a local battle's PC runs no other city (SOS-112)
            this.heldTxns.add(sosdet.game.HeldTxn.of(t)); // the queue clears and reuses t after the step (SOS-97)
        } else if (t.human == cityHuman() && !frozen(t.human)) { // a fighter's waits on its own PC, a watcher's game too
            txnApplier().accept(t);
        } else if (iced(t.human)) {
            city().holdFrozen(t); // a frozen human's waits for its return, on every PC alike (SOS-193)
        }
    };

    // ------------------------------------------------------------ city views (plan 0013, SOS-82)

    /** The city views in the log, by the viewer's slot: the same on every PC; null where there is none. */
    final View[] views = new View[SLOTS];

    // ------------------------------------------------------------ working saves (SOS-155)

    /** Where the engine's working saves go ({@code __battle}, {@code __view} and the like); null: the game's saves folder. */
    java.nio.file.Path workFolder;

    // ------------------------------------------------------------ local battles (plan 0016, SOS-93)

    /** Battles against NPC armies run on their human's PC only (SOS-93); off, every PC runs them (plan 0006). */
    boolean localBattles = "1".equals(System.getenv("SOSDET_LOCAL_BATTLES")); // spike: the rig's switch
    /** The local battles in the world, by human slot: the same on every PC; null where there is none. */
    final LocalBattle[] locals = new LocalBattle[SLOTS];
    /** The armies of the world-battle prompt that just closed: a local battle's Engage keeps them waiting. */
    int[] closedPromptArmies = NO_ARMIES;

    /** How far a watcher may run behind a local battle, in seconds of the world at 1× (SOS-109). */
    private static final double WATCH_BEHIND_SECONDS = 180;
    /** The most rounds of a local battle in one world step: vanilla's fastest speed. */
    private static final int LOCAL_ROUNDS_MAX = 25;
    /** The share of its capacity a local battle's PC keeps free, and how often its rounds are looked at. */
    private static final double LOCAL_MARGIN = 1.1;
    private static final double LOCAL_RAISE_MARGIN = 1.5;
    private static final long LOCAL_CHECK_NANOS = 5_000_000_000L;
    /** Steps behind the host at which a battle PC has caught up: the catch-up's own limit and one hash interval and more. */
    private static final int LOCAL_CAUGHT_UP_STEPS = Hooks.VIEW_CATCH_UP_LAG + 60;
    /** The host: the local battles hold the world at 1× (spec §4). */
    private boolean localCapped;
    private double localCapFrom;
    /** The battle PC: the fighting human's speed and pause, and the rounds it can run per world step. */
    private int localWanted = 1;
    private int localRounds = 1;
    private boolean localPaused;
    private long localCheckedAt;
    /** The battle PC: the extra rounds run so far, for the rig. */
    long localRoundsRun;
    /** The orders and rounds of a local battle: the fighter's, or the one this PC watches (plan 0017, SOS-109). */
    final LocalTape tape = new LocalTape(SLOTS);
    /** The watcher: the rounds of the step that runs now, from the tape; 0 paused, or past the battle's result. */
    private int watchRounds;
    /** The host as a watcher: the step the world has reached for the other PCs, and when; -1 while it doesn't watch. */
    private double watchLead = -1;
    private long watchLeadAt;

    /** The local battle whose Engage runs now, inside its step: vanilla's Engage hands it its parts. */
    /** A local battle whose after-battle runs now, on every PC (SOS-119). */
    LocalBattle resulting;
    LocalBattle engaging;
    /** The battle PC between its result's step and the next: the world it ran, for its own city loaded back. */
    private java.nio.file.Path localWorld;
    private double[] localMoves;
    /** The battle PC: its own city, as saved at the freeze, is loading back. */
    boolean localBackLoading;
    /** The battle PC: what puts back each message to its player since the freeze, which the load back would lose. */
    final java.util.ArrayList<Runnable> localMessages = new java.util.ArrayList<>();
    /** The battle PC: how many of them the last load back put in the list; for the rig. */
    int localMessagesBack;

    /** Every PC, at the Engage step: the battle of {@code human} runs on its PC only, from the next report step. */
    LocalBattle localEngage(long step, int human) {
        // every ally who joined: the battle runs on each of their PCs (spec §8, SOS-160)
        int[] allies = alliesJoined(human);
        LocalBattle b = localStart(step, human, closedPromptArmies, allies);
        closedPromptArmies = NO_ARMIES;
        return b;
    }

    /**
     * Every PC, at the step a sally against an invasion of {@code human}'s capital engages (SOS-145): a local battle with
     * {@code armies} waiting and the {@code allies} who joined it (SOS-232), with no prompt of its own.
     */
    LocalBattle localSally(long step, int human, int[] armies, int[] allies) {
        return localStart(step, human, armies, allies);
    }

    /** The battle PC, while the sally's Engage of vanilla's Attack runs at the freeze step: that battle (SOS-232). */
    LocalBattle sallyGenerating;
    /** The defender's city tail, while vanilla's after-battle of a sally with allies runs: who shares, and who left. */
    SallyLayout sallySharing;
    boolean[] sallyGone;

    private LocalBattle localStart(long step, int human, int[] armies, int[] allies) {
        LocalBattle b = new LocalBattle(step, human, pcOf(human), nextReportStep(step), armies, null, allies);
        locals[human] = b;
        for (View v : views) {
            if (v != null && (b.roster.commander(v.viewer) >= 0 || b.roster.commander(v.owner) >= 0)) {
                endView(v.viewer, step, View.GAME, "A battle started."); // the city goes under the battle map
            }
        }
        return b;
    }

    /**
     * Every PC, at the start of each step: the local battles whose freeze step it is freeze their human, and those
     * whose thaw step it is are over: the human's reports are read again.
     */
    void localsAt(long step) {
        for (int slot = 0; slot < SLOTS; slot++) {
            LocalBattle b = locals[slot];
            if (b != null && b.state == LocalBattle.ENGAGED && b.freeze == step) {
                b.state = LocalBattle.RUNNING;
                alliesIn(b);
                localCommanders(b.roster);
                if (ai().mode() == AiMode.HOST && b.pc != ai().localPc()) {
                    b.away = true; // it generates the battle, seconds in one step: the others don't wait
                    pacer.away(b.pc, true);
                }
            }
            if (b != null) {
                allyWatches(step, b);
            }
            if (b != null && b.state == LocalBattle.RUNNING && b.roster.allies() && b.resultStep < 0 && alliesIn(b)) {
                localCommanders(b.roster); // an ally's view ended or began: their divisions change hands (owner, 2026-11-19)
            }
            if (b != null && b.thaw == step && b.after != null) {
                b.thaw = nextReportStep(step + 1); // its after-battle waits for another human's prompt: it comes first
            } else if (b != null && b.thaw == step) {
                locals[slot] = null;
                thawReports(slot, step);
                if (slot == localHuman && !heldTxns.isEmpty()) {
                    applyHeldTxns(); // none should be left: none waits for a return that has happened (SOS-149)
                }
                if (b.away) {
                    pacer.away(b.pc, false);
                }
            }
        }
    }

    /**
     * Every PC: an ally's PC follows the battle from the fighter's tape, as a watcher's does (SOS-119). It starts once
     * nothing else holds its view, and again after a view the game ended or a desync; not after the ally left it, or
     * their PC fell too far behind (spec section 16).
     */
    private void allyWatches(long step, LocalBattle b) {
        if (!b.roster.allies() || b.state != LocalBattle.RUNNING || b.resultStep >= 0) {
            return;
        }
        for (int c = b.roster.leads; c < b.roster.commanders.length; c++) { // every ally's PC (SOS-160)
            int ally = b.roster.commanders[c];
            if (removeDue[ally] || retired(ally) || iced(ally)) {
                continue; // no view for a PC that leaves: it would be cancelled at each freeze
            }
            View v = views[ally];
            if (v != null && v.state != View.ENDED && v.state != View.CANCELLED) {
                continue;
            }
            if (v == null || v.freeze <= b.freeze || v.why == View.GAME || v.why == View.DESYNC) {
                views[ally] = new View(ally, pcOf(ally), b.human, b.pc, nextReportStep(step + 1));
            }
        }
    }

    /**
     * Every PC, each step of a local battle with allies: which allies' views of it run ({@link BattleRoster#in}), the
     * same on every PC as views are. True when that changed.
     */
    private boolean alliesIn(LocalBattle b) {
        boolean changed = false;
        BattleRoster r = b.roster;
        for (int c = r.leads; c < r.commanders.length; c++) {
            View v = views[r.commanders[c]];
            boolean in = v != null && v.owner == b.human && v.frozen();
            changed |= in != r.in[c];
            r.in[c] = in;
        }
        return changed;
    }

    /**
     * The two PCs running a battle with an ally: who commands what, from the battle's start to its end (SOS-119). An
     * ally whose view of the battle doesn't run leaves their divisions to the battle's human until it runs again (owner,
     * 2026-11-19): nobody else could order them.
     */
    private void localCommanders(BattleRoster r) {
        if (!r.allies() || r.owners == null || r.commander(localHuman) < 0) {
            return;
        }
        int fighter = pcOf(r.commanders[0]);
        int[] byDivision = new int[r.owners.length];
        for (int i = 0; i < byDivision.length; i++) {
            int c = r.owners[i] >= 0 ? r.commander(r.owners[i]) : -1;
            byDivision[i] = r.owners[i] < 0 ? (i < byDivision.length / 2 ? fighter : sosdet.ai.AiEntry.AI)
                    : c >= 0 && !r.in[c] ? fighter : pcOf(r.owners[i]);
        }
        ai().localCommanders(byDivision, new int[] {fighter, sosdet.ai.AiEntry.AI});
    }

    /** The host: a battle PC that generated its battle and has caught up is waited for again. */
    private void localCaughtUp() {
        for (LocalBattle b : locals) {
            if (b != null && b.away) {
                long reached = pacer.reachedBy(b.pc);
                if (reached > b.freeze && clock.step() - reached <= LOCAL_CAUGHT_UP_STEPS) {
                    b.away = false;
                    pacer.away(b.pc, false);
                }
            }
        }
    }

    private boolean anyLocal() {
        for (LocalBattle b : locals) {
            if (b != null) {
                return true;
            }
        }
        return false;
    }

    /** The host: true from the first local battle's Engage until the last one's human has thawed. */
    boolean localCapped() {
        return localCapped;
    }

    /**
     * The host: the speed to log now for the local battles' cap, or 0: 1× from the first Engage, and {@code wanted} (the
     * speed from before the cap if the host chose none) once the last battle's human has thawed.
     */
    double localCap(double wanted) {
        boolean on = anyLocal();
        if (on == localCapped) {
            return 0;
        }
        localCapped = on;
        if (on) {
            localCapFrom = clock.agreedSpeed();
            return 1;
        }
        return wanted > 0 ? wanted : localCapFrom;
    }

    /** The battle PC, every frame: the game's speed is its battle's own; a slow PC lowers the rounds, not the world. */
    private void localSpeed(double speed, long now) {
        localPaused = speed <= 0;
        if (speed <= 0) {
            return;
        }
        int wanted = Math.max(1, Math.min(LOCAL_ROUNDS_MAX, (int) Math.round(speed)));
        if (wanted != localWanted) {
            localWanted = wanted;
            localRounds = wanted;
            localCheckedAt = now;
        }
        if (now - localCheckedAt >= LOCAL_CHECK_NANOS) {
            localCheckedAt = now;
            localRounds = roundsFor(localRounds, localWanted, pacer.capacity(), clock.agreedSpeed() / clock.stepSeconds());
        }
    }

    /**
     * A local battle's rounds per world step on a PC of this capacity (steps a second, with the rounds it ran; below 0
     * unknown) at this world rate: one fewer while it can't hold the rate, one more once one more would fit.
     */
    static int roundsFor(int rounds, int wanted, double capacity, double rate) {
        if (capacity < 0) {
            return rounds;
        }
        if (rounds > 1 && capacity < LOCAL_MARGIN * rate) {
            return rounds - 1;
        }
        if (rounds < wanted && capacity * rounds / (rounds + 1) > LOCAL_RAISE_MARGIN * rate) {
            return rounds + 1;
        }
        return rounds;
    }

    /** The steps behind the host at which a watch ends; a slower PC watches on, behind. */
    long watchBehindSteps() {
        return (long) (WATCH_BEHIND_SECONDS / StepClock.STEP_SECONDS);
    }

    /** The battle PC: the human paused its battle. */
    boolean localPaused() {
        return localHere() != null ? localPaused : watchingBattle() != null && watchRounds == 0;
    }

    /** The battle PC: the battle's rounds beyond the one every step runs. */
    int localExtraRounds() {
        if (localHere() == null) {
            return watchingBattle() != null ? Math.max(0, watchRounds - 1) : 0;
        }
        localRoundsRun += localRounds - 1;
        return localRounds - 1;
    }

    /** Every PC, inside the step: the battle PC's result, once; false for a battle with no result due. */
    boolean localResult(long step, int human, Object result) {
        LocalBattle b = human >= 0 && human < SLOTS ? locals[human] : null;
        if (b == null || b.state != LocalBattle.RUNNING || b.resultStep >= 0) {
            return false; // a repeat, or a result for a battle not running: nothing changes
        }
        b.resultStep = step;
        b.result = result;
        b.thaw = nextReportStep(step + 1);
        for (View v : views) {
            if (v != null && v.battle && v.owner == human) {
                endView(v.viewer, step, View.GAME, "The battle is over.");
                viewHashes[v.viewer] = null; // its PC loads its own city now: the battles no longer run alike
            }
        }
        return true;
    }

    /** The result command, on every PC: those who left the field earlier, which only the battle's PCs saw (SOS-119). */
    void localGone(int human, int[] gone) {
        LocalBattle b = human >= 0 && human < SLOTS ? locals[human] : null;
        if (b == null || b.resultStep >= 0) {
            return;
        }
        for (int h : gone) {
            b.roster.gone[b.roster.commander(h)] = true;
        }
    }

    /**
     * Between steps, after a local battle's result step: the battle PC saves the world it ran and loads its own city
     * as saved at the freeze, then the world into it ({@link #localBackWorld}); every other PC reloads its own world at
     * the same step, as for a view, so what a load resets is reset alike everywhere. It waits while a prompt or question
     * is open, as a view's thaw does: the battle PC's load would drop it there and every other PC keep it.
     */
    void localBacks() {
        for (LocalBattle b : locals) {
            if (!localBackDue(b)) {
                continue;
            }
            b.back = true;
            if (b.roster.allies() && b.roster.commander(localHuman) >= 0) {
                ai().localCommanders(null, null);
            }
            if (b.human != localHuman) {
                if (!viewBackLoading) { // a watcher's load back resets the same
                    reloadOwnWorld();
                }
                continue;
            }
            try {
                localWorld = java.nio.file.Files.createTempFile("sosdet-localworld", ".save");
            } catch (java.io.IOException e) {
                throw new IllegalStateException("SOSDET: no file for the world a local battle leaves", e);
            }
            sosdet.game.GameWorldLoad.save(localWorld);
            localMoves = sosdet.game.GameWorldLoad.unsaved();
            rememberRetired();
            localBackLoading = true;
            sosdet.game.GameView.loadBeforeBattle();
        }
    }

    /**
     * This PC's local battle is over and its own city is loaded back: the city runs again and takes its transactions,
     * while the world reads its human frozen until the thaw (SOS-149).
     */
    boolean localCityBack() {
        LocalBattle b = locals[localHuman];
        return b != null && b.back && !localBackLoading;
    }

    /** Between steps, this PC's own city is back: the transactions it missed apply, as its city's tail would have. */
    private void applyHeldTxns() {
        part = StepParts.CITY;
        for (int i = 0; i < heldTxns.size(); i++) {
            Txn t = heldTxns.get(i).resolve(); // the loaded game's objects (SOS-97)
            if (t != null) {
                txnApplier().accept(t);
            }
        }
        part = -1;
        heldTxns.clear();
    }

    /** Between steps, the same on every PC: this battle's result has applied, it hasn't gone back, and no prompt is open. */
    boolean localBackDue(LocalBattle b) {
        return b != null && !b.back && b.resultStep >= 0 && worldPromptOrQuestion() == null;
    }

    /** The battle PC's own city is set again: the world it ran goes into it, then the transactions it missed. */
    void localBackWorld() {
        localBackLoading = false;
        loadWorld(localWorld, localMoves);
        restoreRetired();
        localWorld = null;
        localMoves = null;
        applyHeldTxns();
        localMessagesBack = localMessages.size();
        for (int i = 0; i < localMessages.size(); i++) {
            localMessages.get(i).run();
        }
        localMessages.clear();
    }

    /**
     * True while the prompts that need this faction wait for its human's local battle, and until that battle's own
     * result has been asked (spec §8). A prompt that would ask it stays in the game's queue; it opens after that.
     */
    boolean localBusy(int faction) {
        for (LocalBattle b : locals) {
            if (b != null && b.after != null && b.roster.commander(faction) >= 0) {
                return true; // an ally's prompts wait too: one would end their view of the battle (SOS-119)
            }
        }
        return false;
    }

    /**
     * The world part, from the step after a local battle's load back: every PC runs vanilla's after-battle alike, as
     * soon as no other prompt is open, as vanilla's panel is one and every PC's copy of it the same.
     */
    void localAfter(long step) {
        for (LocalBattle b : locals) {
            if (b == null || !b.back || b.after == null || worldPrompt != null || watched(b.human)) {
                continue; // a watcher's game is still the battle's: it takes the result in its own city, as every PC
            }
            java.util.function.Consumer<Object> after = b.after;
            b.after = null;
            b.armies = NO_ARMIES; // the armies move again once the result applies
            long worldDraws = streams.worldDraws();
            streams.reseed(battleSeed(step));
            currentHuman = b.human; // as the human whose battle it was, whose result prompt opens
            resulting = b;
            try {
                after.accept(b.result);
            } finally {
                resulting = null;
                currentHuman = living;
                streams.reseed(worldSeed(step));
                streams.worldDraws(worldDraws);
            }
        }
    }

    /** This PC's running local battle: the battle map is the game this PC runs. Null otherwise. */
    LocalBattle localHere() {
        LocalBattle b = locals[localHuman];
        return b != null && b.state == LocalBattle.RUNNING && !b.back ? b : null; // back: its own city again
    }

    /** This PC's view as a watcher of a local battle, until its own city is back; null otherwise (SOS-109). */
    View watchingBattle() {
        View v = viewing();
        return v != null && v.battle ? v : null;
    }

    /** True while this PC's game is a local battle: its own, or the one it watches. */
    boolean localRuns() {
        return localHere() != null || watchingBattle() != null;
    }

    /** True while a watcher of the battle of the human in {@code owner} hasn't thawed, the same on every PC. */
    private boolean watched(int owner) {
        for (View v : views) {
            if (v != null && v.battle && v.owner == owner && v.frozen()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Every PC running a local battle, at the start of a step, right after the log: the fighter's orders since the last
     * step apply and go on the tape with this step's rounds; a watcher applies the same from the tape. The step's
     * rounds are decided here, so both run the same battle, whenever each reaches this step.
     */
    void localOrders(long step) {
        LocalBattle b = localHere();
        if (b != null) {
            localGeneral.drainInto(tape); // the general's changes since the last step, as the player's orders (SOS-150)
            java.util.ArrayList<sosdet.ai.AiEntry> orders = tape.queued();
            for (int i = orders.size() - 1; i >= 0; i--) {
                if (!ai().allowsTaped(orders.get(i))) {
                    orders.remove(i); // the tape holds what runs here: a watcher has no commanders table (SOS-160)
                } else if (!startPasses(orders.get(i))) {
                    orders.remove(i); // a Ready before the last: the battle PC alone counts them (owner, 2026-11-19)
                }
            }
            tape.record(step, localPaused ? 0 : localRounds);
            for (int i = 0; i < orders.size(); i++) {
                ai().applyTaped(orders.get(i));
            }
            tape.clearQueued();
            return;
        }
        View v = watchingBattle();
        if (v == null) {
            return;
        }
        if (!watchNeedsTape(v, step)) {
            watchRounds = 0;
            return;
        }
        LocalTape.Step t = tape.take(step);
        watchRounds = t.rounds;
        for (sosdet.ai.AiEntry e : t.orders) {
            ai().applyTaped(e);
        }
    }

    /**
     * The host as a watcher, every frame, between steps: the world goes on for the other PCs at the agreed speed however
     * slowly this PC runs the battle, so a slow host doesn't hold the fighter or anyone else. {@code speed} is this PC's
     * game speed: a shared pause stops it.
     */
    void watchLead(long now, double speed) {
        if (ai().mode() != AiMode.HOST || watchingBattle() == null) {
            watchLead = -1;
            return;
        }
        if (watchLead < 0) {
            watchLead = clock.step();
        } else if (speed > 0) {
            double steps = (now - watchLeadAt) / 1e9 * clock.agreedSpeed() / clock.stepSeconds();
            watchLead = Math.max(clock.step(), watchLead + steps);
        }
        watchLeadAt = now;
        ai().leadTo((long) watchLead);
    }

    /** The steps this PC, the host, is behind the world while it watches; 0 otherwise. */
    long watchBehind() {
        return watchLead < 0 ? 0 : Math.max(0, (long) watchLead - clock.step());
    }

    /** The watcher: step {@code step} runs from the tape, until the battle's result has applied. */
    private boolean watchNeedsTape(View v, long step) {
        LocalBattle b = locals[v.owner];
        if (removing[v.owner] || retired(v.owner)) {
            return false; // its PC has gone: no more tape comes, and the removal ends the watch
        }
        return step > v.freeze && b != null && (b.resultStep < 0 || b.resultStep >= step);
    }

    /** Before step {@code step}: false while a watcher waits for that step of the battle's tape (SOS-109). */
    boolean watchMayRun(long step) {
        View v = watchingBattle();
        return v == null || !watchNeedsTape(v, step) || tape.has(step);
    }

    /** The step the human in {@code slot} froze at: its view's, or its local battle's. */
    long freezeStep(int slot) {
        View v = views[slot];
        return v != null && v.frozen() ? v.freeze : locals[slot].freeze;
    }
    /** This PC as a viewer: the transactions for its own city since the freeze, applied when the city is back. */
    final java.util.ArrayList<sosdet.game.HeldTxn> heldTxns = new java.util.ArrayList<>();

    /** The fighter's PC: its local battle's general, on its own thread (SOS-150). */
    final LocalGeneral localGeneral = new LocalGeneral();
    /** This PC as a viewer: its own city's engine state at the freeze ({@link ViewCity#cityState}), or null. */
    byte[] ownCityState;
    /** The owner's city's engine state, put in by the view load on the owner's and the viewer's PC, then cleared. */
    byte[] viewLoad;
    /** A view load runs: the owner's save loading on the owner's or the viewer's PC, or another PC's own game. */
    boolean viewLoading;
    /** When the running view load started ({@code System.nanoTime}), and how long the last one took, in ms. */
    private long viewLoadStarted;
    double lastViewLoadMs;
    /** Test tooling (rig dumps): run once the next view load is set, before any step ({@code reloadOwnForDebug}). */
    Runnable viewLoadDone;
    /** Test tooling (rig dumps): run once between steps, after step {@link #debugAtStep} ({@code Engine.debugAt}). */
    long debugAtStep = -1;
    Runnable debugAt;
    /** The viewer whose view hashes start once the view load is set. */
    int viewHashFor = -1;
    /** The view hashes: the viewer's copy of the owner's city, or the owner's city for one viewer, by viewer slot. */
    final HashLog[] viewHashes = new HashLog[SLOTS];
    /** The city's draws at the freeze step, by viewer slot, so both PCs count from there alike. */
    final long[] viewDrawsBase = new long[SLOTS];
    /** This PC as a viewer: its limits' clock, from its view load (M2). */
    final ViewLimit viewLimit = new ViewLimit();

    /** True from a view's freeze step: the human in {@code slot} views another city, and every world reads it frozen. */
    boolean frozen(int slot) {
        View v = views[slot];
        LocalBattle b = locals[slot];
        return v != null && v.frozen() || b != null && b.frozen(); // a local battle's human too (SOS-93)
    }

    /** {@link #reloadOwnWorld}: the game; tests put in their own. */
    Runnable ownWorldReload = this::reloadOwnWorld;

    /** Saves this PC's own world and loads it back, as another PC loads at the same step (a view, a local battle). */
    private void reloadOwnWorld() {
        long started = System.nanoTime();
        java.nio.file.Path file;
        try {
            file = java.nio.file.Files.createTempFile("sosdet-viewreload", ".save");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("SOSDET: no file for this PC's world reload", e);
        }
        double[] unsaved = sosdet.game.GameWorldLoad.unsaved();
        sosdet.game.GameWorldLoad.save(file);
        loadWorld(file, unsaved);
        lastViewLoadMs = (System.nanoTime() - started) / 1e6;
    }

    /** This PC's view as the viewer, running: the owner's city is the one this PC runs. Null otherwise. */
    View viewing() {
        View v = views[localHuman];
        return v != null && v.state == View.RUNNING && !v.back ? v : null;
    }

    /** Who was retired before a load of this PC's own older game, which the world load after it doesn't correct. */
    private boolean[] retiredBefore;

    private void rememberRetired() {
        humans();
        retiredBefore = retired.clone();
    }

    /** After that load: the humans retired since the older game was saved stay retired, or the world waits for them. */
    private void restoreRetired() {
        for (int slot = 0; slot < SLOTS; slot++) {
            if (retiredBefore[slot]) {
                city().retiredAgain(slot, spectators[slot]);
            }
        }
        humans = null;
    }

    /** This PC as a viewer: the world saved at the step before the thaw, loaded into its own game once that is back. */
    java.nio.file.Path viewWorld;
    /** The world's move remainders, which no save holds: put back after a view load or the load back. */
    double[] viewMoves;

    /**
     * Between steps, before a view load (the owner's save, on the owner's or the viewer's PC): the city's engine state
     * and the world's move remainders the load puts in, and the viewer whose view hashes start after it.
     */
    void viewLoadStart(byte[] state, double[] moves, int hashesFor) {
        viewLoadStarted = System.nanoTime();
        viewLoad = state;
        viewMoves = moves;
        viewHashFor = hashesFor;
        viewLoading = true;
    }

    /** This PC as a viewer: the running view load is a rejoin's ({@link #viewRejoinStart}). */
    boolean viewRejoining;

    /** This PC as a viewer, between steps: its view holds at its rejoin step for the owner's save from there (SOS-151). */
    boolean viewRejoinDue() {
        View v = viewing();
        return v != null && v.rejoinAt >= 0 && v.rejoinLoaded != v.rejoinAt && clock.step() == v.rejoinAt && !viewLoading;
    }

    /**
     * The viewer's PC, between steps at its view's rejoin step, before the game loads {@code c}: the same load as the
     * view's own ({@link Engine#viewIn}), but this PC's own city stays as saved at the freeze, with its engine state and
     * the transactions it waits for; the view's hashes and a battle's tape go on.
     */
    void viewRejoinStart(ViewCity c) {
        View v = viewing();
        if (v == null || !viewRejoinDue()) {
            throw new IllegalStateException("SOSDET: a view's city to load again, with no view holding for it on this PC ("
                    + views[localHuman] + ")");
        }
        if (c.step != v.rejoinAt) {
            throw new IllegalStateException("SOSDET: the city of step " + c.step + " for the view rejoined at step "
                    + v.rejoinAt);
        }
        v.rejoinLoaded = v.rejoinAt;
        viewLoadStart(c.state, c.moves, localHuman);
        viewRejoining = true;
    }

    /** The view load is set: the world's move remainders go back, and the view's hashes count from here. */
    void viewLoadEnd() {
        sosdet.game.GameWorldLoad.unsaved(viewMoves);
        viewLoadSet();
    }

    /**
     * {@link #viewLoadEnd} past the game's part. A new view's hashes start here; a view rejoined at this load keeps its
     * hash log, and only its draws count from here, on the owner's PC and the viewer's alike (SOS-151).
     */
    void viewLoadSet() {
        viewMoves = null;
        if (viewHashFor >= 0) {
            if (viewRejoining) {
                viewDrawsBase[viewHashFor] = cityDraws();
            } else {
                viewHashesFrom(viewHashFor);
            }
            for (View o : views) { // every viewer of this city, from the one load
                if (o == null || o.viewer == viewHashFor || o.owner != localHuman || !o.sent || !o.frozen()) {
                    continue;
                }
                if (o.freeze == clock.step()) {
                    viewHashesFrom(o.viewer);
                } else if (o.rejoinAt == clock.step()) {
                    viewDrawsBase[o.viewer] = cityDraws();
                }
            }
        }
        viewRejoining = false;
        lastViewLoadMs = (System.nanoTime() - viewLoadStarted) / 1e6;
        if (viewing() != null) {
            viewLimit.start(System.nanoTime()); // catching up starts: the save, the download and the load don't count
        }
        if (viewLoadDone != null) {
            Runnable r = viewLoadDone;
            viewLoadDone = null;
            r.run(); // debugging: the rig's restore, before any step (SOS-82)
        }
        viewHashFor = -1;
        viewLoading = false;
    }
    /** This PC's own game is loading back for the thaw. */
    boolean viewBackLoading;

    /**
     * Between steps, before each step: the viewer at the step before its thaw saves the world it runs and loads its
     * own game back; the world goes into it once it is set ({@link #viewBackWorld}).
     */
    void viewBackStart() {
        View v = viewing();
        if (v == null || v.thaw < 0 || viewBackLoading || clock.step() != v.thaw - 1) {
            return; // a thaw put off (a prompt open, a battle) moved at the end of this step already (viewsEnd)
        }
        try {
            viewWorld = java.nio.file.Files.createTempFile("sosdet-viewworld", ".save");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("SOSDET: no file for the world a view leaves", e);
        }
        sosdet.game.GameWorldLoad.save(viewWorld);
        viewMoves = sosdet.game.GameWorldLoad.unsaved();
        rememberRetired();
        viewBackLoading = true;
        sosdet.game.GameView.loadOwn();
    }

    /**
     * The viewer's own game is set again: the world it ran while viewing goes into it, keeping its city, with the
     * world's move remainders; then the transactions its city missed apply, and its player acts again.
     */
    void viewBackWorld() {
        View v = views[localHuman];
        viewBackLoading = false;
        v.back = true; // FACTIONS.player() is this PC's own human again: the world load keeps its city's part
        loadWorld(viewWorld, viewMoves);
        restoreRetired();
        viewWorld = null;
        viewMoves = null;
        applyHeldTxns(); // the city tail's work, before the thaw step's report is taken
        ai().watchOnly(spectating());
        viewLimit.stop();
        viewLimit.battle(-1);
    }

    /**
     * This PC as a viewer, between steps while its view holds for the owner's save: the owner's PC has gone, so the save
     * never comes. Its player stays in their own city, which never left, and reloads the world as a PC outside the view
     * does ({@link #viewWorldReloads}); every world reads them frozen until the view's logged end. A save it waited for
     * because another player joined ({@link View#rejoinAt}) is given up the same way, and the copy it runs goes on. When a
     * PC hears of the owner's leaving is its own business here: the world stays the same either way.
     */
    void viewsLost() {
        View v = views[localHuman];
        if (v == null || viewLoading || !removing[v.owner] && !removeDue[v.owner] && !retired(v.owner) && !iced(v.owner)) {
            return;
        }
        if (v.state == View.LOADING && clock.step() == v.freeze) {
            v.lost = true;
            v.state = View.RUNNING;
            v.back = true; // its own city never left
        } else if (viewRejoinDue()) {
            v.rejoinLoaded = v.rejoinAt;
            ownWorldReload.run();
        }
    }

    /**
     * Between steps, before each step: every PC but a view's owner and viewer saves its own world and loads it back
     * after the view's freeze step, and the owner too before its thaw step, where the viewer loads, as the owner loads
     * its save for the view. A load resets world state no save holds; so it does on every PC alike, and the world
     * stays the same everywhere. What a whole game's load resets beyond the world's ({@code GameWorldLoad.unsaved},
     * rig runs V82N to V82X) is carried or reset alike, so these PCs load only their world (owner, 2026-10-28).
     */
    void viewWorldReloads() {
        View mine = views[localHuman];
        for (View v : views) {
            if (v == null || !v.frozen() || v.viewer == localHuman && !v.lost || v.loadSkipped) {
                continue; // a view a battle ended before its load: nobody loaded, so nobody reloads
            }
            boolean rejoins = mine != null && mine != v && mine.owner == v.owner && mine.rejoinAt == v.freeze && !mine.lost;
            // this PC's own view of that city loads the owner's whole save there instead (SOS-151)
            boolean atFreeze = v.owner != localHuman && clock.step() == v.freeze && !rejoins;
            boolean atThaw = v.thaw >= 0 && clock.step() == v.thaw - 1;
            long at = atFreeze ? v.freeze : atThaw ? v.thaw : -1;
            if (at < 0 || v.reloaded == at) {
                continue;
            }
            v.reloaded = at;
            ownWorldReload.run();
        }
    }

    /** Loads the world saved in {@code file} into this PC's game, keeping its city, with {@code unsaved} put back. */
    private void loadWorld(java.nio.file.Path file, double[] unsaved) {
        java.nio.file.Path scratch;
        try {
            scratch = java.nio.file.Files.createTempFile("sosdet-city", ".bin");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("SOSDET: no scratch file for the city's part of the player faction", e);
        }
        worldLoading = true;
        try {
            sosdet.game.GameWorldLoad.load(file, scratch);
        } finally {
            worldLoading = false;
        }
        worldLoads++;
        sosdet.game.GameWorldLoad.unsaved(unsaved);
        try {
            java.nio.file.Files.deleteIfExists(file);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("SOSDET: cannot delete " + file, e);
        }
    }

    /** The human whose city this PC runs: its own, or while it views another's, that owner's (SOS-82). */
    int cityHuman() {
        View v = viewing();
        return v != null ? v.owner : localHuman;
    }

    /** The PC whose city this PC runs: its own, or the viewed city's owner's PC. */
    int cityPc() {
        View v = viewing();
        return v != null ? v.ownerPc : ai().localPc();
    }

    /** The city's own draws so far: every draw since the load but the world part's. */
    long cityDraws() {
        return streams.drawsSinceLoad() - streams.worldDraws();
    }

    /**
     * Every PC, as a view entry applies at {@code step}: the viewer's human freezes at the next report step, or with
     * {@code owner} -1, the view ends (M2), {@code ownerPc} then holding why ({@link View#CLOSED} to
     * {@link View#DESYNC}; below 0 for closed).
     */
    void viewEntry(long step, int viewer, int owner, int ownerPc) {
        if (owner < 0) {
            if (ownerPc == View.RETREAT) {
                assaultRetreat(viewer);
                return;
            }
            int why = ownerPc < 0 || ownerPc > View.LAST_ASKED ? View.CLOSED : ownerPc;
            View v = views[viewer];
            Assault a = assault;
            boolean assaultView = a != null && a.endStep < 0 && v != null && assaultView(v, a);
            if (assaultView && why == View.CLOSED && !spectators[viewer]) {
                return; // nobody walks out of an assault: only its end or a PC's limit ends this view
            }
            endView(viewer, step, why, v != null && v.battle ? View.battleSentence(why) : View.sentence(why));
            if (assaultView && a.started && why == View.DESYNC) {
                a.reopen = true; // the owner's reload would lose every other view too: all reload together
                for (View o : views) {
                    if (assaultView(o, a)) {
                        endView(o.viewer, step, View.DESYNC, "The assault's view is reloading.");
                    }
                }
            }
            if (assaultView && a.started && (a.attacks(viewer) || a.reopen)) {
                commandAssault(a);
            }
            return;
        }
        views[viewer] = new View(viewer, pcOf(viewer), owner, ownerPc, nextReportStep(step));
    }

    /** Host, between steps: whether the human in {@code viewer} has a view, open, about to, or still on its way in the log. */
    boolean viewOpen(int viewer) {
        View v = views[viewer];
        return v != null && v.state != View.CANCELLED && v.state != View.ENDED || ai().viewComing(viewer);
    }

    /** At its step, every PC: an attacker in the running assault orders the retreat, for every attacker (mod spec §9). */
    private void assaultRetreat(int human) {
        Assault a = assault;
        if (a != null && a.started && a.endStep < 0 && a.attacks(human)) {
            a.forced = Assault.RETREAT;
        }
    }

    // ------------------------------------------------------------ the assault on a human's capital (SOS-92 step B)

    /** The assault on a human's capital, from Storm until the world took its outcome; null when none runs. */
    Assault assault;
    /** True while the assault's invasion is being built in the defender's city: it starts at the bombardment. */
    boolean assaultStarting;
    /** The last assault over, for the mod's notices and the rig; null before the first. */
    Assault lastAssault;
    /** The assault whose outcome the world just took, until the mod takes it (SOS-92 C). */
    Assault assaultOutcome;
    /** A taken throne whose attacker hasn't chosen what to take yet; saves wait for it (SOS-92 D). */
    Assault taken;
    /** The assault whose terms the world just applied, until the mod takes it (SOS-92 D). */
    Assault assaultTermsOutcome;
    /** NPC invasions of a human's capital, as the world part starts them: step, human, invading faction (-1: rebels). */
    final java.util.ArrayDeque<long[]> invasionNotices = new java.util.ArrayDeque<>();
    /** The notices kept for the mod at most; a mod that never takes them loses the oldest past this. */
    static final int NOTICES_MAX = 64;
    /** Events every PC learns at the same step, in the same order, for the mod's chat (SOS-110). */
    final java.util.ArrayDeque<Notice> notices = new java.util.ArrayDeque<>();

    /** In the step: tells the mod of an event. Neither the save nor the hash knows these. */
    void notice(int kind, int first, int second, int value) {
        if (notices.size() < NOTICES_MAX) {
            notices.add(new Notice(clock.step(), kind, first, second, value));
        }
    }

    /** Why no assault can start now, the same on every PC; null when one can. */
    String assaultRefusal() {
        if (assault != null) {
            return "An assault is running.";
        }
        if (taken != null) {
            return "An attacker is choosing what to take from a throne.";
        }
        if (battle != null) {
            return "A battle is running.";
        }
        if (anyLocal()) {
            return "A player is fighting a battle: the assault starts once it ends."; // that human can't view it
        }
        for (View v : views) {
            if (v != null && v.state != View.CANCELLED && v.state != View.ENDED) {
                return "A city view is open: the assault starts once it is closed.";
            }
        }
        return null;
    }

    /**
     * Every PC, in the world part at Storm's step: {@code attacker}'s armies assault {@code defender}'s capital. Every
     * other human views the defender's city from the next report step, where the world holds; the invasion starts at
     * the step after it ({@link #assaultStep}).
     */
    void assaultBegin(long step, int attacker, int defender, Object spec, int[] armies, int men, int[] divOwners,
            int[] attackers, int[] attackerMen) {
        String why = assaultRefusal();
        if (why != null) {
            throw new IllegalStateException("SOSDET: an assault at step " + step + ": " + why);
        }
        long freeze = nextReportStep(step);
        assault = new Assault(step, attacker, defender, freeze, spec, armies, men, divOwners, attackers, attackerMen);
        for (int h : humans()) {
            if (h != defender && (!retired(h) || watching(h))) {
                views[h] = new View(h, pcOf(h), defender, pcOf(defender), freeze);
            }
        }
        notice(Notice.ASSAULT, attacker, defender, 0);
    }

    /**
     * Every PC, in the city tail of each step: the assault's invasion starts in the defender's city the step after the
     * freeze, on every PC that runs it; it ends as the invasion ends, and every view of it thaws at the next report
     * step. A view that couldn't freeze calls the assault off.
     */
    void assaultStep(long step) {
        Assault a = assault;
        if (a == null || a.endStep >= 0) {
            return;
        }
        if (anyGone(a)) {
            if (a.started && cityHuman() == a.defender) {
                sosdet.game.GameAssault.stop(a.invasionRef);
            }
            assaultOver(step, "A player left."); // no result: what they held goes with them (mod spec §11)
            return;
        }
        if (a.reopen) {
            assaultReopen(step, a);
            return;
        }
        if (step <= a.freeze) {
            return;
        }
        if (a.recommand) {
            a.recommand = false;
            commandAssault(a);
        }
        if (!a.started) {
            for (View v : views) {
                if (assaultView(v, a) && v.state == View.CANCELLED && !spectators[v.viewer]) { // a spectator only misses it
                    assaultOver(step, "the view of human " + v.viewer + " couldn't start: " + v.reason);
                    return;
                }
            }
            if (cityHuman() == a.defender) {
                assaultStarting = true;
                try {
                    a.invasionRef = sosdet.game.GameAssault.invade(a.spec); // stationed soldiers are in the city already
                } finally {
                    assaultStarting = false;
                }
            }
            a.started = true;
            a.startedAt = step;
            commandAssault(a);
            return;
        }
        if (ai().mode() != sosdet.ai.AiMode.HOST || a.endLogged) {
            return; // only the host ends it: a PC whose view ended no longer runs the city
        }
        if (cityHuman() != a.defender) {
            logAssaultEnd(a, -1, 0); // the host's own view ended: no PC can tell the outcome here
        } else if (a.forced >= 0) {
            logAssaultEnd(a, a.forced, sosdet.game.GameAssault.invaders(a.invasionRef)); // the attackers' retreat; or a rig test's
        } else if (a.detected >= 0) {
            logAssaultEnd(a, a.detected, a.survivors);
        } else if (!sosdet.game.GameAssault.invading()) {
            logAssaultEnd(a, -1, 0); // the game dropped it: no room to fight in
        }
    }

    /** Once every view of the assault has thawed, all open again at one freeze, from the city as it stands then. */
    private void assaultReopen(long step, Assault a) {
        for (View v : views) {
            if (assaultView(v, a) && v.state != View.ENDED && v.state != View.CANCELLED) {
                return;
            }
        }
        long freeze = nextReportStep(step);
        for (int h : humans()) {
            if (h != a.defender && (!retired(h) || watching(h))) {
                views[h] = new View(h, pcOf(h), a.defender, pcOf(a.defender), freeze);
            }
        }
        a.freeze = freeze;
        a.reopen = false;
        a.recommand = true;
    }

    private void logAssaultEnd(Assault a, int outcome, int survivors) {
        a.endLogged = true;
        ai().captureAssaultEnd(sosdet.ai.AiEntry.ints(outcome, survivors));
    }

    /** At the logged step, every PC: the assault ends with the outcome the host's city reached (SOS-92). */
    void assaultEnded(long step, int outcome, int survivors) {
        Assault a = assault;
        if (a == null || a.endStep >= 0) {
            return; // a player left first
        }
        if (a.detected < 0 && cityHuman() == a.defender && sosdet.game.GameAssault.invading()) {
            sosdet.game.GameAssault.stop(a.invasionRef); // the invasion didn't end by itself: a retreat
        }
        a.outcome = outcome;
        a.survivors = survivors;
        assaultOver(step, outcome < 0 ? "the invasion stopped" : null);
    }

    /** Every PC alike, in the step: the removal of the defender or an attacker has applied. */
    private boolean anyGone(Assault a) {
        boolean gone = removeDue[a.defender] || retired(a.defender);
        for (int h : a.attackers) {
            gone |= removeDue[h] || retired(h);
        }
        return gone;
    }

    /** Whether this attacker's view of the assault still runs: while it doesn't, the general runs their soldiers. */
    private boolean commands(int human, Assault a) {
        View v = views[human];
        return assaultView(v, a) && v.thaw < 0 && v.state != View.CANCELLED && v.state != View.ENDED;
    }

    /**
     * Every PC, in the city tail as the invasion starts: the defender commands the city's soldiers and artillery, and
     * each attacker their own invaders, each division claimed by their first order for it; until then the general runs
     * it. Again when an attacker's view ends early: the general runs those invaders from there.
     */
    private void commandAssault(Assault a) {
        int divisions = sosdet.game.OwnArmy.divisions();
        int armies = sosdet.game.OwnArmy.armies();
        int perArmy = divisions / armies;
        int defender = pcOf(a.defender);
        int attacker = commands(a.attacker, a) ? sosdet.ai.Commanders.claimBy(pcOf(a.attacker)) : sosdet.ai.AiEntry.AI;
        int[] byDivision = new int[divisions];
        for (int i = 0; i < divisions; i++) {
            int army = i / perArmy;
            byDivision[i] = army == 0 ? defender : army == 1 ? attacker : sosdet.ai.AiEntry.AI;
        }
        for (int i = 0; i < a.divOwners.length && i < perArmy; i++) { // the invasion fills army 1 as its divisions deploy
            int owner = a.divOwners[i];
            byDivision[perArmy + i] = commands(owner, a) ? sosdet.ai.Commanders.claimBy(pcOf(owner)) : sosdet.ai.AiEntry.AI;
        }
        int[] artillery = new int[armies];
        for (int k = 0; k < armies; k++) {
            artillery[k] = k == 0 ? defender : k == 1 ? attacker : sosdet.ai.AiEntry.AI;
        }
        ai().assaultCommanders(byDivision, artillery, a.attacks(localHuman) && commands(localHuman, a));
    }

    /** A view of the assault: those that opened with it, and any that joined while it ran (SOS-151). */
    private static boolean assaultView(View v, Assault a) {
        return v != null && v.owner == a.defender && v.freeze >= a.freeze;
    }

    private void assaultOver(long step, String cancelled) {
        Assault a = assault;
        a.cancelled = cancelled;
        a.endStep = step;
        if (a.started) {
            ai().assaultCommanders(null, null, false);
        }
        for (View v : views) {
            if (assaultView(v, a)) {
                endView(v.viewer, step, View.GAME, "The assault is over.");
            }
        }
    }

    /**
     * Every PC: true from the step after Storm until every view of the assault has thawed; the world stands still
     * meanwhile (mod spec §4), so no siege window or battle opens before the views freeze.
     */
    boolean assaultHolds(long step) {
        Assault a = assault;
        if (a == null || step <= a.step) {
            return false;
        }
        if (a.endStep < 0) {
            return true;
        }
        for (View v : views) {
            if (assaultView(v, a) && v.state != View.ENDED && v.state != View.CANCELLED) {
                return true;
            }
        }
        return false;
    }

    /** Every PC, in the world part: once every view of an ended assault has thawed, the outcome reaches the world. */
    void assaultResolve(long step) {
        Assault a = assault;
        if (a == null || a.endStep < 0 || assaultHolds(step)) {
            return;
        }
        assault = null;
        lastAssault = a;
        if (a.cancelled == null) {
            sosdet.game.GameAssault.resolve(a.defender, a.outcome, a.armies, a.men, a.survivors);
            assaultOutcome = a;
            if (a.outcome == Assault.TAKEN) {
                a.termsDue = step + TERMS_WINDOWS * windowSteps(clock.agreedSpeed());
                taken = a;
            }
        }
    }

    /** The attacker chooses what to take within two minutes of real time: 240 half-second windows (SOS-92 D). */
    static final int TERMS_WINDOWS = 240;

    /**
     * Every PC, in the world part: the attacker's choice after a taken throne ({@code ASSAULT_TERMS}), or the default
     * once it is due. Returns false when there is no such choice to make, or {@code attacker} isn't the one to make it.
     */
    boolean assaultTerms(int attacker, int kind, int percent, int[] people) {
        Assault a = taken;
        if (a == null || a.chooser != attacker || AssaultTerms.refusal(kind, percent, people) != null) {
            return false;
        }
        int[] removed = kind == AssaultTerms.ELIMINATE ? sosdet.game.cmd.Sieges.peopleEliminated(a.defender, people)
                : sosdet.game.cmd.Sieges.peopleLimited(a.defender, people);
        a.termsCredits = sosdet.game.cmd.Sieges.applyTerms(a.defender, a.chooser, a.attackers, a.attackerMen, kind, percent, removed);
        a.termsPeople = removed;
        a.termsKind = kind;
        a.termsPercent = percent;
        taken = null;
        assaultTermsOutcome = a;
        if (kind == AssaultTerms.ELIMINATE) {
            spectators[a.defender] = true;
            removing[a.defender] = true;
            removeDue[a.defender] = true; // the next world part, after what was taken has left (mod spec §9, SOS-111)
        }
        return true;
    }

    /** This PC's player was eliminated and watches: its city never runs again, and nothing it does reaches the game. */
    boolean spectating() {
        return spectators[localHuman];
    }

    /** Whether the eliminated human in {@code slot} has a PC here to watch with, the same on every PC. */
    private boolean watching(int slot) {
        if (!spectators[slot] || spectatorGone[slot]) {
            return false;
        }
        for (int h : pcHumans) {
            if (h == slot) {
                return true;
            }
        }
        return false;
    }

    /** Host: a resumed spectator's PC is no peer of the pace (mod spec §11). */
    void spectatorsLeavePace() {
        for (int pc = 0; pc < pcHumans.length; pc++) {
            if (pcHumans[pc] >= 0 && spectators[pcHumans[pc]]) {
                pacer.drop(pc);
            }
        }
    }

    /** Recounts {@link #living} and, on a spectator's PC, keeps its orders out. Every PC, after a retirement or a load. */
    void spectatorsChanged() {
        living = -1;
        for (int h : humans()) {
            if (!retired(h) && (living < 0 || icedSlots[living])) {
                living = h; // a frozen one only when nobody plays
                if (!icedSlots[h]) {
                    break;
                }
            }
        }
        living = Math.max(living, 0);
        if (spectating()) {
            ai().watchOnly(true);
        }
    }

    /** Every PC, in the world part: the default terms once the attacker's choice is due. */
    void assaultTermsDue(long step) {
        Assault a = taken;
        if (a != null && step >= a.termsDue) {
            assaultTerms(a.chooser, AssaultTerms.DEFAULT_KIND, AssaultTerms.DEFAULT_PERCENT, AssaultTerms.NO_PEOPLE);
        }
    }

    /**
     * The step a regular report taken at {@code step} applies at: a window later at the agreed speed, never before the
     * last report's promise (SOS-90).
     */
    long reportAppliesAt(long step) {
        return Math.max(step + windowSteps(clock.agreedSpeed()), reportPromise);
    }

    /** How long a regular report and a log entry stay in flight: half a second of real time (SOS-90). */
    static final double WINDOW_SECONDS = 0.5;

    /**
     * The lockstep window at this agreed speed, in steps: {@link #WINDOW_SECONDS} of real time, 30 steps at 1x and at
     * least that, at most the log's longest delay (SOS-90).
     */
    static int windowSteps(double speed) {
        double perSecond = speed / StepClock.stepSecondsAt(speed);
        long steps = (long) Math.ceil(WINDOW_SECONDS * perSecond - 1e-9);
        return (int) Math.max(AiLog.DELAY_STEPS, Math.min(AiLog.MAX_DELAY_STEPS, steps));
    }

    // ------------------------------------------------------------ a battle's restart by vote (mod spec §8, SOS-231)

    /** Host: the restart in the log, until it applies; no other is logged before. */
    BattleKey restartLogged;
    /** This PC's player pressed the battle's own Restart, for the mod to take once. */
    boolean restartAsked;
    /** The battle PC of a local battle: its battle as generated is loading; the world it ran goes in once it is set. */
    boolean localRestartLoading;
    /** The battle PC: the world it ran up to the restart, and the move remainders no save holds. */
    private java.nio.file.Path restartWorld;
    private double[] restartMoves;
    /** The battle PC or the defender: the restart step whose save the watchers or viewers still wait for; -1 for none. */
    long restartOut = -1;
    /** The last step this PC did its part of a restart at, between steps; -1 before any. */
    private long restartHandled = -1;
    /** The defender's PC: its city as the assault's invasion started, which a restart loads, and the state no save holds. */
    private Assault assaultStartOf;
    private byte[] assaultStartState;
    private double[] assaultStartMoves;
    /** The defender's PC: the start save loaded for a restart, until it goes out to the viewers. */
    private byte[] restartSave;

    /** This PC's player pressed Restart: true once. */
    boolean takeRestartAsked() {
        boolean asked = restartAsked;
        restartAsked = false;
        return asked;
    }

    /**
     * The battle this PC's player sees, as a {@link BattleKey#toLong}: the one on the battle map every PC runs, its own
     * local battle or the one it watches, or the assault on the city it runs. {@link BattleKey#NONE} for none.
     */
    long battleHere() {
        OwnBattle o = battle;
        if (o != null && !o.awaiting) {
            return BattleKey.pack(BattleKey.BATTLE, o.human, o.step);
        }
        LocalBattle b = localHere();
        View w = watchingBattle();
        if (b == null && w != null) {
            b = locals[w.owner];
        }
        if (b != null) {
            return BattleKey.pack(BattleKey.LOCAL, b.human, b.engage);
        }
        Assault a = assault;
        if (a != null && a.started && a.endStep < 0 && cityHuman() == a.defender) {
            return BattleKey.pack(BattleKey.ASSAULT, a.defender, a.step);
        }
        return BattleKey.NONE;
    }

    /**
     * Why the battle {@code k} can't restart now; null when it can. Inside the step every PC reads it alike, so a leaving
     * player counts from their removal's step ({@link #removeDue}), not from when a PC hears of it; between steps the host
     * also asks {@link #restartRefusalHost} first.
     */
    String restartRefusal(BattleKey k) {
        switch (k.kind) {
        case BattleKey.BATTLE:
            OwnBattle o = battle;
            if (o == null || o.awaiting || o.human != k.human || o.step != k.step || battleLeaving) {
                return "That battle is over.";
            }
            if (removeDue[o.human] || o.other >= 0 && removeDue[o.other]) {
                return "A player in it is leaving the game.";
            }
            return null;
        case BattleKey.LOCAL:
            LocalBattle b = locals[k.human];
            if (b == null || b.engage != k.step || b.state != LocalBattle.RUNNING || b.resultStep >= 0 || b.back) {
                return "That battle is over.";
            }
            if (clock.step() <= b.freeze) {
                return "That battle is starting.";
            }
            if (removeDue[b.human] || retired(b.human)) {
                return "Its player is leaving the game.";
            }
            return rejoinRefusal(b.human);
        case BattleKey.ASSAULT:
            Assault a = assault;
            if (a == null || a.defender != k.human || a.step != k.step || a.endStep >= 0) {
                return "That assault is over.";
            }
            if (!a.started || a.reopen || clock.step() <= a.startedAt) {
                return "The assault is starting or reloading.";
            }
            if (anyGone(a)) {
                return "A player in it is leaving the game.";
            }
            return rejoinRefusal(a.defender);
        default:
            throw new IllegalArgumentException("SOSDET: a battle of kind " + k.kind);
        }
    }

    /** {@link #restartRefusal}, and what only the host knows: a restart already in the log, an assault's end logged. */
    String restartRefusalHost(BattleKey k) {
        if (restartLogged != null) {
            return "A restart is on its way.";
        }
        Assault a = assault;
        if (k.kind == BattleKey.ASSAULT && a != null && a.endLogged) {
            return "The assault is ending.";
        }
        LocalBattle b = k.kind == BattleKey.LOCAL ? locals[k.human] : null;
        if (b != null && removing[b.human]) {
            return "Its player is leaving the game.";
        }
        if (b != null && b.away) {
            // its PC hasn't caught up since generating it: a battle it couldn't make (a sally called off) sends its
            // result from there, and that comes first, so the restart is refused in its step on every PC alike
            return "That battle is being set up.";
        }
        return restartRefusal(k);
    }

    /**
     * Why every view of {@code owner}'s city or battle can't load it again now, the same on every PC: one is about to
     * open or is closing, or a world prompt or question is open, which the owner's load would drop on its PC only.
     */
    private String rejoinRefusal(int owner) {
        for (View v : views) {
            if (v == null || v.owner != owner) {
                continue;
            }
            if (v.state == View.SCHEDULED) {
                return "A player is joining it.";
            }
            if (v.frozen() && v.thaw >= 0) {
                return "A player is leaving it.";
            }
        }
        return worldPromptOrQuestion();
    }

    /**
     * Every PC, inside the step at {@code step}: the restart the players voted for applies, or on every PC alike nothing
     * when the battle can't restart now. A battle on every PC loads its start here; a local battle's PC and the defender
     * load theirs between steps ({@link #restarts}), and their watchers and viewers load it from them, as when another
     * viewer joins (SOS-151).
     */
    void battleRestart(long step, BattleKey k) {
        restartLogged = null;
        deployPressed = null; // it deploys again: every commander presses Ready again (owner, 2026-11-19)
        String why = restartRefusal(k);
        notice(Notice.RESTART, k.human, k.kind, why == null ? 1 : 0);
        if (why != null) {
            return;
        }
        if (k.kind == BattleKey.BATTLE) {
            restartOwnBattle();
            return;
        }
        int owner;
        if (k.kind == BattleKey.LOCAL) {
            LocalBattle b = locals[k.human];
            b.restartAt = step;
            b.roster.restart();
            b.votedSpeed = 1; // it starts again at 1x (owner, 2026-11-19)
            b.paused = false;
            b.seenSpeed = -1;
            if (localHere() == b || watchingBattle() != null && watchingBattle().owner == b.human) {
                speedShown = 1; // the frame sets this PC's game speed to it: the fighter's own, alone in it
            }
            owner = b.human;
        } else {
            Assault a = assault;
            a.restartAt = step;
            a.detected = -1;
            a.forced = -1;
            a.survivors = -1;
            owner = a.defender;
        }
        for (View v : views) {
            if (v != null && v.owner == owner && v.frozen() && !v.loadSkipped) {
                v.rejoinAt = step; // its PC loads the owner's save from the restart
            }
        }
    }

    /** A battle every PC runs: each loads it as at Engage, now, and it deploys again (SOS-41's restart). */
    private void restartOwnBattle() {
        OwnBattle o = battle;
        o.deployReady = 0;
        o.army1Retreat = false;
        o.closeAt = -1;
        o.restarting = true;
        o.roster.restart();
        battleSpeed(1); // it starts again at 1x, as at Engage (owner, 2026-11-19)
        battleConclude = null;
        deployTimer.close();
        battleLoading = true;
        try {
            sosdet.game.cmd.MapBattles.restartForAll();
        } finally {
            battleLoading = false;
        }
    }

    /**
     * Between steps, before each step: the defender saves its city once the assault's invasion started; after a restart's
     * step, the local battle's PC or the defender loads the battle's start, and every PC that neither runs that battle
     * nor watches or views it reloads its own world, as for a view, so what a load resets is reset alike everywhere.
     */
    void restarts() {
        long step = clock.step();
        Assault a = assault;
        if (a != null && a.defender == localHuman && a.startedAt == step && assaultStartOf != a && !viewLoading) {
            assaultStartOf = a;
            sosdet.game.GameView.saveAssaultStart();
            assaultStartState = ViewCity.cityState(this);
            assaultStartMoves = sosdet.game.GameWorldLoad.unsaved();
        }
        if (restartHandled == step) {
            return;
        }
        int owner = -1;
        for (LocalBattle b : locals) {
            if (b != null && b.restartAt == step) {
                owner = b.human;
            }
        }
        if (a != null && a.restartAt == step) {
            owner = a.defender;
        }
        if (owner < 0) {
            return;
        }
        restartHandled = step;
        View mine = views[localHuman];
        if (owner == localHuman) {
            restartOut = firstRejoiner(step) >= 0 ? step : -1;
            if (a != null && a.restartAt == step) {
                assaultRestartLoad(step);
            } else {
                localRestartLoad(locals[owner]);
            }
        } else if (mine == null || mine.owner != owner || mine.rejoinAt != step || mine.back) {
            if (!viewBackLoading) {
                reloadOwnWorld();
            }
        } // a watcher or viewer of it loads the owner's save from the restart (Engine.viewRejoin)
    }

    /** The first viewer of this PC's city or battle that loads it again at {@code step}; -1 for none. */
    private int firstRejoiner(long step) {
        for (View v : views) {
            if (v != null && v.owner == localHuman && v.frozen() && v.rejoinAt == step) {
                return v.viewer;
            }
        }
        return -1;
    }

    /**
     * The defender, between steps at the restart: loads its city as the invasion started, with that city's engine state,
     * as the viewers load it; the world stood still meanwhile, all but the battle held (mod spec §9).
     */
    private void assaultRestartLoad(long step) {
        if (assaultStartOf != assault) {
            throw new IllegalStateException("SOSDET: the assault's restart at step " + step + " on the defender's PC, which"
                    + " saved no city as it started");
        }
        restartSave = sosdet.game.GameView.assaultStart();
        int first = firstRejoiner(step);
        viewLoadStart(assaultStartState, assaultStartMoves, first);
        viewRejoining = first >= 0;
        sosdet.game.GameView.loadView(restartSave);
        if (first < 0) {
            restartSave = null;
        }
    }

    /**
     * The local battle's PC, between steps at the restart: saves the world it ran and loads its battle as generated,
     * then the world goes into it ({@link #localRestartWorld}), as at the battle's end with its own city.
     */
    private void localRestartLoad(LocalBattle b) {
        if (b.start == null) {
            // no battle was generated here (a sally called off): the host logs no restart until this PC caught up after
            // generating ({@link #restartRefusalHost}), and the called-off result it sent first makes every PC refuse it
            throw new IllegalStateException("SOSDET: the restart at step " + clock.step() + " of human " + b.human
                    + "'s battle against NPCs, which generated none on this PC");
        }
        try {
            restartWorld = java.nio.file.Files.createTempFile("sosdet-restartworld", ".save");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("SOSDET: no file for the world a local battle's restart keeps", e);
        }
        sosdet.game.GameWorldLoad.save(restartWorld);
        restartMoves = sosdet.game.GameWorldLoad.unsaved();
        rememberRetired();
        localRestartLoading = true;
        sosdet.game.GameView.loadBattleStart(sosdet.game.GameResync.exiter(), b.start);
    }

    /** The load of the battle as generated: the session goes on at this step, as after a view load. */
    private void localRestartLoaded() {
        viewHuman = -1;
        humans = null;
        currentHuman = living;
        battleConclude = null;
        resyncDraws = streams.drawsSinceLoad(); // the load's own draws don't count, as in a resync
    }

    /** The battle as generated is set: the world this PC ran goes into it. */
    void localRestartWorld() {
        localRestartLoading = false;
        loadWorld(restartWorld, restartMoves);
        restoreRetired();
        restartWorld = null;
        restartMoves = null;
    }

    /** Before the next step: this PC's part of a restart isn't done yet (SOS-231). */
    private boolean restartHolds() {
        return localRestartLoading || restartOut >= 0;
    }

    /**
     * The owner's PC between steps at a restart ({@link Engine#viewOut}): the save its watchers or viewers load, once its
     * own load is done; null until then. A local battle's PC saves its game and loads it again, as for a joining viewer;
     * the defender hands out the save it loaded.
     */
    byte[] restartViewOut() {
        long step = clock.step();
        if (localRestartLoading || viewLoading || restartOut != step) {
            return null;
        }
        restartOut = -1;
        Assault a = assault;
        if (a != null && a.restartAt == step && a.defender == localHuman) {
            byte[] save = restartSave;
            restartSave = null;
            return ViewCity.toBytes(step, assaultStartState, assaultStartMoves, new byte[0], save);
        }
        byte[] save = sosdet.game.GameView.saveForView();
        byte[] state = ViewCity.cityState(this);
        double[] moves = sosdet.game.GameWorldLoad.unsaved();
        byte[] battleState = sosdet.game.GameResync.captureLocal();
        viewLoadStart(state, moves, firstRejoiner(step));
        viewRejoining = true;
        sosdet.game.GameView.loadSavedBattle(sosdet.game.GameResync.exiter(), battleState);
        return ViewCity.toBytes(step, state, moves, battleState, save);
    }

    /** The first report step after {@code step}: where a view freezes or thaws its viewer. */
    private static long nextReportStep(long step) {
        return (step / Reports.EVERY + 1) * Reports.EVERY;
    }

    /**
     * Every PC alike at {@code step}: the view of the human in {@code viewer} ends at the next report step, or, not
     * frozen yet, is cancelled; {@code why} and {@code reason} say why ({@link View#why}, {@link View#reason}). Nothing
     * for a view already ending or over. A view ended in its own freeze step loads nothing ({@link #skipLoad}).
     */
    void endView(int viewer, long step, int why, String reason) {
        View v = views[viewer];
        if (v == null || v.thaw >= 0 || v.state == View.CANCELLED || v.state == View.ENDED) {
            return;
        }
        v.why = why;
        v.reason = reason;
        if (v.state == View.SCHEDULED) {
            if (why == View.CLOSED) {
                v.reason = "Closed before it opened.";
            }
            v.state = View.CANCELLED;
            return;
        }
        v.thaw = nextReportStep(step);
        if (step == v.freeze) {
            skipLoad(v);
        }
    }

    /**
     * A view ended in its freeze step, before any PC loaded for it (the loads run after that step): nobody loads. Its
     * viewer stays frozen in every world until the thaw, as its report at the freeze step went untaken, while its PC
     * runs its own city on, and its player can answer what ended the view (a prompt) there.
     */
    private void skipLoad(View v) {
        v.loadSkipped = true;
        v.sent = true; // the owner holds for no save
        v.reloaded = v.freeze; // no other PC reloads its world
        viewHashes[v.viewer] = null;
        if (v.viewer == localHuman) {
            v.state = View.RUNNING;
            v.back = true; // its own city never left
        }
        for (View o : views) {
            if (o != null && o.owner == v.owner && o.freeze == v.freeze && o.frozen() && !o.loadSkipped) {
                return; // another view freezing here still loads: the owner reloads, and the views rejoin
            }
        }
        for (View o : views) {
            if (o != null && o.owner == v.owner && o.rejoinAt == v.freeze) {
                o.rejoinAt = -1; // the owner doesn't reload for it: nothing to load again (SOS-151)
            }
        }
    }

    /**
     * Every PC, own-city mode, inside the step that engages a battle on the battle map (plan 0006): every PC loads that
     * battle and later its own city back, so no view lives through it (mod spec §10: a battle ends the view). The views
     * not frozen yet are cancelled; the others thaw at the first report step after the battle ({@link #viewsEnd}), and
     * their hashes stop here, as the battle's loads start every PC's draws again.
     */
    void battleEndsViews(long step) {
        for (View v : views) {
            if (v == null) {
                continue;
            }
            endView(v.viewer, step, View.GAME, "A battle started.");
            if (v.frozen()) {
                viewHashes[v.viewer] = null;
            }
        }
    }

    /**
     * Every PC, at the end of each step: a view due to thaw at the next step is put off by a report interval while a
     * battle runs or a world prompt or question is open, whose actions are game objects the viewer's load back would
     * lose. Decided here, inside the step, so every PC moves it alike before any of them acts on it between steps.
     */
    void viewsEnd(long step) {
        for (View v : views) {
            if (v != null && v.frozen() && v.thaw == step + 1 && (battle != null || worldPromptOrQuestion() != null)) {
                v.thaw += Reports.EVERY;
            }
        }
    }

    /**
     * Every PC, at the start of each step: the views whose freeze step it is freeze their viewer, or are cancelled
     * alike on every PC when the view can't start now.
     */
    void viewsAt(long step) {
        for (View v : views) {
            if (v != null && v.frozen() && v.thaw == step) {
                thaw(v, step);
            }
            if (v == null || v.state != View.SCHEDULED || v.freeze != step) {
                continue;
            }
            String why = viewRefusal(v);
            if (why != null) {
                v.why = View.GAME;
                v.reason = why;
                v.state = View.CANCELLED;
                continue;
            }
            v.state = v.viewer == localHuman ? View.LOADING : View.RUNNING;
            v.battle = locals[v.owner] != null;
            pacer.away(v.viewerPc, true); // the host's pace waits for no viewer
            rejoinViews(v, step);
            Assault a = assault;
            if (a != null && a.started && a.endStep < 0 && assaultView(v, a) && a.attacks(v.viewer)) {
                a.recommand = true; // an attacker back in the assault commands their soldiers again (SOS-151)
            }
        }
    }

    /**
     * Every PC, as {@code v} freezes at {@code step}: the owner reloads its game for it, so every view of that owner
     * already running loads the same save there too (SOS-151): a reloaded and an unreloaded game don't run alike (plan
     * 0013, rig run V82D).
     */
    private void rejoinViews(View v, long step) {
        for (View o : views) {
            if (o != null && o != v && o.owner == v.owner && o.frozen() && o.freeze != step && !o.loadSkipped) {
                o.rejoinAt = step;
            }
        }
    }

    /**
     * Every PC at a view's thaw step: the viewer's reports are read again from the one it takes now, and the pace
     * waits for it again. Until that report applies, every world reads the frozen one, as no PC holds an earlier one.
     */
    private void thaw(View v, long step) {
        if (v.viewer == localHuman && !v.back) {
            throw new IllegalStateException("SOSDET: " + v + " thaws at step " + step + ", but this PC's own city isn't back");
        }
        v.state = View.ENDED;
        viewHashes[v.viewer] = null;
        if (v.battle && v.owner == localHuman) {
            tape.unwatch(v.viewer);
        }
        pacer.away(v.viewerPc, false);
        thawReports(v.viewer, step);
        if (v.viewer == localHuman && !heldTxns.isEmpty()) {
            applyHeldTxns(); // of a view that loaded nothing: its city never left, so no load back applied them
        }
    }

    /** Every PC but the human's own, at its thaw step (a view, a local battle): the human's reports are read again. */
    private void thawReports(int human, long step) {
        if (human != localHuman) {
            // the world reads the frozen report through the step before the thaw report applies (ADR 0005 §4)
            receivedTakenAt[human] = Math.max(receivedTakenAt[human], step - Reports.EVERY);
            // the thaw report applies at the least delay after it, or later (SOS-90)
            receivedNextAt[human] = Math.max(receivedNextAt[human], step + Reports.DELAY);
        }
    }

    /** Why a view can't freeze its viewer now, the same on every PC; null when it can. */
    private String viewRefusal(View v) {
        return viewRefusal(v.viewer, v.owner, v);
    }

    /**
     * Why the human in {@code viewer} can't view {@code owner}'s city now; null when it can. {@code self} is that view
     * when it is in the log already, or null for a view still to ask for ({@code Engine.viewRefusal}). One in the log
     * freezes or not on every PC alike, so a leaving player counts from their removal's step, not from when a PC hears of
     * it; the owner's city may then never come ({@link #viewsLost}).
     */
    String viewRefusal(int viewer, int owner, View self) {
        boolean[] leaving = self == null ? removing : removeDue;
        if (viewer == owner || !isHuman(viewer) || !isHuman(owner) || retired(viewer) && !watching(viewer)
                || retired(owner) || leaving[viewer] || leaving[owner] || iced(viewer) || iced(owner)) {
            return "That city can't be viewed.";
        }
        if (locals[viewer] != null) {
            return "A battle is running.";
        }
        LocalBattle fight = locals[owner];
        if (fight != null && (fight.state != LocalBattle.RUNNING || fight.resultStep >= 0)) {
            return "That battle is starting or ending.";
        }
        if (fight == null && frozen(owner)) {
            return "Its player is viewing another city.";
        }
        Assault a = assault;
        if (a != null && a.defender == owner && (!a.started || a.endStep >= 0) && (self == null || self.freeze != a.freeze)) {
            // its views open together; one that joins later is the assault's too, which then waits for it to end
            return "The assault is starting or ending.";
        }
        for (View o : views) {
            if (o != null && o != self && o.frozen() && o.owner == viewer) {
                return "Your own city is being viewed.";
            }
        }
        if (battle != null) {
            return "A battle is running.";
        }
        return worldPromptOrQuestion(); // other viewers of that city load it again with this one (SOS-151)
    }

    /**
     * Why no view may freeze or thaw now, the same on every PC: a world prompt or a world question is open, whose
     * actions are game objects a viewer's load would lose. Null when none is.
     */
    private String worldPromptOrQuestion() {
        if (worldPrompt != null) {
            return "A battle prompt is open.";
        }
        for (Long key : stepPrompts.keySet()) {
            if (Hooks.stepPromptWorld(key)) {
                return "A question is open on the world map.";
            }
        }
        return null;
    }

    /** Before step {@code step}: true while this PC, the viewer or the owner of a view, holds at its freeze step. */
    boolean viewHolds(long step) {
        if (viewLoading || localBackLoading || restartHolds()) {
            return true; // a view load runs: the owner's, the viewer's or another PC's own; or a restart's (SOS-231)
        }
        for (View v : views) {
            if (v == null || step <= v.freeze) {
                continue;
            }
            if (v.state == View.LOADING && v.viewer == localHuman) {
                return true; // until the owner's city is loaded
            }
            if (v.viewer == localHuman && v.rejoinAt >= 0 && step > v.rejoinAt && v.rejoinLoaded != v.rejoinAt && !v.back) {
                return true; // until the owner's city is loaded again, as another viewer joined (SOS-151)
            }
            if (v.viewer == localHuman && v.thaw >= 0 && step >= v.thaw && !v.back) {
                return true; // until its own city is loaded back
            }
            if (v.frozen() && v.owner == localHuman && (!v.sent || viewLoading)) {
                return true; // until the mod has taken its save (Engine.viewOut) and this PC has loaded it
            }
        }
        return false;
    }

    /** End of a step: each view this PC is part of hashes the city it runs, at the hash steps after the freeze. */
    void viewHashes(long step) {
        for (View v : views) {
            if (v == null || !v.frozen()) {
                continue;
            }
            HashLog h = viewHashes[v.viewer];
            if (h == null || !h.due(step) || step <= v.freeze) {
                continue;
            }
            long clock = HashLog.mix(HashLog.mix(HashLog.start(), step), cityDraws() - viewDrawsBase[v.viewer]);
            h.take(step, clock, clockParts, 0, source());
        }
    }

    /** A view's hash log for the city this PC runs, from now: the owner's, or the viewer's copy. */
    void viewHashesFrom(int viewer) {
        HashLog h = new HashLog();
        h.every(hashes.interval());
        viewHashes[viewer] = h;
        viewDrawsBase[viewer] = cityDraws();
    }

    private static long[] none() {
        long[] l = new long[SLOTS];
        java.util.Arrays.fill(l, -1);
        return l;
    }

    /** The reports of the human in {@code slot}. */
    Reports reports(int slot) {
        Reports r = reports[slot];
        if (r == null) {
            r = new Reports();
            reports[slot] = r;
        }
        return r;
    }

    /** The reports read now: in the world part the current human's, elsewhere this PC's human's. */
    Reports reports() {
        return reports(part == StepParts.WORLD_PART ? currentHuman : localHuman);
    }

    /** The game's human slots, in slot order. */
    int[] humans() {
        if (humans == null) {
            int[] hs = city().humans();
            boolean[] r = new boolean[SLOTS];
            boolean[] ice = new boolean[SLOTS];
            boolean any = false;
            for (int h : hs) {
                r[h] = city().retired(h);
                ice[h] = city().frozen(h);
                any |= ice[h];
                spectators[h] |= city().eliminated(h); // who the save holds as eliminated watches on
            }
            retired = r;
            icedSlots = ice;
            anyIced = any;
            humans = hs;
            int was = living;
            spectatorsChanged();
            if (currentHuman == was) {
                currentHuman = living;
            }
        }
        return humans;
    }

    /**
     * The human whose report the world reads for {@code human}: their own, or for a removed human, who has none, the first
     * one living. The game's army strength scale asks for slot 0's, whose player may be the one who left.
     */
    int reportedHuman(int human) {
        return retired(human) ? living : human;
    }

    /** True for a human slot whose human was removed (SOS-66). */
    boolean retired(int slot) {
        humans();
        return retired[slot];
    }

    /**
     * Peer, before each step it may run: each removal entry that came in with the host's log. From now this PC reads no
     * report of that human taken after the host's last one (SOS-66). After a load in the session (a battle's end, a
     * resync) no PC holds any report of that human, so none waits for one.
     */
    void takeRemovals() {
        if (ai().mode() != AiMode.PEER) {
            return;
        }
        AiEntry e;
        while ((e = ai().takeRemoval()) != null) {
            int slot = e.intAt(0);
            if (removing[slot] || retired(slot)) {
                continue;
            }
            removing[slot] = true;
            freezing[slot] = e.ints() > 3 && e.intAt(3) == 1; // a freeze (SOS-193)
            long cutoff = ((long) e.intAt(1) << 32) | (e.intAt(2) & 0xFFFFFFFFL);
            removeCutoff[slot] = reportsLost[slot] ? -1 : cutoff;
            dropReportsAfter(slot, cutoff);
        }
    }

    /** No report of the human in {@code slot} taken after {@code takenAt} is read on any PC (SOS-66). */
    private void dropReportsAfter(int slot, long takenAt) {
        reports(slot).dropTakenAfter(takenAt);
        receivedTakenAt[slot] = Math.min(receivedTakenAt[slot], takenAt);
    }

    /** Every PC, as a removal entry applies: its realm is freed in the next world part with no battle running. */
    void humanRemoved(int slot) {
        humanRemoved(slot, false);
    }

    /** As {@link #humanRemoved(int)}; {@code freeze}: the human is frozen instead (SOS-193). */
    void humanRemoved(int slot, boolean freeze) {
        if (!isHuman(slot)) {
            throw new IllegalStateException("SOSDET: a removal of slot " + slot + ", no human");
        }
        if (retired(slot)) {
            spectatorGone[slot] = spectators[slot]; // the entry of Engine.spectatorLeft: its PC watches no more
            return; // or retired already, after a load before its step (dueWithoutReports)
        }
        if (freeze && iced(slot)) {
            return; // frozen already, the same way
        }
        removing[slot] = true;
        removeDue[slot] = true;
        freezing[slot] = freeze;
    }

    /**
     * A human retiring with no report on any PC (SOS-239: removed at a resume's start, or after a load before its step):
     * disbanding its armies reads its city, so every PC reads the save's last report of it, or an empty one when the
     * save holds none (an older version's save), alike.
     */
    private void reportToRetire(int slot) {
        if (reports(slot).current() != null) {
            return;
        }
        byte[][] saved = city().lastReport(slot);
        if (saved != null) {
            restoreReport(slot, saved);
            return;
        }
        sosdet.report.ReportLayout layout = city().layout();
        reports(slot).restore(new CityReport(layout, slot, 0, 0, new double[layout.size()]));
    }

    /** Whether every PC could read a report of the human in {@code slot} as it freezes: a live one, or the last save's. */
    boolean reportToFreeze(int slot) {
        return reports(slot).current() != null || reports(slot).pending() || city().lastReport(slot) != null;
    }

    /**
     * As a freeze applies (SOS-193): the human keeps its slot and its last report, which every PC reads from now; its
     * battle ends with no result, as at a removal, and nobody waits for its PC.
     */
    private void freezeDue(int slot) {
        if (reports(slot).current() == null && !reports(slot).pending()) {
            // frozen at the start (Engine.freezeHumanAtStart): no PC sends its report, every PC reads the save's
            byte[][] saved = city().lastReport(slot);
            if (saved == null) {
                throw new IllegalStateException("SOSDET: the human in slot " + slot + " freezes with no report, and the"
                        + " save holds none");
            }
            restoreReport(slot, saved);
        }
        freezer().accept(slot);
        removeDue[slot] = false;
        removing[slot] = false;
        freezing[slot] = false;
        locals[slot] = null;
        humansChanged();
        humans(); // the world works on another human now if it was the first
    }

    /**
     * Start of a world part (SOS-66): a human being removed whose reports a load in the session cleared (a battle's
     * end, a resync, before the removal's step) retires now. No PC has a report of it then, and a PC runs this step only
     * once it knows of the removal, so every PC that runs it retires that human here alike.
     */
    void dueWithoutReports() {
        for (int slot = 0; slot < SLOTS; slot++) {
            if (removing[slot] && !removeDue[slot] && !retired(slot) && reports(slot).current() == null
                    && !reports(slot).pending()) {
                removeDue[slot] = true;
            }
        }
    }

    /**
     * Start of a world part with no battle running (SOS-66): each removal due retires its human on every PC. A
     * world-battle prompt or question asking that human closes unanswered, so nothing of it applies.
     */
    void retireDue() {
        for (int slot = 0; slot < SLOTS; slot++) {
            if (!removeDue[slot]) {
                continue;
            }
            if (worldPrompt != null && (worldPromptHuman == slot || promptHoldsArmyOf(slot))) {
                Hooks.worldPromptClose(); // its sides would name armies that are disbanded now
            }
            int asked = slot;
            stepPrompts.values().removeIf(p -> (Integer) p[2] == asked);
            if (freezing[slot]) {
                freezeDue(slot);
                continue;
            }
            reportToRetire(slot);
            remover().accept(slot);
            retired[slot] = true;
            icedSlots[slot] = false; // a frozen human removed for good (SOS-193)
            removeDue[slot] = false;
            removing[slot] = false;
            reports(slot).clear();
            locals[slot] = null; // its battle ends with it: no result will come, and its armies and the speed go free
            if (spectators[slot]) {
                pacer.drop(pcOf(slot)); // a spectator never limits the speed (SOS-111)
            }
            boolean first = currentHuman == living;
            spectatorsChanged();
            if (first) {
                currentHuman = living; // the first human itself may have gone
            }
        }
    }

    private boolean promptHoldsArmyOf(int slot) {
        for (int army : worldPromptArmies) {
            if (armyOwner().applyAsInt(army) == slot) {
                return true;
            }
        }
        return false;
    }

    /** The slot of a world army's faction, by its index (-1: none): the game, made at first use; tests put in their own. */
    java.util.function.IntUnaryOperator armyOwner;

    java.util.function.IntUnaryOperator armyOwner() {
        if (armyOwner == null) {
            armyOwner = sosdet.game.GameHumans::armyOwner;
        }
        return armyOwner;
    }

    java.util.function.IntConsumer remover() {
        if (remover == null) {
            remover = slot -> sosdet.game.GameHumans.get().retire(slot);
        }
        return remover;
    }

    java.util.function.IntConsumer freezer() {
        if (freezer == null) {
            freezer = slot -> sosdet.game.GameHumans.get().freeze(slot);
        }
        return freezer;
    }

    /**
     * True for a human slot whose human is frozen (SOS-193): its player left and may rejoin; no PC runs its city, and
     * every PC reads it as its last report showed it.
     */
    boolean iced(int slot) {
        humans();
        return icedSlots[slot];
    }

    /** A rejoin's world load (SOS-193): the reports this PC has, set aside while it reads the host's. */
    sosdet.report.Reports[] reportsAside() {
        sosdet.report.Reports[] was = reports.clone();
        java.util.Arrays.fill(reports, null);
        return was;
    }

    /** After that load: the reports set aside are back, as they were. */
    void reportsBack(sosdet.report.Reports[] was) {
        System.arraycopy(was, 0, reports, 0, reports.length);
    }

    /** The human slots' flags changed (a load, a thaw): {@link #humans} reads them again. */
    void humansChanged() {
        humans = null;
    }

    /** A rejoin's world load (SOS-193): the host's world sections into this PC's game, keeping its city. */
    void rejoinWorld(java.nio.file.Path file, double[] unsaved, long worldDraws) {
        java.nio.file.Path scratch;
        try {
            scratch = java.nio.file.Files.createTempFile("sosdet-city", ".bin");
        } catch (java.io.IOException e) {
            throw new IllegalStateException("SOSDET: no scratch file for the city's part of the player faction", e);
        }
        worldLoading = true;
        try {
            sosdet.game.GameWorldLoad.load(file, scratch); // the host's file stays: the mod deletes it
        } finally {
            worldLoading = false;
        }
        worldLoads++;
        sosdet.game.GameWorldLoad.unsaved(unsaved);
        streams.worldDraws(worldDraws);
        humans = null;
    }

    /** A rejoin (SOS-193): the human in {@code slot} thaws; on its own PC the transactions that waited for it apply. */
    void thaw(int slot) {
        java.util.List<sosdet.game.HeldTxn> held = sosdet.game.GameHumans.get().frozen().thaw(slot);
        reports(slot).thaw(); // a load report of the returning PC that came in already stays
        humans = null;
        if (slot != localHuman || reportsFrom >= 0) {
            return;
        }
        inFlightStays();
        part = StepParts.CITY;
        for (sosdet.game.HeldTxn h : held) {
            Txn t = h.resolve(); // the loaded game's objects (SOS-97)
            if (t != null) {
                txnApplier().accept(t);
            }
        }
        part = -1;
    }

    /** A frozen human's report after a load, which no PC sends again: the one the world save holds (SOS-193). */
    void restoreFrozen(int slot) {
        byte[][] saved = city().frozenReport(slot);
        if (saved == null) {
            throw new IllegalStateException("SOSDET: the frozen human in slot " + slot + " has no report in the save");
        }
        restoreReport(slot, saved);
    }

    /** A report and its ledger from a save, {report, ledger}: the world reads them from now. */
    private void restoreReport(int slot, byte[][] saved) {
        sosdet.report.CityReport r = sosdet.report.CityReport.fromBytes(saved[0], city().layout());
        reports(slot).restore(r, saved[1]);
    }

    /**
     * The slot {@code FACTIONS.player()} is now: in the world part the current human, elsewhere this PC's human (or the
     * one it reads as outside the step).
     */
    int humanNow() {
        if (battle != null && !battle.awaiting) {
            return battle.human; // the battle is the battle PC's game on every PC, its human's boosts too (plan 0006)
        }
        if (part == StepParts.WORLD_PART) {
            return currentHuman;
        }
        int h = viewHuman >= 0 ? viewHuman : cityHuman(); // a viewed city's player is its owner (SOS-82)
        return spectators[h] ? living : h; // a spectator's own human has no realm left for the game to read (SOS-111)
    }

    /** The ordinal of the human in {@code slot} among the human slots; 0 for slot 0 and while a game loads (SOS-46). */
    int ordinal(int slot) {
        if (slot == 0 || loading) {
            return 0;
        }
        int[] hs = humans();
        for (int i = 0; i < hs.length; i++) {
            if (hs[i] == slot) {
                return i;
            }
        }
        throw new IllegalStateException("SOSDET: slot " + slot + " is no human (ADR 0004)");
    }

    /** True when a human's city reports come from another PC: every human but this PC's, and this PC's on a follower. */
    boolean remote(int slot) {
        return slot != localHuman || reportsFrom >= 0;
    }

    boolean isHuman(int slot) {
        for (int h : humans()) {
            if (h == slot) {
                return true;
            }
        }
        return false;
    }

    /** Another PC's report stream. */
    sosdet.report.ReportFeed feedIn(int pc) {
        return feedsIn.computeIfAbsent(pc, k -> new sosdet.report.ReportFeed());
    }

    /** Debugging: every report in force, dumped ({@link CityReport#dump}), by slot. */
    String reportsDump() {
        StringBuilder b = new StringBuilder();
        for (int slot = 0; slot < SLOTS; slot++) {
            if (reports[slot] != null && reports[slot].current() != null) {
                b.append("slot ").append(slot).append(": ").append(reports[slot].current().dump());
            }
        }
        return b.toString();
    }

    /**
     * The reports the world part reads now, as one hash: none 0, one its own hash (as with a single human), several
     * each with its slot, mixed in slot order.
     */
    long reportsHash() {
        CityReport one = null;
        int n = 0;
        for (Reports r : reports) {
            if (r != null && r.current() != null) {
                one = r.current();
                n++;
            }
        }
        if (n <= 1) {
            return one == null ? 0 : one.hash();
        }
        long h = HashLog.start();
        for (int slot = 0; slot < SLOTS; slot++) {
            if (reports[slot] != null && reports[slot].current() != null) {
                h = HashLog.mix(HashLog.mix(h, slot), reports[slot].current().hash());
            }
        }
        return h;
    }

    /** The seed of the random stream at a step: the same on every PC, whatever happened before. */
    int stepSeed(long step) {
        long h = HashLog.mix(HashLog.mix(HashLog.start(), seed), step);
        return (int) (h ^ (h >>> 32));
    }

    /**
     * The seed of the city's stream at a step: in co-op the step's seed; an own city's also mixes in the PC, so no
     * two cities draw alike and nothing the city draws can stand in for a world draw.
     */
    int citySeed(long step) {
        if (!ownCity || battle != null) {
            return stepSeed(step); // in a battle every PC runs the same game (plan 0006)
        }
        // a viewed city draws on its viewer's PC as on its owner's (SOS-82)
        long h = HashLog.mix(HashLog.mix(HashLog.mix(HashLog.mix(HashLog.start(), seed), step), CITY_STREAM),
                cityPc());
        return (int) (h ^ (h >>> 32));
    }

    /** The seed of a map battle's result at a step, drawn outside the step after the load (SOS-32). */
    int battleSeed(long step) {
        long h = HashLog.mix(HashLog.mix(HashLog.mix(HashLog.start(), seed), step), BATTLE_STREAM);
        return (int) (h ^ (h >>> 32));
    }

    /** The world stream's seed after a battle's Engage in own-city mode: every PC's own generation drew differently. */
    int afterEngageSeed(long step) {
        long h = HashLog.mix(HashLog.mix(HashLog.mix(HashLog.start(), seed), step), BATTLE_STREAM + 1);
        return (int) (h ^ (h >>> 32));
    }

    /**
     * Every PC alike, in the step: whether the player at {@code pc} views the city this PC runs now, their view running
     * as an assault's commanders read it ({@link #commands}). SOS-234.
     */
    boolean viewsCityHere(int pc) {
        if (pc < 0 || pc >= pcHumans.length || pcHumans[pc] < 0 || pcHumans[pc] >= views.length) {
            return false;
        }
        View v = views[pcHumans[pc]];
        return v != null && v.owner == cityHuman() && clock.step() > v.freeze && v.thaw < 0 && v.state != View.CANCELLED
                && v.state != View.ENDED;
    }

    /** The PC whose human is {@code slot} (ADR 0004); the host (0) when no PC has it, as with one human. */
    int pcOf(int slot) {
        for (int pc = 0; pc < pcHumans.length; pc++) {
            if (pcHumans[pc] == slot) {
                return pc;
            }
        }
        return 0;
    }

    /** The seed of the world part's random stream at a step: never the city part's, whatever the city drew. */
    int worldSeed(long step) {
        long h = HashLog.mix(HashLog.mix(HashLog.mix(HashLog.start(), seed), step), WORLD_STREAM);
        return (int) (h ^ (h >>> 32));
    }

    /**
     * A load starts the run again from step 0; a resync load continues at the host's step instead, with the engine
     * state the save leaves out (B14).
     */
    void afterLoad() {
        if (viewLoad != null) {
            viewLoaded();
            return;
        }
        if (viewBackLoading || localBackLoading) {
            ownCityBack(); // a local battle's PC too: its city as at the freeze (SOS-93)
            return;
        }
        if (localRestartLoading) {
            localRestartLoaded(); // the battle as generated, then the world it ran goes into it (SOS-231)
            return;
        }
        if (resync != null && battle != null && !battle.awaiting) {
            battleResynced();
            return;
        }
        playerUpdateAcc = 0;
        viewHuman = -1; // a read as another human never outlives a load (SOS-46)
        for (Reports r : reports) {
            if (r != null) {
                r.clear(); // every PC reloads, so every PC takes its load report from the loaded city
            }
        }
        humans = null;
        currentHuman = living;
        reportFeed.clear();
        for (sosdet.report.ReportFeed f : feedsIn.values()) {
            f.clear();
        }
        java.util.Arrays.fill(receivedTakenAt, -1);
        java.util.Arrays.fill(receivedNextAt, -1);
        java.util.Arrays.fill(reportTakenAt, -1);
        reportPromise = 0;
        for (int slot = 0; slot < SLOTS; slot++) {
            if (removing[slot]) {
                removeCutoff[slot] = -1; // a human being removed sends no load report: no PC waits for one (SOS-66)
            }
        }
        txns.dropQueued();
        cityInputs.clear(); // the loaded world has the city's state as saved
        sentSupplies.clear();
        eventMarks.clear();
        battleConclude = null;
        if (battleLeaving || resync != null) {
            java.util.Arrays.fill(reportsLost, true); // a load in the session: no PC holds an earlier report (SOS-66)
        }
        if (battleLeaving) {
            // every PC left the battle at this step: the step, the hashes and the AI log go on (SOS-32)
            battleLeaving = false;
            resyncDraws = streams.drawsSinceLoad(); // the load's own draws don't count, as in a resync
            if (battle != null) {
                battleLoaded();
            }
            return;
        }
        if (resync != null) {
            Resync r = resync;
            resync = null;
            clock.resetTo(r.step);
            txns.appliedThrough(r.step); // the loaded city has every transaction up to the resync step
            clock.agreedSpeed(r.speed);
            seed = r.seed;
            resyncDraws = r.draws; // the load's own draws don't count: set when it ends
            hashes.rewind(r.step, r.hashEpoch);
            ringsCut(r.step);
            ai().resyncIn(r.ai);
            return;
        }
        inFlightDue = true;
        clock.reset();
        txns.appliedThrough(-1);
        streams.loaded();
        int interval = hashes.interval();
        hashes = new HashLog();
        hashes.every(interval);
        hashes.worldOnly(ownCity);
    }

    /**
     * A running battle's resync (plan 0006 M3): only the battle reloads. The world stood still and every PC's city waits
     * in its own save, so the reports, the feeds and the queued transactions all stay.
     */
    private void battleResynced() {
        Resync r = resync;
        resync = null;
        playerUpdateAcc = 0;
        viewHuman = -1;
        humans = null;
        currentHuman = living;
        battleConclude = null;
        clock.resetTo(r.step);
        clock.agreedSpeed(r.speed);
        resyncDraws = r.draws;
        hashes.rewind(r.step, r.hashEpoch);
        ringsCut(r.step);
        ai().resyncIn(r.ai);
    }

    /** A resync to the end of {@code step}: the logs' rings drop the later steps' entries, which run again (SOS-249). */
    void ringsCut(long step) {
        ai().appliedLog().cut(step);
        armyOrders.cut(step);
    }

    /**
     * A viewer loads the owner's city (SOS-82): only this PC loads, at the freeze step every PC has reached alike, so
     * the session goes on as it was. The reports, the feeds, the log, the hashes and the clock stay; the city's engine
     * state is the owner's from now, and so is the city this PC runs.
     */
    private void viewLoaded() {
        byte[] state = viewLoad;
        viewLoad = null;
        viewHuman = -1;
        humans = null;
        currentHuman = living;
        battleConclude = null;
        resyncDraws = streams.drawsSinceLoad(); // the load's own draws don't count, as in a resync
        ViewCity.restoreCity(this, state);
        View v = views[localHuman];
        if (v != null && v.state == View.LOADING) {
            v.state = View.RUNNING; // the viewer; the owner runs its own city still
        }
    }

    /** The viewer's own game loads back: as a view load, with its own city's engine state from the freeze step. */
    private void ownCityBack() {
        viewHuman = -1;
        humans = null;
        currentHuman = living;
        battleConclude = null;
        resyncDraws = streams.drawsSinceLoad();
        ViewCity.restoreCity(this, ownCityState);
        ownCityState = null;
        viewHashes[localHuman] = null;
    }

    /**
     * Own-city mode, a load in a battle (plan 0006): the battle PC's battle, loaded on every PC, or each PC's own city
     * back at the battle's end. Each PC's own city drew its own count, so both start the draws from 0 alike; the world's
     * count goes back to the Engage step's, as the world stood still. The hash covers the battle while it runs.
     */
    private void battleLoaded() {
        resyncDraws = 0;
        streams.worldDraws(battle.worldDraws);
        if (battle.awaiting) {
            battle.awaiting = false;
            hashes.worldOnly(false);
            commandBattle();
            if (battle.other >= 0) {
                deployTimer.open();
            }
        } else if (battle.restarting) {
            battle.restarting = false; // loaded again as at Engage: it deploys again, the same commanders (SOS-231)
            commandBattle();
            if (battle.other >= 0) {
                deployTimer.open();
            }
        } else {
            deployTimer.close();
            hashes.worldOnly(true);
        }
    }

    /**
     * Every PC alike, as the battle loads (plan 0006 M2, SOS-83): who commands it, from the Engage step on. Not through
     * the log: its stamp waits past the world's horizon, up to 400 steps of the deployment (SOS-164). Army 0, the
     * battle's human's, goes to that human's PC; army 1 to the other human's PC in a battle between two humans, else to
     * the host's AI general. Divisions come in army order, split evenly.
     */
    private void commandBattle() {
        int divisions = sosdet.game.OwnArmy.divisions();
        int armies = sosdet.game.OwnArmy.armies();
        int army1 = battle.other >= 0 ? pcOf(battle.other) : sosdet.ai.AiEntry.AI;
        int[] byDivision = new int[divisions];
        for (int i = 0; i < divisions; i++) {
            int army = i / (divisions / armies);
            byDivision[i] = army == 0 ? battle.pc : army == 1 ? army1 : sosdet.ai.AiEntry.AI;
            if (battle.roster.owners != null && battle.roster.owners[i] >= 0) {
                byDivision[i] = pcOf(battle.roster.owners[i]); // each human commands their own army (spec §8); an NPC ally's goes to the side's first
            }
        }
        int[] artillery = new int[armies];
        for (int a = 0; a < armies; a++) {
            artillery[a] = a == 0 ? battle.pc : a == 1 ? army1 : sosdet.ai.AiEntry.AI;
        }
        ai().battleCommanders(byDivision, artillery);
    }

    /**
     * Inside the step, the Start command from the PC applying it (SOS-83): true when the battle may start now. Between
     * two humans it waits for both sides' commanders, each PC pressing for its own army; any other battle starts at once.
     */
    boolean deployReady(int fromPc) {
        if (battle == null) {
            return true; // a local battle's Start passed its battle PC's count before the tape (localOrders)
        }
        if (battle.other < 0) {
            return true;
        }
        if (commander(fromPc) >= 0) {
            battle.deployReady |= 1 << commander(fromPc);
        }
        if (battle.deployReady != (1 << roster().commanders.length) - 1) {
            return false;
        }
        deployTimer.close();
        return true;
    }

    /** The battle PC, before the tape: whether a taped entry goes on: any but a Start, and a Start that is the last Ready. */
    private boolean startPasses(sosdet.ai.AiEntry e) {
        return e.kind != sosdet.ai.AiEntry.COMMAND || !sosdet.game.cmd.MapBattles.isDeploy(e.payload()) || localReady(e.pc);
    }

    /**
     * The battle PC, before the tape: a local battle's Start from {@code fromPc}. With allies it is that commander's
     * Ready, and the battle starts once every commander still in it is ready (owner, 2026-11-19): only that last Start
     * goes on the tape, which every PC that runs the battle applies alike. The battle PC alone counts the Readys: a
     * watcher's copy starts from the battle PC's save and would miss the presses before it. An ally whose view of the
     * battle ended, or who left the field, isn't waited for; one whose view is still to load is.
     */
    boolean localReady(int fromPc) {
        BattleRoster r = roster();
        if (r == null || !r.allies()) {
            return true;
        }
        int c = commander(fromPc);
        if (c < 0) {
            return false; // a watcher's press
        }
        r.ready |= 1 << c;
        LocalBattle b = locals[r.commanders[0]];
        for (int k = 0; k < r.commanders.length; k++) {
            if ((r.ready & 1 << k) == 0 && !r.gone[k] && (k < r.leads || b == null || allyComing(b, k))) {
                return false;
            }
        }
        return true;
    }

    /** Whether ally {@code c} of local battle {@code b} views it, or is about to: its view of the battle is open. */
    private boolean allyComing(LocalBattle b, int c) {
        View v = views[b.roster.commanders[c]];
        return v != null && v.owner == b.human && v.state <= View.RUNNING;
    }

    /** The battle whose Start this PC's player pressed, until it restarts; null for none (owner, 2026-11-19). */
    private BattleRoster deployPressed;

    /** This PC's player pressed the deploy panel's Start, between steps. */
    void deployPressed() {
        deployPressed = roster();
    }

    /**
     * The deploy panel, outside the step (owner, 2026-11-19): its button's text in a battle with several commanders,
     * Ready, then Waiting once this PC's player pressed it, until the battle starts; null for one commander, where it is
     * Start. Only the battle PC counts the Readys, so the button shows no count.
     */
    String deployLabel() {
        BattleRoster r = roster();
        if (r == null || r.commanders.length < 2 || r.commander(localHuman) < 0) {
            return null;
        }
        return deployPressed == r ? "Waiting" : "Ready";
    }

    /**
     * Inside the step, the Retreat command from the PC applying it (plan 0006 M2, SOS-83): the army it retreats, 0 or 1,
     * or -1 when that PC commands neither side. Army 0 is the battle's human's; army 1 retreats only between two humans,
     * from the other human's PC. With no own-city battle (co-op) it is army 0, as in vanilla.
     */
    int retreatSide(int fromPc) {
        if (roster() == null || battle == null && !roster().allies()) {
            return 0;
        }
        int c = commander(fromPc);
        if (c < 0 || roster().gone[c]) {
            return -1;
        }
        if (roster().allyStays(c)) {
            roster().leaving = c;
        } else if (roster().sides[c] == 1 && battle != null) {
            battle.army1Retreat = true;
        }
        return roster().sides[c];
    }

    /**
     * Inside the Retreat command, after {@link #retreatSide}: true when the army left the field and the battle goes on
     * (mod spec §8). Otherwise it was its side's last army, which vanilla's retreat ends the battle for.
     */
    boolean armyLeaves() {
        if (roster().leaving < 0) {
            return false;
        }
        int c = roster().leaving;
        roster().leaving = -1;
        BattleAllies.leave(this, c);
        roster().gone[c] = true;
        notice(Notice.ARMY_LEFT, roster().commanders[c], -1, 0);
        double settled = roster().speedVote.leave(c);
        if (battle == null) {
            LocalBattle b = localHere();
            if (b != null && settled > 0) {
                b.votedSpeed = settled;
            }
        } else if (settled > 0 && settled != clock.agreedSpeed()) {
            battleSpeed(settled);
        }
        return true;
    }

    /** True when every human the open prompt asked to join has answered. */
    boolean alliesAnswered() {
        for (int a : allyAnswers) {
            if (a == 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Inside a field battle's auto-resolve, every PC alike: whether the human in {@code slot} on the side of the human
     * {@code asked} counts in it: that human, or an ally who answered Join. Who stayed out or never answered keeps its
     * army out of it, as out of a fought battle (spec §8, SOS-168).
     */
    boolean autoResolveCounts(int asked, int slot) {
        if (slot == asked) {
            return true;
        }
        for (int i = 0; i < allies.length; i++) {
            if (allies[i] == slot && allyAnswers[i] == 1) {
                return true;
            }
        }
        return false;
    }

    /** The allies who answered Join; the chat hears of each who was asked (SOS-118). */
    int[] alliesJoined(int lead) {
        int[] joined = new int[allies.length];
        int n = 0;
        for (int i = 0; i < allies.length; i++) {
            boolean in = allyAnswers[i] == 1;
            if (in) {
                joined[n++] = allies[i];
            }
            notice(in ? Notice.ALLY_JOINED : Notice.ALLY_OUT, allies[i], lead, 0);
        }
        allies = NO_ARMIES;
        allyAnswers = NO_ARMIES;
        return java.util.Arrays.copyOf(joined, n);
    }

    /**
     * Whether the world part of this step may run: it waits for each report it reads from another PC, every other
     * human's and, on a follower, the source's (ADR 0005 §4, ADR 0004).
     */
    boolean worldMayRun(long step) {
        if (!ownCity || battle != null) {
            return true; // co-op: every PC takes the same reports itself; in a battle the world stands still
        }
        for (int h : humans()) {
            // a viewer's world reads its last report (SOS-82), once the last it took before the freeze is in (SOS-166)
            if (!remote(h) || retired(h) || iced(h) || frozen(h) && receivedTakenAt[h] >= reportTakenAt[h]
                    || receivedTakenAt[h] >= 0 && step < receivedNextAt[h]) {
                continue;
            }
            // a human being removed is waited for only until its last report every PC reads is in (SOS-66)
            if (!removing[h] || receivedTakenAt[h] < removeCutoff[h]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Every PC, in the world part of each step: the other humans whose PCs take a report now, by the same rule as this
     * PC's own (Hooks.stepPart), so a frozen human's last report is known on every PC (SOS-166).
     */
    void reportStepSeen(long step, boolean battleRuns) {
        if (battleRuns || !Reports.takenAt(step)) {
            return;
        }
        for (int h : humans()) {
            if (remote(h) && !frozen(h) && !spectators[h] && !iced(h)) {
                reportTakenAt[h] = step;
            }
        }
    }

    /** A report from another PC, of a human it runs: it applies at its step as this PC's own would have. */
    void reportReceived(CityReport r) {
        if (r.faction < 0 || r.faction >= SLOTS || !isHuman(r.faction) || !remote(r.faction)) {
            throw new IllegalArgumentException("SOSDET: a city report of faction " + r.faction + ", not a human whose city"
                    + " the world reads from another PC");
        }
        if (r.takenAt <= receivedTakenAt[r.faction]) {
            return; // a repeat changes nothing
        }
        // a human takes no report while frozen, so one from past its freeze is its thaw report, from a PC ahead of this
        // one: it applies after this PC's own thaw (SOS-109, SOS-95)
        // a frozen human's report before the first step after a load is the returning PC's load report, which may come
        // in before this PC's own thaw (SOS-193); later, none comes from a PC that is gone
        if (retired(r.faction) || iced(r.faction) && clock.step() > 0
                || removing[r.faction] && r.takenAt > removeCutoff[r.faction]) {
            return; // past its human's last report every PC reads (SOS-66)
        }
        reports(r.faction).stamp(r);
        receivedTakenAt[r.faction] = r.takenAt;
        receivedNextAt[r.faction] = Math.max(receivedNextAt[r.faction], r.nextAt);
        reportsLost[r.faction] = false;
        reportsReceived++;
    }

    /**
     * The city part ends: a report of the city as it is now, which the world part reads from {@code appliesAt}. Its
     * bytes are counted, as another PC would receive them.
     */
    void takeReport(long step, long appliesAt) {
        long start = System.nanoTime();
        CitySource c = city();
        double[] v = new double[c.layout().size()];
        c.fill(v);
        double[] mods = new double[c.layout().modSize()];
        c.fillMods(mods); // other mods' values and crossing totals (engine ADR 0006)
        // the next regular report applies a window after its step at the earliest, whatever the speed is then
        reportPromise = Math.max(nextReportStep(step) + windowSteps(clock.agreedSpeed()), appliesAt + 1);
        CityReport r = new CityReport(c.layout(), c.faction(), step, appliesAt, reportPromise, v, cityInputs, mods);
        inputsSent += cityInputs.size();
        cityInputs.clear();
        byte[] bytes = r.toBytes();
        reportBytes = bytes.length;
        reportMaxBytes = Math.max(reportMaxBytes, reportBytes);
        if (ownCity) {
            reportFeed.write(bytes);
        }
        if (reportsFrom < 0) {
            reports(c.faction()).stamp(r); // a follower's world reads the source's report instead
        }
        reportsTaken++;
        reportNanos += System.nanoTime() - start;
    }

    /** What this PC's city sent that no world has applied: in its reports yet to apply, and for its next one. */
    byte[] inFlightOut() {
        java.util.List<Input> all = reports(localHuman).pendingInputs();
        all.addAll(cityInputs);
        return ViewCity.cityState(this, all);
    }

    /**
     * Before the first report after a campaign save's load: what this city had in flight then is in flight again. Every
     * PC's world is that save's step, which none of it had reached, so each is applied once. A returning human's isn't:
     * the others played on from its save ({@link #thaw}).
     */
    void inFlightBack() {
        if (!inFlightDue) {
            return;
        }
        inFlightDue = false;
        byte[] state = city().inFlight(localHuman);
        if (state != null) {
            ViewCity.restoreCity(this, state);
            playerUpdateAcc = 0; // as after any load
        }
    }

    /** A returning human's city: the worlds may have applied what it had in flight since its save. */
    void inFlightStays() {
        inFlightDue = false;
    }

    CitySource city() {
        if (city == null) {
            city = new GameReport();
        }
        return city;
    }

    /**
     * A world-part read the report has no slot for, read live instead: counted, and refused with several humans,
     * where the live value is another human's on each PC (SOS-46).
     */
    void reportMiss(Object what) {
        reportMisses++;
        if (humans().length > 1) {
            throw new IllegalStateException("SOSDET: the world part read " + what + " live; with several humans every"
                    + " city value it reads needs a report slot (ADR 0004)");
        }
    }

    /**
     * A load builds a new game: the report's lookups, the inputs and the transactions' applier were made from the old
     * one's values, boosts and locks, and would miss every one of the new game's (SOS-46). Made again at first use.
     */
    void dropGameObjects() {
        city = null;
        humans = null;
        inputs = null;
        inputApplier = null;
        txnApplier = null;
    }

    /**
     * Before the run (step 0), with several humans: each human has exactly one PC, and this PC's is its own human
     * (ADR 0004). A PC without a human, or two PCs on one, would act for the wrong human everywhere.
     */
    void checkPcHumans() {
        int[] hs = humans();
        if (hs.length < 2) {
            return;
        }
        for (int h : hs) {
            if (retired(h) || removing[h] || iced(h)) {
                continue; // a removed or frozen human has no PC (SOS-66, SOS-193)
            }
            int pcs = 0;
            for (int pc : pcHumans) {
                if (pc == h) {
                    pcs++;
                }
            }
            if (pcs != 1) {
                throw new IllegalStateException("SOSDET: the human in slot " + h + " has " + pcs + " PCs; give each human"
                        + " one PC with pcHuman before the run");
            }
        }
        if (pcHumans[ai().localPc()] != localHuman) {
            throw new IllegalStateException("SOSDET: this PC (" + ai().localPc() + ") is slot " + pcHumans[ai().localPc()]
                    + "'s, its local human is slot " + localHuman);
        }
    }

    private static int[] unset(int[] a) {
        java.util.Arrays.fill(a, -1);
        return a;
    }

    AiLog ai() {
        AiLog a = ai;
        if (a == null) {
            synchronized (this) { // the general's thread may ask first
                if (ai == null) {
                    ai = AiLog.host(0, new GameAi());
                }
                a = ai;
            }
        }
        return a;
    }

    /**
     * This PC's game speed, every frame. In-step it is the agreed speed at once (one PC). The host logs a change, and
     * every PC switches at the stamped step. A peer's own speed only sets its pace.
     */
    void speedSeen(double speed) {
        LocalBattle fought = localHere();
        if (fought != null && fought.roster.allies()) {
            localPressed(fought, speed);
            localSpeed(fought.paused ? 0 : fought.votedSpeed, System.nanoTime());
            return;
        }
        if (fought != null) {
            localSpeed(speed, System.nanoTime()); // the fighting human's alone (spec §8)
            return;
        }
        if (allyHere() != null) {
            localPressed(locals[allyHere().owner], speed);
            return;
        }
        if (battleVoting()) {
            battleSpeedPressed(speed);
            return;
        }
        if (speed <= 0 || speed == seenSpeed) {
            return; // paused, or no change
        }
        AiLog log = ai();
        if (log.mode() == AiMode.PEER && followSpeed && battle == null && watchingBattle() == null) {
            // the host sets the world's speed (mod spec §4): another PC's press only asks for one, and its buttons go
            // back to the agreed speed (playtest 2026-11-14)
            if (speed != clock.agreedSpeed()) {
                speedAsked = speed;
                speedShown = clock.agreedSpeed();
            }
            seenSpeed = clock.agreedSpeed();
            return;
        }
        seenSpeed = speed;
        if (log.mode() == AiMode.IN_STEP) {
            clock.agreedSpeed(speed);
        } else if (log.mode() == AiMode.HOST) {
            pacer.wanted(speed, System.nanoTime());
            if (!localCapped) {
                logSpeed(speed, speed, -1); // under the cap it waits for the last battle's end (spec §4)
            }
        }
    }

    /** Host, every frame outside the step: the cap the slowest PC sets, and the governor's speed change (SOS-42). */
    void pace(long now) {
        boolean w = waited;
        waited = false;
        long stepNanos = frameStepNanos;
        frameStepNanos = 0;
        if (ai().mode() != AiMode.HOST) {
            pacer.frame(now, clock.step(), clock.lastStep(), w, stepNanos); // only counts this PC's waits as held (SOS-90)
            hashes.ownCapacity(pacer.capacity()); // goes to the host with this PC's next hash (SOS-94)
            return;
        }
        holdForDesync();
        localCaughtUp();
        ai().delay(windowSteps(clock.agreedSpeed())); // orders stay in flight the same real time at every speed
        clock.paceCap(pacer.frame(now, clock.step(), clock.lastStep(), w, stepNanos));
        hashes.ownCapacity(pacer.capacity());
        double wanted = pacer.wantedSpeed();
        double cap = localCap(wanted);
        if (cap > 0) {
            if (!localCapped) {
                pacer.wanted(cap, now); // the governor starts again from the host's speed
            }
            logSpeed(cap, localCapped && wanted > 0 ? wanted : cap, localCapped ? Pacer.LOCAL_BATTLE : -1);
        }
        if (localCapped) {
            return;
        }
        double speed = pacer.speed(now);
        if (speed > 0) {
            logSpeed(speed, pacer.wantedSpeed(), pacer.slowPc());
        }
    }

    /**
     * Host, every frame: the first desync its hashes show puts a hold entry in the log, so every PC, the host too,
     * stops at that entry's step and the host chooses what follows (SOS-53). The desync and the differing PC travel in
     * the entry, so every PC's window can name them.
     */
    private void holdForDesync() {
        Desync d = hashes.desync();
        if (d == null || holdLogged) {
            return;
        }
        holdLogged = true;
        ai().captureHold(AiEntry.ints(d.pc, (int) (d.step >>> 32), (int) d.step));
    }

    /**
     * Host, between steps: a hold for a world edit (SOS-188), logged as a desync hold with no PC and no desync step, so
     * every PC stops at the same step. False when a hold is already logged or held.
     */
    boolean worldEditHold() {
        if (holdLogged || desyncHold != null) {
            return false;
        }
        holdLogged = true;
        ai().captureHold(AiEntry.ints(-1, -1, -1));
        return true;
    }

    /** Every PC, as the host's hold entry applies at {@code step}: no step past it until a resync ends the hold. */
    void desyncHold(long step, int pc, long desyncStep) {
        desyncHold = new DesyncHold(desyncStep, pc, step);
        clock.holdAt(step);
    }

    /** A world resync at the hold's step ends the hold (SOS-53). */
    void endDesyncHold(long resyncStep) {
        if (desyncHold != null && desyncHold.holdStep == resyncStep) {
            desyncHold = null;
            holdLogged = false;
            clock.holdAt(StepClock.NO_LIMIT);
        }
    }

    /** Who fights the battle this PC is in, at Engage, while it runs or as its result opens; null outside one (SOS-118). */
    BattleRoster roster() {
        if (battle != null) {
            return battle.roster;
        }
        if (engaging != null) {
            return engaging.roster;
        }
        if (resulting != null) {
            return resulting.roster;
        }
        LocalBattle b = localHere();
        if (b != null) {
            return b.roster;
        }
        View v = watchingBattle();
        return v == null || locals[v.owner] == null ? null : locals[v.owner].roster;
    }

    /** {@link #roster} while its battle is on the map with its owners set; null otherwise. Soldiers' bonuses read this. */
    BattleRoster running() {
        if (battle == null && part == StepParts.WORLD_PART) {
            return null; // the world runs on around a local battle: it reads every human's own values
        }
        BattleRoster r = battle != null && battle.awaiting ? null : roster();
        return r == null || r.owners == null ? null : r;
    }

    /** The game's update counter at step 0, as every PC's counts one per step; unset before the first step. */
    private int updateBase;
    private boolean updateBaseSet;

    /**
     * A step starts, the counter already counted for it: returns the counter for this step. The first step sets it to
     * {@code agreed}, the same on every PC, not to the counter of this PC's own save. A PC that loaded an older save
     * (a player back from a freeze, or one who joined) counted from another number, and a city whose timers read the
     * counter (a house's candle) then ran differently on a viewer's PC (playtest 2026-11-14, SOS-208).
     */
    int updateSeen(int updateI, int agreed) {
        if (!updateBaseSet) {
            updateBase = agreed - (int) clock.step() - 1;
            updateBaseSet = true;
        }
        return updateBase + (int) clock.step() + 1;
    }

    /** The counter after a load between steps: the step's, however old the save; before the first step, the save's. */
    int updateLoaded(int saved) {
        return updateBaseSet ? updateBase + (int) clock.step() : saved;
    }

    /** This PC's view while its player fights as an ally in another's local battle, until its city is back; else null. */
    View allyHere() {
        View v = watchingBattle();
        return v != null && locals[v.owner] != null && locals[v.owner].roster.ally(localHuman) ? v : null;
    }

    /** The speed this PC's buttons show from the next frame (a local battle's voted, or the world's agreed); -1 for none. */
    private double speedShown = -1;
    /** A speed this PC's player pressed that only the host can set, until the mod takes it; 0 for none. */
    private double speedAsked;

    /** The speed this PC's player last asked the host for since the last call, or 0 (mod spec §4). */
    double takeSpeedAsked() {
        double s = speedAsked;
        speedAsked = 0;
        return s;
    }

    /** A speed change from the log set this PC's game speed: no press, in the world or in a local battle (SOS-171). */
    void speedFollowed(double speed) {
        seenSpeed = speed;
        for (LocalBattle b : locals) {
            if (b != null) {
                b.seenSpeed = speed;
            }
        }
    }

    /**
     * A commander's PC in a local battle, every frame: a press of the speed buttons goes to every PC as a vote, and the
     * buttons go back to the battle's speed, which changes once a majority votes for one (spec §8, SOS-160).
     */
    private void localPressed(LocalBattle b, double speed) {
        if (b.seenSpeed < 0) {
            b.seenSpeed = speed;
        } else if (speed != b.seenSpeed) {
            b.seenSpeed = speed;
            sosdet.game.cmd.MapBattles.localVote(Math.max(speed, 0));
        }
        localShown(b, speed);
    }

    /** The buttons at {@code speed}, a press already sent: they show the battle's speed, the voted one (SOS-160). */
    void localShown(LocalBattle b, double speed) {
        if (speed > 0 && !b.paused && speed != b.votedSpeed) {
            b.seenSpeed = b.votedSpeed;
            speedShown = b.votedSpeed;
        }
    }

    /** The speed this PC's buttons show from the next frame (a local battle's voted speed), once; -1 for none. */
    double takeSpeedShown() {
        double s = speedShown;
        speedShown = -1;
        return s;
    }

    /** Inside the step: the current human's vote in their local battle, or 0 to pause it (spec §8, SOS-119). */
    void localVote(double speed) {
        for (LocalBattle b : locals) {
            int c = b == null ? -1 : b.roster.commander(currentHuman);
            if (c < 0 || b.roster.gone[c] || b.state != LocalBattle.RUNNING) {
                continue;
            }
            b.paused = speed <= 0;
            double settled = speed <= 0 ? 0 : b.roster.speedVote.vote(c, speed);
            if (settled > 0) {
                b.votedSpeed = settled;
            }
            if (speed > 0 && b.roster.commander(localHuman) >= 0) {
                notice(Notice.SPEED_VOTE, currentHuman, -1, (int) Math.round(speed));
            }
        }
    }

    /** Inside the step, on every PC: the current human's order as an ally: the battle's PC puts it on the tape (SOS-119). */
    void localAllyOrder(int kind, int div, byte[] payload) {
        LocalBattle b = localHere();
        if (b != null && b.roster.ally(currentHuman)) {
            tape.add(kind, div, pcOf(currentHuman), payload);
        }
    }

    /** True while a battle on every PC runs: its commanders choose its speed (spec §8). */
    boolean battleVoting() {
        return battle != null && !battle.awaiting;
    }

    /** This PC, every frame of a battle: a commander's press of a speed button is their vote. A spectator's does nothing. */
    private void battleSpeedPressed(double speed) {
        if (speed <= 0) {
            return;
        }
        if (!battle.speedSeen) {
            battle.speedSeen = true; // what the load left, not a press
            seenSpeed = speed;
        } else if (speed != seenSpeed) {
            seenSpeed = speed;
            if (commander(pcOf(localHuman)) >= 0) {
                sosdet.game.cmd.MapBattles.speedVote(Math.max(speed, 1)); // vanilla's 0.25x isn't offered (spec §4)
            }
        }
    }

    /** The vote's commander number of the PC {@code pc}, or -1 for a spectator. */
    private int commander(int pc) {
        for (int c = 0; c < roster().commanders.length; c++) {
            if (pc == pcOf(roster().commanders[c])) {
                return c;
            }
        }
        return -1;
    }

    /** Every PC, inside the step: a commander's vote; the speed changes at the step a majority forms (spec §8). */
    boolean battleVote(int fromPc, double speed) {
        if (!battleVoting() || commander(fromPc) < 0 || roster().gone[commander(fromPc)]) {
            return false;
        }
        int c = commander(fromPc);
        double settled = roster().speedVote.vote(c, speed);
        notice(Notice.SPEED_VOTE, roster().commanders[c], -1, (int) Math.round(speed));
        speedNotice = "SOSDET: battle speed " + speedText(clock.agreedSpeed()) + ", " + roster().speedVote.count(speed) + " of "
                + roster().speedVote.commanders() + " for " + speedText(speed);
        speedNoticeUntil = System.nanoTime() + 5 * Pacer.SECOND;
        if (settled > 0 && settled != clock.agreedSpeed()) {
            battleSpeed(settled);
        }
        return true;
    }

    /** Every PC, inside the step: a battle's speed; the host's governor starts again from it. */
    void battleSpeed(double speed) {
        if (ai().mode() == AiMode.HOST) {
            pacer.wanted(speed, System.nanoTime());
        }
        Hooks.agreedSpeed(speed, speed, -1);
    }

    /** A speed change for every PC at its step: the agreed speed, the host player's, the PC that held it down or -1. */
    private void logSpeed(double speed, double wanted, int slowPc) {
        ai().captureOrder(AiEntry.SPEED, -1, AiEntry.ints((int) Math.round(speed * 1000),
                (int) Math.round(wanted * 1000), slowPc));
    }

    /** Every PC, as a speed change applies: the line the top bar shows while a slow PC holds the speed down. */
    void speedNotice(double speed, double wanted, int slowPc, long now) {
        if (slowPc >= 0 && speed < wanted) {
            speedNoticeUntil = 0;
            speedNotice = "SOSDET: speed " + speedText(speed) + ", PC " + slowPc + " can't keep up (host set "
                    + speedText(wanted) + ")";
        } else if (slowPc == Pacer.LINK && speed < wanted) {
            speedNoticeUntil = 0;
            speedNotice = "SOSDET: speed " + speedText(speed) + ", the connection between the PCs can't keep up (host set "
                    + speedText(wanted) + ")";
        } else if (slowPc == Pacer.LOCAL_BATTLE) {
            speedNoticeUntil = 0;
            speedNotice = "SOSDET: speed " + speedText(speed) + " while a player fights a battle against NPCs";
        } else if (speedNotice != null && speedNoticeUntil == 0) {
            speedNoticeUntil = now + 5 * Pacer.SECOND;
            speedNotice = "SOSDET: every PC keeps up again, speed " + speedText(speed);
        }
    }

    /** The speed line to show now, or null. */
    String speedNoticeNow(long now) {
        String n = speedNotice;
        long until = speedNoticeUntil;
        return n == null || until != 0 && now > until ? null : n;
    }

    /** The top bar's speed line, made at first use (it needs the game's fonts). */
    SpeedLine speedLine() {
        if (speedLine == null) {
            speedLine = new SpeedLine();
        }
        return speedLine;
    }

    private static String speedText(double speed) {
        double r = Math.round(speed * 10) / 10.0;
        return (r == Math.floor(r) ? String.valueOf((long) r) : String.valueOf(r)) + "x";
    }

    void ai(AiLog log) {
        ai = log;
    }

    PlanStash plans() {
        if (plans == null) {
            plans = new PlanStash();
        }
        return plans;
    }

    /** The developer debug panels and the test switch (plan 0024), made at first use. */
    private DebugPanels debugPanels;

    DebugPanels debugPanels() {
        if (debugPanels == null) {
            debugPanels = new DebugPanels();
        }
        return debugPanels;
    }

    private GameInputs inputs;

    /** Makes the city's inputs and applies them in the world part: the game, made at first use. */
    GameInputs inputs() {
        if (inputs == null) {
            inputs = new GameInputs(sentSupplies, eventMarks, globalEvents, () -> reportsFrom < 0 && currentHuman == cityHuman());
        }
        return inputs;
    }

    /** What applies a report's inputs in the world part: the game, made at first use; tests put in their own. */
    java.util.function.Consumer<CityReport> inputApplier;

    java.util.function.Consumer<CityReport> inputApplier() {
        if (inputApplier == null) {
            inputApplier = inputs();
        }
        return inputApplier;
    }

    java.util.function.Consumer<Txn> txnApplier() {
        if (txnApplier == null) {
            txnApplier = new GameTxns(inputs(), cityInputs, () -> reportsFrom >= 0);
        }
        return txnApplier;
    }

    StateSource source() {
        if (source == null) {
            source = new GameHash();
        }
        return source;
    }

    void resetStats() {
        times.reset();
        streams.resetCounts();
        pathJobs = 0;
        pathNanos = 0;
        reportsTaken = 0;
        reportNanos = 0;
        reportMaxBytes = 0;
        reportMisses = 0;
        inputsSent = 0;
        reportsReceived = 0;
        txns.resetStats();
        java.util.Arrays.fill(jobs.nanos, 0);
        pacer.resetCounts();
    }
}
