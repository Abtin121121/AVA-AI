#!/usr/bin/env python3
"""Assemble the single-file Persian dictation app: whisper-fa-studio.html"""
import base64, json, os

APP = '/home/z/my-project/appbuild'
OUT = '/home/z/my-project/download'
os.makedirs(OUT, exist_ok=True)

def read(p):
    with open(p, 'r', encoding='utf-8') as f:
        return f.read()

def b64(p):
    with open(p, 'rb') as f:
        return base64.b64encode(f.read()).decode('ascii')

def js_str(s):
    """Embed a JS source as a safe JS string literal."""
    return json.dumps(s, ensure_ascii=False)

ui = read(f'{APP}/ui.html')
app_js = read(f'{APP}/app.js')
text_engine = read(f'{APP}/fa_text_engine.js')
worker_core = read(f'{APP}/worker_src.js')
glue_st = read(f'{APP}/fa_engine.js')
glue_mt = read(f'{APP}/fa_engine_mt.js')
wasm_st = b64(f'{APP}/fa_engine.wasm')
wasm_mt = b64(f'{APP}/fa_engine_mt.wasm')
lex = json.load(open(f'{APP}/lexicon_payload.json'))
font_reg = b64(f'{APP}/font/vazirmatn-regular.woff2')
font_bold = b64(f'{APP}/font/vazirmatn-bold.woff2')
icon_datauri = 'data:image/png;base64,' + b64(f'{APP}/icon/icon_web.png')

# worker sources = glue + worker core
worker_st = glue_st + '\n' + worker_core
worker_mt = glue_mt + '\n' + worker_core

payload = f"""
var WASM_B64 = {js_str(wasm_st)};
var WASM_MT_B64 = {js_str(wasm_mt)};
var WORKER_SOURCE_ST = {js_str(worker_st)};
var WORKER_SOURCE_MT = {js_str(worker_mt)};
var LEXICON_PAYLOAD = {json.dumps(lex, ensure_ascii=False)};
"""

script = payload + '\n' + text_engine + '\n' + app_js + """
FaApp.initLexicon(LEXICON_PAYLOAD).then(function () {
  FaApp.init();
}).catch(function (e) {
  console.error('init failed', e);
  FaApp.init();
});
"""

out = (ui.replace('{{FONT_REG}}', font_reg)
         .replace('{{FONT_BOLD}}', font_bold)
         .replace('{{ICON_DATAURI}}', icon_datauri)
         .replace('{{APP_SCRIPT}}', script))
dst = f'{OUT}/whisper-fa-studio.html'
with open(dst, 'w', encoding='utf-8') as f:
    f.write(out)
print('written', dst, os.path.getsize(dst), 'bytes')