package com.yg.geoseek;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * WorkBuddy / CodeBuddy 手机号登录（协议取自 dsh-xdpool vendor/channel-pack，
 * MIT (c) 2026 XDTrees）。
 *
 * 实测三步（2026-12，国内端点 copilot.tencent.com）：
 *  1. POST /v2/plugin/auth/state?platform=ide  → {state, authUrl}
 *  2. 用户在该 authUrl 里用手机号+验证码登录
 *  3. GET  /v2/plugin/auth/token?state=         → 200 + access_token
 *  4. GET  /v2/plugin/login/account?state=      → 账号信息
 */
public final class BuddyLogin {

    public static final String ENDPOINT = "https://copilot.tencent.com";
    public static final String UA = "CodeBuddyIDE/1.106.1";
    public static final String DOMAIN = "copilot.tencent.com";
    static final String STATE_PATH = "/v2/plugin/auth/state?platform=";
    static final String TOKEN_PATH = "/v2/plugin/auth/token?state=";
    static final String ACCOUNT_PATH = "/v2/plugin/login/account?state=";

    private BuddyLogin() {}

    private static HttpURLConnection open(String url, String method, boolean withAuth, String token, String domain) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("X-Domain", domain == null ? DOMAIN : domain);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "application/json");
        if (withAuth) {
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("X-No-User-Id", "true");
            c.setRequestProperty("X-No-Enterprise-Id", "true");
        } else {
            c.setRequestProperty("X-No-Authorization", "true");
            c.setRequestProperty("X-No-User-Id", "true");
            c.setRequestProperty("X-No-Enterprise-Id", "true");
            c.setRequestProperty("X-No-Department-Info", "true");
        }
        return c;
    }

    private static JSONObject post(String path) throws Exception {
        HttpURLConnection c = open(ENDPOINT + path, "POST", false, null, null);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.getOutputStream().write("{}".getBytes("UTF-8"));
        c.getOutputStream().flush();
        c.getOutputStream().close();
        return readJson(c);
    }

    private static JSONObject getJson(String path, String token, String domain) throws Exception {
        HttpURLConnection c = open(ENDPOINT + path, "GET", true, token, domain);
        return readJson(c);
    }

    private static JSONObject readJson(HttpURLConnection c) throws Exception {
        int code = c.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        String text = "";
        if (is != null) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0 && bo.size() < 512 * 1024) bo.write(buf, 0, n);
            is.close();
            text = new String(bo.toByteArray(), "UTF-8");
        }
        c.disconnect();
        JSONObject o;
        try { o = new JSONObject(text); }
        catch (Throwable t) { o = new JSONObject(); o.put("_raw", text); }
        o.put("_http", code);
        return o;
    }

    /** 起一次登录：拿 state + authUrl，然后后台轮询 token。 */
    /** platform: personal=个人版, ide=CodeBuddy IDE, workbuddy-ai=WorkBuddy AI */
    public static Thread start(final LoginSink sink) { return start(sink, "personal"); }

    public static Thread start(final LoginSink sink, final String platform) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject st = post(STATE_PATH + platform);
                    if (st.optInt("_http") != 200) {
                        sink.onError("取得登录地址失败 HTTP " + st.optInt("_http"));
                        return;
                    }
                    JSONObject data = st.optJSONObject("data");
                    if (data == null) { sink.onError("响应缺少 data"); return; }
                    final String state = data.optString("state", "");
                    String authUrl = data.optString("authUrl", "");
                    if (state.isEmpty() || authUrl.isEmpty()) { sink.onError("state / authUrl 为空"); return; }
                    sink.onState(state, authUrl);

                    long deadline = System.currentTimeMillis() + 300000L;
                    int lastCode = Integer.MIN_VALUE;
                    while (System.currentTimeMillis() < deadline) {
                        Thread.sleep(2500);
                        JSONObject t;
                        try {
                            t = getJson(TOKEN_PATH + enc(state), null, null);
                        } catch (Throwable e) { continue; }
                        int http = t.optInt("_http");
                        int code = t.optInt("code", -1);
                        if (http == 200 && t.optJSONObject("data") != null) {
                            JSONObject tok = t.getJSONObject("data");
                            String access = tok.optString("accessToken", tok.optString("access_token", ""));
                            if (access.isEmpty()) { sink.onError("token 为空"); return; }
                            sink.onProgress("拿到 token，正在取账号…");
                            String domain = tok.optString("domain", DOMAIN);
                            JSONObject acc = new JSONObject();
                            try {
                                JSONObject a = getJson(ACCOUNT_PATH + enc(state), access, domain);
                                if (a.optJSONObject("data") != null) acc = a.getJSONObject("data");
                            } catch (Throwable ignored) {}

                            JSONObject cred = new JSONObject();
                            cred.put("accessToken", access);
                            String rt = tok.optString("refreshToken", tok.optString("refresh_token", ""));
                            if (!rt.isEmpty()) cred.put("refreshToken", rt);
                            long exp = tok.optLong("expiresAtMs", 0);
                            if (exp == 0) exp = tok.optLong("expiresAt", 0);
                            if (exp > 0) cred.put("expiresAtMs", exp);
                            cred.put("nickname", acc.optString("nickname", acc.optString("name", "")));
                            cred.put("uid", acc.optString("uid", acc.optString("userId", "")));
                            cred.put("domain", domain);
                            cred.put("sourcePath", "channel-pack:buddy:BUDDY_ACCOUNT_LOCAL");
                            sink.onToken(cred);
                            return;
                        }
                        if (code != lastCode) {
                            lastCode = code;
                            sink.onProgress("等待登录…(code=" + code + ")");
                        }
                    }
                    sink.onError("登录超时（5 分钟）");
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                }
            }
        }, "buddy-login");
        th.start();
        return th;
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Throwable t) { return s; }
    }
}
