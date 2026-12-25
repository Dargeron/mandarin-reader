#!/usr/bin/env python3
"""Compile CC-CEDICT and the tables in data/ into app/src/main/assets/lexicon.bin.

Standard library only. The app maps the result straight into memory, so nothing is parsed at start-up.

  python3 scripts/build_lexicon.py [cedict.gz] [out.bin]
  python3 scripts/build_lexicon.py --list 400      # review the glosses of the 400 commonest words

File layout, little endian:
  int32  magic 'MRL2', slot count (power of two), word count, longest key, rule slot count
  int32  slots[]      low 22 bits: record offset / 4 + 1, or 0 for empty; high 10 bits: top of the key's hash.
                      Open addressing with linear probing, so most misses never touch a record.
  int32  ruleSlots[]  the same for rules
  bytes  records, 4-byte aligned:
    word: uint16 key length, uint16 cost, uint8 reading count, uint8 flags, chars UTF-16LE,
          then per reading: uint8 length + pinyin (ASCII, "ni3 hao3"), uint8 length + gloss (UTF-8)
          or, with FLAG_ALIAS, an int32 offset of the record that holds the readings
    rule: uint16 key length, uint8 reading index, uint8 weight, chars UTF-16LE
"""
import collections
import gzip
import math
import os
import re
import struct
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')
HAN = re.compile(r'[\u3400-\u9fff\uf900-\ufaff\U00020000-\U0003ffff]')
ENTRY = re.compile(r'^([^ ]+) ([^ ]+) \[([^\]]+)] /(.*)/$')
MAX_KEY = 12
MAX_GLOSS = 40
FLAG_ALIAS, FLAG_CLASSIFIER, FLAG_NAME, FLAG_SURNAME = 1, 2, 4, 8

# Senses that only point at another entry, or describe use instead of meaning.
SKIP = re.compile(r'^(CL:|variant of|old variant|surname |see |see also|also written|also pr\.|used in |'
                  r'unofficial variant|erroneous variant|japanese variant|euphemistic variant|Taiwan pr\.|'
                  r'abbr\. (for|of)|abbr\. to|same as|equivalent (of|to)|\((pronoun )?particle|'
                  r'(Kangxi|radical)|\(neologism)', re.I)
# Labels that mark a sense a learner is unlikely to meet first.
RARE = re.compile(r'\((literary|old|archaic|classical|dialect|formal|slang|Internet slang|vulgar|Tw|Taiwan|'
                  r'loanword|onom\.|Buddhism|math\.|chemistry|physics|law|botany|zoology|medicine|TCM|computing|'
                  r'linguistics|grammar|music|astronomy|geometry|mahjong|chess|finance|military|bound form)[^)]*\)', re.I)


def read_tsv(name):
    path = os.path.join(ROOT, 'data', name)
    opener = gzip.open if name.endswith('.gz') else open
    with opener(path, 'rt', encoding='utf-8') as lines:
        for line in lines:
            line = line.rstrip('\n')
            if line and not line.startswith('#'):
                yield line.split('\t')


def tidy(sense):
    """'to look at; to see (sth)' becomes 'look at'."""
    sense = re.sub(r'\[[^\]]*]', '', sense)
    sense = re.sub(r'[\u3400-\u9fff]+\|', '', sense)
    first = None
    depth, start = 0, 0
    for i, ch in enumerate(sense + ';'):
        if ch == '(':
            depth += 1
        elif ch == ')':
            depth = max(0, depth - 1)
        elif ch == ';' and depth == 0:
            part = clean(sense[start:i])
            start = i + 1
            if part and (first is None or len(first) > MAX_GLOSS):
                first = part
    return first or ''


def clean(part):
    part = re.sub(r'\s*\([^()]*\)\s*', ' ', part)
    part = re.sub(r'\s*\([^()]*\)\s*', ' ', part).strip(' ,;:.')
    part = re.sub(r'^to (?=\w)', '', part)
    part = re.sub(r'\b(sth|sb)\b', lambda m: {'sth': 'something', 'sb': 'someone'}[m[1]], part)
    return re.sub(r'\s+', ' ', part)


def gloss_score(raw, gloss, order):
    score = order * 1.0
    if RARE.search(raw):
        score += 4 if '(bound form)' in raw else 7
    if len(gloss) > 18:
        score += (len(gloss) - 18) / 6
    if HAN.search(gloss):
        score += 12
    if re.search(r'\b(indicating|indicate|particle|suffix|prefix|classifier|radical)\b', raw):
        score += 6
    return score


