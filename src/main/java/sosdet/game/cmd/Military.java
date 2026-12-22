package sosdet.game.cmd;

import java.util.List;

import game.GAME;
import game.battle.div.Div;
import game.faction.FACTIONS;
import init.constant.Config;
import init.race.Race;
import init.type.HTYPES;
import settlement.entity.EntityIterator;
import settlement.entity.humanoid.Humanoid;
import settlement.main.SETT;
import settlement.room.main.RoomInstance;
import settlement.room.military.artillery.ArtilleryInstance;
import settlement.stats.Induvidual;
import settlement.stats.STATS;
import settlement.stats.colls.StatsBattle.StatTraining;
import settlement.stats.equip.EquipBattle;
import sosdet.ai.CmdWriter;
import world.army.AD;

/** The city's army: divisions' size, training and equipment targets, recruitment (ids 4000-4999). */
public final class Military {

    static final int MEN = 4000;
    static final int RACE = 4001;
    static final int TRAINING = 4002;
    static final int EQUIPMENT = 4003;
    static final int BANNER = 4004;
    static final int ORDER = 4005;
    static final int SEND_UNTRAINED = 4006;
    static final int ARTILLERY_CLEAR = 4007;
    static final int ARTILLERY_TARGET_DIV = 4008;
    static final int RECRUIT_FOR_TEST = 4009;

    static final List<Command> ALL = List.of(
            new Command(MEN, "divisionMen", r -> {
                Div d = GAME.ARMIES().division((short) r.i());
                if (sosdet.Hooks.stationedDiv(d)) {
                    return false; // a stationed ally's soldiers: the host edits its own divisions only (SOS-234)
                }
                d.info.menSet(r.i());
                return true;
            }),
            new Command(RACE, "divisionRace", r -> {
                Div d = Args.div(r);
                Race race = Args.race(r);
                if (race == null || sosdet.Hooks.stationedDiv(d)) {
                    return false;
                }
                d.info.raceSet(race);
                return true;
            }),
            new Command(TRAINING, "divisionTraining", r -> {
                Div d = Args.div(r);
                StatTraining t = STATS.BATTLE().TRAINING_ALL.get(r.i());
                double value = r.d();
                if (sosdet.Hooks.stationedDiv(d)) {
                    return false; // a stationed ally's soldiers: the host edits its own divisions only (SOS-234)
                }
                d.info.trainingSet(t, value);
                return true;
            }),
            new Command(EQUIPMENT, "divisionEquipment", r -> {
                EquipBattle e = STATS.EQUIP().BATTLE_ALL().get(r.i());
                Div d = Args.div(r);
                int target = r.i();
                if (sosdet.Hooks.stationedDiv(d)) {
                    return false; // a stationed ally's soldiers: the host edits its own divisions only (SOS-234)
                }
                e.targetSet(d, target);
                return true;
            }),
            new Command(BANNER, "divisionBanner", r -> {
                Div d = Args.div(r);
                int banner = r.i();
                if (sosdet.Hooks.stationedDiv(d)) {
                    return false; // a stationed ally's soldiers: the host edits its own divisions only (SOS-234)
                }
                d.info.bannerISet(banner);
                return true;
            }),
            new Command(ORDER, "divisionOrder", r -> {
                Div replaced = Args.div(r);
                Div replacer = Args.div(r);
                if (replaced == replacer || replaced.army() != replacer.army() || sosdet.Hooks.stationedDiv(replaced)
                        || sosdet.Hooks.stationedDiv(replacer)) {
                    return false;
                }
                replaced.army().setDivAtOrderedIndex(replaced, replacer);
                return true;
            }),
            new Command(SEND_UNTRAINED, "sendOutUntrained", r -> {
                SETT.BATTLE().info.sendOutWithoutTraining(r.b());
                return true;
            }),
            new Command(ARTILLERY_CLEAR, "artilleryClear", r -> {
                RoomInstance room = Args.room(r);
                if (!(room instanceof ArtilleryInstance) || !artilleryIts((ArtilleryInstance) room)) {
                    return false;
                }
                ((ArtilleryInstance) room).clearTarget();
                return true;
            }),
            new Command(ARTILLERY_TARGET_DIV, "artilleryTargetDiv", r -> {
                RoomInstance room = Args.room(r);
                Div target = Args.div(r);
                boolean userSet = r.b();
                if (!(room instanceof ArtilleryInstance) || !artilleryIts((ArtilleryInstance) room)) {
                    return false;
                }
                ((ArtilleryInstance) room).targetDivSet(target, userSet);
                return true;
            }),
            new Command(RECRUIT_FOR_TEST, "divisionRecruitForTest", r -> applyRecruit(r.i())));

    private Military() {
    }

    /** Whether the PC whose command applies commands this artillery, as its other orders ask ({@code GameAi.artillery}). */
    private static boolean artilleryIts(ArtilleryInstance a) {
        return sosdet.Hooks.artilleryCommandHere(a.army().index());
    }

