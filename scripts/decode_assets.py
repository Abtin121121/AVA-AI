#!/usr/bin/env python3
"""Restore split/base64-stored binary assets into the repo layout.

The GitHub repository keeps binary assets (fonts, images, launcher icons)
as `assets_bin/<original/path>.b64` text files, and very large text assets
(e.g. the lexicon payload) as `assets_bin/<original/path>.part0..partN`
chunks, so the whole repo stays pushable via text-only APIs.

This script (called at the start of scripts/build_ava_apk.sh) restores
them before aapt2 runs. Existing real files are left untouched (local
builds use them directly).
"""
import base64
import re
import sys
from pathlib import Path

root = Path(sys.argv[1] if len(sys.argv) > 1 else '.').resolve()
bin_dir = root / 'assets_bin'
if not bin_dir.is_dir():
    print('no assets_bin directory — nothing to restore')
    sys.exit(0)

count = 0

# 1) base64-encoded binaries
for b64 in sorted(bin_dir.glob('**/*.b64')):
    rel = b64.relative_to(bin_dir).with_suffix('')
    target = root / rel
    if target.exists():
        continue
    target.parent.mkdir(parents=True, exist_ok=True)
    data = base64.b64decode(b64.read_text())
    target.write_bytes(data)
    count += 1
    print('decoded:', rel, len(data), 'bytes')

# 2) chunked files (<name>.part0, .part1, ... -> <name>)
parts = {}
for p in sorted(bin_dir.glob('**/*.part*')):
    m = re.match(r'^(.*)\.part(\d+)$', p.name)
    if not m:
        continue
    key = str(p.parent / m.group(1))
    parts.setdefault(key, []).append((int(m.group(2)), p))

for key, chunks in sorted(parts.items()):
    target = root / Path(key).relative_to(bin_dir)
    if target.exists():
        continue
    chunks.sort()
    target.parent.mkdir(parents=True, exist_ok=True)
    with open(target, 'wb') as out:
        for _, p in chunks:
            out.write(p.read_bytes())
    count += 1
    size = target.stat().st_size
    print('reassembled:', target.relative_to(root), size, 'bytes from', len(chunks), 'parts')

print('restored files:', count)
