package sosdet;

/**
 * The rules of a battle with allies (mod spec §8, ADR 0009), as plain arithmetic: who gets a side's division slots, what
 * a retreating army loses, and how winners share captives and spoils. Each PC works them out alike, inside the step.
 */
final class BattleRules {

    private BattleRules() {
    }

    /**
     * A side's slots: {@code wanted[i]} divisions for each human, and the side's NPC armies as the last entry. The humans
     * take one slot each in turn, so they split evenly and what one doesn't use goes to the others; NPCs get what's left.
     */
    static int[] slots(int[] wanted, int slots) {
        int humans = wanted.length - 1;
        int[] got = new int[wanted.length];
        int left = slots;
        boolean more = true;
        while (left > 0 && more) {
            more = false;
            for (int h = 0; h < humans && left > 0; h++) {
                if (got[h] < wanted[h]) {
                    got[h]++;
                    left--;
                    more = true;
                }
            }
        }
        got[humans] = Math.min(wanted[humans], left);
        return got;
    }

    /**
     * The losses per man of an army that leaves while an ally stays behind: its share by men of what vanilla's retreat
     * costs the side (the penalty on the enemy's men), halved.
     */
    static double leavingLoss(int enemyMen, int armyMen, int sideMen, double penalty) {
        if (armyMen <= 0 || sideMen <= 0) {
            return 0;
        }
        double sideLoss = Math.ceil(enemyMen * penalty);
        return Math.min(sideLoss * armyMen / sideMen / 2 / armyMen, 1);
    }

    /** The men a division of {@code men} loses as its army leaves: a division in melee loses 75% more, as in vanilla. */
    static int divisionLoss(int men, double lossPerMan, boolean fighting) {
        int lost = (int) (men * lossPerMan);
        if (fighting) {
            lost += (int) (men * 0.75);
        }
        return Math.max(0, Math.min(lost, men));
    }

    /**
     * Cuts each division {@code owner} commands to the {@code kept} soldiers its list holds; every other commander's lists
     * stay whole, those of one who left the field before too.
     */
    static <T> void trim(T[][] left, int[] owners, int owner, int[] kept) {
        for (int i = 0; i < left.length; i++) {
            if (owners[i] == owner && left[i] != null && kept[i] < left[i].length) {
                left[i] = java.util.Arrays.copyOf(left[i], kept[i]);
            }
        }
    }

    /**
     * The owners of an invasion's divisions in the order they deploy. The game takes the first division left each time and
     * puts the last in its place ({@code DivDeployer}), so divisions A1, A2, B1 come as A1, B1, A2.
     */
    static int[] deployOrder(int[] owners) {
        int[] left = owners.clone();
        int[] order = new int[owners.length];
        for (int i = 0, last = left.length - 1; last >= 0; i++, last--) {
            order[i] = left[0];
            left[0] = left[last];
        }
        return order;
    }

    /** Each winner's part of {@code total}, by men brought; what doesn't divide evenly goes to the one with the most. */
    static int[] share(int total, int[] men) {
        int[] part = new int[men.length];
        long sum = 0;
        int most = 0;
        for (int i = 0; i < men.length; i++) {
            sum += men[i];
            if (men[i] > men[most]) {
                most = i;
            }
        }
        if (sum == 0) {
            part[most] = total;
            return part;
        }
        int given = 0;
        for (int i = 0; i < men.length; i++) {
            part[i] = (int) (total * (long) men[i] / sum);
            given += part[i];
        }
        part[most] += total - given;
        return part;
    }

    /**
     * The part of an army's {@code current} supply its dead lose, {@code lost} of its {@code men}: what vanilla's
     * auto-resolve counts and takes ({@code ResolverUnit.count}), 1.1 times the share dead. The survivors keep the rest;
     * an army with no men left keeps none (owner, 2026-11-18; SOS-225).
     */
    static int deadGear(int current, int lost, int men) {
        if (current <= 0) {
            return 0;
        }
        if (men <= 0) {
            return current;
        }
        double d = Math.max(0, Math.min(1.1 * ((double) lost / men), 1));
        return (int) (current * d);
    }

    /** Vanilla places a side's line within this many tiles of its middle (BattleStateGenArmy). */
    static final int HALF_LINE = 220;

    /**
     * A deployment group's half-width, cut so that the side's groups and the gaps between them stay within vanilla's
     * line (SOS-160: with three groups or more the outer ones had no room left, and their divisions were never placed).
     * A group past its width grows in depth instead.
     */
    static int groupHalf(int half, int groups, int gap) {
        return Math.min(half, (2 * HALF_LINE - gap * (groups - 1)) / groups / 2);
    }
}
