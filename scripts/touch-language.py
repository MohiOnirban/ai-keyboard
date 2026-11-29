"""Build a small offline next-key table from KothaKey's bundled language data."""
from collections import Counter, defaultdict
from pathlib import Path
import json
import math
import re

shared = Path(__file__).resolve().parents[1] / "shared"
max_word_prefix = 6
long_prefix_budget = 384  # Per language, in addition to the one- and two-scalar tables.
counts = defaultdict(Counter)


def observe(language, word, weight):
    for i in range(1, len(word)):
        if i <= max_word_prefix:
            counts[language, "^" + word[:i]][word[i]] += weight ** 1.5
        for n in range(1, min(2, i) + 1):
            counts[language, word[i - n:i]][word[i]] += weight


def strengths(freqs):
    total = sum(freqs.values())
    if total < 9:
        return {}
    result = {}
    for letter, count in sorted(freqs.items(), key=lambda item: (-item[1], item[0]))[:5]:
        confidence = round(100 * count / (total + 18))
        if confidence >= 8:
            result[letter] = confidence
    return result


for line in (shared / "wordfreq.tsv").read_text().splitlines():
    language, word, count = line.split("\t")
    if re.fullmatch(r"[a-z]+|[\u0980-\u09ff]+", word):
        observe(language, word, math.sqrt(int(count)))

for line in (shared / "predict.tsv").read_text().splitlines():
    language, sentence = line.split("\t", 1)
    for word in re.findall(r"[a-z]+|[\u0980-\u09ff]+", sentence.lower()):
        observe(language, word, 3)

# Roman spellings in the offline phonetic dictionary inform word-initial continuations.
for word in json.loads((shared / "phonetic.json").read_text())["words"]:
    if re.fullmatch(r"[a-z]+", word):
        for i in range(3, min(max_word_prefix + 1, len(word))):
            counts["banglish", "^" + word[:i]][word[i]] += 3 ** 1.5

table = {}
long_prefixes = defaultdict(list)
for (language, prefix), freqs in counts.items():
    weights = strengths(freqs)
    if not weights:
        continue
    if prefix.startswith("^") and len(prefix) > 3:
        long_prefixes[language].append((prefix, weights, sum(freqs.values())))
    else:
        table[language, prefix] = weights

for language, candidates in long_prefixes.items():
    ranked = []
    for prefix, weights, support in candidates:
        fallback = table.get((language, prefix[-2:]), table.get((language, prefix[-1]), {}))
        # Spend the extra rows where more observations change the suffix prediction most.
        difference = sum(abs(weights.get(k, 0) - fallback.get(k, 0)) for k in weights.keys() | fallback.keys())
        if difference:
            ranked.append((support * difference, prefix, weights))
    for _, prefix, weights in sorted(ranked, reverse=True)[:long_prefix_budget]:
        table[language, prefix] = weights

with (shared / "touch-language.tsv").open("w", encoding="utf-8") as dest:
    for (language, prefix), weights in sorted(table.items()):
        entries = ",".join(f"{key}={value}" for key, value in weights.items())
        dest.write(f"{language}\t{prefix}\t{entries}\n")
