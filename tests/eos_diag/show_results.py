import json
import sys

path = sys.argv[1]
d = json.load(open(path, encoding="utf-8"))
rows = d["rows"]
print("byClass", json.dumps(d["summary"].get("byClass", {}), ensure_ascii=False))
print("byVariant", json.dumps(d["summary"].get("byVariant", {}), ensure_ascii=False))
print("byVoice", json.dumps(d["summary"].get("byVoice", {}), ensure_ascii=False))
mode = sys.argv[2] if len(sys.argv) > 2 else "all"
if mode in ("all", "text"):
    print("byText cuts:")
    for k, v in d["summary"]["byText"].items():
        if v["minor_cut"] + v["major_cut"] + v["empty"]:
            print(" ", k[:44], {x: v[x] for x in ("n", "ok", "minor_cut", "major_cut", "empty", "retried")})
if mode in ("all", "bad"):
    print("Multi-word non-ok samples:")
    for r in rows:
        if not r.get("singleWord") and r.get("tail") != "ok":
            print(f"  {r.get('tail'):9} {r.get('variant')} {r['voice']:8} s={r['seed']:<4} {r['audioSec']:5.2f}s att={r['attempts']} retried={r['retried']} early={r['earlyEosSuspected']} | {r['text']} | ASR: {r.get('hyp')}")
    print("Retried samples:")
    for r in rows:
        if r.get("retried") or r.get("earlyEosSuspected"):
            print(f"  {r.get('tail'):9} {r.get('variant')} {r['voice']:8} s={r['seed']:<4} {r['audioSec']:5.2f}s att={r['attempts']} retried={r['retried']} early={r['earlyEosSuspected']} | {r['text']} | ASR: {r.get('hyp')}")
if mode == "single":
    print("Single word non-ok:")
    for r in rows:
        if r.get("singleWord") and r.get("tail") != "ok":
            print(f"  {r.get('tail'):9} {r.get('variant')} {r['voice']:8} s={r['seed']:<4} {r['audioSec']:5.2f}s | {r['text']} | {r.get('hyp')}")
