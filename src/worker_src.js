/* fa-studio worker v3 — engine host + audio DSP (chunking + speaker clustering)
 * Robust protocol: commands arriving before init are QUEUED (never rejected).
 *  {cmd:'init', wasmB64, scriptUrl}
 *  {cmd:'load-model', fromOpfs:'name' | bytes}
 *  {cmd:'transcribe-long', pcm, lang, prompt, vocab, speakers, maxChunkSec}
 */
var Module = typeof Module !== 'undefined' ? Module : {};
var M = null;
var READY = false;
var QUEUE = [];
var BUSY = false;

function post(msg) { self.postMessage(msg); }
function b64ToBytes(b64) {
  const bin = atob(b64);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes;
}

async function handle(d) {
  if (d.cmd === 'init') {
    const factory = typeof FaEngineModule === 'function' ? FaEngineModule : self.FaEngineModule;
    if (!factory) { post({ cmd: 'init', ok: false, error: 'glue missing' }); return; }
    // مهم: wasm باید از یک URL واقعی fetch شود (data: در وب، https: در APK، file: در تست)
    Module = {
      locateFile: function () { return d.wasmUrl; },
      mainScriptUrlOrBlob: d.scriptUrl || undefined
    };
    M = await factory(Module);
    READY = true;
    post({ cmd: 'init', ok: true, workerfs: !!(M.FS && M.FS.filesystems && M.FS.filesystems.WORKERFS) });
    return;
  }

  if (d.cmd === 'load-model') {
    if (!M) { post({ cmd: 'load-model', ok: false, error: 'engine missing' }); return; }
    if (d.bytes) {
        try {
          M.FS.writeFile('/model.gguf', new Uint8Array(d.bytes));
          const st2 = M.ccall('fa_load_model', 'number', ['string'], ['/model.gguf']);
          if (st2 < 0) {
            const e2 = M.ccall('fa_last_error', 'string', [], []) || ('status ' + st2);
            post({ cmd: 'load-model', ok: false, error: e2 });
          } else {
            post({ cmd: 'load-model', ok: true, size: d.bytes.byteLength, path: 'memfs' });
          }
          try { M.FS.unlink('/model.gguf'); } catch (x) {}
        } catch (err) {
          post({ cmd: 'load-model', ok: false, error: 'MEMFS: ' + err.message });
        }
        return;
      }
      const name = d.fromOpfs;
      let file;
      try {
        const root = await navigator.storage.getDirectory();
        const dir = await root.getDirectoryHandle('fa-studio-models', { create: false });
        const fh = await dir.getFileHandle(name);
        file = await fh.getFile();
      } catch (err) {
        post({ cmd: 'load-model', ok: false, error: 'فایل مدل در حافظه دستگاه پیدا نشد: ' + err.message });
        return;
      }
      // Primary: WORKERFS (lazy disk-backed reads, no full copy in wasm heap)
      let loaded = false, lastErr = '';
      if (M.FS.filesystems && M.FS.filesystems.WORKERFS) {
        try {
          try { M.FS.unmount('/mnt'); } catch (x) {}
          M.FS.mount(M.FS.filesystems.WORKERFS, { blobs: [{ name: 'model.gguf', data: file }] }, '/mnt');
          const st = M.ccall('fa_load_model', 'number', ['string'], ['/mnt/model.gguf']);
          if (st < 0) {
            lastErr = M.ccall('fa_last_error', 'string', [], []) || ('status ' + st);
          } else { loaded = true; }
          try { M.FS.unmount('/mnt'); } catch (x) {}
        } catch (err) { lastErr = 'WORKERFS: ' + err.message; }
      }
      // Fallback: progressive MEMFS write with progress events
      if (!loaded) {
        try {
          post({ cmd: 'load-progress', pct: 0, stage: 'copy' });
          const CH = 8 * 1024 * 1024;
          const f = M.FS.open('/model.gguf', 'w+');
          let off = 0;
          while (off < file.size) {
            const slice = file.slice(off, Math.min(off + CH, file.size));
            const buf = new Uint8Array(await slice.arrayBuffer());
            M.FS.write(f, buf, 0, buf.length, off);
            off += buf.length;
            post({ cmd: 'load-progress', pct: Math.round(off / file.size * 92), stage: 'copy' });
          }
          M.FS.close(f);
          const st = M.ccall('fa_load_model', 'number', ['string'], ['/model.gguf']);
          if (st < 0) {
            const e2 = M.ccall('fa_last_error', 'string', [], []) || ('status ' + st);
            lastErr = lastErr ? (lastErr + ' | ' + e2) : e2;
          } else { loaded = true; try { M.FS.unlink('/model.gguf'); } catch (x) {} }
        } catch (err) { lastErr = (lastErr ? lastErr + ' | ' : '') + 'MEMFS: ' + err.message; }
      }
      post(loaded ? { cmd: 'load-model', ok: true, size: file.size }
                  : { cmd: 'load-model', ok: false, error: lastErr || 'بارگذاری ناموفق بود' });
      return;
    }

    if (d.cmd === 'transcribe-long') {
      if (!M) { post({ cmd: 'transcribe', ok: false, error: 'engine missing' }); return; }
      runLong(d);
      return;
    }
  }

  async function drain() {
    if (BUSY) return;
    BUSY = true;
    while (QUEUE.length) {
      const d = QUEUE.shift();
      try { await handle(d); }
      catch (err) { post({ cmd: d.cmd || '?', ok: false, error: String((err && err.message) || err) }); }
    }
    BUSY = false;
  }

  self.onmessage = function (e) {
    const d = e.data;
    if (d.cmd !== 'init' && !READY) {
      // صف: هیچ دستوری قبل از آماده‌سازی موتور رد نمی‌شود
      QUEUE.push(d);
      post({ cmd: 'queued', orig: d.cmd });
      return;
    }
    if (d.cmd === 'init') {
      handle(d).catch(function (err) {
        post({ cmd: 'init', ok: false, error: String((err && err.message) || err) });
      });
      return;
    }
    QUEUE.push(d);
    drain();
  };

