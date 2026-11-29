"""Build a small offline next-key table from KothaKey's bundled, licensed language data."""
from collections import Counter, defaultdict
from pathlib import Path
import math
import re

ROOT = Path(__file__).resolve().parents[1]
shared = ROOT / "shared"
counts = defaultdict(Counter)


def observe(language, word, weight):
    for i in range(1, len(word)):
        if i <= 2:
            counts[language, "^" + word[:i]][word[i]] += weight ** 1.5
        for n in range(1, min(2, i) + 1):
            counts[language, word[i - n:i]][word[i]] += weight


for line in (shared / "wordfreq.tsv").read_text().splitlines():
    language, word, count = line.split("\t")
    if re.fullmatch(r"[a-z]+|[\u0980-\u09ff]+", word):
        observe(language, word, math.sqrt(int(count)))

for line in (shared / "predict.tsv").read_text().splitlines():
    language, sentence = line.split("\t", 1)
    for word in re.findall(r"[a-z]+|[\u0980-\u09ff]+", sentence.lower()):
        observe(language, word, 3)

rows = []
for (language, prefix), freqs in sorted(counts.items()):
    total = sum(freqs.values())
    if total < 9:
        continue
    entries = []
    for letter, count in sorted(freqs.items(), key=lambda item: (-item[1], item[0]))[:5]:
        # A handful of observations should have little effect on a boundary.
        confidence = round(100 * count / (total + 18))
        if confidence >= 8:
            entries.append(f"{letter}={confidence}")
    if entries:
        rows.append(f"{language}\t{prefix}\t{','.join(entries)}\n")

(shared / "touch-language.tsv").write_text("".join(rows))
