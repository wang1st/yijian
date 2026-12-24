#!/usr/bin/env python3
"""Build the expanded modern Chinese pinyin dictionary shipped in the IME.

Source data:
  - rime_8105.yaml : 《通用规范汉字表》8105 chars + 25B-corpus freq (iDvel/rime-ice, GPL-3.0)
  - rime_base.yaml : ~543k modern Chinese words with calibrated freq (iDvel/rime-ice, GPL-3.0)
  - pinyin.txt     : fallback per-character readings for rare CJK chars (mozillazg/pinyin-data, MIT)

Output format (app/src/main/assets/pinyin_dict.txt), one entry per line:
    <syllable_pinyin>,<initials>,<word>,<freq>
  e.g.  ni'hao,nh,你好,332885

Single-line apostrophe format avoids duplicating compact lines, doubling vocabulary capacity
within the same asset footprint while PinyinEngine indexes both compact and apostrophe forms
in a single pass.
"""
import os
import re
import sys

RIME_8105 = '/tmp/rime_8105.yaml'
RIME_BASE = '/tmp/rime_base.yaml'
RIME_EXT = '/tmp/rime_ext.yaml'
PINYIN_FILE = '/tmp/pinyin.txt'
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                   'app/src/main/assets/pinyin_dict.txt')

MAX_MULTI_WORDS = 560_000
SINGLE_CHAR_DIVISOR = 25
MULTI_FREQ_CAP = 2_000_000

TONE_TABLE = str.maketrans(
    'āáǎàēéěèīíǐìōóǒòūúǔùǖǘǚǜüńňǹḿ',
    'aaaaeeeeiiiioooouuuuvvvvvnnnm',
)
SYL_RE = re.compile(r'^[a-z]+$')


def clean_syllable(s: str) -> str:
    s = s.translate(TONE_TABLE)
    s = re.sub(r'\d$', '', s).replace('u:', 'v').lower()
    return s


def is_cjk_word(word: str) -> bool:
    return all('\u4e00' <= c <= '\u9fff' for c in word)


def parse_rime_yaml(path: str):
    in_body = False
    with open(path, encoding='utf-8') as f:
        for line in f:
            s = line.strip()
            if s == '...':
                in_body = True
                continue
            if not in_body or not s or s.startswith('#'):
                continue
            parts = s.split('\t')
            if len(parts) < 2:
                continue
            word = parts[0].strip()
            raw_py = parts[1].strip()
            freq = int(parts[2]) if len(parts) >= 3 and parts[2].isdigit() else 1
            syls = [clean_syllable(x) for x in raw_py.split()]
            if not syls or len(syls) != len(word):
                continue
            if not all(SYL_RE.match(x) for x in syls):
                continue
            yield word, "'".join(syls), ''.join(x[0] for x in syls), freq


# 1. Single characters from rime-ice 8105 (normalized to align with multi-char weights)
single_entries = {}
for word, py, ini, freq in parse_rime_yaml(RIME_8105):
    if len(word) != 1 or not is_cjk_word(word):
        continue
    # Demote dialect reading "zhei" for 这 slightly below standard "zhe"
    adj = max(1, freq // SINGLE_CHAR_DIVISOR)
    if word == '这' and py == 'zhei':
        adj = max(1, adj // 20)
    key = (py, word)
    single_entries[key] = max(single_entries.get(key, 0), adj)

seen_single_chars = {w for (_, w) in single_entries}

# 2. Fallback rare CJK single characters from mozillazg/pinyin-data
if os.path.exists(PINYIN_FILE):
    num_re = re.compile(r'^U\+([0-9A-Fa-f]+):\s*([^#]+)')
    with open(PINYIN_FILE, encoding='utf-8') as f:
        for line in f:
            if line.startswith('#'):
                continue
            m = num_re.match(line)
            if not m:
                continue
            ch = chr(int(m.group(1), 16))
            if not is_cjk_word(ch) or ch in seen_single_chars:
                continue
            readings = [clean_syllable(r.strip()) for r in m.group(2).split(',') if r.strip()]
            readings = [r for r in readings if SYL_RE.match(r)]
            if readings:
                single_entries[(readings[0], ch)] = 1
                seen_single_chars.add(ch)

# 3. Multi-character modern words from rime-ice base (2..8 chars)
multi_entries = {}
for word, py, ini, freq in parse_rime_yaml(RIME_BASE):
    if not (2 <= len(word) <= 8) or not is_cjk_word(word):
        continue
    adj = min(max(1, freq), MULTI_FREQ_CAP)
    key = (py, word)
    if adj > multi_entries.get(key, 0):
        multi_entries[key] = adj

# 4. Supplement with 3..6 char phrases from rime-ice ext (up to cap)
if os.path.exists(RIME_EXT) and len(multi_entries) < MAX_MULTI_WORDS:
    for word, py, ini, freq in parse_rime_yaml(RIME_EXT):
        if not (3 <= len(word) <= 6) or not is_cjk_word(word):
            continue
        key = (py, word)
        if key not in multi_entries:
            multi_entries[key] = min(max(1, freq), 100)
            if len(multi_entries) >= MAX_MULTI_WORDS:
                break

single_list = [(py, py[0], word, fq) for (py, word), fq in single_entries.items()]
single_list.sort(key=lambda e: -e[3])

multi_list = [
    (py, ''.join(s[0] for s in py.split("'")), word, fq)
    for (py, word), fq in multi_entries.items()
]
multi_list.sort(key=lambda e: -e[3])
multi_list = multi_list[:MAX_MULTI_WORDS]

all_entries = single_list + multi_list

with open(OUT, 'w', encoding='utf-8') as f:
    for py, ini, word, fq in all_entries:
        f.write(f'{py},{ini},{word},{fq}\n')

size_mb = os.path.getsize(OUT) / (1024 * 1024)
print(
    f'wrote {len(all_entries)} entries ({len(single_list)} singles, {len(multi_list)} multi) '
    f'-> {OUT} ({size_mb:.2f} MB)',
    file=sys.stderr,
)
