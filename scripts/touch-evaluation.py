"""Generate a deterministic held-out motor replay, or summarize its native output.
Usage: python3 scripts/touch-evaluation.py > /tmp/taps.tsv
       python3 scripts/touch-evaluation.py results /tmp/decisions.tsv
All coordinates, contexts and calibration events are synthetic.
"""
import csv
from contextlib import ExitStack
import random
import sys
from collections import Counter, defaultdict

if sys.argv[1:2] == ["results"]:
    results = defaultdict(Counter)
    with ExitStack() as files:
        source = files.enter_context(open(sys.argv[2]))
        events = None
        if len(sys.argv) > 3:
            fixture = files.enter_context(open(sys.argv[3]))
            events = (row for row in csv.reader(fixture, delimiter="\t") if row[0] == "test")
        for group, intended, *decisions in csv.reader(source, delimiter="\t"):
            names = [group, "ALL"]
            if events is not None:
                event = next(events, None)
                if event is None or (event[2], event[5]) != (group, intended):
                    raise ValueError("Touch decisions do not match the supplied fixture")
                names.append("mode/" + event[1].split("_")[1])
            for name in names:
                results[name]["n"] += 1
                for stage, decision in zip(["baseline", "geometry", "context", "personal"], decisions):
                    results[name][stage] += decision == intended
        if events is not None and next(events, None) is not None:
            raise ValueError("Touch decisions end before the fixture")
    print("group\ttaps\tbaseline\tgeometry\tcontext\tpersonal")
    for group, counts in sorted(results.items()):
        print(group, *(counts[col] for col in ["n", "baseline", "geometry", "context", "personal"]), sep="\t")
    sys.exit()

# 19073 was used to compare maximum offset sizes. The default test seed was held back.
rng = random.Random(int(sys.argv[2]) if sys.argv[1:2] == ["--seed"] else 71413)
rows = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
bengali = ["অআইউএওকখগঘ", "চছজটডতদনপব", "মযরলশসহাি্", "ীুূেৈোৌংঁঃ"]
phrases = {
    "en": "the bike is by the river did you bring the keyboard "
          "my gym closes before sunset meet me in a few minutes we are almost there",
    "banglish": "kalke raate kothay chile bondhura bhalo acho aj ekhanei thako amar shathe cholo",
    "phonetic": "ami tomake bhalobashi shobai mile khelbo shokal bela chole esho",
    "bn": "আমি এখানে এসে তোমাকে কাছে পেলাম কাল কি আবার সবার সাথে দেখা হবে তুমি কবে আসবে",
}
# Deliberately literal spellings probe whether strong priors overrule clear input.
rare = {"en": "qziv vhok tyyx tbere", "banglish": "aizka hoise koira zzz",
        "phonetic": "khaisi aijka bhoy nai", "bn": "ক্ষ্ম জ্ঞ ঁর"}

for width, height in [(320, 192), (390, 220), (760, 168)]:
    for mode, phrase in phrases.items():
        lang = "banglish" if mode == "phonetic" else mode
        layout = f"{width}_{mode}"
        keys = {}
        lines = bengali if mode == "bn" else rows
        w, h = width / 10, height / (5 if mode == "bn" else 4)
        for row, letters in enumerate(lines):
            for i, letter in enumerate(letters):
                cx = ((10 - len(letters)) / 2 + i + .5) * w
                cy = (row + .5) * h
                keys[letter] = (cx, cy, w, h)
                print("key", layout, letter, cx, cy, w, h, sep="\t")
        # Each synthetic user's row/hand tendencies differ. Calibration and evaluation
        # are separate random draws. Letter labels in training never reach the model.
        biases = {k: ((.19 if x < width / 2 else -.15) + rng.uniform(-.07, .07),
                      rng.uniform(-.20, .20)) for k, (x, _, _, _) in keys.items()}

        def emit(kind, group, word, i, spread, biased):
            key = word[i]
            if key not in keys:
                return
            x, y, w, h = keys[key]
            dx, dy = biases[key] if biased else (0, 0)
            if group == "intentional":
                jx, jy = rng.uniform(-.29, .29), rng.uniform(-.29, .29)
            else:
                jx, jy = rng.gauss(0, spread), rng.gauss(0, spread)
            print(kind, layout, group, lang, word[:i] or "-", key,
                  f"{x + (dx+jx)*w:.4f}", f"{y + (dy+jy)*h:.4f}", sep="\t")

        for _ in range(38):
            for letter in keys:
                emit("train", "calibration", letter, 0, .13, True)
        for name, spread, bias, words in [
            ("centered", .15, False, phrase), ("boundary", .30, False, phrase),
            ("habitual", .22, True, phrase), ("intentional", 0, False, rare[mode])
        ]:
            for _ in range(12):
                for word in words.split():
                    for i in range(len(word)):
                        emit("test", name, word, i, spread, bias)


        # A second user has no systematic aim shift. Train an independent bank and
        # check for regressions when key-center adaptation offers little benefit.
        layout += "_neutral"
        for label, cell in keys.items():
            print("key", layout, label, *cell, sep="\t")
        for _ in range(38):
            for letter in keys:
                emit("train", "calibration", letter, 0, .13, False)
        for _ in range(12):
            for word in phrase.split():
                for i in range(len(word)):
                    emit("test", "neutral", word, i, .24, False)
