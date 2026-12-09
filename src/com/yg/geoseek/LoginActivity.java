package com.yg.geoseek;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 内置登录器：WebView 打开渠道登录页，取到凭据后 POST 回 dsh 的 receipt 口。
 *
 * 逻辑移植自 dsh-xdpool 的 xdpool-login.apk（MIT (c) 2026 XDTrees），
 * 反编译后按其行为重写，去掉了深链依赖，直接在本 App 内完成。
 */
public class LoginActivity extends Activity {

    public static final String EXTRA_CHANNEL = "channel";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_ORIGIN = "origin";
    public static final String EXTRA_READ = "read";
    public static final String EXTRA_RET = "ret";
    public static final String EXTRA_UA = "ua";
    public static final String EXTRA_PLATFORM = "platform";

    private static final String DEFAULT_ORIGIN = "http://127.0.0.1:3080";
    private static final String DEFAULT_RET = "/plugins/dsh-xdpool/launcher/receipt";
    private static final long POLL_MS = 1600;
    private static final long MAX_MS = 600000;

    private WebView web;
    private TextView hint;
    private ProgressBar bar;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private String channel = "";
    private String origin = DEFAULT_ORIGIN;
    private String readExpr = "";
    private String retPath = DEFAULT_RET;
    private boolean desktopUa = false;
    private boolean pageReady = false;
    private String lastSent = "";
    private long lastAt = 0;
    private String capturedUrl = "";
    private boolean minimaxMode = false;
    private final AtomicBoolean done = new AtomicBoolean(false);
    private final long startedAt = System.currentTimeMillis();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        readIntent();
        buildUi();
        configure(desktopUa);
        if (url != null && !url.isEmpty()) {
            // 浏览器登录模式：打开给定页面，抓 cookie 回传
            web.loadUrl(url);
            ui.postDelayed(poll, POLL_MS);
        } else {
            // 应用内协议登录：全渠道统一走 ChannelLogin
            startChannel();
        }
        ui.postDelayed(guard, MAX_MS);
    }

    private String url = "";
    private String platform = "personal";

    private boolean readIntent() {
        android.content.Intent it = getIntent();
        if (it == null) return false;
        Bundle ex = it.getExtras();
        Uri d = it.getData();
        if (ex != null) {
            channel = nz(ex.getString(EXTRA_CHANNEL));
            origin = nz(ex.getString(EXTRA_ORIGIN), DEFAULT_ORIGIN);
            url = nz(ex.getString(EXTRA_URL));
            desktopUa = "desktop".equalsIgnoreCase(nz(ex.getString(EXTRA_UA)));
            readExpr = nz(ex.getString(EXTRA_READ));
            platform = nz(ex.getString(EXTRA_PLATFORM), "personal");
            retPath = nz(ex.getString(EXTRA_RET), DEFAULT_RET);
        }
        if (d != null && channel.isEmpty()) {
            channel = nz(d.getQueryParameter("channel"));
            origin = nz(d.getQueryParameter("origin"), DEFAULT_ORIGIN);
            url = nz(d.getQueryParameter("url"));
            desktopUa = "desktop".equalsIgnoreCase(nz(d.getQueryParameter("ua")));
            readExpr = nz(d.getQueryParameter("read"));
            retPath = nz(d.getQueryParameter("ret"), DEFAULT_RET);
        }
        return url.startsWith("http://") || url.startsWith("https://");
    }

    private static String nz(String s) { return s == null ? "" : s; }
    private static String nz(String s, String d) { return (s == null || s.isEmpty()) ? d : s; }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A0C0B);

        web = new WebView(this);
        FrameLayout.LayoutParams wp = new FrameLayout.LayoutParams(-1, -1);
        wp.topMargin = dp(52);
        root.addView(web, wp);

        LinearLayout barRow = new LinearLayout(this);
        barRow.setOrientation(LinearLayout.VERTICAL);
        
        barRow.setBackgroundColor(0xFF141918);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        head.setPadding(dp(14), dp(11), dp(14), dp(11));

        ProgressBar spin = new ProgressBar(this, null, android.R.attr.progressBarStyleSmall);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(16), dp(16));
        head.addView(spin, sp);

        hint = new TextView(this);
        hint.setText("正在打开登录页…");
        hint.setTextColor(0xFF8E9490);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        hint.setPadding(dp(10), 0, 0, 0);
        head.addView(hint, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView close = new TextView(this);
        close.setText("关闭");
        close.setTextColor(0xFFD6A45C);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        close.setPadding(dp(12), dp(6), dp(4), dp(6));
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        head.addView(close);
        barRow.addView(head, new LinearLayout.LayoutParams(-1, -2));

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFD6A45C));
        barRow.addView(bar, new LinearLayout.LayoutParams(-1, dp(2)));

        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(-1, -2);
        hp.gravity = android.view.Gravity.TOP;
        root.addView(barRow, hp);

        setContentView(root);
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void configure(boolean desk) {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSaveFormData(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        CookieManager.getInstance().setAcceptCookie(true);
        if (desk) {
            s.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
            hint.setText("登录成功后会自动回传");
        } else {
            hint.setText("在下方完成登录，成功后自动回传");
        }

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String u) {
                if (u == null) return false;
                // OAuth 本地回调：交给对应登录器，阻止 WebView 继续加载
                if (u.contains("/oauth-callback")) {
                    try { GeminiLogin.submitCallbackUrl(u); } catch (Throwable ignored) {}
                    hint.setText("授权完成，正在换取凭据…");
                    return true;
                }
                if (!u.startsWith("http://") && !u.startsWith("https://")) {
                    try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u))); }
                    catch (Throwable ignored) {}
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView v, String u) {
                pageReady = true;
                ui.removeCallbacks(readOnce);
                ui.postDelayed(readOnce, 700);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int p) {
                bar.setProgress(p);
                bar.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
            }
        });
    }

    private final Runnable readOnce = new Runnable() {
        public void run() {
            if (done.get() || web == null || !pageReady) return;
            if (!capturedUrl.isEmpty()) { deliver(capturedUrl); return; }
            String pageUrl = web.getUrl();
            String ck = pageUrl == null ? "" : cookieFor(pageUrl);
            // readExpr 为 @cookie:<url> 时按指定域取
            if (readExpr.startsWith("@cookie:")) ck = cookieFor(readExpr.substring(8));
            if (ck != null && !ck.isEmpty()) deliver(ck);
        }
    };

    private final Runnable poll = new Runnable() {
        public void run() {
            if (done.get()) return;
            ui.post(readOnce);
            ui.postDelayed(this, POLL_MS);
        }
    };

    private final Runnable guard = new Runnable() {
        public void run() {
            if (!done.get()) hint.setText("还没检测到登录完成，可继续操作或点关闭");
        }
    };

    private String cookieFor(String u) {
        try {
            String c = CookieManager.getInstance().getCookie(u);
            return c == null ? "" : c;
        } catch (Throwable t) { return ""; }
    }

    private void deliver(final String value) {
        if (value == null || value.isEmpty()) return;
        if (value.equals(lastSent) && System.currentTimeMillis() - lastAt < 5000) return;
        lastSent = value;
        lastAt = System.currentTimeMillis();
        final String pageUrl = web == null ? "" : String.valueOf(web.getUrl());
        final String ck = pageUrl.isEmpty() ? "" : cookieFor(pageUrl);

        new Thread(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(origin + retPath).openConnection();
                    c.setRequestMethod("POST");
                    c.setConnectTimeout(4000);
                    c.setReadTimeout(5000);
                    c.setDoOutput(true);
                    c.setRequestProperty("content-type", "application/json; charset=utf-8");
                    c.setRequestProperty("accept", "application/json");
                    JSONObject o = new JSONObject();
                    o.put("channel", channel);
                    o.put("value", value);
                    o.put("cookie", ck);
                    o.put("url", pageUrl);
                    byte[] raw = o.toString().getBytes("UTF-8");
                    c.setFixedLengthStreamingMode(raw.length);
                    OutputStream os = c.getOutputStream();
                    os.write(raw);
                    os.flush();
                    os.close();
                    int code = c.getResponseCode();
                    if (code == 200) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                        br.close();
                        final boolean ok = new JSONObject(sb.toString()).optBoolean("accepted");
                        ui.post(new Runnable() {
                            public void run() {
                                hint.setText(ok ? "已交回登录信息，可以关闭了" : "已回传，等插件确认");
                                if (ok) { done.set(true); ui.postDelayed(fin, 1200); }
                            }
                        });
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (c != null) c.disconnect();
                }
            }
        }).start();
    }

    private final Runnable fin = new Runnable() {
        public void run() {
            try { finish(); } catch (Throwable ignored) {}
        }
    };

    /** 全渠道协议登录：统一回调，凭据落 AccountStore，授权页进 WebView。 */
    private void startChannel() {
        final String ch = channel.isEmpty() ? "personal" : channel;
        final String label = channelLabel(ch);
        hint.setText("正在申请 " + label + " 登录地址…");
        AccountStore store = new AccountStore(this);
        Thread t = ChannelLogin.start(ch, platform, new LoginSink() {
            public void onState(final String code, final String authUrl) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (code != null && !code.isEmpty()) {
                            hint.setText(label + " · " + code + " · 请在页面完成授权");
                        } else {
                            hint.setText(label + " · 请在页面完成登录");
                        }
                        if (authUrl != null && !authUrl.isEmpty() && web != null) {
                            web.loadUrl(authUrl);
                        }
                    }
                });
            }
            public void onToken(final JSONObject cred) {
                store.upsert(cred, ch);
                runOnUiThread(new Runnable() {
                    public void run() {
                        hint.setText(label + " 登录成功，已保存账号");
                        done.set(true);
                        ui.postDelayed(fin, 1200);
                    }
                });
            }
            public void onError(final String m) {
                runOnUiThread(new Runnable() {
                    public void run() { hint.setText(label + " 登录失败：" + m); }
                });
            }
            public void onProgress(final String note) {
                runOnUiThread(new Runnable() {
                    public void run() { hint.setText(note); }
                });
            }
        });
        if (t == null) hint.setText(label + " 启动失败");
    }

    private static String channelLabel(String ch) {
        String[][] all = ChannelLogin.CHANNELS;
        for (int i = 0; i < all.length; i++) {
            if (all[i][0].equalsIgnoreCase(ch)) return all[i][1];
        }
        return ch;
    }

    private void showError() {
        TextView t = new TextView(this);
        t.setText("登录参数没收到。请回到「寻地」的 API 页重新点登录。");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        t.setTextColor(0xFF8E9490);
        t.setPadding(dp(24), dp(24), dp(24), dp(24));
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(0xFF0A0C0B);
        f.addView(t);
        setContentView(f);
        done.set(true);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else finish();
    }

    @Override
    protected void onDestroy() {
        try { ui.removeCallbacksAndMessages(null); } catch (Throwable ignored) {}
        if (web != null) {
            try { web.stopLoading(); web.destroy(); } catch (Throwable ignored) {}
            web = null;
        }
        super.onDestroy();
    }
}