/* ---------- audio DSP ---------- */

// silence-aware chunking: chunks ≤ maxSec, cut at silence boundaries
function planChunks(pcm, sr, maxSec) {
  const frameLen = Math.round(sr * 0.1); // 100ms frames
  const nF = Math.ceil(pcm.length / frameLen);
  const rms = new Float32Array(nF);
  for (let f = 0; f < nF; f++) {
    let s = 0; const st = f * frameLen; const en = Math.min(st + frameLen, pcm.length);
    for (let i = st; i < en; i++) s += pcm[i] * pcm[i];
    rms[f] = Math.sqrt(s / Math.max(1, en - st));
  }
  const sorted = Array.prototype.slice.call(rms).sort(function (a, b) { return a - b; });
  const floor = sorted[Math.floor(nF * 0.2)] || 0.001;
  const thr = Math.max(0.012, floor * 4);
  const silent = new Uint8Array(nF);
  for (let f = 0; f < nF; f++) silent[f] = rms[f] < thr ? 1 : 0;

  const maxFrames = Math.floor((maxSec * sr) / frameLen);
  const minSilFrames = 5; // ≥0.5s silence
  const chunks = [];
  let start = 0;
  while (start < nF) {
    let end = Math.min(start + maxFrames, nF);
    if (end < nF) {
      const lookback = Math.floor(maxFrames * 0.2);
      let cut = -1, run = 0;
      for (let f = end - 1; f >= Math.max(start + maxFrames - lookback, start + 1); f--) {
        if (silent[f]) { run++; if (run >= minSilFrames) { cut = f + Math.floor(run / 2); break; } }
        else run = 0;
      }
      if (cut > start + Math.floor(maxFrames * 0.3)) end = cut;
    }
    chunks.push([start * frameLen, Math.min(end * frameLen, pcm.length)]);
    start = end;
  }
  return { chunks: chunks, threshold: thr };
}

