#!/usr/bin/env bash
# Ensure binary assets (fonts, images, launcher icons, lexicon payload) exist.
# Priority:
#   1) already present in the working tree (local build)  -> nothing to do
#   2) GitHub release asset  ava_assets.zip (tag: assets) -> download + unpack
#   3) official Vazirmatn fonts + generated placeholder images (CI fallback)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

need_fonts() { [ ! -f assets/ui/fonts/Vazirmatn-Regular.ttf ]; }
need_images() { [ ! -f assets/ui/logo.png ]; }
need_lexicon() { [ ! -f assets/ui/engine/data/lexicon_payload_v3.json ]; }
need_engine() { [ ! -f assets/ui/engine/fa_text_engine_v3.js ]; }
need_nb() { [ ! -f assets/notebook/AVA_Cloud_Worker_Colab.ipynb ]; }

if ! need_fonts && ! need_images && ! need_lexicon && ! need_engine && ! need_nb; then
  echo "assets: all present — nothing to fetch"
  exit 0
fi

ASSETS_URL="https://github.com/Abtin121121/AVA-AI/releases/download/assets/ava_assets.zip"

# ---- 2) try the release assets pack ----
if need_fonts || need_images || need_lexicon || need_engine || need_nb; then
  echo "assets: trying pack download: $ASSETS_URL"
  if curl -L --fail --retry 2 --connect-timeout 20 -o /tmp/ava_assets.zip "$ASSETS_URL" 2>/dev/null; then
    unzip -oq /tmp/ava_assets.zip -d "$ROOT"
    rm -f /tmp/ava_assets.zip
    echo "assets: pack installed"
  else
    echo "assets: pack not available (release tag 'assets' / file ava_assets.zip missing)"
  fi
fi

# ---- 3a) fonts from the official Vazirmatn release ----
if need_fonts; then
  echo "assets: downloading Vazirmatn fonts (official release)"
  curl -L --fail --retry 3 -o /tmp/vazirmatn.zip \
    "https://github.com/rastikerdar/vazirmatn/releases/download/v33.003/vazirmatn-v33.003.zip"
  rm -rf /tmp/vz && mkdir -p /tmp/vz && unzip -q /tmp/vazirmatn.zip -d /tmp/vz
  mkdir -p assets/ui/fonts
  for W in Regular Medium SemiBold Bold; do
    SRC=$(find /tmp/vz -iname "Vazirmatn-$W.ttf" | head -1)
    [ -n "$SRC" ] && cp "$SRC" "assets/ui/fonts/Vazirmatn-$W.ttf"
  done
  rm -rf /tmp/vz /tmp/vazirmatn.zip
  if need_fonts; then
    echo "ERROR: Vazirmatn fonts could not be fetched"; exit 1
  fi
  echo "assets: fonts installed"
fi

# ---- 3b) placeholder images (CI fallback) ----
if need_images; then
  echo "assets: generating placeholder images (real art ships in ava_assets.zip)"
  python3 - <<'PYEOF'
import struct, zlib, math
from pathlib import Path

OLIVE = (62, 79, 53); OLIVE2 = (85, 107, 71); CREAM = (249, 246, 238); GOLD = (197, 155, 95)

def png(w, h, pix):
    raw = b''.join(b'\x00' + b''.join(bytes(pix(x, y)) for x in range(w)) for y in range(h))
    def chunk(t, d):
        c = t + d
        return struct.pack('>I', len(d)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)
    return (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(raw, 9)) + chunk(b'IEND', b''))

def grad(x, y, w, h):
    t = y / max(1, h - 1)
    r = int(CREAM[0] + (OLIVE[0] - CREAM[0]) * t)
    g = int(CREAM[1] + (OLIVE[1] - CREAM[1]) * t)
    b = int(CREAM[2] + (OLIVE[2] - CREAM[2]) * t)
    cx, cy, R = w * 0.5, h * 0.5, w * 0.42
    d = math.hypot(x - cx, y - cy)
    if d < R:
        k = (R - d) / R
        r = int(r + (OLIVE2[0] - r) * k); g = int(g + (OLIVE2[1] - g) * k); b = int(b + (OLIVE2[2] - b) * k)
        if d > R * 0.82:
            r, g, b = GOLD
    return (r, g, b)

Path('assets/ui').mkdir(parents=True, exist_ok=True)
Path('res/mipmap-mdpi').mkdir(parents=True, exist_ok=True)
Path('res/mipmap-hdpi').mkdir(parents=True, exist_ok=True)
Path('res/mipmap-xhdpi').mkdir(parents=True, exist_ok=True)
Path('res/mipmap-xxhdpi').mkdir(parents=True, exist_ok=True)
Path('res/mipmap-xxxhdpi').mkdir(parents=True, exist_ok=True)

logo = png(512, 512, lambda x, y: grad(x, y, 512, 512))
Path('assets/ui/logo.png').write_bytes(logo)
for name, size in [('about_art.jpg', 480), ('result_done.jpg', 480), ('tutorial_hero.jpg', 480)]:
    Path(f'assets/ui/{name}').write_bytes(logo)  # placeholder art
sizes = {'mdpi': 48, 'hdpi': 72, 'xhdpi': 96, 'xxhdpi': 144, 'xxxhdpi': 192}
for q, s in sizes.items():
    Path(f'res/mipmap-{q}/ic_launcher.png').write_bytes(png(s, s, lambda x, y, w=s: grad(x, y, w, w)))
    Path(f'res/mipmap-{q}/ic_launcher_round.png').write_bytes(png(s, s, lambda x, y, w=s: grad(x, y, w, w)))
Path('res/mipmap-xxxhdpi/ic_launcher_foreground.png').write_bytes(
    png(192, 192, lambda x, y: grad(x, y, 192, 192)))
print('placeholder images written')
PYEOF
fi

if need_lexicon || need_engine; then
  echo "assets: engine data incomplete — engine runs with internal tables (fallback)"
fi

echo "assets: done"
