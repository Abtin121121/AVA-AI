package art.abtinz.avaai;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {

    private static final int RC_PICK_AUDIO = 41;
    private static final int RC_FILE_CHOOSER = 42;
    private static final String NOTEBOOK_ASSET = "notebook/AVA_Cloud_Worker_Colab.ipynb";

    private WebView web;
    private ValueCallback<Uri[]> fileChooserCallback;

    /* ---- v1.2: in-app Google Colab popup (one-time Google login, persistent cookies) ---- */
    private FrameLayout colabOverlay;
    private WebView colabWeb;
    private ProgressBar colabProgress;

    /** Chrome-like UA so Google OAuth works inside the popup WebView */
    private static final String COLAB_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        web.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setDefaultTextEncodingName("utf-8");
        s.setSupportZoom(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url.startsWith("file://")) return false;
                openExternalIntent(url);
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb,
                                             FileChooserParams params) {
                fileChooserCallback = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("audio/*");
                try {
                    startActivityForResult(
                            Intent.createChooser(i, "انتخاب فایل صوتی"), RC_FILE_CHOOSER);
                } catch (Exception e) {
                    fileChooserCallback = null;
                    return false;
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Ava(), "Ava");

        /* root = main web + (hidden) colab popup overlay */
        FrameLayout root = new FrameLayout(this);
        root.addView(web);
        buildColabOverlay(root);
        setContentView(root);
        web.loadUrl("file:///android_asset/ui/index.html");
    }

    /* ================= v1.2: Colab auth popup ================= */

    /** Fullscreen overlay WebView for Google/Colab one-time login + running the notebook in-app. */
    private void buildColabOverlay(FrameLayout root) {
        colabOverlay = new FrameLayout(this);
        colabOverlay.setVisibility(FrameLayout.GONE);
        colabOverlay.setBackgroundColor(Color.rgb(250, 247, 239)); // cream

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Color.rgb(62, 79, 53)); // deep olive
        bar.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        barLp.gravity = Gravity.TOP;
        bar.setLayoutParams(barLp);
        bar.setPadding(dp(6), 0, dp(6), 0);

        Button back = barBtn("‹ اپ");
        back.setOnClickListener(v -> closeColabPopup());
        Button reload = barBtn("اجرای دوباره");
        reload.setOnClickListener(v -> {
            if (colabWeb != null) colabWeb.reload();
        });
        Button ext = barBtn("مرورگر ↗");
        ext.setOnClickListener(v -> {
            Object u = colabWeb == null ? null : colabWeb.getUrl();
            if (u != null) openExternalIntent(String.valueOf(u));
        });

        bar.addView(back, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(reload, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        bar.addView(ext, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        colabProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        FrameLayout.LayoutParams pbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4));
        pbLp.topMargin = dp(52);
        colabProgress.setMax(100);
        colabProgress.setLayoutParams(pbLp);

        colabWeb = new WebView(this);
        FrameLayout.LayoutParams wvLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        wvLp.topMargin = dp(56);
        colabWeb.setLayoutParams(wvLp);
        WebSettings cs = colabWeb.getSettings();
        cs.setJavaScriptEnabled(true);
        cs.setDomStorageEnabled(true);
        cs.setUserAgentString(COLAB_UA);            // Google OAuth works with Chrome UA
        cs.setSupportZoom(false);
        cs.setLoadWithOverviewMode(true);
        cs.setUseWideViewPort(true);
        cs.setMediaPlaybackRequiresUserGesture(false);
        CookieManager ck = CookieManager.getInstance();
        ck.setAcceptCookie(true);
        ck.setAcceptThirdPartyCookies(colabWeb, true);
        colabWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return !isColabHost(url) && !openExternalIntent(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                String url = req.getUrl().toString();
                return !isColabHost(url) && !openExternalIntent(url);
            }
        });
        colabWeb.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int p) {
                colabProgress.setProgress(p);
                colabProgress.setVisibility(p >= 100 ? ProgressBar.GONE : ProgressBar.VISIBLE);
            }
        });

        colabOverlay.addView(bar);
        colabOverlay.addView(colabProgress);
        colabOverlay.addView(colabWeb);
        root.addView(colabOverlay);
    }

    private Button barBtn(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(Color.WHITE);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.TRANSPARENT));
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private boolean isColabHost(String url) {
        if (url == null) return false;
        return url.contains("colab.research.google.com")
                || url.contains("accounts.google.com")
                || url.contains("googleusercontent.com")
                || url.contains("google.com/o/oauth")
                || url.contains("apis.google.com")
                || url.contains("ssl.gstatic.com")
                || url.contains("www.google.com")
                || url.contains("huggingface.co");
    }

    /** @return true when an external viewer was started */
    private boolean openExternalIntent(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Exception e) {
            toast("برنامه‌ای برای باز کردن لینک یافت نشد");
            return false;
        }
    }

    @Override
    public void onBackPressed() {
        if (colabOverlay != null && colabOverlay.getVisibility() == FrameLayout.VISIBLE) {
            closeColabPopup();
            return;
        }
        web.evaluateJavascript(
                "(function(){try{return String(window.__avaBack&&window.__avaBack());}catch(e){return 'false';}})();",
                v -> {
                    boolean consumed = v != null && v.contains("true");
                    if (!consumed) finish();
                });
    }

    @Override
    protected void onPause() {
        super.onPause();
        try { CookieManager.getInstance().flush(); } catch (Exception ignored) { }
    }

    private void closeColabPopup() {
        runOnUiThread(() -> {
            if (colabOverlay != null) colabOverlay.setVisibility(FrameLayout.GONE);
            try { CookieManager.getInstance().flush(); } catch (Exception ignored) { }
            js("window.__avaColabClosed&&window.__avaColabClosed()");
        });
    }

    /* ---------------- JavaScript bridge ---------------- */

    class Ava {

        @JavascriptInterface
        public String appInfo() {
            try {
                JSONObject o = new JSONObject();
                o.put("name", "AVA.ai");
                o.put("version", "1.2.0");
                o.put("maker", "Abtinz_art");
                o.put("hasBridge", true);
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void pickAudio() {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("audio/*");
            i.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivityForResult(i, RC_PICK_AUDIO);
            } catch (Exception e) {
                js("window.__avaToast('برنامه‌ای برای انتخاب فایل صوتی یافت نشد')");
            }
        }

        /** duration (ms), name, size of the picked audio */
        @JavascriptInterface
        public void meta(final String uriStr) {
            new Thread(() -> {
                try {
                    Uri uri = Uri.parse(uriStr);
                    MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                    long dur = -1;
                    try {
                        mmr.setDataSource(getApplicationContext(), uri);
                        String d = mmr.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_DURATION);
                        if (d != null) dur = Long.parseLong(d);
                    } finally {
                        try { mmr.release(); } catch (Exception ignored) { }
                    }
                    long size = -1;
                    String name = "audio";
                    Cursor c = getContentResolver().query(uri, null, null, null, null);
                    if (c != null) {
                        try {
                            int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                            int si = c.getColumnIndex(OpenableColumns.SIZE);
                            if (c.moveToFirst()) {
                                if (ni >= 0) name = c.getString(ni);
                                if (si >= 0) size = c.getLong(si);
                            }
                        } finally {
                            c.close();
                        }
                    }
                    JSONObject o = new JSONObject();
                    if (dur >= 0) o.put("durationMs", dur);
                    o.put("name", name);
                    if (size >= 0) o.put("size", size);
                    js("window.__avaMeta(" + o.toString() + ")");
                } catch (Exception e) {
                    js("window.__avaMeta(" +
                            JSONObject.quote("{\"error\":\"" + e.getMessage() + "\"}") + ")");
                }
            }).start();
        }

        /** Compress (16kHz mono AAC) then streamed multipart upload: POST {server}/jobs */
        @JavascriptInterface
        public void startUpload(final String uriStr, final String server,
                                final String presetId, final String language,
                                final String diarize) {
            new Thread(() -> {
                HttpURLConnection conn = null;
                File compressed = null;
                try {
                    Uri uri = Uri.parse(uriStr);
                    String base = server.trim();
                    while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
                    String name = "audio.wav";
                    long size = -1;
                    Cursor c = getContentResolver().query(uri, null, null, null, null);
                    if (c != null) {
                        try {
                            int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                            int si = c.getColumnIndex(OpenableColumns.SIZE);
                            if (c.moveToFirst()) {
                                if (ni >= 0) name = c.getString(ni);
                                if (si >= 0) size = c.getLong(si);
                            }
                        } finally {
                            c.close();
                        }
                    }

                    /* ---- 1) compress for upload (big files) ---- */
                    InputStream in;
                    String upName = name;
                    if (size > 5L * 1024 * 1024) {
                        try {
                            js("window.__avaCompressProgress(0)");
                            compressed = compressToM4a(uri);
                            if (compressed != null && compressed.length() > 0
                                    && compressed.length() < size) {
                                in = new FileInputStream(compressed);
                                upName = name + ".m4a";
                                size = compressed.length();
                                js("window.__avaCompressProgress(100)");
                            } else {
                                if (compressed != null) compressed.delete();
                                compressed = null;
                                in = getContentResolver().openInputStream(uri);
                            }
                        } catch (Exception ce) {
                            compressed = null;
                            js("window.__avaToast(" + JSONObject.quote(
                                    "فشرده‌سازی ممکن نشد — ارسال فایل اصلی") + ")");
                            in = getContentResolver().openInputStream(uri);
                        }
                    } else {
                        in = getContentResolver().openInputStream(uri);
                    }
                    if (in == null) throw new Exception("دسترسی به فایل ممکن نشد");
                    if (size < 0) {
                        size = in.available();
                        if (size <= 0) throw new Exception("اندازه فایل نامعلوم است");
                    }

                    /* ---- 2) stream multipart upload ---- */
                    String boundary = "----AvaBoundary" + System.currentTimeMillis();
                    String pre = "--" + boundary + "\r\n"
                            + "Content-Disposition: form-data; name=\"file\"; filename=\""
                            + upName + "\"\r\n" + "Content-Type: application/octet-stream\r\n\r\n";
                    StringBuilder f = new StringBuilder();
                    field(f, boundary, "preset_id", presetId);
                    field(f, boundary, "language", language);
                    field(f, boundary, "use_diarization", diarize);
                    String post = "\r\n--" + boundary + "--\r\n";
                    byte[] preB = pre.getBytes(StandardCharsets.UTF_8);
                    byte[] postB = post.getBytes(StandardCharsets.UTF_8);
                    byte[] fieldB = f.toString().getBytes(StandardCharsets.UTF_8);
                    long total = preB.length + size + fieldB.length + postB.length;

                    URL url = new URL(base + "/jobs");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setFixedLengthStreamingMode(total);
                    conn.setConnectTimeout(20000);
                    conn.setReadTimeout(60000);
                    conn.setRequestProperty("Content-Type",
                            "multipart/form-data; boundary=" + boundary);
                    OutputStream out = conn.getOutputStream();
                    out.write(preB);
                    long sent = preB.length;
                    byte[] buf = new byte[65536];
                    int n;
                    long lastPing = 0;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        sent += n;
                        long now = System.currentTimeMillis();
                        if (now - lastPing > 400) {
                            lastPing = now;
                            final long sNow = sent, tNow = total;
                            js("window.__avaUploadProgress(" + sNow + "," + tNow + ")");
                        }
                    }
                    in.close();
                    out.write(fieldB);
                    out.write(postB);
                    out.flush();
                    js("window.__avaUploadProgress(" + total + "," + total + ")");

                    int code = conn.getResponseCode();
                    String body = readStream(
                            code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                    if (code >= 400) throw new Exception("HTTP " + code + ": " + body);
                    js("window.__avaJobCreated(" + JSONObject.quote(body) + ")");
                } catch (Exception e) {
                    js("window.__avaUploadError(" + JSONObject.quote(
                            String.valueOf(e.getMessage())) + ")");
                } finally {
                    if (conn != null) conn.disconnect();
                    if (compressed != null && compressed.exists()) compressed.delete();
                }
            }).start();
        }

        private void field(StringBuilder sb, String boundary, String k, String v) {
            sb.append("--").append(boundary).append("\r\n")
              .append("Content-Disposition: form-data; name=\"").append(k)
              .append("\"\r\n\r\n").append(v == null ? "" : v).append("\r\n");
        }

        /* ---------------- audio compression (16kHz mono AAC 64k) ---------------- */

        private void compressProgress(long doneUs, long totalUs) {
            int pct = totalUs > 0 ? (int) Math.min(100, doneUs * 100 / totalUs) : 0;
            js("window.__avaCompressProgress(" + pct + ")");
        }

        private File compressToM4a(Uri uri) throws Exception {
            MediaExtractor extractor = new MediaExtractor();
            MediaCodec decoder = null, encoder = null;
            MediaMuxer muxer = null;
            File out = new File(getCacheDir(), "ava_up_" + System.currentTimeMillis() + ".m4a");
            try {
                extractor.setDataSource(getApplicationContext(), uri, null);
                int trackIndex = -1;
                MediaFormat inFormat = null;
                for (int i = 0; i < extractor.getTrackCount(); i++) {
                    MediaFormat fmt = extractor.getTrackFormat(i);
                    String mime = fmt.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) {
                        trackIndex = i;
                        inFormat = fmt;
                        break;
                    }
                }
                if (trackIndex < 0 || inFormat == null)
                    throw new Exception("تراک صوتی یافت نشد");
                extractor.selectTrack(trackIndex);
                String inMime = inFormat.getString(MediaFormat.KEY_MIME);
                int inRate = inFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                        ? inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
                int inCh = inFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                        ? inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
                long durUs = inFormat.containsKey(MediaFormat.KEY_DURATION)
                        ? inFormat.getLong(MediaFormat.KEY_DURATION) : 0L;
                if (inCh < 1) inCh = 1;

                decoder = MediaCodec.createDecoderByType(inMime);
                decoder.configure(inFormat, null, null, 0);
                decoder.start();

                MediaFormat encFormat = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC, 16000, 1);
                encFormat.setInteger(MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                encFormat.setInteger(MediaFormat.KEY_BIT_RATE, 64000);
                encFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536);
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
                encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                encoder.start();

                muxer = new MediaMuxer(out.getAbsolutePath(),
                        MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

                Resampler res = new Resampler(inRate, inCh, 16000);
                MediaCodec.BufferInfo decInfo = new MediaCodec.BufferInfo();
                MediaCodec.BufferInfo encInfo = new MediaCodec.BufferInfo();
                boolean decInEos = false, decOutEos = false, encInEos = false, encOutEos = false;
                boolean decFloat = false;
                int muxTrack = -1;
                boolean muxStarted = false;
                long lastProg = 0;
                short[] pending = new short[0];
                int pOff = 0, pLen = 0;

                while (!encOutEos) {
                    /* feed decoder */
                    if (!decInEos) {
                        int ib = decoder.dequeueInputBuffer(10000);
                        if (ib >= 0) {
                            ByteBuffer bb = decoder.getInputBuffer(ib);
                            int sz = (bb == null) ? -1 : extractor.readSampleData(bb, 0);
                            if (sz < 0) {
                                decoder.queueInputBuffer(ib, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                decInEos = true;
                            } else {
                                decoder.queueInputBuffer(ib, 0, sz,
                                        extractor.getSampleTime(), 0);
                                extractor.advance();
                            }
                        }
                    }

                    /* drain decoder -> resample -> feed encoder */
                    if (!decOutEos) {
                        int ob = decoder.dequeueOutputBuffer(decInfo, 10000);
                        if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            MediaFormat of = decoder.getOutputFormat();
                            Integer enc2 = of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                                    ? of.getInteger(MediaFormat.KEY_PCM_ENCODING) : null;
                            decFloat = enc2 != null
                                    && enc2 == android.media.AudioFormat.ENCODING_PCM_FLOAT;
                        } else if (ob >= 0) {
                            ByteBuffer pcm = decoder.getOutputBuffer(ob);
                            if (pcm != null && decInfo.size > 0) {
                                int frames = decFloat
                                        ? decInfo.size / 4 : decInfo.size / 2;
                                short[] mono = new short[(frames + inCh - 1) / inCh + 8];
                                int m = 0;
                                if (decFloat) {
                                    pcm.order(ByteOrder.nativeOrder());
                                    for (int i = 0; i + inCh <= frames * inCh
                                            && (i / inCh) < mono.length; i += inCh) {
                                        int pos = pcm.position() + i * 4;
                                        if (pos + 4 * inCh > pcm.limit()) break;
                                        float acc = 0;
                                        for (int c = 0; c < inCh; c++)
                                            acc += pcm.getFloat(pos + c * 4);
                                        mono[m++] = (short) Math.max(-32768,
                                                Math.min(32767, acc / inCh));
                                    }
                                } else {
                                    pcm.order(ByteOrder.nativeOrder());
                                    int idx = pcm.position();
                                    while (idx + 2 * inCh <= pcm.limit() && m < mono.length) {
                                        int acc = 0;
                                        for (int c = 0; c < inCh; c++) {
                                            acc += pcm.getShort(idx + c * 2);
                                        }
                                        mono[m++] = (short) (acc / inCh);
                                        idx += 2 * inCh;
                                    }
                                }
                                short[] newSamples = res.push(mono, m);
                                /* append to pending queue */
                                if (pLen == 0) {
                                    pending = newSamples;
                                    pOff = 0;
                                    pLen = newSamples.length;
                                } else {
                                    short[] merged = new short[pLen + newSamples.length];
                                    System.arraycopy(pending, pOff, merged, 0, pLen);
                                    System.arraycopy(newSamples, 0, merged, pLen,
                                            newSamples.length);
                                    pending = merged;
                                    pOff = 0;
                                    pLen = merged.length;
                                }
                                /* feed encoder as much as possible */
                                while (pLen > 0 && !encInEos) {
                                    int eb = encoder.dequeueInputBuffer(10000);
                                    if (eb < 0) break;
                                    ByteBuffer ebuf = encoder.getInputBuffer(eb);
                                    int maxShorts = ebuf.capacity() / 2;
                                    int take = Math.min(pLen, maxShorts);
                                    ebuf.order(ByteOrder.nativeOrder());
                                    ebuf.clear();
                                    for (int i = 0; i < take; i++)
                                        ebuf.putShort(pending[pOff + i]);
                                    boolean last = decOutEos && pLen == take;
                                    encoder.queueInputBuffer(eb, 0, take * 2,
                                            decInfo.presentationTimeUs,
                                            last ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                                    pOff += take;
                                    pLen -= take;
                                    if (last) encInEos = true;
                                }
                                if (decInEos && pLen == 0 && !encInEos) {
                                    int eb = encoder.dequeueInputBuffer(10000);
                                    if (eb >= 0) {
                                        encoder.queueInputBuffer(eb, 0, 0, 0,
                                                MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                        encInEos = true;
                                    }
                                }
                            }
                            decoder.releaseOutputBuffer(ob, false);
                            if ((decInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                /* flush resampler tail */
                                short[] tail = res.flush();
                                if (tail.length > 0 && !encInEos) {
                                    short[] merged = new short[pLen + tail.length];
                                    System.arraycopy(pending, pOff, merged, 0, pLen);
                                    System.arraycopy(tail, 0, merged, pLen, tail.length);
                                    pending = merged;
                                    pOff = 0;
                                    pLen = merged.length;
                                }
                                decOutEos = true;
                            }
                        }
                        if (durUs > 0 && decInfo.presentationTimeUs - lastProg > durUs / 25) {
                            lastProg = decInfo.presentationTimeUs;
                            compressProgress(lastProg, durUs);
                        }
                    }

                    /* drain encoder -> muxer */
                    int eob = encoder.dequeueOutputBuffer(encInfo, 10000);
                    if (eob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        muxTrack = muxer.addTrack(encoder.getOutputFormat());
                        muxer.start();
                        muxStarted = true;
                    } else if (eob == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        /* keep looping */
                    } else if (eob >= 0) {
                        ByteBuffer ob2 = encoder.getOutputBuffer(eob);
                        if (muxStarted && ob2 != null && encInfo.size > 0) {
                            ob2.position(encInfo.offset);
                            ob2.limit(encInfo.offset + encInfo.size);
                            muxer.writeSampleData(muxTrack, ob2, encInfo);
                        }
                        encoder.releaseOutputBuffer(eob, false);
                        if ((encInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encOutEos = true;
                        }
                    }
                }
                if (muxStarted) {
                    muxer.stop();
                }
                return out;
            } catch (Exception e) {
                try { out.delete(); } catch (Exception ignored) { }
                throw e;
            } finally {
                try { extractor.release(); } catch (Exception ignored) { }
                try { decoder.stop(); decoder.release(); } catch (Exception ignored) { }
                try { encoder.stop(); encoder.release(); } catch (Exception ignored) { }
                try { muxer.release(); } catch (Exception ignored) { }
            }
        }

        /** linear-interpolation resampler with channel mixdown */
        private final class Resampler {
            private final double step;
            private double pos = 0.0;
            private short prev = 0, cur = 0;
            private boolean hasPrev = false, hasCur = false;

            Resampler(int inRate, int inCh, int outRate) {
                step = (double) inRate / (double) outRate;
            }

            short[] push(short[] mono, int n) {
                if (n <= 0) return new short[0];
                int cap = (int) (n / step) + 8;
                short[] outBuf = new short[cap];
                int oc = 0;
                for (int i = 0; i < n; i++) {
                    short x = mono[i];
                    if (!hasCur) {
                        cur = x;
                        hasCur = true;
                        continue;
                    }
                    prev = cur;
                    cur = x;
                    if (!hasPrev) {
                        hasPrev = true;
                        pos = 0;
                    }
                    while (pos <= 1.0 && oc < cap) {
                        double v = prev + (cur - prev) * pos;
                        outBuf[oc++] = (short) Math.max(-32768,
                                Math.min(32767, Math.round(v)));
                        pos += step;
                    }
                    if (pos > 1.0) pos -= 1.0;
                }
                short[] res = new short[oc];
                System.arraycopy(outBuf, 0, res, 0, oc);
                return res;
            }

            short[] flush() {
                if (!hasCur) return new short[0];
                return new short[]{cur};
            }
        }

        /* ---------------- misc bridge ---------------- */

        @JavascriptInterface
        public void openExternal(final String url) {
            openExternalIntent(url);
        }

        /** v1.2 — open Colab inside the app: one-time Google login, cookies persist */
        @JavascriptInterface
        public void openColabPopup(final String url) {
            runOnUiThread(() -> {
                try {
                    if (colabWeb != null) {
                        CookieManager ck = CookieManager.getInstance();
                        ck.setAcceptCookie(true);
                        ck.setAcceptThirdPartyCookies(colabWeb, true);
                        colabProgress.setVisibility(ProgressBar.VISIBLE);
                        colabOverlay.setVisibility(FrameLayout.VISIBLE);
                        String u = (url == null || url.trim().isEmpty())
                                ? "https://colab.research.google.com/" : url;
                        String cur = colabWeb.getUrl();
                        if (cur == null || cur.isEmpty()) {
                            colabWeb.loadUrl(u);          // first open of the session
                        }
                        // if the session is already loaded, just show it (keeps state)
                    }
                } catch (Exception e) {
                    openExternalIntent(url);
                }
            });
        }

        @JavascriptInterface
        public void readClipboard() {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                String text = "";
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                        && cm.getPrimaryClip().getItemCount() > 0
                        && cm.getPrimaryClip().getItemAt(0).getText() != null) {
                    text = String.valueOf(cm.getPrimaryClip().getItemAt(0).getText());
                }
                js("window.__avaClipboard(" + JSONObject.quote(text) + ")");
            } catch (Exception e) {
                js("window.__avaClipboard(\"\")");
            }
        }

        @JavascriptInterface
        public String exportNotebook() {
            try {
                byte[] data = readAsset(NOTEBOOK_ASSET);
                String filename = "AVA_Cloud_Worker_Colab.ipynb";
                String path;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/AVA.ai");
                    Uri u = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (u == null) throw new Exception("ایجاد فایل ناموفق بود");
                    OutputStream os = getContentResolver().openOutputStream(u);
                    os.write(data);
                    os.close();
                    path = "Download/AVA.ai/" + filename;
                } else {
                    File dir = new File(getExternalFilesDir(null), "notebook");
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, filename);
                    FileOutputStream fo = new FileOutputStream(f);
                    fo.write(data);
                    fo.close();
                    path = f.getAbsolutePath();
                }
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("path", path);
                return o.toString();
            } catch (Exception e) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("ok", false);
                    o.put("error", String.valueOf(e.getMessage()));
                    return o.toString();
                } catch (Exception ignored) {
                    return "{\"ok\":false}";
                }
            }
        }

        private byte[] readAsset(String path) throws Exception {
            InputStream is = getAssets().open(path);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) b.write(buf, 0, n);
            is.close();
            return b.toByteArray();
        }

        @JavascriptInterface
        public void ping(final String server) {
            new Thread(() -> {
                try {
                    String base = server.trim();
                    while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
                    String body = httpGet(base + "/health");
                    js("window.__avaHealth(" + JSONObject.quote(body) + ")");
                } catch (Exception e) {
                    js("window.__avaHealth(" + JSONObject.quote(
                            "{\"status\":\"error\",\"error\":\"" + e.getMessage() + "\"}") + ")");
                }
            }).start();
        }

        @JavascriptInterface
        public void poll(final String server, final String jobId) {
            new Thread(() -> {
                try {
                    String base = server.trim();
                    while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
                    String body = httpGet(base + "/jobs/" + jobId);
                    js("window.__avaPoll(" + JSONObject.quote(body) + ")");
                } catch (Exception e) {
                    js("window.__avaPoll(" + JSONObject.quote(
                            "{\"error\":\"" + e.getMessage() + "\"}") + ")");
                }
            }).start();
        }

        @JavascriptInterface
        public void fetchResult(final String server, final String jobId) {
            new Thread(() -> {
                try {
                    String base = server.trim();
                    while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
                    String body = httpGet(base + "/jobs/" + jobId + "/result");
                    js("window.__avaResult(" + JSONObject.quote(body) + ")");
                } catch (Exception e) {
                    js("window.__avaResult(" + JSONObject.quote(
                            "{\"error\":\"" + e.getMessage() + "\"}") + ")");
                }
            }).start();
        }

        private String httpGet(String urlStr) throws Exception {
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            try {
                int code = conn.getResponseCode();
                String body = readStream(
                        code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                if (code >= 400) throw new Exception("HTTP " + code + ": " + body);
                return body;
            } finally {
                conn.disconnect();
            }
        }

        private String readStream(InputStream in) throws Exception {
            if (in == null) return "";
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            in.close();
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }

        /** Save text/markdown/html/srt result. Returns JSON: {ok, where, path} */
        @JavascriptInterface
        public String saveFile(final String content, final String filename,
                               final String mime) {
            try {
                String m = (mime == null || mime.isEmpty()) ? "text/plain" : mime;
                // 1) private copy used for sharing
                File dir = new File(getExternalFilesDir(null), "results");
                if (!dir.exists()) dir.mkdirs();
                File local = new File(dir, filename);
                FileOutputStream fo = new FileOutputStream(local);
                fo.write(content.getBytes(StandardCharsets.UTF_8));
                fo.close();

                String where = "app";
                String path = local.getAbsolutePath();
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, m);
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/AVA.ai");
                    Uri uri = getContentResolver().insert(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        OutputStream os = getContentResolver().openOutputStream(uri);
                        os.write(content.getBytes(StandardCharsets.UTF_8));
                        os.close();
                        where = "downloads";
                        path = "Download/AVA.ai/" + filename;
                    }
                }
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("where", where);
                o.put("path", path);
                return o.toString();
            } catch (Exception e) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("ok", false);
                    o.put("error", String.valueOf(e.getMessage()));
                    return o.toString();
                } catch (Exception ignored) {
                    return "{\"ok\":false}";
                }
            }
        }

        /** legacy alias (v1.1) — markdown save */
        @JavascriptInterface
        public String saveText(final String content, final String filename) {
            return saveFile(content, filename, "text/markdown");
        }

        /** v1.2 — system print dialog (choose «Save as PDF») for an HTML document */
        @JavascriptInterface
        public void printHtml(final String title, final String html) {
            runOnUiThread(() -> {
                WebView pw = new WebView(getApplicationContext());
                pw.getSettings().setJavaScriptEnabled(false);
                pw.setWebViewClient(new WebViewClient() {
                    @Override
                    public void onPageFinished(WebView v, String url) {
                        try {
                            PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                            String job = (title == null || title.isEmpty())
                                    ? "AVA.ai Result" : title;
                            PrintDocumentAdapter ad = v.createPrintDocumentAdapter(job);
                            if (pm != null) pm.print(job, ad,
                                    new android.print.PrintAttributes.Builder().build());
                        } catch (Exception e) {
                            toast("چاپ PDF ممکن نشد: " + e.getMessage());
                        }
                    }
                });
                pw.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
            });
        }

        @JavascriptInterface
        public void shareText(final String content, final String title) {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, title);
            i.putExtra(Intent.EXTRA_TEXT, content);
            try {
                startActivity(Intent.createChooser(i, "اشتراک‌گذاری نتیجه"));
            } catch (Exception e) {
                toast("برنامه‌ای برای اشتراک‌گذاری یافت نشد");
            }
        }

        @JavascriptInterface
        public void toast(final String m) {
            MainActivity.this.toast(m);
        }

        @JavascriptInterface
        public void vibrate() {
            try {
                Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
                if (v == null) return;
                if (Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(VibrationEffect.createOneShot(30,
                            VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    v.vibrate(30);
                }
            } catch (Exception ignored) { }
        }
    }

    private void toast(final String m) {
        runOnUiThread(() -> Toast.makeText(getApplicationContext(), m,
                Toast.LENGTH_SHORT).show());
    }

    private void js(String script) {
        runOnUiThread(() -> web.evaluateJavascript(script, null));
    }
}
