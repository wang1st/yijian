#!/usr/bin/env python3
"""Move the translation module into layered packages.

One-shot migration: move files, rewrite package declarations, then rewrite
every import and fully-qualified reference in the whole Kotlin source tree.

Written as a script rather than by hand because 26 moves plus their imports
is more edits than a human can keep consistent.
"""
import os, re, pathlib, shutil, sys

ROOT = pathlib.Path('app/src/main/kotlin')
BASE = ROOT / 'dev/patrickgold/florisboard'
SRC = BASE / 'ime/translation'
NEW = BASE / 'yijian'

# file -> (new package path under BASE, short name)
PLAN = {
    # core/translate
    'TranslationManager.kt': ('yijian/core/translate', 'TranslationManager.kt'),
    'TranslationRange.kt':   ('yijian/core/translate', 'TranslationRange.kt'),
    'TranslationPanel.kt':   ('yijian/core/translate', 'TranslationPanel.kt'),
    # core/speak
    'SpeechClient.kt':       ('yijian/core/speak', 'SpeechClient.kt'),
    'VoiceRecorder.kt':      ('yijian/core/speak', 'VoiceRecorder.kt'),
    'AudioPlayer.kt':        ('yijian/core/speak', 'AudioPlayer.kt'),
    # core/pinyin
    'pinyin/PinyinEngine.kt': ('yijian/core/pinyin', 'PinyinEngine.kt'),
    'pinyin/PinyinInput.kt':  ('yijian/core/pinyin', 'PinyinInput.kt'),
    # core/io
    'AtomicFileWrite.kt':    ('yijian/core/io', 'AtomicFileWrite.kt'),
    'ConfigTransfer.kt':     ('yijian/core/io', 'ConfigTransfer.kt'),
    # learner/mistakes
    'mistake/MistakeStore.kt':   ('yijian/learner/mistakes', 'MistakeStore.kt'),
    'mistake/MistakePoint.kt':   ('yijian/learner/mistakes', 'MistakePoint.kt'),
    'mistake/MistakeGrouper.kt': ('yijian/learner/mistakes', 'MistakeGrouper.kt'),
    'mistake/MistakeSession.kt': ('yijian/learner/mistakes', 'MistakeSession.kt'),
    'review/MistakeTracker.kt':  ('yijian/learner/mistakes', 'MistakeTracker.kt'),
    'mistake/ReviewStats.kt':    ('yijian/learner/mistakes', 'ReviewStats.kt'),
    # learner/expressions
    'mistake/ExpressionStore.kt': ('yijian/learner/expressions', 'ExpressionStore.kt'),
    # learner/practice
    'review/PersonalPractice.kt': ('yijian/learner/practice', 'PersonalPractice.kt'),
    'review/RecentPatterns.kt':   ('yijian/learner/practice', 'RecentPatterns.kt'),
    'review/ReviewAi.kt':         ('yijian/learner/practice', 'ReviewAi.kt'),
    'review/ReviewStore.kt':      ('yijian/learner/practice', 'ReviewStore.kt'),
    'review/WordDiff.kt':         ('yijian/learner/practice', 'WordDiff.kt'),
    # learner/report
    'EnglishTeacher.kt':          ('yijian/learner/report', 'EnglishTeacher.kt'),
    'PdfReportWriter.kt':         ('yijian/learner/report', 'PdfReportWriter.kt'),
    'Mailer.kt':                  ('yijian/learner/report', 'Mailer.kt'),
    'PracticeExporter.kt':        ('yijian/learner/report', 'PracticeExporter.kt'),
}

OLD_PKG = 'dev.patrickgold.florisboard.ime.translation'

def old_pkg_of(rel):
    d = os.path.dirname(rel)
    return OLD_PKG + ('.' + d.replace('/', '.') if d else '')

def move():
    moves = []  # (old_fqcn, new_fqcn)
    for rel, (dest, name) in PLAN.items():
        src = SRC / rel
        if not src.exists():
            print('MISSING', src); sys.exit(1)
        target_dir = BASE / dest
        target_dir.mkdir(parents=True, exist_ok=True)
        target = target_dir / name
        text = src.read_text()
        oldp = old_pkg_of(rel)
        newp = 'dev.patrickgold.florisboard.' + dest.replace('/', '.')
        text = re.sub(r'^package .*$', f'package {newp}', text, count=1, flags=re.M)
        target.write_text(text)
        src.unlink()
        cls = name[:-3]
        moves.append((f'{oldp}.{cls}', f'{newp}.{cls}'))
        print(f'moved {rel} -> {dest}/{name}')
    # remove now-empty dirs
    for d in [SRC/'pinyin', SRC/'mistake', SRC/'review', SRC]:
        if d.exists() and not any(d.iterdir()):
            d.rmdir(); print('rmdir', d)
    return moves

def rewrite(moves):
    pairs = [(o, n) for o, n in moves]
    pairs.sort(key=lambda x: -len(x[0]))  # longest first so prefixes don't clobber
    changed = 0
    for f in ROOT.rglob('*.kt'):
        s = f.read_text(); orig = s
        for o, n in pairs:
            if o in s:
                s = s.replace(o, n)
        if s != orig:
            f.write_text(s); changed += 1
    print('files rewritten:', changed)

if __name__ == '__main__':
    m = move()
    rewrite(m)
    print('done,', len(m), 'symbols relocated')
