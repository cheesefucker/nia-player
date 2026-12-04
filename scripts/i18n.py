#!/usr/bin/env python3
"""Checks i18n/strings.tsv against the interface strings used by the clients.

The Russian text is the key. Clients call t/tf/tn (Rust, TypeScript) or tr/trf/trn (Kotlin);
messages the server sends are matched on the clients by tm/trm and come from the server sources.

  scripts/i18n.py check     list missing and unused keys, exit 1 if a key or a translation is missing
  scripts/i18n.py missing   print the missing keys, one per line
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / 'i18n' / 'strings.tsv'
CYRILLIC = re.compile(r'[А-Яа-яЁё]')

SOURCES = [
    (ROOT / 'crates' / 'ponos-desktop' / 'src', '*.rs', re.compile(r'(?<![\w.])(?:t|tf|tn)\("((?:[^"\\]|\\.)*)"')),
    (ROOT / 'frontend' / 'src', '*.ts*', re.compile(r"(?<![\w.])(?:t|tf|tn)\('((?:[^'\\]|\\.)*)'")),
    (ROOT / 'android' / 'app' / 'src' / 'main' / 'java', '*.kt', re.compile(r'(?<![\w.])tr[fn]?\("((?:[^"\\]|\\.)*)"')),
]

SERVER_DIRS = [ROOT / 'crates' / 'ponos-server' / 'src', ROOT / 'crates' / 'ponos-core' / 'src']
SERVER_SKIP = re.compile(r'Regex::new|LazyLock|const |assert|encode\(|replace\(|FEAT_WORDS|#\[test\]')
RUST_LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')
FORMAT_SLOT = re.compile(r'\{[^{}]*\}')


def code_keys():
    keys = {}
    for root, pattern, call in SOURCES:
        for path in sorted(root.rglob(pattern)):
            if path.name in ('i18n.rs', 'i18n.ts', 'I18n.kt'):
                continue
            for match in call.finditer(path.read_text(encoding='utf-8')):
                keys.setdefault(match.group(1), path.relative_to(ROOT))
    return keys


def server_keys():
    keys = {}
    for root in SERVER_DIRS:
        for path in sorted(root.rglob('*.rs')):
            text = path.read_text(encoding='utf-8')
            if '#[cfg(test)]' in text:
                text = text[:text.index('#[cfg(test)]')]
            for line in text.splitlines():
                if SERVER_SKIP.search(line) or line.lstrip().startswith('//'):
                    continue
                for match in RUST_LITERAL.finditer(line):
                    literal = match.group(1)
                    if CYRILLIC.search(literal):
                        keys.setdefault(FORMAT_SLOT.sub('{}', literal), path.relative_to(ROOT))
    return keys


def catalog():
    entries = {}
    for number, line in enumerate(CATALOG.read_text(encoding='utf-8').splitlines()[1:], start=2):
        if not line.strip() or line.startswith('#'):
            continue
        fields = line.split('\t')
        entries[fields[0]] = (number, fields)
    return entries


def problems(entries):
    found = []
    for key, (number, fields) in entries.items():
        if len(fields) != 5:
            found.append(f'line {number}: {len(fields)} columns: {key}')
            continue
        slots = key.count('{}')
        for lang, text in zip(('en', 'es', 'ky'), fields[2:]):
            if not text:
                found.append(f'line {number}: no {lang}: {key}')
            elif any(form.count('{}') != slots for form in text.split('|')):
                found.append(f'line {number}: {lang} has a different number of {{}}: {key}')
        if fields[1] and any(form.count('{}') != slots for form in fields[1].split('|')):
            found.append(f'line {number}: ru has a different number of {{}}: {key}')
    return found


def main():
    command = sys.argv[1] if len(sys.argv) > 1 else 'check'
    used = {**server_keys(), **code_keys()}
    entries = catalog()
    missing = [key for key in used if key not in entries]
    if command == 'missing':
        for key in missing:
            print(key)
        return 0
    unused = [key for key in entries if key not in used]
    for key in missing:
        print(f'missing: {key}    ({used[key]})')
    for key in unused:
        print(f'unused: {key}')
    errors = problems(entries)
    for error in errors:
        print(error)
    print(f'{len(used)} keys used, {len(entries)} in catalog, {len(missing)} missing, {len(unused)} unused')
    return 1 if missing or errors else 0


if __name__ == '__main__':
    sys.exit(main())
