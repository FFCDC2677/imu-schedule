package cn.imu.schedule;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.Calendar;
import java.util.Locale;
import java.util.UUID;

public class JwxtImportActivity extends Activity {
    private static final String IMU_CURRICULUM_URL = "https://jwxt.imu.edu.cn/student/courseSelect/thisSemesterCurriculum/index";
    private static final String IMU_EXAM_URL = "https://jwxt.imu.edu.cn/student/examinationManagement/examPlan/index";
    private static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    private String[] semLabels;
    private String[] semCodes;

    /** 根据当前系统年份与月份动态生成近期学期选项，跨年无需更新代码 */
    private void initDynamicSemesters() {
        Calendar cal = Calendar.getInstance();
        int year = cal.get(Calendar.YEAR);
        int month = cal.get(Calendar.MONTH) + 1; // 1..12
        // 8月~次年1月属于秋季学期(第1学期)，2月~7月属于春季学期(第2学期)
        int curFallStartYear = (month >= 8) ? year : (year - 1);
        boolean isCurSpring = (month >= 2 && month <= 7);

        if (isCurSpring) {
            int y = curFallStartYear;
            semLabels = new String[]{
                    (y + 1) + "春 (" + (y % 100) + "-" + ((y + 1) % 100) + "-2)",
                    y + "秋 (" + (y % 100) + "-" + ((y + 1) % 100) + "-1)",
                    (y + 1) + "秋 (" + ((y + 1) % 100) + "-" + ((y + 2) % 100) + "-1)",
                    y + "春 (" + ((y - 1) % 100) + "-" + (y % 100) + "-2)"
            };
            semCodes = new String[]{
                    y + "-" + (y + 1) + "-2-2",
                    y + "-" + (y + 1) + "-1-2",
                    (y + 1) + "-" + (y + 2) + "-1-2",
                    (y - 1) + "-" + y + "-2-2"
            };
        } else {
            int y = curFallStartYear;
            semLabels = new String[]{
                    y + "秋 (" + (y % 100) + "-" + ((y + 1) % 100) + "-1)",
                    (y + 1) + "春 (" + (y % 100) + "-" + ((y + 1) % 100) + "-2)",
                    (y - 1) + "秋 (" + ((y - 1) % 100) + "-" + (y % 100) + "-1)",
                    y + "春 (" + ((y - 1) % 100) + "-" + (y % 100) + "-2)"
            };
            semCodes = new String[]{
                    y + "-" + (y + 1) + "-1-2",
                    y + "-" + (y + 1) + "-2-2",
                    (y - 1) + "-" + y + "-1-2",
                    (y - 1) + "-" + y + "-2-2"
            };
        }
    }

    private WebView webView;
    private EditText urlInput;
    private ProgressBar progressBar;
    private Button uaToggleBtn;
    private Button grabBtn;
    private Spinner semSpinner;
    private boolean desktopMode = true;
    private boolean isExamMode = false;
    private String mobileUa = "";
    private boolean extracting = false;
    private String activeExtractNonce = null;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable timeoutTask;

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    /**
     * 严格校验内蒙古大学官方域名：
     * 1. 拒绝反斜杠、控制字符和 userinfo (@)，防范 android.net.Uri 与 Chromium 解析差异绕过；
     * 2. 双重校验 android.net.Uri 与 java.net.URI 解析出的 host 完全一致且为 imu.edu.cn 或 *.imu.edu.cn；
     * 3. 登录与教务主页面默认仅允许 HTTPS，杜绝明文泄露学号与密码。
     */
    static boolean isAllowedImuUrl(String url, boolean requireHttps) {
        if (url == null || url.isEmpty()) return false;
        if (url.indexOf('\\') >= 0 || url.indexOf('\r') >= 0 || url.indexOf('\n') >= 0) return false;
        try {
            Uri uri = Uri.parse(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) return false;
            if (uri.getUserInfo() != null) return false;
            String sl = scheme.toLowerCase(Locale.ROOT);
            if (requireHttps) {
                if (!"https".equals(sl)) return false;
            } else {
                if (!"https".equals(sl) && !"http".equals(sl)) return false;
            }
            URI jUri = new URI(url);
            if (jUri.getUserInfo() != null) return false;
            String jHost = jUri.getHost();
            if (jHost == null || !host.equalsIgnoreCase(jHost)) return false;
            String h = host.toLowerCase(Locale.ROOT);
            if (!h.matches("^[a-z0-9.-]+$")) return false;
            return h.equals("imu.edu.cn") || h.endsWith(".imu.edu.cn");
        } catch (Exception e) {
            return false;
        }
    }

