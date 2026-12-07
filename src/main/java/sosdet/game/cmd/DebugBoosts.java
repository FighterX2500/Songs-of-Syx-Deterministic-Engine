package sosdet.game.cmd;

import game.boosting.BOOSTABLE_O;
import game.boosting.BOOSTING;
import game.boosting.BSourceInfo;
import game.boosting.BValue;
import game.boosting.Boostable;
import game.boosting.Booster;
import game.boosting.BoosterValue;
import game.faction.FACTIONS;
import init.sprite.UI.UI;
import snake2d.util.sprite.SPRITE;
import sosdet.Hooks;
import sosdet.game.GameHumans;

/**
 * The boosters the debug entries add (plan 0024): {@code diplomacy + 10000}, {@code noble galore} and
 * {@code unlockrooms}. Vanilla's values are worth something for any Player, which in a session is every human. In a
 * session each is worth 1 for the human who clicked only ({@link DebugBoost}); the entries are world commands, so every
 * PC adds the same booster at one step, and the world part may read them live ({@link Debug#everyPc}). No game section
 * holds a booster, so the game's {@link DebugBook} lists them, saved with the world ({@code GameDebug}), and a load puts
 * back what the game doesn't hold: after a resume, a hot-join, a resync or a view every PC holds them alike.
 */
final class DebugBoosts {

    private DebugBoosts() {
    }

    /** This game's debug book. */
    static DebugBook book() {
        return GameHumans.get().debug().book();
    }

    /** {@code new BoosterValue(vanilla, info, from, to, mul).add(target)}, as a session's booster for the current human. */
    static void boost(BValue vanilla, BSourceInfo info, double from, double to, boolean mul, Boostable target) {
        if (Hooks.debugPanels() == null) {
            new BoosterValue(vanilla, info, from, to, mul).add(target);
            return;
        }
        DebugBook.Boost b = new DebugBook.Boost(target.key, FACTIONS.player().index(), from, to, mul,
                info.name.toString(), icon(info.icon));
        add(b, target);
        book().add(b);
    }

    /** After the book loaded: each of its boosters the game doesn't hold yet, added, in the book's order. */
    static void apply(DebugBook book) {
        for (int i = 0; i < book.boosts().size(); i++) {
            DebugBook.Boost b = book.boosts().get(i);
            Boostable target = boostable(b.boostable());
            if (count(target, b) < book.sameUpTo(i)) {
                add(b, target);
            }
        }
    }

    private static void add(DebugBook.Boost b, Boostable target) {
        new BoosterValue(new DebugBoost(b.human()), new BSourceInfo(b.source(), sprite(b.icon())), b.from(), b.to(),
                b.mul()).add(target);
    }

    private static int icon(SPRITE s) {
        return s == UI.icons().s.cancel ? DebugBook.ICON_CANCEL : s == UI.icons().s.expand ? DebugBook.ICON_EXPAND
                : DebugBook.ICON_ADMIN;
    }

    private static SPRITE sprite(int icon) {
        return icon == DebugBook.ICON_CANCEL ? UI.icons().s.cancel : icon == DebugBook.ICON_EXPAND ? UI.icons().s.expand
                : UI.icons().s.admin;
    }

    private static Boostable boostable(String key) {
        for (Boostable b : BOOSTING.ALL()) {
            if (b.key.equals(key)) {
                return b;
            }
        }
        throw new IllegalStateException("SOSDET: no boostable " + key + " for a debug booster after a load");
    }

    /** How many of {@code b}'s boosters {@code target} holds. */
    private static int count(Boostable target, DebugBook.Boost b) {
        int n = 0;
        int[] hits = {0};
        BOOSTABLE_O seen = v -> {
            if (v instanceof DebugBoost && ((DebugBoost) v).human == b.human()) {
                hits[0]++;
            }
            return 0;
        };
        for (Booster x : target.all()) {
            if (x.isMul != b.mul() || x.from() != b.from() || x.to() != b.to()) {
                continue;
            }
            hits[0] = 0;
            x.get(seen);
            n += hits[0];
        }
        return n;
    }
}
