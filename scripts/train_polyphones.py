#!/usr/bin/env python3
"""Learn context rules for characters with several readings, and write data/polyphones.tsv.

  python3 scripts/train_polyphones.py cedict.gz train.sent train.lb

The training data is the CPP set from https://github.com/kakaobrain/g2pM (Apache 2.0): sentences with one
character marked and its reading given. The app does not need this script; its output is committed.
Each rule says: next to this character or word, this reading, with this weight (log odds x 10).
"""
import collections
import math
import sys

import build_lexicon as lexicon


def features(text, start, spans, index):
    """Feature keys: the character, one letter for the kind of context, then the context itself."""
    c = text[start]
    end = start + 1
    before, after = text[max(0, start - 2):start], text[end:end + 2]
    if before:
        yield c + 'a' + before[-1]
    if after:
        yield c + 'b' + after[0]
    if len(before) == 2:
        yield c + 'c' + before
    if len(after) == 2:
        yield c + 'd' + after
    if before and after:
        yield c + 'e' + before[-1] + after[0]
    if index and spans[index - 1][1] - spans[index - 1][0] > 1:
        yield c + 'w' + text[slice(*spans[index - 1])]
    if index + 1 < len(spans) and spans[index + 1][1] - spans[index + 1][0] > 1:
        yield c + 'x' + text[slice(*spans[index + 1])]


def samples(words, cost, sentences, labels):
    for sentence, label in zip(open(sentences, encoding='utf-8'), open(labels, encoding='utf-8')):
        left, char, right = sentence.rstrip('\n').split('▁')
        text = left + char + right
        spans = lexicon.segment(text, words, cost)
        index = next(i for i, (a, b) in enumerate(spans) if a <= len(left) < b)
        yield text, len(left), spans, index, label.strip().replace('v', 'u:')


def predict(words, rules, text, at, spans, index):
    a, b = spans[index]
    word = text[a:b]
    if word not in words:
        return ''
    if b - a > 1:
        syllables = words[word][0][0].split()
        return syllables[at - a].lower() if len(syllables) == b - a else ''
    best, weight = 0, 0
    for key in features(text, a, spans, index):
        reading, w = rules.get(key, (0, 0))
        if w > weight:
            best, weight = reading, w
    return words[word][best][0].lower()


def score(words, cost, rules, sentences, labels):
    right = total = 0
    for text, at, spans, index, label in samples(words, cost, sentences, labels):
        total += 1
        right += predict(words, rules, text, at, spans, index) == label
    return right / total


def main():
    cedict, sentences, labels = sys.argv[1:4]
    words, frequency, simplified_of, _ = lexicon.load(cedict)
    cost = lexicon.costs(words, frequency, simplified_of)
    counts = collections.defaultdict(collections.Counter)
    prior = collections.defaultdict(collections.Counter)
    for text, at, spans, index, label in samples(words, cost, sentences, labels):
        if spans[index][1] - spans[index][0] > 1:
            continue
        readings = [r[0].lower() for r in words.get(text[at], [])]
        if len(readings) < 2 or label not in readings:
            continue
        prior[text[at]][label] += 1
        for key in features(text, at, spans, index):
            counts[key][label] += 1
    rules = {}
    for key, seen in counts.items():
        readings = [r[0].lower() for r in words[key[0]]]
        label, hits = seen.most_common(1)[0]
        misses = sum(seen.values()) - hits
        # A single sighting counts only for a word or for both neighbours together.
        if hits < (1 if key[1] in 'wxcde' else 2):
            continue
        weight = 10 * math.log((hits + 0.3) / (misses + 0.3) / 1.0)
        if key[1] in 'ab':
            weight *= 0.9
        if weight < 7:
            continue
        rules[key] = (readings.index(label), min(255, round(weight)))
    # Characters whose every sighting agrees with the default need no rules at all.
    keep = {}
    for key, (reading, weight) in rules.items():
        if reading or any(r for k, (r, _) in rules.items() if False) or len(prior[key[0]]) > 1:
            keep[key] = (reading, weight)
    print('rules', len(keep), 'accuracy', round(score(words, cost, keep, sentences, labels), 4), 'on the training set')
    for extra in range(4, len(sys.argv), 2):
        print(sys.argv[extra], 'without rules', round(score(words, cost, {}, *sys.argv[extra:extra + 2]), 4),
              'with rules', round(score(words, cost, keep, *sys.argv[extra:extra + 2]), 4))
    with open(lexicon.os.path.join(lexicon.ROOT, 'data', 'polyphones.tsv'), 'w', encoding='utf-8') as out:
        out.write('# Learned by scripts/train_polyphones.py from the CPP data set of kakaobrain/g2pM (Apache 2.0).\n')
        out.write('# character + kind of context + context\treading\tweight\n')
        for key in sorted(keep):
            reading, weight = keep[key]
            out.write('%s\t%s\t%d\n' % (key, words[key[0]][reading][0].lower(), weight))


if __name__ == '__main__':
    main()
