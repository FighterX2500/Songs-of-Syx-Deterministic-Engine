# Spike: can SOSDET ship a patched Humanoid (and AIManager, Induvidual) without crashing the main menu?
# Not for merging. From the spike worktree: python tools/mkpatch.py 43-humanoid-menu-safe spikes/humanoid-menu/edits.py
# The negative control (AIManager and Induvidual alone, Humanoid unpatched): edits-control.py.
HU = "settlement/entity/humanoid/Humanoid.java"
AI = "settlement/entity/humanoid/ai/main/AIManager.java"
IN = "settlement/stats/Induvidual.java"
FILES = [HU, AI, IN]
T = "\t"
N = "\n"
CFG = "init.constant.Config.sett()"

EDITS = [
    # TIME's own arithmetic (TIME.java: workHours = hoursPerDay*8/16), from Config, which the main menu has built;
    # the same int and double values, the same field names and types, so the game's readers link as before
    (HU, T + "public final static int WORK_TICKS = 16*TIME.workHours()/TIME.hoursPerDay();" + N,
         T + "public final static int WORK_TICKS = 16*(" + CFG + ".hoursPerDay*8/16)/" + CFG + ".hoursPerDay; // SOSDET spike: menu-safe" + N),
    (HU, T*2 + "public final static double updateDelta = (TIME.secondsPerHour()*TIME.hoursPerDay() / updatesPerDay);" + N,
         T*2 + "public final static double updateDelta = (" + CFG + ".secondsPerHour*" + CFG + ".hoursPerDay / updatesPerDay); // SOSDET spike" + N),
    # a line moved down, so the class's bytes differ and the build ships it
    (AI, "package settlement.entity.humanoid.ai.main;" + N, "package settlement.entity.humanoid.ai.main;" + N + "// SOSDET spike: shipped to prove it survives the menu" + N),
    (IN, "package settlement.stats;" + N, "package settlement.stats;" + N + "// SOSDET spike: shipped to prove it survives the menu" + N),
]