// lightweight speaker clustering: F0 (autocorr) + energy per second, k-means k=2
function detectSpeakers(pcm, sr, threshold) {
  const hop = sr;
  const win = Math.floor(sr * 0.75);
  const pts = [];
  for (let st = 0; st + win <= pcm.length; st += hop) {
    let e = 0;
    for (let i = st; i < st + win; i++) e += pcm[i] * pcm[i];
    const rms = Math.sqrt(e / win);
    if (rms < threshold) continue;
    const D = 2; const N = Math.floor(win / D);
    const sig = new Float32Array(N);
    for (let i = 0; i < N; i++) sig[i] = pcm[st + i * D];
    const srD = sr / D;
    const lagMin = Math.floor(srD / 350), lagMax = Math.min(N - 1, Math.ceil(srD / 70));
    let bestLag = -1, bestVal = 0;
    let energy0 = 0;
    for (let i = 0; i < N; i++) energy0 += sig[i] * sig[i];
    if (energy0 < 1e-7) continue;
    for (let lag = lagMin; lag <= lagMax; lag += 2) {
      let s = 0;
      for (let i = 0; i + lag < N; i += 2) s += sig[i] * sig[i + lag];
      const v = s / (energy0 + 1e-9);
      if (v > bestVal) { bestVal = v; bestLag = lag; }
    }
    if (bestLag < 0 || bestVal < 0.30) continue;
    const f0 = srD / bestLag;
    if (f0 < 60 || f0 > 400) continue;
    pts.push({ t: st / sr, f0: Math.log(f0), rms: Math.log(rms + 1e-6) });
  }
  if (pts.length < 8) return { speakers: 1, labels: [] };
  let f0min = 1e9, f0max = -1e9, rmin = 1e9, rmax = -1e9;
  for (const p of pts) { f0min = Math.min(f0min, p.f0); f0max = Math.max(f0max, p.f0); rmin = Math.min(rmin, p.rms); rmax = Math.max(rmax, p.rms); }
  const fr = function (v, a, b) { return (b - a < 1e-9 ? 0.5 : (v - a) / (b - a)); };
  let c0 = [0.15, 0.5], c1 = [0.85, 0.5];
  const assign = new Uint8Array(pts.length);
  for (let it = 0; it < 8; it++) {
    for (let i = 0; i < pts.length; i++) {
      const x = fr(pts[i].f0, f0min, f0max), y = fr(pts[i].rms, rmin, rmax);
      const d0 = (x - c0[0]) * (x - c0[0]) + (y - c0[1]) * (y - c0[1]);
      const d1 = (x - c1[0]) * (x - c1[0]) + (y - c1[1]) * (y - c1[1]);
      assign[i] = d0 <= d1 ? 0 : 1;
    }
    let s0x = 0, s0y = 0, s1x = 0, s1y = 0, n0 = 0, n1 = 0;
    for (let i = 0; i < pts.length; i++) {
      const x = fr(pts[i].f0, f0min, f0max), y = fr(pts[i].rms, rmin, rmax);
      if (assign[i] === 0) { s0x += x; s0y += y; n0++; } else { s1x += x; s1y += y; n1++; }
    }
    if (n0) c0 = [s0x / n0, s0y / n0];
    if (n1) c1 = [s1x / n1, s1y / n1];
    if (!n0 || !n1) break;
  }
  const labels = new Array(pts.length);
  for (let i = 0; i < pts.length; i++) labels[i] = { t: pts[i].t, spk: assign[i] };
  let n0 = 0, n1 = 0;
  for (const l of labels) (l.spk === 0 ? n0++ : n1++);
  const two = Math.min(n0, n1) >= Math.max(4, pts.length * 0.12);
  return { speakers: two ? 2 : 1, labels: labels };
}

/* ---------- long transcription ---------- */