    private static String upgradeToHttpsIfImuHttp(String url) {
        if (url != null && url.regionMatches(true, 0, "http://", 0, 7)) {
            String upgraded = "https://" + url.substring(7);
            if (isAllowedImuUrl(upgraded, true)) return upgraded;
        }
        return null;
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 防止教务登录页被系统最近任务缩略图或截屏录屏泄露账号密码
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        initDynamicSemesters();
        isExamMode = "exam".equals(getIntent().getStringExtra("mode"));
        String startUrl = isExamMode ? IMU_EXAM_URL : IMU_CURRICULUM_URL;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F8FAFC"));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.WHITE);
        topBar.setPadding(dp(8), dp(8), dp(8), dp(8));
        topBar.setElevation(dp(2));

        Button backBtn = makeFlatBtn("返回", "#1E293B", "#F1F5F9");
        backBtn.setOnClickListener(v -> {
            if (webView != null && webView.canGoBack()) webView.goBack();
            else finish();
        });
        topBar.addView(backBtn);

        urlInput = new EditText(this);
        urlInput.setText(startUrl);
        urlInput.setSingleLine(true);
        urlInput.setTextSize(12.5f);
        urlInput.setTextColor(Color.parseColor("#1E293B"));
        urlInput.setPadding(dp(10), dp(6), dp(10), dp(6));
        urlInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            urlInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        GradientDrawable urlBg = new GradientDrawable();
        urlBg.setColor(Color.parseColor("#F1F5F9"));
        urlBg.setCornerRadius(dp(16));
        urlInput.setBackground(urlBg);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        urlLp.setMargins(dp(6), 0, dp(6), 0);
        urlInput.setLayoutParams(urlLp);
        urlInput.setOnEditorActionListener((v, actionId, event) -> {
            boolean isGo = actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN);
            if (!isGo) return false;
            String u = urlInput.getText().toString().trim();
            if (u.regionMatches(true, 0, "http://", 0, 7)) {
                u = "https://" + u.substring(7);
            } else if (!u.regionMatches(true, 0, "https://", 0, 8)) {
                u = "https://" + u;
            }
            if (!isAllowedImuUrl(u, true)) {
                Toast.makeText(this, "安全限制：仅允许通过 HTTPS 访问内大官方域名 (*.imu.edu.cn)", Toast.LENGTH_SHORT).show();
                return true;
            }
            if (webView != null) webView.loadUrl(u);
            return true;
        });
        topBar.addView(urlInput);

        uaToggleBtn = makeFlatBtn("电脑版", "#4F7CF6", "#EEF2FF");
        uaToggleBtn.setOnClickListener(v -> {
            desktopMode = !desktopMode;
            if (webView != null) {
                webView.getSettings().setUserAgentString(desktopMode ? DESKTOP_UA : mobileUa);
                uaToggleBtn.setText(desktopMode ? "电脑版" : "手机版");
                webView.reload();
            }
        });
        topBar.addView(uaToggleBtn);

        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
        root.addView(progressBar);

        WebView.setWebContentsDebuggingEnabled(false);
        webView = new WebView(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // 阻止系统/第三方输入法自动填充服务采集教务账号密码
            webView.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setAllowFileAccessFromFileURLs(false);
        ws.setAllowUniversalAccessFromFileURLs(false);
        ws.setGeolocationEnabled(false);
        ws.setSaveFormData(false);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        mobileUa = ws.getUserAgentString();
        ws.setUserAgentString(DESKTOP_UA);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, false);

