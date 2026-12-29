package cn.imu.schedule;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.Display;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebViewDatabase;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final String APP_ENTRY_URL = "file:///android_asset/index.html";
    private static final String APP_ASSET_PREFIX = "file:///android_asset/";
    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_JWXT_IMPORT = 1002;
    private static final int REQ_EXAM_IMPORT = 1003;
    private static final int MAX_BACKUP_BYTES = 12 * 1024 * 1024;

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private final AtomicBoolean calSyncRunning = new AtomicBoolean(false);
    // 区分“跳转到教务导入页/系统文件选择器”与“真正切出 App 后台”
    private boolean launchingInternalActivity = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestHighRefreshRate();
        // 冷启动时兜底清理上次可能异常退出残留的教务登录态（绝不影响 file:// 下的本地课表）
        clearImuWebSession(this, null);

        WebView.setWebContentsDebuggingEnabled(false);
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#EEF1FB"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        setContentView(webView);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(false);
        s.setBlockNetworkImage(true);
        // 严格安全加固：本地离线页禁止跨源/本地文件任意读取、定位与表单密码保存
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setGeolocationEnabled(false);
        s.setSaveFormData(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setTextZoom(100);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
        // 锁定主 WebView 仅加载本地内置页面，阻断一切外部跳转与网络子资源请求
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request != null ? request.getUrl() : null;
                return u == null || !APP_ENTRY_URL.equals(u.toString());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !APP_ENTRY_URL.equals(url);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request != null ? request.getUrl() : null;
                String sUrl = u != null ? u.toString() : "";
                if (sUrl.startsWith(APP_ASSET_PREFIX) || sUrl.startsWith("data:") || sUrl.startsWith("blob:")) {
                    return null;
                }
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = cb;
                launchingInternalActivity = true;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    launchingInternalActivity = false;
                    filePathCallback = null;
                    Toast.makeText(MainActivity.this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }
        });

        webView.loadUrl(APP_ENTRY_URL);
    }

    /**
     * 精准清除教务系统登录态（Cookie / HTTP认证 / 缓存 / *.imu.edu.cn WebStorage），
     * 绝不删除 file:// 域下的本地课表与设置数据。
     */
    static void clearImuWebSession(Context ctx, WebView targetWebView) {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
        } catch (Exception ignored) {
        }
        try {
            WebStorage ws = WebStorage.getInstance();
            ws.getOrigins((Map origins) -> {
                if (origins == null) return;
                for (Object keyObj : origins.keySet()) {
                    if (!(keyObj instanceof String)) continue;
                    String origin = (String) keyObj;
                    if (isImuOrigin(origin)) {
                        try {
                            ws.deleteOrigin(origin);
                        } catch (Exception ignored) {
                        }
                    }
                }
            });
        } catch (Exception ignored) {
        }
        if (ctx != null) {
            try {
                WebViewDatabase db = WebViewDatabase.getInstance(ctx);
                if (db != null) {
                    db.clearHttpAuthUsernamePassword();
                    db.clearFormData();
                }
            } catch (Exception ignored) {
            }
        }
        if (targetWebView != null) {
            try {
                targetWebView.clearCache(true);
                targetWebView.clearFormData();
                targetWebView.clearHistory();
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean isImuOrigin(String origin) {
        if (origin == null || origin.isEmpty()) return false;
        try {
            URI u = new URI(origin);
            String host = u.getHost();
            if (host == null) return false;
            String h = host.toLowerCase(Locale.ROOT);
            return "imu.edu.cn".equals(h) || h.endsWith(".imu.edu.cn");
        } catch (Exception e) {
            return false;
        }
    }

    private void requestHighRefreshRate() {
        try {
            Window w = getWindow();
            if (w == null) return;
            Display display = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    ? getDisplay()
                    : getWindowManager().getDefaultDisplay();
            if (display == null) return;
            Display.Mode current = display.getMode();
            Display.Mode best = current;
            for (Display.Mode m : display.getSupportedModes()) {
                if (m.getPhysicalWidth() == current.getPhysicalWidth()
                        && m.getPhysicalHeight() == current.getPhysicalHeight()
                        && m.getRefreshRate() > best.getRefreshRate()) {
                    best = m;
                }
            }
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.preferredDisplayModeId = best.getModeId();
            lp.preferredRefreshRate = best.getRefreshRate();
            w.setAttributes(lp);
        } catch (Exception ignored) {
        }
    }

    private static String sanitizeFilename(String raw) {
        String name = raw == null ? "内大课表备份.json" : raw.trim();
        name = name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_");
        while (name.contains("..")) name = name.replace("..", "_");
        if (name.isEmpty()) name = "内大课表备份.json";
        String lower = name.toLowerCase(Locale.ROOT);
        String ext;
        String base;
        if (lower.endsWith(".ics")) {
            ext = ".ics";
            base = name.substring(0, name.length() - 4);
        } else if (lower.endsWith(".json")) {
            ext = ".json";
            base = name.substring(0, name.length() - 5);
        } else {
            ext = ".json";
            base = name;
        }
        base = base.replaceAll("^\\.+|\\.+$", "").trim();
        if (base.isEmpty()) base = "内大课表备份";
        int maxBase = 80 - ext.length();
        if (base.length() > maxBase) base = base.substring(0, maxBase);
        return base + ext;
    }

    private static String sanitizeMime(String mime, String safeName) {
        if (safeName.endsWith(".ics")) return "text/calendar";
        if (safeName.endsWith(".json")) return "application/json";
        return (mime != null && !mime.trim().isEmpty()) ? mime.trim() : "application/octet-stream";
    }

    public class AndroidBridge {
        @JavascriptInterface
        public boolean isAndroidApp() { return true; }

        @JavascriptInterface
        public void openJwxtImporter() {
            runOnUiThread(() -> {
                launchingInternalActivity = true;
                Intent intent = new Intent(MainActivity.this, JwxtImportActivity.class);
                intent.putExtra("mode", "schedule");
                startActivityForResult(intent, REQ_JWXT_IMPORT);
            });
        }

        @JavascriptInterface
        public void openExamImporter() {
            runOnUiThread(() -> {
                launchingInternalActivity = true;
                Intent intent = new Intent(MainActivity.this, JwxtImportActivity.class);
                intent.putExtra("mode", "exam");
                startActivityForResult(intent, REQ_EXAM_IMPORT);
            });
        }

        @JavascriptInterface
        public void clearJwxtSession() {
            runOnUiThread(() -> {
                clearImuWebSession(MainActivity.this, webView);
                Toast.makeText(MainActivity.this, "已清除教务登录态与缓存（本地课表不受影响）", Toast.LENGTH_SHORT).show();
            });
        }

        @JavascriptInterface
        public void setPrivacyScreenEnabled(final boolean enabled) {
            runOnUiThread(() -> {
                try {
                    Window w = getWindow();
                    if (w == null) return;
                    if (enabled) {
                        w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    } else {
                        w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    }
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public void setStatusBarStyle(final String colorHex, final boolean lightIcons) {
            runOnUiThread(() -> {
                try {
                    Window w = getWindow();
                    w.setStatusBarColor(Color.parseColor(colorHex));
                    w.setNavigationBarColor(lightIcons ? Color.parseColor("#E6ECF8") : Color.parseColor("#0F172A"));
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowInsetsController ctrl = w.getInsetsController();
                        if (ctrl != null) {
                            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                            ctrl.setSystemBarsAppearance(lightIcons ? mask : 0, mask);
                        }
                    } else {
                        int flags = w.getDecorView().getSystemUiVisibility();
                        if (lightIcons) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                        w.getDecorView().setSystemUiVisibility(flags);
                    }
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public String getCachedCalendarsJson() {
            return SchoolCalendarSync.getCachedListJson(MainActivity.this);
        }

        @JavascriptInterface
        public String getCachedCalendarImage(final String id) {
            return SchoolCalendarSync.getCalendarDataUrl(MainActivity.this, id);
        }

        @JavascriptInterface
        public boolean deleteCachedCalendar(final String id) {
            return SchoolCalendarSync.deleteCalendar(MainActivity.this, id);
        }

        @JavascriptInterface
        public void syncSchoolCalendars() {
            if (!calSyncRunning.compareAndSet(false, true)) return;
            final Context appCtx = getApplicationContext();
            new Thread(() -> {
                try {
                    final String resultJson = SchoolCalendarSync.syncOfficial(appCtx);
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed() && webView != null) {
                            final String quoted = JSONObject.quote(resultJson);
                            webView.evaluateJavascript(
                                    "window.onSchoolCalendarSyncResult && window.onSchoolCalendarSyncResult(" + quoted + ");",
                                    null);
                        }
                    });
                } finally {
                    calSyncRunning.set(false);
                }
            }, "imu-cal-sync").start();
        }

        @JavascriptInterface
        public void showNativeToast(final String msg) {
            if (msg == null) return;
            runOnUiThread(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
        }

        @JavascriptInterface
        public boolean saveBackupFile(final String filename, final String content, final String mime) {
            if (content == null) return false;
            final String safeName = sanitizeFilename(filename);
            final String safeMime = sanitizeMime(mime, safeName);
            try {
                byte[] data = content.getBytes(StandardCharsets.UTF_8);
                if (data.length > MAX_BACKUP_BYTES) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "导出内容过大，已取消保存", Toast.LENGTH_SHORT).show());
                    return false;
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, safeMime);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/内大课表");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri != null) {
                        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                            if (os != null) os.write(data);
                        }
                        runOnUiThread(() -> Toast.makeText(MainActivity.this,
                                "已保存到 Download/内大课表/" + safeName, Toast.LENGTH_LONG).show());
                        return true;
                    }
                } else {
                    File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "内大课表");
                    if (!dir.exists()) dir.mkdirs();
                    File out = new File(dir, safeName);
                    try (FileOutputStream fos = new FileOutputStream(out)) { fos.write(data); }
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "已保存到：" + out.getAbsolutePath(), Toast.LENGTH_LONG).show());
                    return true;
                }
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "保存失败，请检查存储空间后重试", Toast.LENGTH_SHORT).show());
            }
            return false;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        launchingInternalActivity = false;
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
                filePathCallback = null;
            }
        } else if (requestCode == REQ_JWXT_IMPORT && resultCode == RESULT_OK && data != null) {
            final String json = data.getStringExtra("courses_json");
            if (json != null && !json.isEmpty() && webView != null) {
                final String quoted = JSONObject.quote(json);
                webView.post(() -> webView.evaluateJavascript(
                        "window.receiveJwxtImport && window.receiveJwxtImport(" + quoted + ");", null));
            }
        } else if (requestCode == REQ_EXAM_IMPORT && resultCode == RESULT_OK && data != null) {
            final String json = data.getStringExtra("exams_json");
            if (json != null && !json.isEmpty() && webView != null) {
                final String quoted = JSONObject.quote(json);
                webView.post(() -> webView.evaluateJavascript(
                        "window.receiveExamImport && window.receiveExamImport(" + quoted + ");", null));
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView != null) {
            webView.evaluateJavascript(
                    "(function(){if(window._closeTopOverlay&&window._closeTopOverlay())return '1';var a=document.getElementById('overlayAppear');if(a&&a.classList.contains('open')){a.classList.remove('open');return '1';}var m=document.querySelector('.sheet-mask.open');if(m){m.classList.remove('open');return '1';}return '0';})();",
                    value -> {
                        if (!"\"1\"".equals(value)) runOnUiThread(MainActivity.this::finish);
                    });
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null) webView.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // 切出 App 后台时自动销毁教务登录态（同次使用内跳去导入课表/考试不受影响）
        if (!launchingInternalActivity) {
            clearImuWebSession(this, null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        launchingInternalActivity = false;
        requestHighRefreshRate();
        if (webView != null) {
            webView.onResume();
            webView.evaluateJavascript("window._onAppResume && window._onAppResume();", null);
        }
    }

    @Override
    protected void onDestroy() {
        clearImuWebSession(this, null);
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        if (webView != null) {
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) parent.removeView(webView);
            webView.stopLoading();
            webView.removeJavascriptInterface("AndroidBridge");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
