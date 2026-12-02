"""Pasture restock probe run on one rig copy (test tooling).

    python pasture_run.py vanilla|session <save file> <wall minutes> <speed> <tag> [probe every s]

vanilla: no engine session, the game's own stepping (SOSDET loaded, but it simulates as vanilla without a session).
session: an engine session on one copy, as the co-op city runs (host, AI on the host).
Every 20 s of wall time the rig's `pastures` probe notes each pasture's herd and fetch state. Results go to
build/rig/runs/<tag>/ next to this file's rig folder: events.jsonl and pastures.txt (the probe notes only).
Lives in rig/ (copy it to the checkout root to run it beside rig/; build/ assembled) and SOS_GAME_DIR set.
"""
import json
import os
import pathlib
import shutil
import sys
import time
import zlib

HERE = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / "rig"))
import rig  # noqa: E402


def main():
    mode, save, minutes, speed, tag = sys.argv[1], pathlib.Path(sys.argv[2]), float(sys.argv[3]), sys.argv[4], sys.argv[5]
    game = pathlib.Path(os.environ["SOS_GAME_DIR"])
    run_dir = rig.RUNS / tag
    shutil.rmtree(run_dir, ignore_errors=True)
    run_dir.mkdir(parents=True)
    rig.stop_copies()
    c = rig.Copy(1, game)
    c.prepare({"sosdet-city.save": save})
    c.start("sosdet-city")
    c.wait("loaded", 0, 900)
    time.sleep(5)
    if mode == "vanilla":
        c.send("load sosdet-city", "loaded", 900)
        time.sleep(5)
        c.send("vanilla city 100000 %s %s" % (speed, tag), "running")
    else:
        start_id = "%x" % zlib.crc32(save.read_bytes())
        c.send("begin", "begin")
        c.send("ai host %s" % start_id, "ai")
        c.send("pc 0", "pc")
        c.send("loadseed 555", "loadseed")
        c.send("load sosdet-city", "loaded", 900)
        c.send("ailog host %s" % (c.rig / "ai-host.log"), "ailog")
        c.send("answerprompts", "answerprompts")
        c.send("seed 777", "seeded")
        c.send("speed %s" % speed, "speed")
        c.send("run city 0 %s %s" % (speed, tag), "running")
    every = float(sys.argv[6]) if len(sys.argv) > 6 else 20
    end = time.time() + minutes * 60
    while time.time() < end:
        c.command("cmd pastures")
        time.sleep(every)
        if not c.alive():
            rig.log("the copy is gone")
            break
    c.command("cmd pastures")
    time.sleep(10)
    rig.stop_copies()
    shutil.copy2(c.events, run_dir / "events.jsonl")
    with open(run_dir / "pastures.txt", "w", encoding="utf-8") as out:
        for line in c.events.read_text(encoding="utf-8").splitlines():
            e = json.loads(line)
            if e["event"] in ("note", "cmdskipped", "error", "refused") or e["event"] == "running":
                out.write(line + "\n")
    logs = c.data / "logs"
    if logs.is_dir():
        shutil.copytree(logs, run_dir / "logs")
    rig.log("done: %s" % run_dir)


if __name__ == "__main__":
    main()