def best_gloss(entries):
    candidates = []
    order = 0
    # Several entries can share a reading (后 is both 'after' and 'empress'); the fuller one comes first.
    for definitions in sorted(entries, key=lambda d: -len(d.split('/'))):
        for raw in definitions.split('/'):
            raw = raw.strip()
            if not raw or SKIP.match(raw):
                continue
            gloss = tidy(raw)
            if gloss:
                candidates.append((gloss_score(raw, gloss, order), order, gloss))
                order += 1
    if not candidates:
        return ''
    gloss = min(candidates)[2]
    if len(gloss) > MAX_GLOSS:
        cut = gloss[:MAX_GLOSS]
        gloss = (cut[:cut.rfind(' ')] if ' ' in cut else cut).rstrip(' ,;:-') + '…'
    return gloss


def informative(definitions):
    return any(raw.strip() and not SKIP.match(raw.strip()) for raw in definitions.split('/'))


def load(cedict):
    """word -> [[pinyin, gloss, raw definitions], ...], preferred reading first."""
    groups = collections.defaultdict(lambda: collections.OrderedDict())
    simplified_of = {}
    surnames = set()
    with gzip.open(cedict, 'rt', encoding='utf-8') as lines:
        for line in lines:
            match = ENTRY.match(line.rstrip('\r\n'))
            if not match:
                continue
            traditional, simplified, pinyin, definitions = match.groups()
            pinyin = re.sub(r'\bxx5\b', '', pinyin).replace('u : ', 'u:').strip()
            if 'surname ' in definitions and len(simplified) <= 2:
                surnames.update((simplified, traditional))
            simplified_of.setdefault(traditional, simplified)
            for key in {traditional, simplified}:
                if len(key) <= MAX_KEY and HAN.search(key):
                    groups[key].setdefault(pinyin, []).append(definitions)

    frequency = {row[0]: int(row[1]) for row in read_tsv('frequency.tsv.gz')}
    common = {}
    for row in read_tsv('readings.tsv'):
        common[row[0]] = row[1]
    overrides = collections.defaultdict(collections.OrderedDict)
    drop = set()
    for row in read_tsv('glosses.tsv'):
        if row[1] == 'x':
            drop.add(row[0])
        else:
            overrides[row[0]][row[1]] = row[2] if len(row) > 2 else ''

    words = {}
    for key, readings in groups.items():
        simplified = simplified_of.get(key, key)
        if key in drop or simplified in drop:
            continue
        ranked = []
        manual = overrides.get(key) or overrides.get(simplified) or {}
        for order, (pinyin, definitions) in enumerate(readings.items()):
            useful = [d for d in definitions if informative(d)]
            score = order * 0.1
            if not useful:
                score += 20
            if pinyin[:1].isupper():
                score += 9
            score -= min(6, sum(len(d.split('/')) for d in useful)) * 0.3
            if all(RARE.match(d) for d in useful):
                score += 3
            gloss = best_gloss(useful) or best_gloss([re.sub(r'(?:abbr\. (?:for|of|to)|surname) ', '', d)
                                                      for d in definitions])
            if common.get(key) == pinyin or common.get(simplified) == pinyin:
                score -= 50
            if pinyin[:1].isupper():
                # 'Beijing municipality, capital of the...' is a definition, not a gloss.
                gloss = re.sub(r' (sub-provincial|prefecture level|special|municipality).*', '', gloss.split(',')[0])
            ranked.append([score, pinyin, gloss])
        for rank, (pinyin, gloss) in enumerate(manual.items()):
            if pinyin == '-':
                continue
            found = next((r for r in ranked if r[1] == pinyin), None)
            if found is None:
                found = [0, pinyin, gloss]
                ranked.append(found)
            found[0], found[2] = -100 + rank, gloss
        ranked.sort(key=lambda r: r[0])
        if '-' in manual:
            ranked[0][2] = manual['-']
        # 'Li3' the surname and 'li3' the plum differ only in case: keep the first of each reading.
        unique = collections.OrderedDict()
        for _, pinyin, gloss in ranked:
            unique.setdefault(pinyin.lower(), (pinyin, gloss))
        if not unique:
            continue
        limit = 6 if len(key) == 1 else 1
        words[key] = list(unique.values())[:limit]
    return words, frequency, simplified_of, surnames


def costs(words, frequency, simplified_of):
    """Unigram cost, -log p scaled by 100. Words jieba has not seen are rare but still beat single characters."""
    total = sum(frequency.values())
    result = {}
    for word in words:
        # Traditional forms are as common as their simplified ones; jieba has seen few of them.
        count = max(frequency.get(word, 0), frequency.get(simplified_of.get(word, word), 0))
        if len(word) == 1:
            count = max(count, 2)
        result[word] = min(65535, round(100 * (math.log(total) - math.log(count + 1.5))))
    return result