        webView.addJavascriptInterface(new JwxtBridge(), "JwxtBridge");
        webView.setWebViewClient(new WebViewClient() {
            private boolean handleNav(WebView view, String target) {
                if (isAllowedImuUrl(target, true)) return false;
                String upgraded = upgradeToHttpsIfImuHttp(target);
                if (upgraded != null) {
                    view.loadUrl(upgraded);
                    return true;
                }
                Toast.makeText(JwxtImportActivity.this, "已拦截非内大官方 HTTPS 域名跳转", Toast.LENGTH_SHORT).show();
                return true;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String target = request != null && request.getUrl() != null ? request.getUrl().toString() : "";
                return handleNav(view, target);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleNav(view, url);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request != null ? request.getUrl() : null;
                if (u == null) return null;
                String s = u.toString();
                if (s.startsWith("data:") || s.startsWith("blob:") || s.startsWith("about:")) return null;
                if (isAllowedImuUrl(s, true)) return null;
                // 拦截页面内指向外部域名的脚本/埋点/图片，防止潜在第三方追踪或凭据泄露
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
                runOnUiThread(() -> Toast.makeText(
                        JwxtImportActivity.this,
                        "SSL 证书校验失败，已终止连接以保护账号安全",
                        Toast.LENGTH_LONG
                ).show());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url != null) urlInput.setText(url);
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
                progressBar.setVisibility(newProgress >= 100 ? ProgressBar.GONE : ProgressBar.VISIBLE);
            }
        });

        root.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(Color.WHITE);
        bottomBar.setPadding(dp(10), dp(10), dp(12), dp(14));
        bottomBar.setElevation(dp(8));

        if (!isExamMode) {
            semSpinner = new Spinner(this);
            ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, semLabels);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            semSpinner.setAdapter(adapter);
            LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
            spLp.setMargins(0, 0, dp(8), 0);
            semSpinner.setLayoutParams(spLp);
            bottomBar.addView(semSpinner);
        } else {
            TextView tip = new TextView(this);
            tip.setText("直连内大教务 · 仅本地提取考试\n登录看到时间轴后点右侧导入");
            tip.setTextSize(12);
            tip.setTextColor(Color.parseColor("#475569"));
            bottomBar.addView(tip, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        grabBtn = new Button(this);
        grabBtn.setText(isExamMode ? "一键导入考试" : "一键导入课表");
        grabBtn.setTextColor(Color.WHITE);
        grabBtn.setTextSize(13.5f);
        grabBtn.setAllCaps(false);
        grabBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        GradientDrawable grabBg = new GradientDrawable();
        grabBg.setColor(Color.parseColor("#4F7CF6"));
        grabBg.setCornerRadius(dp(20));
        grabBtn.setBackground(grabBg);
        grabBtn.setOnClickListener(v -> triggerExtract());
        bottomBar.addView(grabBtn);

        root.addView(bottomBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        webView.loadUrl(startUrl);
    }

    private Button makeFlatBtn(String text, String fgHex, String bgHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setMinimumHeight(dp(34));
        b.setMinHeight(dp(34));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(16));
        b.setBackground(bg);
        return b;
    }

    private void resetGrabButton() {
        extracting = false;
        activeExtractNonce = null;
        if (timeoutTask != null) {
            handler.removeCallbacks(timeoutTask);
            timeoutTask = null;
        }
        if (grabBtn != null) {
            grabBtn.setEnabled(true);
            grabBtn.setText(isExamMode ? "一键导入考试" : "一键导入课表");
        }
    }

    private void triggerExtract() {
        if (extracting || webView == null) return;
        String curUrl = webView.getUrl();
        if (!isAllowedImuUrl(curUrl, true)) {
            Toast.makeText(this, "请先在内大官方教务页面登录后再导入", Toast.LENGTH_SHORT).show();
            return;
        }
        extracting = true;
        final String nonce = UUID.randomUUID().toString();
        activeExtractNonce = nonce;
        grabBtn.setEnabled(false);
        grabBtn.setText("正在获取...");

        if (timeoutTask != null) handler.removeCallbacks(timeoutTask);
        timeoutTask = () -> {
            if (extracting && nonce.equals(activeExtractNonce) && !isFinishing() && !isDestroyed()) {
                resetGrabButton();
                new AlertDialog.Builder(JwxtImportActivity.this)
                        .setTitle("获取超时")
                        .setMessage("教务响应超时，请确认已登录后重试。")
                        .setPositiveButton("知道了", null)
                        .show();
            }
        };
        handler.postDelayed(timeoutTask, 12000);

        if (isExamMode) {
            webView.evaluateJavascript(buildExamExtractorJs(nonce), null);
        } else {
            int idx = Math.max(0, Math.min(semCodes.length - 1, semSpinner.getSelectedItemPosition()));
            String code = semCodes[idx];
            if (code == null || !code.matches("^[0-9-]+$")) code = "";
            webView.evaluateJavascript(buildImuExtractorJs(code, nonce), null);
        }
    }

    private String buildExamExtractorJs(String nonce) {
        return "(function(){" +
                "var __N=" + JSONObject.quote(nonce) + ";" +
                "try{" +
                "  var out=[];var seen={};var dbg=[];" +
                "  function pad(n){return n<10?'0'+n:String(n);}" +
                "  function normDate(s){var m=String(s||'').match(/(20\\d{2})[-/.年](\\d{1,2})[-/.月](\\d{1,2})/);return m?(m[1]+'-'+pad(+m[2])+'-'+pad(+m[3])):'';}" +
                "  function normTime(s){var m=String(s||'').match(/(\\d{1,2}:\\d{2})\\s*[-~至到]\\s*(\\d{1,2}:\\d{2})/);if(m)return m[1]+'-'+m[2];var m2=String(s||'').match(/(\\d{1,2}:\\d{2})/);return m2?m2[1]:'';}" +
                "  function cleanCourseTitle(raw){var s=String(raw||'').replace(/\\s+/g,' ').trim();s=s.replace(/^[（(][^）)]+[）)]\\s*/,'');return s.trim();}" +
                "  function addExam(it){" +
                "    if(!it||!it.name||!it.date)return;" +
                "    var name=cleanCourseTitle(it.name);" +
                "    if(name.length<2||/\\?{2,}/.test(name))return;" +
                "    var k=name+'|'+it.date+'|'+(it.time||'');" +
                "    if(seen[k])return;seen[k]=1;" +
                "    out.push({name:name.slice(0,36),date:it.date,time:String(it.time||'').trim(),room:String(it.room||'').trim(),seat:String(it.seat||'').trim(),note:String(it.note||'期末考试').trim()});" +
                "  }" +
                "  function parseCardText(titleHint, fullTxt){" +
                "    var txt=String(fullTxt||'').replace(/\\r/g,'');" +
                "    var d=normDate(txt);" +
                "    if(!d)return;" +
                "    var time=normTime(txt);" +
                "    var name=titleHint||'';" +
                "    if(!name){" +
                "      var mT=txt.match(/[（(][0-9A-Za-z\\-_]+[）)]\\s*([^\\n]+)/);" +
                "      if(mT)name=mT[1];" +
                "      else{" +
                "        var lines=txt.split('\\n').map(function(x){return x.trim();}).filter(Boolean);" +
                "        name=lines.find(function(l){return l.length>=2&&!/^(考试名称|考试时间|地点|座位号|准考证号|考试提示|20\\d{6})/.test(l);})||'';" +
                "      }" +
                "    }" +
                "    var mRoom=txt.match(/地点\\s*[：:][ \\t\\u00A0\\u3000]*([^\\n]+)/);" +
                "    var room=mRoom?mRoom[1].replace(/\\s+/g,' ').trim():'';" +
                "    var mSeat=txt.match(/(?:座位号?|座号)\\s*[：:][ \\t\\u00A0\\u3000]*([A-Za-z0-9\\-]+)号?/);" +
                "    if(!mSeat){var mS2=txt.match(/(?:座位号?|座号)\\s*[：:]?[ \\t\\u00A0\\u3000]*\\n[ \\t\\u00A0\\u3000]*([A-Za-z0-9\\-]+)号?(?=\\s|$)/);if(mS2&&!/^20\\d{6}/.test(mS2[1])&&!/^\\d{4}-\\d{2}/.test(mS2[1]))mSeat=mS2;}" +
                "    if(!mSeat){var mS3=txt.match(/(?:座位号?|座号)[ \\t\\u00A0\\u3000]+([A-Za-z0-9\\-]+)号?(?=\\s|$)/);if(mS3&&!/^20\\d{6}/.test(mS3[1]))mSeat=mS3;}" +
                "    var seat=mSeat?mSeat[1].trim():'';" +
                "    var mType=txt.match(/考试名称[：:]\\s*([^\\n]+)/);" +
                "    var note=mType?mType[1].trim():'教务导入';" +
                "    addExam({name:name,date:d,time:time,room:room,seat:seat,note:note});" +
                "  }" +
                "  function scanDoc(doc){" +
                "    if(!doc)return;" +
                "    var boxes=doc.querySelectorAll('.widget-box, .timeline-item');" +
                "    dbg.push('B:'+boxes.length);" +
                "    for(var i=0;i<boxes.length;i++){" +
                "      var b=boxes[i];" +
                "      var hdr=b.querySelector('.widget-header, .widget-title, h4, h5');" +
                "      var titleHint=hdr?(hdr.innerText||'').replace(/\\s+/g,' ').trim():'';" +
                "      parseCardText(titleHint, b.innerText||'');" +
                "    }" +
                "    if(out.length===0){" +
                "      var bodyTxt=(doc.body&&doc.body.innerText)?doc.body.innerText:'';" +
                "      var parts=bodyTxt.split(/(?=[（(][0-9]{5,}[-_0-9A-Za-z]*[）)])/);" +
                "      for(var p=0;p<parts.length;p++){parseCardText('',parts[p]);}" +
                "      dbg.push('TXT:'+out.length);" +
                "    }" +
                "  }" +
                "  scanDoc(document);" +
                "  var frms=document.querySelectorAll('iframe');" +
                "  for(var f=0;f<frms.length;f++){try{scanDoc(frms[f].contentDocument);}catch(e){}}" +
                "  var detectedStart='';try{var allTxt=(document.body&&document.body.innerText)?document.body.innerText:'';" +
                "  var mw=allTxt.match(/考试时间[：:]\\s*(\\d{1,2})\\s*周\\s*(20\\d{2})[-/.年](\\d{1,2})[-/.月](\\d{1,2})/);if(mw){var wkNum=+mw[1];if(wkNum>=1&&wkNum<=25){var dt=new Date(+mw[2],+mw[3]-1,+mw[4]);var wd=dt.getDay();var toMon=(wd===0?-6:1-wd);dt.setDate(dt.getDate()+toMon-(wkNum-1)*7);detectedStart=dt.getFullYear()+'-'+pad(dt.getMonth()+1)+'-'+pad(dt.getDate());}}}catch(e){}" +
                "  JwxtBridge.onExtracted(__N, JSON.stringify({items:out,startDate:detectedStart}), dbg.join(' | '));" +
                "}catch(err){JwxtBridge.onError(__N, String(err&&err.message?err.message:err));}" +
                "})();";
    }

    private String buildImuExtractorJs(String planCode, String nonce) {
        return "(async function(){" +
                "var __N=" + JSONObject.quote(nonce) + ";" +
                "try{" +
                "  var out=[];var seen={};" +
                "  function addItem(it){if(!it||!it.name)return;var k=[it.name,it.day,it.start,it.end,it.room,(it.weeks||[]).join(',')].join('|');if(seen[k])return;seen[k]=1;out.push(it);}" +
                "  function parseBitWeeks(cw,desc){" +
                "    var wks=[];if(cw&&typeof cw==='string'){for(var i=0;i<cw.length;i++){if(cw.charAt(i)==='1')wks.push(i+1);}}" +
                "    if(wks.length)return wks;" +
                "    if(desc&&typeof desc==='string'){var odd=/单/.test(desc),even=/双/.test(desc),set={};var parts=desc.replace(/[周第()（）单双上课]/g,'').split(/[,，、;；]/);for(var p=0;p<parts.length;p++){var s=parts[p].trim();var m=s.match(/^(\\d+)\\s*[-~到至]\\s*(\\d+)$/);if(m){for(var w=+m[1];w<=Math.min(24,+m[2]);w++){if(odd&&w%2===0)continue;if(even&&w%2===1)continue;set[w]=1;}}else if(/^\\d+$/.test(s)){var w2=+s;if(w2>=1&&w2<=24)set[w2]=1;}}wks=Object.keys(set).map(Number).sort(function(a,b){return a-b;});}" +
                "    return wks.length?wks:[1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16];" +
                "  }" +
                "  function cleanRoom(tp){var b=String(tp.teachingBuildingName||'').trim(),r=String(tp.classroomName||'').trim();if(r&&b&&r.indexOf(b)>=0)return r;return (b+r).trim();}" +
                "  function parseUrpJson(d){" +
                "    if(!d||typeof d!=='object')return;var groups=[];" +
                "    if(Array.isArray(d.dateList)){for(var i=0;i<d.dateList.length;i++){var sl=d.dateList[i].selectCourseList;if(Array.isArray(sl))groups=groups.concat(sl);}}" +
                "    if(Array.isArray(d.xkxx)){for(var j=0;j<d.xkxx.length;j++){var obj=d.xkxx[j];if(obj&&typeof obj==='object'){groups=groups.concat(Object.keys(obj).map(function(k){return obj[k];}));}}}" +
                "    for(var g=0;g<groups.length;g++){var c=groups[g];if(!c)continue;var name=String(c.courseName||c.kcm||'').trim();if(!name)continue;var teacher=String(c.attendClassTeacher||c.jsm||'').replace(/\\*/g,'').trim();var tps=c.timeAndPlaceList||[];for(var t=0;t<tps.length;t++){var tp=tps[t];var day=Number(tp.classDay||tp.skxq||0);var start=Number(tp.classSessions||tp.skjc||0);var step=Number(tp.continuingSession||tp.cxjc||2);if(day<1||day>7||start<1||start>11)continue;addItem({name:name,day:day,start:start,end:Math.min(11,start+Math.max(1,step)-1),weeks:parseBitWeeks(tp.classWeek,tp.weekDescription),room:cleanRoom(tp),teacher:teacher});}}" +
                "  }" +
                "  var debugLog=[];var apiBase=location.origin+'/student/courseSelect/thisSemesterCurriculum/ajaxStudentSchedule/';" +
                "  var attempts=[" +
                "    {url:apiBase+'callback',opt:{method:'POST',credentials:'include',headers:{'content-type':'application/x-www-form-urlencoded; charset=UTF-8','x-requested-with':'XMLHttpRequest'},body:'&planCode=" + planCode + "'}}," +
                "    {url:apiBase+'callback',opt:{method:'POST',credentials:'include',headers:{'content-type':'application/x-www-form-urlencoded; charset=UTF-8','x-requested-with':'XMLHttpRequest'},body:''}}," +
                "    {url:apiBase+'curr/callback',opt:{method:'GET',credentials:'include',headers:{'x-requested-with':'XMLHttpRequest'}}}" +
                "  ];" +
                "  for(var a=0;a<attempts.length&&out.length===0;a++){try{var resp=await fetch(attempts[a].url,attempts[a].opt);var txt=await resp.text();debugLog.push('A'+a+':'+resp.status);if(txt&&txt.trim().charAt(0)==='{'){parseUrpJson(JSON.parse(txt));}}catch(fe){debugLog.push('A'+a+':ERR');}}" +
                "  var detectedStart='';try{function pad2(n){return n<10?'0'+n:String(n);}var pageTxt='';try{pageTxt+=(window.top&&window.top.document&&window.top.document.body?window.top.document.body.innerText:'');}catch(e){}try{pageTxt+=' '+(document.body?document.body.innerText:'');}catch(e){}" +
                "  var wm=pageTxt.match(/(?:当前为?|现在是?|本学期当前)\\s*第\\s*(\\d{1,2})\\s*教学?周/);if(wm){var curWk=+wm[1];if(curWk>=1&&curWk<=25){var now=new Date();var wd=now.getDay();var toMon=(wd===0?-6:1-wd);var st=new Date(now.getFullYear(),now.getMonth(),now.getDate()+toMon-(curWk-1)*7);detectedStart=st.getFullYear()+'-'+pad2(st.getMonth()+1)+'-'+pad2(st.getDate());}}}catch(e){}" +
                "  JwxtBridge.onExtracted(__N, JSON.stringify({items:out,startDate:detectedStart,planCode:'" + planCode + "'}), debugLog.join(' | '));" +
                "}catch(err){JwxtBridge.onError(__N, String(err&&err.message?err.message:err));}" +
                "})();";
    }

    private static boolean hasValidItems(String json) {
        if (json == null || json.length() < 2) return false;
        try {
            String trimmed = json.trim();
            if (trimmed.startsWith("[")) {
                return new JSONArray(trimmed).length() > 0;
            }
            JSONObject obj = new JSONObject(trimmed);
            JSONArray items = obj.optJSONArray("items");
            return items != null && items.length() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    public class JwxtBridge {
        @JavascriptInterface
        public void onExtracted(final String nonce, final String json, final String debugInfo) {
            runOnUiThread(() -> {
                if (!extracting || activeExtractNonce == null || !activeExtractNonce.equals(nonce)) return;
                if (isFinishing() || isDestroyed() || webView == null || !isAllowedImuUrl(webView.getUrl(), true)) return;
                resetGrabButton();
                if (!hasValidItems(json)) {
                    String msg = isExamMode
                            ? "未在当前页面识别到考试时间轴卡片，请确认已切到「时间轴模式」并加载出考试列表后再点导入。\n\n调试：" + debugInfo
                            : "请确认已登录内大教务并选择了正确的学期。\n\n调试：" + debugInfo;
                    new AlertDialog.Builder(JwxtImportActivity.this)
                            .setTitle(isExamMode ? "未获取到考试安排" : "未获取到该学期课程")
                            .setMessage(msg)
                            .setPositiveButton("我知道了", null)
                            .show();
                    return;
                }
                Intent res = new Intent();
                res.putExtra(isExamMode ? "exams_json" : "courses_json", json);
                setResult(RESULT_OK, res);
                finish();
            });
        }

        @JavascriptInterface
        public void onError(final String nonce, final String errMsg) {
            runOnUiThread(() -> {
                if (!extracting || activeExtractNonce == null || !activeExtractNonce.equals(nonce)) return;
                if (isFinishing() || isDestroyed() || webView == null || !isAllowedImuUrl(webView.getUrl(), true)) return;
                resetGrabButton();
                new AlertDialog.Builder(JwxtImportActivity.this)
                        .setTitle("解析出错")
                        .setMessage(errMsg != null ? errMsg : "未知错误")
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView != null && webView.canGoBack()) {
            webView.goBack();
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
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        timeoutTask = null;
        extracting = false;
        activeExtractNonce = null;
        if (webView != null) {
            // 退出导入页时自动清理表单记录、缓存和历史，不留账号密码痕迹
            webView.clearFormData();
            webView.clearHistory();
            webView.clearCache(true);
            webView.onPause();
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) parent.removeView(webView);
            webView.stopLoading();
            webView.removeJavascriptInterface("JwxtBridge");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
