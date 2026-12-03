import json, os

src = r"C:\Users\Joyshop\tmp_doubao\PhonePositioning\bench-out\benchmark.json"
dst = r"C:\Users\Joyshop\tmp_doubao\PhonePositioning\app\src\main\assets\benchmark.json"

with open(src, "r", encoding="utf-8") as f:
    root = json.load(f)


def decim(pts, target=260):
    n = len(pts)
    if n <= target:
        return pts
    step = n / float(target)
    out = []
    for i in range(target):
        out.append(pts[int(i * step)])
    if out[-1] != pts[-1]:
        out.append(pts[-1])
    return out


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
            "truth": decim(s["truth"]), "est": decim(s["est"]), "opt": decim(s["opt"]),
        }

# 紧凑序列化，控制体积
txt = json.dumps(out, ensure_ascii=False, separators=(",", ":"))
with open(dst, "w", encoding="utf-8") as f:
    f.write(txt)
print("written", dst, round(os.path.getsize(dst) / 1024, 1), "KB")
