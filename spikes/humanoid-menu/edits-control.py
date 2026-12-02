# Spike negative control: AIManager and Induvidual shipped, Humanoid unpatched. Expected: the main menu crashes in
# ScriptLoad.processJarEntry with ExceptionInInitializerError (HumanoidResource.updateDelta reads TIME, still null).
# python tools/mkpatch.py 43-humanoid-menu-safe spikes/humanoid-menu/edits-control.py (on a clean patches/ dir)
AI = "settlement/entity/humanoid/ai/main/AIManager.java"
IN = "settlement/stats/Induvidual.java"
FILES = [AI, IN]
N = "\n"

EDITS = [
    (AI, "package settlement.entity.humanoid.ai.main;" + N, "package settlement.entity.humanoid.ai.main;" + N + "// SOSDET spike: shipped to prove it survives the menu" + N),
    (IN, "package settlement.stats;" + N, "package settlement.stats;" + N + "// SOSDET spike: shipped to prove it survives the menu" + N),
]
