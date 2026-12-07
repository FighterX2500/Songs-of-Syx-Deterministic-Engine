package sosdet.game.cmd;

import game.boosting.BOOSTABLE_O;
import game.boosting.BOOSTING;
import game.boosting.BSourceInfo;
import game.boosting.BValue;
import game.boosting.Boostable;
import game.boosting.Booster;
import game.boosting.BoosterValue;
import game.faction.FACTIONS;
import sosdet.Hooks;

/**
 * The boosters the debug entries add (plan 0024): {@code diplomacy + 10000}, {@code noble galore} and
 * {@code unlockrooms}. Vanilla's values are worth something for any Player, which in a session is every human. In a
 * session each is worth 1 for the human who clicked only ({@link DebugBoost}); the entries are world commands, so every
 * PC adds the same booster at one step, and the world part may read them live ({@link Debug#everyPc}). No save holds a
 * booster, and a load builds a new game on the PCs that load (a viewer, a battle), so the session keeps the list and
 * puts back what a load lost.
 */
final class DebugBoosts {

    /** One booster added: its boostable's key, as vanilla built it, for the human in {@code human}'s slot. */
    record Added(String boostable, BSourceInfo info, double from, double to, boolean mul, int human) {

        /** The same booster but for its info, which each click makes anew. */
        boolean sameAs(Added o) {
            return boostable.equals(o.boostable) && from == o.from && to == o.to && mul == o.mul && human == o.human;
        }
    }

    private DebugBoosts() {
    }

    /** {@code new BoosterValue(vanilla, info, from, to, mul).add(target)}, as a session's booster for the current human. */
    static void boost(BValue vanilla, BSourceInfo info, double from, double to, boolean mul, Boostable target) {
        DebugPanels d = Hooks.debugPanels();
        if (d == null) {
            new BoosterValue(vanilla, info, from, to, mul).add(target);
            return;
        }
        Added a = new Added(target.key, info, from, to, mul, FACTIONS.player().index());
        add(a, target);
        d.boostAdded(a);
    }

    private static void add(Added a, Boostable target) {
        new BoosterValue(new DebugBoost(a.human()), a.info(), a.from(), a.to(), a.mul()).add(target);
    }

    /** After a load: each booster of the session's list that the game no longer holds, added again, in list order. */
    static void afterLoad(DebugPanels d) {
        java.util.List<Added> all = d.boosts();
        for (int i = 0; i < all.size(); i++) {
            Added a = all.get(i);
            int want = 0;
            for (int j = 0; j <= i; j++) {
                if (all.get(j).sameAs(a)) {
                    want++;
                }
            }
            Boostable target = boostable(a.boostable());
            if (count(target, a) < want) {
                add(a, target);
            }
        }
    }

    private static Boostable boostable(String key) {
        for (Boostable b : BOOSTING.ALL()) {
            if (b.key.equals(key)) {
                return b;
            }
        }
        throw new IllegalStateException("SOSDET: no boostable " + key + " for a debug booster after a load");
    }

    /** How many of {@code a}'s boosters {@code target} holds. */
    private static int count(Boostable target, Added a) {
        int n = 0;
        int[] hits = {0};
        BOOSTABLE_O seen = v -> {
            if (v instanceof DebugBoost && ((DebugBoost) v).human == a.human()) {
                hits[0]++;
            }
            return 0;
        };
        for (Booster b : target.all()) {
            if (b.isMul != a.mul() || b.from() != a.from() || b.to() != a.to()) {
                continue;
            }
            hits[0] = 0;
            b.get(seen);
            n += hits[0];
        }
        return n;
    }
}
