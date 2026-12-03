#!/usr/bin/env python3
"""Decimate the benchmark JSON into the app asset without changing statistics.

Usage:
    python tools/shrink_bench.py                       # default paths, run from repo root
    python tools/shrink_bench.py --src bench-out/benchmark.json --dst app/src/main/assets/benchmark.json

Only the per-sample polylines are downsampled (to 260 points); medians,
percentiles and trial lists are copied verbatim, so the charts in the app show
exactly the numbers the benchmark produced.
"""
import argparse
import json
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def decim(pts, target=260):
    n = len(pts)
    if n <= target:
        return pts
    step = n / float(target)
    out = [pts[int(i * step)] for i in range(target)]
    if out[-1] != pts[-1]:
        out.append(pts[-1])
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--src", default=os.path.join(ROOT, "bench-out", "benchmark.json"))
    ap.add_argument("--dst", default=os.path.join(ROOT, "app", "src", "main", "assets", "benchmark.json"))
    ap.add_argument("--points", type=int, default=260, help="points kept per polyline")
    args = ap.parse_args()

    with open(args.src, "r", encoding="utf-8") as f:
        root = json.load(f)

    out = {"imuSpec": root["imuSpec"], "trials": root["trials"], "scenarios": [], "samples": {}}
    for sc in root["scenarios"]:
        cfgs = []
        for c in sc["configs"]:
            cfgs.append({
                "code": c["code"], "label": c["label"],
                "median": c["median"], "mean": c["mean"], "p95": c["p95"], "max": c["max"],
                "rms": c["rms"], "ate": c["ate"], "optMedian": c["optMedian"], "yaw": c["yaw"],
                "trials": c["trials"],
            })
        out["scenarios"].append({"scenario": sc["scenario"], "configs": cfgs})

        key = sc["scenario"]
        out["samples"][key] = {}
        for code, s in root["samples"][key].items():
            out["samples"][key][code] = {
                "loop": s["loop"], "ate": s["ate"], "yaw": s["yaw"],
                "truth": decim(s["truth"], args.points),
                "est": decim(s["est"], args.points),
                "opt": decim(s["opt"], args.points),
            }

    os.makedirs(os.path.dirname(args.dst), exist_ok=True)
    # Compact separators keep the asset small (1.4 MB -> ~120 KB).
    txt = json.dumps(out, ensure_ascii=False, separators=(",", ":"))
    with open(args.dst, "w", encoding="utf-8") as f:
        f.write(txt)
    print("written", args.dst, round(os.path.getsize(args.dst) / 1024, 1), "KB")


if __name__ == "__main__":
    main()
