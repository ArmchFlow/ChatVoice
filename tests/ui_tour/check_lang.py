import io, json, os, re, subprocess, sys, collections

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
LANG_DIR = os.path.join(ROOT, "minecraft-adapters", "fabric-26.3", "src", "main", "resources", "assets", "chatvoice", "lang")
SRC_DIR = os.path.join(ROOT, "minecraft-adapters", "fabric-26.3", "src", "client", "java")

def load(name):
    with io.open(os.path.join(LANG_DIR, name), encoding="utf-8") as f:
        return json.load(f)

en = load("en_us.json")
ru = load("ru_ru.json")
problems = []
print("keys: en=%d ru=%d" % (len(en), len(ru)))
only_en = sorted(set(en) - set(ru))
only_ru = sorted(set(ru) - set(en))
if only_en: problems.append("keys only in en: %s" % only_en)
if only_ru: problems.append("keys only in ru: %s" % only_ru)

# baseline from git HEAD of the last commit (pre-redesign)
try:
    old = json.loads(subprocess.check_output(
        ["git", "-C", ROOT, "show", "HEAD:minecraft-adapters/fabric-26.3/src/main/resources/assets/chatvoice/lang/en_us.json"]).decode("utf-8"))
    missing_old = sorted(set(old) - set(en))
    print("baseline keys: %d; missing from current: %d" % (len(old), len(missing_old)))
    if missing_old: problems.append("old keys removed: %s" % missing_old)
    changed = sorted(k for k in old if k in en and old[k] != en[k])
    print("old values changed: %d" % len(changed))
    for k in changed: print("  changed:", k)
except Exception as e:
    print("baseline check skipped:", e)

# empty values / placeholder parity
PH = re.compile(r"%(?:\d+\$)?[sd]")
for k in sorted(set(en) & set(ru)):
    if not str(en[k]).strip() or not str(ru[k]).strip():
        problems.append("empty value: %s" % k)
    a = collections.Counter(PH.findall(en[k]))
    b = collections.Counter(PH.findall(ru[k]))
    if a != b:
        problems.append("placeholder mismatch %s: en=%s ru=%s" % (k, dict(a), dict(b)))

# collect literals from source (system property names are not translation keys)
PROP_NAMES = {"chatvoice.asrExe", "chatvoice.asrLanguage", "chatvoice.asrModel", "chatvoice.defaultVoice",
              "chatvoice.device", "chatvoice.hostExe", "chatvoice.ipcDll", "chatvoice.language", "chatvoice.logDir",
              "chatvoice.notifications", "chatvoice.speakSelf", "chatvoice.speechEnabled", "chatvoice.talker",
              "chatvoice.testOnJoin", "chatvoice.tokenizer", "chatvoice.engineIdleTimeoutMs", "chatvoice.uiPreview", "chatvoice.uiTour",
              "chatvoice.uiTour.dir", "chatvoice.uiTour.tag", "chatvoice.uiTour.scroll", "chatvoice.volume",
              "chatvoice.storageHome", "chatvoice.dataDir", "chatvoice.modelsDir"}
LIT = re.compile(r'"(chatvoice\.[A-Za-z0-9_.]+)"')
used = set()
dynamic_prefixes = set()
for dirpath, _, files in os.walk(SRC_DIR):
    for fn in files:
        if not fn.endswith(".java"): continue
        p = os.path.join(dirpath, fn)
        s = io.open(p, encoding="utf-8").read()
        for m in LIT.finditer(s):
            key = m.group(1)
            if key in PROP_NAMES:
                continue
            if key.endswith("."):
                dynamic_prefixes.add(key)
            else:
                used.add(key)
missing_used = sorted(k for k in used if k not in en)
print("literals used: %d; missing in en: %d" % (len(used), len(missing_used)))
if missing_used: problems.append("used literals missing: %s" % missing_used)
print("dynamic prefixes:", sorted(dynamic_prefixes))
for pre in ("chatvoice.engine.state.", "chatvoice.lang."):
    if pre in dynamic_prefixes:
        vals = {"chatvoice.engine.state.": ["ready", "starting", "error", "stopped"],
                "chatvoice.lang.": ["russian", "english", "auto", "german", "french", "spanish", "italian",
                                    "portuguese", "japanese", "korean", "chinese"]}[pre]
        for v in vals:
            if pre + v not in en:
                problems.append("missing dynamic key: " + pre + v)
for item in ("qwen-talker", "qwen-tokenizer", "whisper-model", "whisper-binary"):
    k = "chatvoice.model.%s.name" % item
    if k not in en: problems.append("missing model name key: " + k)
for st in ("unknown", "verifying", "verified", "missing", "adopted", "downloading", "paused", "error", "installed"):
    k = "chatvoice.models.state." + st
    if k not in en: problems.append("missing state key: " + k)
for kind in ("model", "asr-model", "asr-package"):
    k = "chatvoice.models.kind." + kind
    if k not in en: problems.append("missing kind key: " + k)
for n in (1, 2, 3, 4):
    k = "chatvoice.wizard.step%d" % n
    if k not in en: problems.append("missing wizard step key: " + k)

# quality: suspicious extra-long ru strings (>150 chars) in new keys
for k in sorted(set(ru) - (set(old) if 'old' in dir() else set())):
    if len(ru[k]) > 150:
        print("long ru:", k, len(ru[k]))

if problems:
    print("PROBLEMS:")
    for p in problems: print(" -", p)
    sys.exit(1)
print("LANG CHECK OK")