// Sequential sub-chunked transcription with REAL progress events.
// Outer chunks ≤ maxSec (≤10min, cut at silence), then each outer chunk is
// split into ≤subSec runs so the UI progress advances continuously —
// this is the root fix for the "stuck at 0%" report.
function runLong(d) {
  const pcm = d.pcm;
  const sr = 16000;
  const maxSec = Math.min(d.maxChunkSec || 600, 600);
  const subSec = Math.max(20, Math.min(d.subSec || 75, maxSec));
  const plan = planChunks(pcm, sr, maxSec);
  const spk = d.speakers ? detectSpeakers(pcm, sr, plan.threshold) : { speakers: 1, labels: [] };
  // flatten to ordered sub-chunks (each ≤ subSec, cut at silence)
  const subs = [];
  for (const c of plan.chunks) {
    const segLen = c[1] - c[0];
    if (segLen <= sr * subSec) { subs.push(c); continue; }
    const seg = pcm.subarray(c[0], c[1]);
    const sp = planChunks(seg, sr, subSec);
    for (const s of sp.chunks) subs.push([c[0] + s[0], c[0] + s[1]]);
  }
  const segsAll = [];
  const t0 = Date.now();
  const totalSamples = pcm.length;
  let doneSamples = 0;
  let lastPctPosted = -1;
  for (let ci = 0; ci < subs.length; ci++) {
    const s0 = subs[ci][0], s1 = subs[ci][1];
    const len = s1 - s0;
    if (len < sr * 0.4) { doneSamples += len; continue; }
    // فوراً پیشرفت را اعلام کن تا UI هرگز روی ۰٪ نماند
    const startPct = Math.max(1, Math.round(doneSamples / totalSamples * 100));
    post({ cmd: 'transcribe-progress', pct: startPct, done: doneSamples, total: totalSamples,
           chunk: ci + 1, chunks: subs.length, elapsed: Date.now() - t0, partial: '' });
    const ptr = M._malloc(len * 4);
    M.HEAPF32.set(pcm.subarray(s0, s1), ptr >> 2);
    let vocabPtr = 0, nV = 0;
    if (d.vocab && d.vocab.length) {
      const strs = d.vocab.slice(0, 200);
      nV = strs.length;
      const ptrs = new Uint32Array(nV);
      for (let i = 0; i < nV; i++) {
        const bytes = M.lengthBytesUTF8(strs[i]) + 1;
        const p = M._malloc(bytes);
        M.stringToUTF8(strs[i], p, bytes);
        ptrs[i] = p;
      }
      vocabPtr = M._malloc(nV * 4);
      M.HEAPU32.set(ptrs, vocabPtr >> 2);
    }
    const res = M.ccall('fa_transcribe', 'string',
      ['number', 'number', 'string', 'string', 'number', 'number'],
      [ptr, len, d.lang || 'fa', d.prompt || '', vocabPtr, nV]);
    M._free(ptr);
    if (!res) {
      const err = M.ccall('fa_last_error', 'string', [], []);
      post({ cmd: 'transcribe', ok: false, error: err || 'run failed', atChunk: ci });
      return;
    }
    const segs = JSON.parse(res);
    const offMs = Math.round(s0 / sr * 1000);
    for (const sg of segs) { sg.t0 += offMs; sg.t1 += offMs; segsAll.push(sg); }
    doneSamples += len;
    const pct = Math.min(99, Math.round(doneSamples / totalSamples * 100));
    post({
      cmd: 'transcribe-progress',
      pct: pct,
      done: doneSamples, total: totalSamples,
      chunk: ci + 1, chunks: subs.length,
      elapsed: Date.now() - t0,
      partial: segsAll.map(function (s) { return s.text; }).join(' ').slice(-140)
    });
    lastPctPosted = pct;
  }
  if (spk.labels.length && segsAll.length) {
    for (const sg of segsAll) {
      const a = sg.t0 / 1000, b = sg.t1 / 1000;
      let c0 = 0, c1 = 0;
      for (const l of spk.labels) {
        if (l.t >= a - 0.6 && l.t <= b + 0.6) (l.spk === 0 ? c0++ : c1++);
      }
      sg.spk = (spk.speakers === 2) ? (c1 > c0 ? 2 : 1) : 1;
    }
  }
  post({
    cmd: 'transcribe', ok: true,
    segments: segsAll,
    speakers: spk.speakers,
    chunks: subs.length,
    ms: Date.now() - t0
  });
}