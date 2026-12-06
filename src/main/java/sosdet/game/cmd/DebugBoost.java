package sosdet.game.cmd;

import game.boosting.BValue;
import game.faction.npc.FactionNPC;
import game.faction.player.Player;

/**
 * The value of a booster a debug panel entry adds for one human (plan 0024, {@code diplomacy + 10000}): 1 for the
 * human in its slot, 0 for every other faction. Vanilla's value was 1 for any Player, and a session holds a Player per
 * human. The entry is a world command, so every PC adds the same booster at the same step; its value reads no city,
 * so the world part may read it live although the city report has no slot for a booster made after its layout
 * ({@link Debug#everyPc}).
 */
final class DebugBoost implements BValue.BValuePlayerOnly {

    final int human;

    DebugBoost(int human) {
        this.human = human;
    }

    @Override
    public double vGet(Player f) {
        return f.index() == human ? 1 : 0;
    }

    @Override
    public double vGet(FactionNPC f) {
        return 0;
    }
}
