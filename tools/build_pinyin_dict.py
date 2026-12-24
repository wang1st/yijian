#!/usr/bin/env python3
"""Build the pre-compiled compact binary Chinese T9/Pinyin dictionary (`pinyin_dict.bin`).

Source data:
  - rime_8105.yaml : 《通用规范汉字表》8105 chars + 25B-corpus freq (iDvel/rime-ice)
  - rime_base.yaml : ~543k modern Chinese words with calibrated freq (iDvel/rime-ice)
  - rime_ext.yaml  : 3+ char modern phrases (iDvel/rime-ice)
  - pinyin.txt     : fallback per-character readings for rare CJK chars (mozillazg/pinyin-data)

Binary format (big-endian, magic 0x594A5439 "YJT9", version 1):
  - Section 1: Syllable table (~414 unique Mandarin syllables + total single-char freq)
  - Section 2: Main dictionary entries (~500k entries, pre-sorted by (t9Key ASC, freq DESC))
      stored as flat primitive arrays (LongArray t9Keys, IntArray freqs, UTF-8 wordBytes,
      ShortArray sylIds) for ~20 MB RAM footprint, ~80 ms cold load, and <1 ms binary search.
  - Section 3: Pre-built T9 Jianpin (initials) index (top 64 per unique initial key)
  - Section 4: Pre-built single-character T9 index (pre-sorted by (t9Key ASC, freq DESC))
  - Section 5: Pre-built offline next-word prediction index (prefix -> top 12 suffixes)
"""
import os
import re
import struct
import sys
from collections import defaultdict

RIME_8105 = '/tmp/rime_8105.yaml'
RIME_BASE = '/tmp/rime_base.yaml'
RIME_EXT = '/tmp/rime_ext.yaml'
PINYIN_FILE = '/tmp/pinyin.txt'

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_BIN = os.path.join(ROOT, 'app/src/main/assets/pinyin_dict.bin')
LEGACY_TXT = os.path.join(ROOT, 'app/src/main/assets/pinyin_dict.txt')

MAGIC = 0x594A5439  # "YJT9"
VERSION = 1

MAX_MULTI_WORDS = 480_000
MAX_T9_DIGITS = 18
SINGLE_CHAR_DIVISOR = 25
MULTI_FREQ_CAP = 2_000_000
MAX_INIT_PER_KEY = 64
MAX_NEXT_PER_KEY = 16

T9_MAP = {}
for digit, letters in [
    ('2', 'abc'), ('3', 'def'), ('4', 'ghi'), ('5', 'jkl'),
    ('6', 'mno'), ('7', 'pqrs'), ('8', 'tuv'), ('9', 'wxyz'),
]:
    for c in letters:
        T9_MAP[c] = digit

POW10 = [10 ** i for i in range(MAX_T9_DIGITS + 1)]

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


def digits_to_left_aligned_long(digits: str) -> int:
    """Encodes a 1..18 digit string ('2'..'9') left-aligned into an 18-digit base-10 int64.

    Because T9 digits never contain '0', numeric order equals lexicographic string order,
    and prefix range [digits, digits + 1) matches all extensions cleanly.
    """
    n = len(digits)
    assert 1 <= n <= MAX_T9_DIGITS
    return int(digits) * POW10[MAX_T9_DIGITS - n]


def pinyin_to_digits(syls) -> str:
    return ''.join(T9_MAP[c] for s in syls for c in s)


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
            yield word, tuple(syls), freq


