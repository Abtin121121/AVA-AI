package com.fastudio.app;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {

    private WebView wv;
    private ValueCallback<Uri[]> fileCb;
    private boolean engineTried = false;
    private boolean engineOk = false;
    private volatile boolean dlRunning = false;
    private PermissionRequest pendingMicRequest = null;

    // --- native engine binding ---
    public static class FaEngine {
        static {
            System.loadLibrary("transcribe"); System.loadLibrary("fastudio");
        }
        public static native int loadModel(String path, int threads);
        public static native boolean isLoaded();
        public static native String lastError();
        public static native String transcribeChunk(float[] pcm, int n, String lang, String prompt);
        public static native void freeModel();
        public static native String engineInfo();
    }

    private boolean tryLoadEngine() {
        if (engineTried) return engineOk;
        engineTried = true;
        try {
            Class.forName("com.fastudio.app.MainActivity$FaEngine");
            engineOk = true;
        } catch (Throwable t) {
            engineOk = false;
        }
        return engineOk;
    }

    private void emit(final String event, final String json) {
        if (wv == null) return;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                wv.evaluateJavascript(
                    "window.FaEvents&&FaEvents.emit('" + event + "'," + json + ")", null);
            }
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7);
        }

        wv = new WebView(this);
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest req) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        boolean mic = false;
                        for (String r : req.getResources()) {
                            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) mic = true;
                        }
                        if (!mic) { req.deny(); return; }
                        // رفع ریشه‌ای NotReadableError/NotAllowedError:
                        // فقط وقتی مجوز سیستمی گرفته شده grant کن؛ وگرنه اول درخواست کن
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                                == PackageManager.PERMISSION_GRANTED) {
                            req.grant(req.getResources());
                        } else {
                            pendingMicRequest = req;
                            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7);
                        }
                    }
                });
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb,
                                             FileChooserParams params) {
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(Intent.createChooser(i, "انتخاب فایل"), 42);
                return true;
            }
        });

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (u.getHost() != null && u.getHost().equals("appassets.local")) {
                    String path = u.getPath();
                    if (path == null || path.equals("/")) path = "/index.html";
                    try {
                        InputStream is;
                        if (path.startsWith("/models/")) {
                            File f = new File(getFilesDir(), path.substring("/models/".length()));
                            if (!f.exists()) return null;
                            is = new java.io.FileInputStream(f);
                        } else {
                            is = getAssets().open(path.substring(1));
                        }
                        Map<String, String> headers = new HashMap<String, String>();
                        headers.put("Content-Type", mime(path));
                        headers.put("Access-Control-Allow-Origin", "*");
                        headers.put("Cross-Origin-Opener-Policy", "same-origin");
                        headers.put("Cross-Origin-Embedder-Policy", "require-corp");
                        headers.put("Cache-Control", "no-store");
                        return new WebResourceResponse(mime(path), "utf-8", 200, "OK", headers, is);
                    } catch (Exception e) {
                        return null;
                    }
                }
                return null;
            }
        });

        setContentView(wv);
        wv.addJavascriptInterface(new FaNative(), "FaNative");
        wv.loadUrl("https://appassets.local/index.html");
    }

    private String mime(String p) {
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js")) return "text/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".woff2")) return "font/woff2";
        return "application/octet-stream";
    }

    @Override
    protected void onActivityResult(int rq, int rc, Intent data) {
        if (rq == 42 && fileCb != null) {
            Uri[] out = null;
            if (rc == RESULT_OK && data != null && data.getData() != null) {
                out = new Uri[]{ data.getData() };
            }
            fileCb.onReceiveValue(out);
            fileCb = null;
        } else {
            super.onActivityResult(rq, rc, data);
        }
    }

    @Override
    public void onRequestPermissionsResult(int rq, String[] perms, int[] results) {
        if (rq == 7) {
            boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            if (pendingMicRequest != null) {
                PermissionRequest req = pendingMicRequest;
                pendingMicRequest = null;
                if (granted) req.grant(req.getResources());
                else {
                    req.deny();
                    Toast.makeText(this, "بدون اجازه میکروفون، ضبط صدا کار نمی‌کند. اجازه را در تنظیمات برنامه فعال کنید.", Toast.LENGTH_LONG).show();
                }
            } else if (!granted) {
                Toast.makeText(this, "بدون اجازه میکروفون، ضبط صدا کار نمی‌کند. اجازه را در تنظیمات برنامه فعال کنید.", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (wv != null && wv.canGoBack()) wv.goBack(); else finish();
    }

    public class FaNative {

        @JavascriptInterface
        public String getPlatform() { return "android"; }

        @JavascriptInterface
        public void toast(final String msg) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void shareText(final String title, final String text) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        Intent send = new Intent();
                        send.setAction(Intent.ACTION_SEND);
                        send.putExtra(Intent.EXTRA_TEXT, text);
                        send.putExtra(Intent.EXTRA_TITLE, title);
                        send.setType("text/plain");
                        startActivity(Intent.createChooser(send, "اشتراک‌گذاری رونویسی"));
                    } catch (Exception e) { }
                }
            });
        }

        @JavascriptInterface
        public boolean engineAvailable() { return tryLoadEngine(); }

        @JavascriptInterface
        public boolean hasModel() {
            File f = new File(getFilesDir(), "model.gguf");
            return f.exists() && f.length() > 400000000L;
        }

        @JavascriptInterface
        public String startModelLoad() {
            if (!tryLoadEngine()) {
                emit("model-load", "{\"ok\":false,\"error\":\"native engine missing\"}");
                return "missing";
            }
            new Thread(new Runnable() {
                @Override public void run() {
                    File f = new File(getFilesDir(), "model.gguf");
                    if (!f.exists()) { emit("model-load", "{\"ok\":false,\"error\":\"model file missing\"}"); return; }
                    int ncpu = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() - 1));
                    int r = FaEngine.loadModel(f.getAbsolutePath(), ncpu);
                    if (r > 0) {
                        emit("model-load", "{\"ok\":true,\"threads\":" + ncpu + "}");
                    } else {
                        String err = FaEngine.lastError().replace("\"", "'");
                        emit("model-load", "{\"ok\":false,\"error\":\"" + err + "\"}");
                    }
                }
            }).start();
            return "started";
        }

        @JavascriptInterface
        public String startDownload(final String url) {
            if (dlRunning) return "busy";
            dlRunning = true;
            new Thread(new Runnable() {
                @Override public void run() {
                    File dst = new File(getFilesDir(), "model.gguf");
                    File tmp = new File(getFilesDir(), "model.gguf.tmp");
                    try {
                        long have = tmp.exists() ? tmp.length() : 0;
                        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                        c.setInstanceFollowRedirects(true);
                        c.setConnectTimeout(20000);
                        c.setReadTimeout(30000);
                        if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
                        c.connect();
                        int code = c.getResponseCode();
                        long total = c.getContentLength();
                        boolean resume = (code == 206 && have > 0);
                        if (code / 100 != 2) throw new Exception("HTTP " + code);
                        if (!resume && have > 0) have = 0;
                        if (total > 0) total += have;
                        else total = 536069888L;
                        InputStream in = c.getInputStream();
                        FileOutputStream out = new FileOutputStream(tmp, resume);
                        byte[] buf = new byte[1 << 16];
                        long got = have;
                        int lastPct = -1;
                        long lastT = 0;
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            got += n;
                            long now = System.currentTimeMillis();
                            int pct = (int) (got * 100 / total);
                            if (pct != lastPct && now - lastT > 300) {
                                lastPct = pct; lastT = now;
                                emit("dl", "{\"pct\":" + pct + ",\"mb\":" + (got / 1048576) + ",\"total\":" + (total / 1048576) + "}");
                            }
                        }
                        out.close(); in.close();
                        if (got < total - 1048576) throw new Exception("download incomplete: " + got + "/" + total);
                        if (dst.exists()) dst.delete();
                        if (!tmp.renameTo(dst)) throw new Exception("rename failed");
                        emit("dl", "{\"pct\":100,\"done\":true,\"mb\":" + (got / 1048576) + "}");
                    } catch (final Exception e) {
                        emit("dl", "{\"pct\":-1,\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}");
                    } finally {
                        dlRunning = false;
                    }
                }
            }).start();
            return "started";
        }

        @JavascriptInterface
        public String transcribeChunk(final String pcmB64, final String lang, final String prompt) {
            if (!tryLoadEngine()) return "{\"error\":\"engine missing\"}";
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        byte[] bytes = Base64.decode(pcmB64, Base64.NO_WRAP);
                        ByteBuffer bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
                        float[] pcm = new float[bytes.length / 4];
                        for (int i = 0; i < pcm.length; i++) pcm[i] = bb.getFloat();
                        String json = FaEngine.transcribeChunk(pcm, pcm.length, lang, prompt);
                        emit("chunk", json == null ? "{\"error\":\"null result\"}" : json);
                    } catch (final Exception e) {
                        emit("chunk", "{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}");
                    }
                }
            }).start();
            return "started";
        }

        @JavascriptInterface
        public boolean exportText(final String name, final String content) {
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    cv.put(MediaStore.MediaColumns.MIME_TYPE,
                            name.endsWith(".srt") ? "application/x-subrip"
                            : name.endsWith(".html") ? "text/html" : "text/plain");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri == null) return false;
                    FileOutputStream os = (FileOutputStream) getContentResolver().openOutputStream(uri);
                    os.write(content.getBytes("UTF-8"));
                    os.close();
                } else {
                    File dir = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
                    if (dir == null) dir = getFilesDir();
                    File f = new File(dir, name);
                    FileOutputStream os = new FileOutputStream(f);
                    os.write(content.getBytes("UTF-8"));
                    os.close();
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(MainActivity.this, "فایل خروجی ذخیره شد: " + name, Toast.LENGTH_SHORT).show();
                    }
                });
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    }
}