    /** Hook in {@code DivInfo.menSet}: a division's target size, set from the army screen or the division editor. */
    public static boolean menSet(Div div, int men) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(new CmdWriter(MEN).i(div.index()).i(men));
        return true;
    }

    /** Hook in {@code DivInfo.raceSet}: the army screen's "create" button and the division editor's race. */
    public static boolean raceSet(Div div, Race race) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(Args.race(Args.div(new CmdWriter(RACE), div), race));
        return true;
    }

    /** Hook in {@code DivInfo.trainingSet}: the army screen's "create" button and the division editor's training. */
    public static boolean trainingSet(Div div, StatTraining t, double value) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(Args.div(new CmdWriter(TRAINING), div).i(t.tIndex).d(value));
        return true;
    }

    /**
     * Hook in {@code EquipBattle.targetSet}: a division's equipment target, from the army screen's "create" button and,
     * through {@code DivInfo.equipSet}, the division editor.
     */
    public static boolean equipmentSet(EquipBattle e, Div div, int target) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(Args.div(new CmdWriter(EQUIPMENT).i(e.indexMilitary()), div).i(target));
        return true;
    }

    /** Hook in {@code DivInfo.bannerISet}: the division editor's banner. */
    public static boolean bannerSet(Div div, int banner) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(Args.div(new CmdWriter(BANNER), div).i(banner));
        return true;
    }

    /** Hook in {@code Army.setDivAtOrderedIndex}: a division card dragged to another place, in the city or a battle. */
    public static boolean orderSet(Div replaced, Div replacer) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(Args.div(Args.div(new CmdWriter(ORDER), replaced), replacer));
        return true;
    }

    /**
     * Test tooling, never a player's (SOS-162): {@code men} of this city's citizens join an empty division at once, with
     * full training and the most equipment as its target, at the command's step in this city only. The division's army
     * gets its gear from its supplies ({@code armyFillForTest}) once the men have joined it.
     */
    public static void recruitForTest(int men) {
        if (!Commands.capturing()) {
            throw new IllegalStateException("SOSDET: a recruitment outside a session's play");
        }
        Commands.capture(new CmdWriter(RECRUIT_FOR_TEST).i(men));
    }

    /** The first citizens of the player's race, in entity order, so every PC running this city drafts the same people. */
    private static boolean applyRecruit(int wanted) {
        int n = Math.min(wanted, Config.battle().MEN_PER_DIVISION);
        Div div = null;
        for (Div d : GAME.ARMIES().player().divisions()) {
            if (d.info.men() == 0 && d.menNrOf() == 0 && AD.cityDivs().attachedArmy(d) == null && AD.cityDivs().get(d).men() == 0) {
                div = d;
                break;
            }
        }
        if (div == null || n <= 0) {
            return false;
        }
        Race race = FACTIONS.player().race();
        div.info.raceSet(race);
        div.info.menSet(n);
        for (StatTraining t : STATS.BATTLE().TRAINING_ALL) {
            div.info.trainingSet(t, 1.0);
        }
        for (EquipBattle e : STATS.EQUIP().BATTLE_ALL()) {
            e.targetSet(div, e.max());
        }
        Div into = div;
        int[] left = {n};
        new EntityIterator.Humans() {
            @Override
            protected boolean processAndShouldBreakH(Humanoid h, int ie) {
                Induvidual i = h.indu();
                if (h.isRemoved() || !i.added() || i.hType() != HTYPES.SUBJECT() || h.race() != race
                        || STATS.BATTLE().DIV.get(h) != null || STATS.BATTLE().RECRUIT.get(h) != null) {
                    return false;
                }
                STATS.BATTLE().basicTraining.setD(i, 1.0);
                for (StatTraining t : STATS.BATTLE().TRAINING_ALL) {
                    t.stat.indu().setD(i, 1.0);
                }
                h.setDivision(into);
                return --left[0] == 0;
            }
        }.iterate();
        return left[0] < n;
    }

    /** Hook in {@code ArtilleryInstance.clearTarget}: the battle screen's stop, for the selected or all artillery. */
    public static boolean artilleryClear(ArtilleryInstance a) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(Args.room(new CmdWriter(ARTILLERY_CLEAR), a));
        return true;
    }

    /** Hook in {@code ArtilleryInstance.targetDivSet}: the battle screen aims the selected artillery at a division. */
    public static boolean artilleryTargetDiv(ArtilleryInstance a, Div target, boolean userSet) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(Args.div(Args.room(new CmdWriter(ARTILLERY_TARGET_DIV), a), target).b(userSet));
        return true;
    }

    /** Hook in {@code ArmyTrainingInfo.sendOutWithoutTraining}: the army screen's "send out untrained" toggle. */
    public static boolean sendOutUntrained(boolean value) {
        if (!Commands.capturing()) {
            return false;
        }
        Commands.capture(new CmdWriter(SEND_UNTRAINED).b(value));
        return true;
    }
}
