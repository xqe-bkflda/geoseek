package com.yg.geoseek;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.net.Uri;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {

    private WebView web;
    private WebView mapweb;   // AI 专用的隐藏百度地图浏览器
    private ValueCallback<Uri[]> filePathCallback;
    private static final int REQ_PICK = 1001;

    /** 后台推理期间持有：防 CPU 进 doze 冻结原生桥线程与 WebView JS 回调。
     *  非计数锁，acquire/release 幂等。 */
    private android.os.PowerManager.WakeLock inferWakeLock;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF0A0C0B));
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 21) {
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
        }
        // 真正 edge-to-edge：内容延伸到状态栏/导航栏后面
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                java.lang.reflect.Method m1 = Window.class.getMethod("setNavigationBarContrastEnforced", boolean.class);
                m1.invoke(w, false);
                java.lang.reflect.Method m2 = Window.class.getMethod("setStatusBarContrastEnforced", boolean.class);
                m2.invoke(w, false);
            }
        } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                java.lang.reflect.Method m = Window.class.getMethod("setDecorFitsSystemWindows", boolean.class);
                m.invoke(w, false);
            } catch (Throwable ignored) {}
        } else {
            w.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
              | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
              | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        setContentView(R.layout.activity_main);

        web = (WebView) findViewById(R.id.web);
        WebSettings st = web.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setDatabaseEnabled(true);
        st.setAllowFileAccess(true);
        st.setAllowContentAccess(true);
        st.setLoadsImagesAutomatically(true);
        st.setMediaPlaybackRequiresUserGesture(false);
        st.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        st.setCacheMode(WebSettings.LOAD_DEFAULT);
        st.setJavaScriptCanOpenWindowsAutomatically(true);
        web.setBackgroundColor(0xFF0A0C0B);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.addJavascriptInterface(new Bridge(), "AndroidGeo");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Throwable ignored) {}
                    return true;
                }
                return false;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) { return true; }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "选择图片"), REQ_PICK);
                } catch (Throwable t) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });
        web.loadUrl("file:///android_asset/ui/index.html");
        initMapBrowser();
        // 主动申请通知权限（Android 13+）；用户可以在系统设置里改
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2001);
            }
        } catch (Throwable ignored) {}
    }

    /** 初始化 AI 专用的隐藏百度地图浏览器。它渲染在屏幕外，用户看不到也点不到，
     *  只通过 mapLoad/mapJs/mapShot 三个桥方法由 AI 驱动。 */
    private void initMapBrowser() {
        try {
            mapweb = (WebView) findViewById(R.id.mapweb);
            if (mapweb == null) return;
            WebSettings ms = mapweb.getSettings();
            ms.setJavaScriptEnabled(true);
            ms.setDomStorageEnabled(true);
            ms.setDatabaseEnabled(true);
            ms.setCacheMode(WebSettings.LOAD_DEFAULT);
            ms.setLoadsImagesAutomatically(true);
            ms.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
            ms.setUserAgentString("Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
            // 关键：软件渲染层，否则被遮挡的 WebView 用硬件层时 draw() 只能拿到空白图
            mapweb.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            // mapweb 在布局里位于主 web 之下（先声明=底层），被不透明主界面完全遮住，
            // 用户看不到也点不到；软件层确保它仍渲染到可被 draw() 截取的位图。
            mapweb.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, String url) { return false; }
                @Override public void onPageFinished(WebView v, String url) {
                    js("window.__mapLoaded && window.__mapLoaded(" + q(String.valueOf(url)) + ")");
                }
            });
        } catch (Throwable t) { mapweb = null; }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_PICK) {
            Uri[] result = null;
            if (res == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    ClipData cd = data.getClipData();
                    List<Uri> list = new ArrayList<Uri>();
                    for (int i = 0; i < cd.getItemCount(); i++) list.add(cd.getItemAt(i).getUri());
                    result = list.toArray(new Uri[0]);
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(result);
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(req, res, data);
    }

    private long lastBackAt = 0;

    @Override
    public void onBackPressed() {
        // 先问前端：有弹层/子页就让它自己收起；前端回 "true" 表示已消费这次返回
        if (web != null) {
            try {
                web.evaluateJavascript(
                    "(function(){try{return window.__geoseekBack&&window.__geoseekBack()?'true':'false'}catch(e){return 'false'}})()",
                    new ValueCallback<String>() {
                        public void onReceiveValue(String v) {
                            if (v != null && v.contains("true")) return; // 前端已收起弹层/回退
                            confirmExit();
                        }
                    });
                return;
            } catch (Throwable ignored) {}
        }
        confirmExit();
    }

    /** 双击返回才退到后台；避免一次返回直接退出应用。 */
    private void confirmExit() {
        long now = System.currentTimeMillis();
        if (now - lastBackAt < 2200) {
            moveTaskToBack(true);
        } else {
            lastBackAt = now;
            Toast.makeText(MainActivity.this, "再按一次返回退出", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        releaseWakeLock();
        super.onDestroy();
    }

    /** JSON 字符串转义（只用于错误消息回传）。 */
    /** 供后台推理服务通知轮次：由 Bridge 更新，Service 读取。 */
    static volatile String sNotifyTitle = "寻地 GeoSeek";
    static volatile String sNotifyText = "准备就绪";
    static volatile int sNotifyRound = 0;

    private static String escaper(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c < 0x20) sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() {
            public void run() {
                try { web.evaluateJavascript(code, null); } catch (Throwable ignored) {}
            }
        });
    }

    /** 持 PARTIAL_WAKE_LOCK：屏幕灭了也保持 CPU 运行，推理线程与 WebView 回调不被 doze 冻住。
     *  非计数锁，重复 acquire 幂等；用 stopNotify() 释放。 */
    private void acquireWakeLock() {
        try {
            if (inferWakeLock == null) {
                android.os.PowerManager pm =
                        (android.os.PowerManager) getSystemService(POWER_SERVICE);
                if (pm == null) return;
                inferWakeLock = pm.newWakeLock(
                        android.os.PowerManager.PARTIAL_WAKE_LOCK, "geoseek:infer");
                inferWakeLock.setReferenceCounted(false);
            }
            if (!inferWakeLock.isHeld()) inferWakeLock.acquire();
        } catch (Throwable ignored) {}
    }

    private void releaseWakeLock() {
        try {
            if (inferWakeLock != null && inferWakeLock.isHeld()) inferWakeLock.release();
        } catch (Throwable ignored) {}
    }

    /** 启动/保持前台通知服务，并按需申请通知权限。 */
    private void startNotify() {
        acquireWakeLock();
        runOnUiThread(new Runnable() { public void run() {
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2002);
                    }
                }
                // 用普通 startService（非前台服务），避免 Android 14 前台服务类型检查崩溃
                Intent i = new Intent(MainActivity.this, InferNotifyService.class);
                startService(i);
            } catch (Throwable ignored) {}
        }});
    }

    private static String q(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append("\"").toString();
    }

    public class Bridge {

        @JavascriptInterface
        public String exifOf(String dataUrl) {
            try {
                File tmp = writeTemp(dataUrl);
                if (tmp == null) return "{}";
                Map<String, String> m = ExifUtil.read(tmp);
                try { tmp.delete(); } catch (Throwable ignored) {}
                JSONObject o = new JSONObject();
                for (Map.Entry<String, String> e : m.entrySet()) {
                    if (e.getValue() != null && !e.getValue().isEmpty()) o.put(e.getKey(), e.getValue());
                }
                return o.toString();
            } catch (Throwable t) {
                return "{}";
            }
        }

        @JavascriptInterface
        public String downscale(String dataUrl, int maxSide) {
            try {
                File tmp = writeTemp(dataUrl);
                if (tmp == null) return "";
                android.graphics.BitmapFactory.Options probe = new android.graphics.BitmapFactory.Options();
                probe.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(tmp.getAbsolutePath(), probe);
                int sample = 1;
                int longest = Math.max(probe.outWidth, probe.outHeight);
                while (longest / sample > maxSide * 2) sample *= 2;
                android.graphics.BitmapFactory.Options op = new android.graphics.BitmapFactory.Options();
                op.inSampleSize = sample;
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeFile(tmp.getAbsolutePath(), op);
                if (bmp == null) { tmp.delete(); return ""; }
                int lw = Math.max(bmp.getWidth(), bmp.getHeight());
                if (lw > maxSide) {
                    float s = (float) maxSide / (float) lw;
                    android.graphics.Bitmap scaled = android.graphics.Bitmap.createScaledBitmap(
                            bmp, Math.max(1, Math.round(bmp.getWidth() * s)),
                            Math.max(1, Math.round(bmp.getHeight() * s)), true);
                    if (scaled != bmp) bmp.recycle();
                    bmp = scaled;
                }
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, bo);
                bmp.recycle();
                tmp.delete();
                return "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
            } catch (Throwable t) {
                return "";
            }
        }

        /** Async HTTP. Replies through window.__netDone(id, payload). */
        @JavascriptInterface
        public void fetch(final String id, final String url, final String method,
                          final String headersJson, final String body, final int timeoutMs) {
            new Thread(new Runnable() {
                public void run() {
                    String out;
                    try {
                        JSONObject h = headersJson == null || headersJson.isEmpty() ? null : new JSONObject(headersJson);
                        out = Net.request(url, method, h, body, timeoutMs <= 0 ? 20000 : timeoutMs);
                    } catch (Throwable t) {
                        out = "{\"ok\":false,\"error\":\"headers\"}";
                    }
                    js("window.__netDone(" + q(id) + "," + out + ")");
                }
            }).start();
        }

        /** Async image fetch -> data URL. Replies through window.__imgDone(id, dataUrl). */
        @JavascriptInterface
        public void image(final String id, final String url, final int maxSide, final String referer) {
            new Thread(new Runnable() {
                public void run() {
                    String dataUrl = Net.imageAsDataUrl(url, maxSide <= 0 ? 320 : maxSide, referer);
                    js("window.__imgDone(" + q(id) + "," + q(dataUrl) + ")");
                }
            }).start();
        }

        @JavascriptInterface
        public void toast(final String msg) {
            runOnUiThread(new Runnable() {
                public void run() { Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show(); }
            });
        }

        @JavascriptInterface
        public String saveText(String filename, String content) {
            try {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "GeoSeek");
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir, filename);
                FileOutputStream fo = new FileOutputStream(out);
                fo.write(content.getBytes("UTF-8"));
                fo.close();
                return out.getAbsolutePath();
            } catch (Throwable t) {
                return "";
            }
        }

        /* ---------- 免 Key 视觉通道（xdpool 移植） ---------- */

        @JavascriptInterface
        public String xdAccounts() {
            try { return XdAccounts.summary(MainActivity.this); }
            catch (Throwable t) { return "[]"; }
        }

        /** 同步取账号数量，供 UI 判断是否显示"免 Key"入口。 */
        @JavascriptInterface
        public int xdCount() {
            try { return XdAccounts.load(MainActivity.this).length(); }
            catch (Throwable t) { return 0; }
        }

        /**
         * 异步视觉对话：window.__xdDone(id, {ok, text|error, model})
         * imageB64 不含 data: 前缀。
         */
        @JavascriptInterface
        public void xdChat(final String id, final String model, final String system,
                           final String user, final String imageB64, final int maxTokens) {
            new Thread(new Runnable() {
                public void run() {
                    String payload;
                    try {
                        JSONArray arr = XdAccounts.load(MainActivity.this);
                        if (arr.length() == 0) {
                            payload = "{\"ok\":false,\"error\":\"未找到 xdpool 账号（accounts.json）\"}";
                        } else {
                            String lastErr = "无可用账号";
                            String text = null;
                            for (int i = 0; i < arr.length() && text == null; i++) {
                                JSONObject a = arr.optJSONObject(i);
                                if (a == null) continue;
                                JSONObject cred = a.optJSONObject("credential");
                                if (cred == null) continue;
                                String tk = cred.optString("accessToken", "");
                                if (tk.isEmpty()) tk = cred.optString("access_token", "");
                                if (tk.length() < 20) continue;
                                try {
                                    // 增量回传思考过程给前端，实时显示
                                    XdPool.Stream stream = new XdPool.Stream() {
                                        public void onDelta(String d) { }
                                        public void onThought(String t) {
                                            if (t == null || t.length() == 0) return;
                                            js("window.__xdDone(" + q(id) + ",{\"__delta\":true,\"kind\":\"thought\",\"text\":" + q(t) + "})");
                                        }
                                    };
                                    text = XdPool.chat(id, cred, model, system, user, imageB64, maxTokens, stream);
                                } catch (Throwable t) {
                                    String m = String.valueOf(t.getMessage());
                                    lastErr = m;
                                    // 401/14018/11128 换下一个账号；其它错误直接抛
                                    if (!(m.contains("401") || m.contains("14018") || m.contains("11128"))) break;
                                }
                            }
                            JSONObject o = new JSONObject();
                            if (text == null) {
                                o.put("ok", false);
                                o.put("error", lastErr);
                            } else {
                                o.put("ok", true);
                                o.put("text", text);
                                o.put("model", model);
                            }
                            payload = o.toString();
                        }
                    } catch (Throwable t) {
                        payload = "{\"ok\":false,\"error\":\"" + escaper(String.valueOf(t.getMessage())) + "\"}";
                    }
                    js("window.__xdDone(" + q(id) + "," + payload + ")");
                }
            }).start();
        }

        /** 手动结束推理：中断进行中的 HTTP 流（id 为当前轮 xdChat 的调用 id）。 */
        @JavascriptInterface
        public void cancelChat(final String id) {
            try { XdPool.cancel(id); } catch (Throwable ignored) {}
        }

        /** 通知栏显示当前推理轮数。 */
        @JavascriptInterface
        public void notifyRound(final int round) {
            sNotifyRound = round;
            sNotifyText = "推理中 · 第 " + round + " 轮";
            startNotify();
        }

        /** 通知栏显示自定义状态。 */
        @JavascriptInterface
        public void notifyStatus(final String text) {
            sNotifyText = String.valueOf(text);
            startNotify();
        }

        /** 推理结束后清除通知。 */
        @JavascriptInterface
        public void stopNotify() {
            try { stopService(new Intent(MainActivity.this, InferNotifyService.class)); } catch (Throwable ignored) {}
            releaseWakeLock();
        }

        /** 通知权限 + 电池优化一次性申请（设置页按钮调用）。 */
        @JavascriptInterface
        public void enableBackground() {
            runOnUiThread(new Runnable() { public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2003);
                    }
                    if (Build.VERSION.SDK_INT >= 23) {
                        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                            i.setData(Uri.parse("package:" + getPackageName()));
                            try { startActivity(i); } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable ignored) {}
            }});
        }

        /** 请求忽略电池优化，保证后台推理持续。 */
        @JavascriptInterface
        public void requestNoBatteryOpt() {
            runOnUiThread(new Runnable() { public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 23) {
                        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                            i.setData(Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        }
                    }
                } catch (Throwable ignored) {}
            }});
        }

        /** 查询所有账号积分，结果回传 window.__creditsDone(id, json)。
         *  返回 {ok, accounts:[{label,domain,remaining,ok,error}], remaining, active}。 */
        @JavascriptInterface
        public void xdCredits(final String id) {
            new Thread(new Runnable() { public void run() {
                String payload;
                try {
                    JSONArray arr = XdAccounts.load(MainActivity.this);
                    if (arr.length() == 0) {
                        payload = "{\"ok\":false,\"error\":\"未找到账号\"}";
                    } else {
                        JSONArray rows = new JSONArray();
                        double total = 0;          // 仅明细用：所有账号之和
                        double activeRemain = 0;   // 主卡片用：当前推理账号（首个可用）的积分
                        int usable = 0, activeIndex = -1;
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject a = arr.optJSONObject(i);
                            if (a == null) continue;
                            JSONObject cred = a.optJSONObject("credential");
                            String label = a.optString("label", "账号" + (i + 1));
                            String domain = cred == null ? "" : cred.optString("domain", "");
                            JSONObject row = new JSONObject();
                            row.put("label", label);
                            row.put("domain", domain);
                            row.put("index", i);
                            if (cred == null) {
                                row.put("ok", false);
                                row.put("error", "凭据为空");
                            } else {
                                try {
                                    JSONObject c = XdPool.credits(cred);
                                    boolean ok = c.optBoolean("ok", false);
                                    double rem = c.optDouble("remaining", 0);
                                    row.put("ok", ok);
                                    row.put("remaining", rem);
                                    if (!ok) row.put("error", c.optString("error", ""));
                                    if (ok) total += rem;
                                    // 与 xdChat 一致：首个有可用 token 的账号就是当前推理账号
                                    String tk = cred.optString("accessToken", "");
                                    if (tk.isEmpty()) tk = cred.optString("access_token", "");
                                    boolean hasToken = tk.length() >= 20;
                                    if (ok && rem > 0) {
                                        usable++;
                                        if (hasToken && activeIndex < 0) { activeIndex = i; activeRemain = rem; }
                                    }
                                } catch (Throwable e) {
                                    row.put("ok", false);
                                    row.put("error", String.valueOf(e.getMessage()));
                                }
                            }
                            rows.put(row);
                        }
                        if (activeIndex < 0) activeRemain = total; // 兜底：没有可用账号时退回总和
                        JSONObject out = new JSONObject();
                        out.put("ok", true);
                        out.put("accounts", rows);
                        out.put("remaining", activeRemain);   // 主卡片 = 当前账号积分，不再 4 个相加
                        out.put("total", total);
                        out.put("usable", usable);
                        out.put("activeIndex", activeIndex);
                        payload = out.toString();
                    }
                } catch (Throwable t) {
                    payload = "{\"ok\":false,\"error\":\"" + escaper(String.valueOf(t.getMessage())) + "\"}";
                }
                js("window.__creditsDone(" + q(id) + "," + payload + ")");
            }}).start();
        }

        /** 启动 xdpool 登录器（手机号+验证码），凭据写进本 App accounts.json。 */
        @JavascriptInterface
        public void startLogin(final String channel, final String url, final String read,
                               final String ua, final String platform) {
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        Intent i = new Intent(MainActivity.this, LoginActivity.class);
                        i.putExtra(LoginActivity.EXTRA_CHANNEL, channel == null ? "" : channel);
                        i.putExtra(LoginActivity.EXTRA_URL, url == null ? "" : url);
                        i.putExtra(LoginActivity.EXTRA_READ, read == null ? "" : read);
                        i.putExtra(LoginActivity.EXTRA_UA, ua == null ? "" : ua);
                        i.putExtra(LoginActivity.EXTRA_PLATFORM, platform == null ? "personal" : platform);
                        startActivity(i);
                    } catch (Throwable t) {
                        Toast.makeText(MainActivity.this, "登录失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void openInBrowser(final String url) {
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void openUrl(final String url) {
            runOnUiThread(new Runnable() {
                public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public String platform() {
            return Build.VERSION.RELEASE + " / SDK " + Build.VERSION.SDK_INT;
        }

        @JavascriptInterface
        public void copy(String text) {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("geoseek", text));
            } catch (Throwable ignored) {}
        }

        /* ---------- AI 专用隐藏地图浏览器（用户不能操作，交给 AI 搜百度地图） ---------- */

        /** 让隐藏浏览器加载 URL（如百度地图搜索结果页）。 */
        @JavascriptInterface
        public void mapLoad(final String url) {
            runOnUiThread(new Runnable() { public void run() {
                try { if (mapweb != null) mapweb.loadUrl(url); } catch (Throwable ignored) {}
            }});
        }

        /** 在隐藏浏览器里执行任意 JS，结果通过 window.__mapJsDone(id, value) 回传。 */
        @JavascriptInterface
        public void mapJs(final String id, final String code) {
            runOnUiThread(new Runnable() { public void run() {
                try {
                    if (mapweb == null) { js("window.__mapJsDone(" + q(id) + ",null)"); return; }
                    mapweb.evaluateJavascript(code, new ValueCallback<String>() {
                        public void onReceiveValue(String v) {
                            js("window.__mapJsDone(" + q(id) + "," + (v == null ? "null" : v) + ")");
                        }
                    });
                } catch (Throwable t) { js("window.__mapJsDone(" + q(id) + ",null)"); }
            }});
        }

        /** 把隐藏浏览器当前画面截成 JPEG data URL，交给视觉模型读。 */
        @JavascriptInterface
        public void mapShot(final String id) {
            runOnUiThread(new Runnable() { public void run() {
                String data = "";
                try {
                    if (mapweb != null) {
                        int w = mapweb.getWidth(), h = mapweb.getHeight();
                        if (w > 0 && h > 0) {
                            // 临时置顶以确保拿到真实渲染内容，同一帧内立刻还原，不会让用户看到
                            mapweb.bringToFront();
                            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                            Canvas cv = new Canvas(bmp);
                            mapweb.draw(cv);
                            web.bringToFront();
                            if (w > 720) {
                                float s = 720f / (float) w;
                                Bitmap sm = Bitmap.createScaledBitmap(bmp, 720, Math.max(1, Math.round(h * s)), true);
                                bmp.recycle();
                                bmp = sm;
                            }
                            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                            bmp.compress(Bitmap.CompressFormat.JPEG, 78, bo);
                            bmp.recycle();
                            data = "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
                        }
                    }
                } catch (Throwable t) {}
                js("window.__mapShotDone(" + q(id) + "," + q(data) + ")");
            }});
        }
    }

    private File writeTemp(String dataUrl) {
        try {
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return null;
            byte[] raw = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
            File f = File.createTempFile("geoseek", ".img", getCacheDir());
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(raw);
            fo.close();
            return f;
        } catch (Throwable t) {
            return null;
        }
    }
}