def segment(text, words, cost):
    """The same best path that Segmenter.java finds; used to train and to review."""
    n = len(text)
    best = [0] + [1 << 60] * n
    back = [0] * (n + 1)
    for i in range(n):
        for j in range(i + 1, min(n, i + MAX_KEY) + 1):
            piece = text[i:j]
            c = cost.get(piece)
            if c is None:
                if j > i + 1:
                    continue
                c = 2200
            if best[i] + c < best[j]:
                best[j], back[j] = best[i] + c, i
    out, end = [], n
    while end:
        out.append((back[end], end))
        end = back[end]
    return out[::-1]


def hash_key(text):
    h = 0x811C9DC5
    data = text.encode('utf-16-le')
    for i in range(0, len(data), 2):
        h = ((h ^ (data[i] | data[i + 1] << 8)) * 0x01000193) & 0xFFFFFFFF
    return h ^ (h >> 15)


def table(keys, minimum):
    size = minimum
    while size < len(keys) * 1.25:
        size *= 2
    slots = [0] * size
    for key, offset in keys:
        h = hash_key(key)
        at = h & (size - 1)
        while slots[at]:
            at = (at + 1) & (size - 1)
        assert offset % 4 == 0 and offset // 4 + 1 < 1 << 22
        slots[at] = (h >> 22) << 22 | (offset // 4 + 1)
    return slots


def compile_bin(words, cost, surnames, out):
    body = bytearray()
    word_keys, rule_keys = [], []
    classifiers = {row[0] for row in read_tsv('function-words.tsv') if row[1] == 'classifier'}

    def align():
        while len(body) % 4:
            body.append(0)

    seen = {}
    for word in sorted(words):
        readings = words[word]
        align()
        flags = FLAG_CLASSIFIER if word in classifiers else 0
        flags |= FLAG_NAME if readings[0][0][:1].isupper() else 0
        flags |= FLAG_SURNAME if word in surnames else 0
        word_keys.append((word, len(body)))
        raw = word.encode('utf-16-le')
        same = tuple(readings)
        if same in seen:
            body += struct.pack('<HHBB', len(raw) // 2, cost[word], 0, flags | FLAG_ALIAS) + raw
            body += struct.pack('<i', seen[same])
            continue
        seen[same] = len(body)
        body += struct.pack('<HHBB', len(raw) // 2, cost[word], len(readings), flags) + raw
        for pinyin, gloss in readings:
            p = pinyin.encode('ascii', 'replace')[:255]
            g = gloss.encode('utf-8')
            assert len(g) < 256
            body.append(len(p))
            body += p
            body.append(len(g))
            body += g
    rules = 0
    for key, reading, weight in read_tsv('polyphones.tsv'):
        char = key[0]
        index = next((i for i, r in enumerate(words.get(char, [])) if r[0].lower() == reading), None)
        if index is None:
            continue
        align()
        rule_keys.append((key, len(body)))
        raw = key.encode('utf-16-le')
        body += struct.pack('<HBB', len(raw) // 2, index, int(weight)) + raw
        rules += 1
    align()
    slots, rule_slots = table(word_keys, 1024), table(rule_keys, 1024)
    with open(out, 'wb') as file:
        file.write(struct.pack('<5i', 0x324C524D, len(slots), len(words), MAX_KEY, len(rule_slots)))
        file.write(struct.pack('<%dI' % len(slots), *slots))
        file.write(struct.pack('<%dI' % len(rule_slots), *rule_slots))
        file.write(body)
    print('%s: %d words, %d context rules, %.1f MB' % (os.path.relpath(out), len(words), rules,
                                                    os.path.getsize(out) / 1e6))


def main():
    args = sys.argv[1:]
    listing = 0
    if args[:1] == ['--list']:
        listing, args = int(args[1]), args[2:]
    assets = os.path.join(ROOT, 'app', 'src', 'main', 'assets')
    cedict = args[0] if args else os.path.join(ROOT, 'data', 'cedict.gz')
    words, frequency, simplified_of, surnames = load(cedict)
    if listing:
        common = sorted((w for w in words if w in frequency), key=lambda w: -frequency[w])
        for word in common[:listing]:
            print(word, ' | '.join('%s %s' % r for r in words[word][:3]))
        return
    compile_bin(words, costs(words, frequency, simplified_of), surnames,
                args[1] if len(args) > 1 else os.path.join(assets, 'lexicon.bin'))


if __name__ == '__main__':
    main()
