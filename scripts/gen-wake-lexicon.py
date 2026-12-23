#!/usr/bin/env python3
"""Regenerate the wake-word lexicons that ship in voice-input's assets.

    scripts/gen-wake-lexicon.py --tokens tokens.txt --cmudict cmudict.txt --out voice-input/src/main/assets/wake

The shipped KWS model (sherpa-onnx-kws-zipformer-zh-en-3M-2025-12-20) is `phone+ppinyin` based: its
keywords file takes *tokens*, never characters. tokens.txt holds 263 entries and not one of them is a
Han character, so a keywords line of «嗨迪卡» is an unknown-token error, and sherpa answers that with
`exit()` — no Java exception, no tombstone, the process is just gone.

Upstream generates tokens with a console tool plus two dictionaries (`en.phone` and a pinyin table) that
the runtime library does not carry. This script bakes both into plain lookup tables instead: every entry
is checked against tokens.txt at generation time, so a lookup hit is *by construction* a valid token
sequence and the app never has to derive or trust a pinyin/ARPAbet spelling itself.

Sources (both permissively licensed, data only):
  * pypinyin 0.53.0  — Han character -> toned pinyin syllables (MIT)
  * cmusphinx/cmudict — English word -> ARPAbet with 0/1/2 stress (BSD-2)
The model's own `en.phone` is the same pronouncing dictionary with the same 45 phonemes; it was not
downloadable from the mirrors we can reach, so CMUdict stands in. Entries whose phonemes fall outside
tokens.txt are dropped, exactly as upstream's text2token would skip them.

Outputs:
  wake/pinyin-tokens.txt  <han>\t<token> <token>[|<alternate>]
  wake/en-tokens.txt      <word>\t<PH> <PH>[|<alternate>]
"""

import argparse
import os
import sys

# Hanyu pinyin initials, longest first so zh/ch/sh win over z/c/s.
INITIALS = [
    "zh", "ch", "sh",
    "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h",
    "j", "q", "x", "r", "z", "c", "s", "y", "w",
]

# Ranges we consider name-able Chinese text. Ext B and CJK Compatibility live outside and simply do not
# resolve to a token, which the app reports as "cannot pronounce" instead of guessing.
CJK_RANGES = [(0x4E00, 0x9FFF), (0x3400, 0x4DBF)]

MAX_HAN_READINGS = 3   # heteronyms kept per character; the app spends a further budget on lines
MAX_EN_WORDS = 2       # CMUdict variants per word
MAX_TOKENS = 12        # a wake phrase longer than ~6 syllables is both unwieldy and badly recognised
MAX_EN_PHONEMES = 6    # with this cap a two-syllable name still fits; compounds and sentences do not
MAX_EN_LETTERS = 12


def load_tokens(path):
    tokens = set()
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            parts = line.split()
            if parts:
                tokens.add(parts[0])
    if not tokens:
        sys.exit("tokens file %s is empty" % path)
    return tokens


def split_syllable(syllable):
    """`hāi` -> ['h', 'āi'], `ér` -> ['ér'], `lüè` -> ['l', 'üè'].

    Plain orthographic split: whatever standard pinyin spells, we slice the leading consonant off and
    keep the rest as the final. That is what the model's ppinyin table does — including the quirk that
    `jué` keeps a plain u while `lüè` keeps its umlaut, because the tokens file has both spellings.
    """
    for initial in INITIALS:
        if syllable.lower().startswith(initial):
            # `n`/`l` before `ǘ ǚ ǜ` and the syllabic nasals must not be eaten as an initial.
            if len(initial) == 1 and syllable[1:2] in "ḿńňǹ":
                continue
            return [initial, syllable[len(initial):]]
    return [syllable]


def valid(seq, tokens):
    return bool(seq) and all(part in tokens for part in seq) and len(seq) <= MAX_TOKENS


def han_entries(tokens):
    """(char, "token token|token token") for every Han character we can spell with this model."""
    try:
        from pypinyin.pinyin_dict import pinyin_dict
    except ImportError:
        sys.exit("pypinyin is required: pip install pypinyin==0.53.0 (see the docstring)")

    out = []
    skipped = 0
    for code, raw in sorted(pinyin_dict.items()):
        if not any(lo <= code <= hi for lo, hi in CJK_RANGES):
            continue
        char = chr(code)
        seen = []
        for syllable in raw.split(","):
            seq = split_syllable(syllable.strip())
            if valid(seq, tokens) and seq not in seen:
                seen.append(seq)
            if len(seen) >= MAX_HAN_READINGS:
                break
        if seen:
            out.append((char, "|".join(" ".join(seq) for seq in seen)))
        else:
            skipped += 1
    # Digits read as their Chinese names, so "小3" wakes on «小三».
    for digit, syllable in zip("0123456789", "零一二三四五六七八九"):
        readings = pinyin_dict.get(ord(syllable), "")
        for cand in readings.split(","):
            seq = split_syllable(cand.strip())
            if valid(seq, tokens):
                out.append((digit, " ".join(seq)))
                break
    return out, skipped


def english_entries(tokens):
    """(word, "PH PH|PH PH") for CMUdict words this model's 45 phonemes can spell."""
    by_word = {}
    with open(ARGS.cmudict, encoding="utf-8", errors="ignore") as handle:
        for line in handle:
            if line.startswith(";;;") or not line.strip():
                continue
            parts = line.split()
            word, phonemes = parts[0], parts[1:]
            base, _, variant = word.partition("(")
            if not base.isalpha() or len(base) > MAX_EN_LETTERS:
                continue
            seq = [p.upper() for p in phonemes]
            if len(seq) > MAX_EN_PHONEMES or not all(p in tokens for p in seq):
                continue
            # The tail of CMUdict is compounds and spelled-out sentences: no wake phrase needs them, and
            # dropping them is what keeps this table small enough to hold in memory on a head unit.
            by_word.setdefault(base.lower(), []).append(seq)
    out = []
    for word, seqs in sorted(by_word.items()):
        uniq = []
        for seq in seqs:
            if seq not in uniq:
                uniq.append(seq)
        out.append((word, "|".join(" ".join(seq) for seq in uniq[:MAX_EN_WORDS])))
    return out


def write(path, header, rows):
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(header.rstrip() + "\n")
        for key, value in rows:
            handle.write("%s\t%s\n" % (key, value))
    size = os.path.getsize(path)
    print("%-28s %6d entries  %7.1f KiB" % (os.path.basename(path), len(rows), size / 1024.0))


def main():
    global ARGS
    parser = argparse.ArgumentParser()
    parser.add_argument("--tokens", required=True, help="tokens.txt from the KWS archive")
    parser.add_argument("--cmudict", required=True, help="cmudict file from cmusphinx/cmudict")
    parser.add_argument("--out", required=True, help="destination assets/wake directory")
    ARGS = parser.parse_args()

    tokens = load_tokens(ARGS.tokens)
    han, dropped = han_entries(tokens)
    english = english_entries(tokens)
    os.makedirs(ARGS.out, exist_ok=True)

    note = (
        "# Generated by scripts/gen-wake-lexicon.py — do not edit by hand.\n"
        "# Every value is already a token sequence from the KWS model's tokens.txt; a key that is\n"
        "# absent here cannot be pronounced by the spotter, and the app must fall back, never guess.\n"
    )
    write(os.path.join(ARGS.out, "pinyin-tokens.txt"), note, han)
    write(os.path.join(ARGS.out, "en-tokens.txt"), note, english)
    print("han characters dropped for lack of tokens: %d" % dropped)


if __name__ == "__main__":
    main()