def main():
    # 1. Single characters from rime-ice 8105
    single_entries = {}
    for word, syls, freq in parse_rime_yaml(RIME_8105):
        if len(word) != 1 or not is_cjk_word(word):
            continue
        adj = max(1, freq // SINGLE_CHAR_DIVISOR)
        if word == '这' and syls[0] == 'zhei':
            adj = max(1, adj // 20)
        key = (syls, word)
        if adj > single_entries.get(key, 0):
            single_entries[key] = adj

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
                    single_entries[((readings[0],), ch)] = 1
                    seen_single_chars.add(ch)

    # 3. Multi-character modern words from rime-ice base (2..6 chars, <= 18 T9 digits)
    multi_entries = {}
    for word, syls, freq in parse_rime_yaml(RIME_BASE):
        if not (2 <= len(word) <= 6) or not is_cjk_word(word):
            continue
        d = pinyin_to_digits(syls)
        if not (1 <= len(d) <= MAX_T9_DIGITS):
            continue
        adj = min(max(1, freq), MULTI_FREQ_CAP)
        key = (syls, word)
        if adj > multi_entries.get(key, 0):
            multi_entries[key] = adj

    # 4. Supplement with 3..5 char phrases from rime-ice ext up to cap
    if os.path.exists(RIME_EXT) and len(multi_entries) < MAX_MULTI_WORDS:
        for word, syls, freq in parse_rime_yaml(RIME_EXT):
            if not (3 <= len(word) <= 5) or not is_cjk_word(word):
                continue
            d = pinyin_to_digits(syls)
            if not (1 <= len(d) <= MAX_T9_DIGITS):
                continue
            key = (syls, word)
            if key not in multi_entries:
                multi_entries[key] = min(max(1, freq), 100)
                if len(multi_entries) >= MAX_MULTI_WORDS:
                    break

    # Keep highest-frequency multi-char entries up to MAX_MULTI_WORDS
    multi_items = sorted(multi_entries.items(), key=lambda kv: -kv[1])[:MAX_MULTI_WORDS]

    # Build syllable table + single-char frequency sums
    syl_freq_sum = defaultdict(int)
    all_syls = set()
    for (syls, _), fq in single_entries.items():
        syl_freq_sum[syls[0]] += fq
        all_syls.add(syls[0])
    for (syls, _), _ in multi_items:
        for s in syls:
            all_syls.add(s)

    sorted_syls = sorted(all_syls)
    syl_to_id = {s: idx for idx, s in enumerate(sorted_syls)}

    # Combine all entries and sort by (t9Key ASC, freq DESC)
    combined = []
    for (syls, word), fq in single_entries.items():
        d = pinyin_to_digits(syls)
        if 1 <= len(d) <= MAX_T9_DIGITS:
            combined.append((digits_to_left_aligned_long(d), -fq, word, syls, fq))
    for (syls, word), fq in multi_items:
        d = pinyin_to_digits(syls)
        combined.append((digits_to_left_aligned_long(d), -fq, word, syls, fq))

    combined.sort(key=lambda item: (item[0], item[1]))
    entry_count = len(combined)

    # Pack Section 2 arrays + build Section 3 (jianpin), Section 4 (singles), Section 5 (next-word)
    t9_keys = [0] * entry_count
    freqs = [0] * entry_count
    word_offsets = [0] * (entry_count + 1)
    word_chunks = []
    word_byte_pos = 0
    syl_offsets = [0] * (entry_count + 1)
    syl_ids = []

    init_buckets = defaultdict(list)  # initT9Key -> [(freq, entryIdx, word)]
    single_indices = []               # already sorted by (t9Key ASC, freq DESC)!
    next_word_raw = defaultdict(dict) # prefix -> {suffix: max_freq}

    for idx, (t9_key, _, word, syls, fq) in enumerate(combined):
        t9_keys[idx] = t9_key
        freqs[idx] = fq
        wb = word.encode('utf-8')
        word_chunks.append(wb)
        word_byte_pos += len(wb)
        word_offsets[idx + 1] = word_byte_pos

        for s in syls:
            syl_ids.append(syl_to_id[s])
        syl_offsets[idx + 1] = len(syl_ids)

        if len(word) == 1:
            single_indices.append(idx)
        else:
            init_digits = ''.join(T9_MAP[s[0]] for s in syls)
            if 2 <= len(init_digits) <= 6:
                init_key = digits_to_left_aligned_long(init_digits)
                init_buckets[init_key].append((fq, idx, word))
            if fq >= 1000 and 2 <= len(word) <= 4:
                p1, s1 = word[0], word[1:]
                if fq > next_word_raw[p1].get(s1, 0):
                    next_word_raw[p1][s1] = fq
                if len(word) >= 3:
                    p2, s2 = word[:2], word[2:]
                    if fq > next_word_raw[p2].get(s2, 0):
                        next_word_raw[p2][s2] = fq

    # Finalize Section 3: sorted initKeys + deduplicated top-K entry indices per key
    sorted_init_keys = sorted(init_buckets.keys())
    init_offsets = [0] * (len(sorted_init_keys) + 1)
    init_entry_indices = []
    for k_idx, ik in enumerate(sorted_init_keys):
        bucket = init_buckets[ik]
        bucket.sort(key=lambda x: -x[0])
        seen_w = set()
        added = 0
        for _, e_idx, w in bucket:
            if w in seen_w:
                continue
            seen_w.add(w)
            init_entry_indices.append(e_idx)
            added += 1
            if added >= MAX_INIT_PER_KEY:
                break
        init_offsets[k_idx + 1] = len(init_entry_indices)

    # Finalize Section 5: sorted prefix keys + top-12 suffixes
    sorted_next_keys = sorted(next_word_raw.keys())
    next_key_offsets = [0] * (len(sorted_next_keys) + 1)
    next_key_chunks = []
    nk_pos = 0
    next_val_group_offsets = [0] * (len(sorted_next_keys) + 1)
    next_val_str_offsets = [0]
    next_val_chunks = []
    nv_byte_pos = 0
    nv_count = 0

    for k_idx, pfx in enumerate(sorted_next_keys):
        kb = pfx.encode('utf-8')
        next_key_chunks.append(kb)
        nk_pos += len(kb)
        next_key_offsets[k_idx + 1] = nk_pos

        top_sufs = sorted(next_word_raw[pfx].items(), key=lambda kv: -kv[1])[:MAX_NEXT_PER_KEY]
        for suf, _ in top_sufs:
            sb = suf.encode('utf-8')
            next_val_chunks.append(sb)
            nv_byte_pos += len(sb)
            next_val_str_offsets.append(nv_byte_pos)
            nv_count += 1
        next_val_group_offsets[k_idx + 1] = nv_count

    word_bytes = b''.join(word_chunks)
    next_key_bytes = b''.join(next_key_chunks)
    next_val_bytes = b''.join(next_val_chunks)

    # Write binary file (big-endian)
    with open(OUT_BIN, 'wb') as out:
        out.write(struct.pack('>II', MAGIC, VERSION))

        # Section 1: Syllables
        out.write(struct.pack('>I', len(sorted_syls)))
        for s in sorted_syls:
            sb = s.encode('ascii')
            out.write(struct.pack('>B', len(sb)))
            out.write(sb)
            out.write(struct.pack('>Q', syl_freq_sum.get(s, 0)))

        # Section 2: Main entries
        out.write(struct.pack('>I', entry_count))
        out.write(struct.pack(f'>{entry_count}q', *t9_keys))
        out.write(struct.pack(f'>{entry_count}i', *freqs))
        out.write(struct.pack(f'>{entry_count + 1}i', *word_offsets))
        out.write(struct.pack('>I', len(word_bytes)))
        out.write(word_bytes)
        out.write(struct.pack(f'>{entry_count + 1}i', *syl_offsets))
        out.write(struct.pack('>I', len(syl_ids)))
        out.write(struct.pack(f'>{len(syl_ids)}h', *syl_ids))

        # Section 3: Jianpin T9 index
        out.write(struct.pack('>I', len(sorted_init_keys)))
        out.write(struct.pack(f'>{len(sorted_init_keys)}q', *sorted_init_keys))
        out.write(struct.pack(f'>{len(init_offsets)}i', *init_offsets))
        out.write(struct.pack('>I', len(init_entry_indices)))
        out.write(struct.pack(f'>{len(init_entry_indices)}i', *init_entry_indices))

        # Section 4: Single-char T9 index
        single_t9_keys = [t9_keys[i] for i in single_indices]
        out.write(struct.pack('>I', len(single_indices)))
        out.write(struct.pack(f'>{len(single_indices)}q', *single_t9_keys))
        out.write(struct.pack(f'>{len(single_indices)}i', *single_indices))

        # Section 5: Next-word prediction index
        out.write(struct.pack('>I', len(sorted_next_keys)))
        out.write(struct.pack(f'>{len(next_key_offsets)}i', *next_key_offsets))
        out.write(struct.pack('>I', len(next_key_bytes)))
        out.write(next_key_bytes)
        out.write(struct.pack(f'>{len(next_val_group_offsets)}i', *next_val_group_offsets))
        out.write(struct.pack('>I', nv_count))
        out.write(struct.pack(f'>{len(next_val_str_offsets)}i', *next_val_str_offsets))
        out.write(struct.pack('>I', len(next_val_bytes)))
        out.write(next_val_bytes)

    size_mb = os.path.getsize(OUT_BIN) / (1024 * 1024)
    print(
        f'wrote {OUT_BIN}: {size_mb:.2f} MB | entries={entry_count} '
        f'(singles={len(single_indices)}, multi={entry_count - len(single_indices)}) | '
        f'syls={len(sorted_syls)} | initKeys={len(sorted_init_keys)} | nextKeys={len(sorted_next_keys)}',
        file=sys.stderr,
    )


if __name__ == '__main__':
    main()
