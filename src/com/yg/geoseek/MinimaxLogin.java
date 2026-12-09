package com.yg.geoseek;

import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * MiniMax 官方登录 —— OAuth 2.0 设备码（device code）+ PKCE。
 * 逻辑逐行取自 dsh-xdpool vendor/channel-pack/pack.js（MIT (c) 2026 XDTrees）：
 *   MINIMAX.accountHost = https://account.minimax.cn
 *   MINIMAX.clientId    = mcode-public
 *   scope=agent.default, audience=agent-backend
 *   POST /oauth2/device/code  -> device_code / user_code / verification_uri_complete
 *   用户打开 verification_uri_complete（带 user_code）授权
 *   POST /oauth2/token (grant_type=urn:ietf:params:oauth:grant-type:device_code) -> access_token(mmoat_)
 * 与 platform.minimax.cn/login 的网页 cookie 无关，那个页面拿不到 agent 的 token。
 */
public final class MinimaxLogin {

    public static final String ACCOUNT_HOST = "https://account.minimax.cn";
    static final String DEVICE_CODE_PATH = "/oauth2/device/code";
    static final String TOKEN_PATH = "/oauth2/token";
    static final String CLIENT_ID = "mcode-public";
    static final String SCOPE = "agent.default";
    static final String AUDIENCE = "agent-backend";

    private MinimaxLogin() {}

    static String b64url(byte[] b) {
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Throwable t) { return s; }
    }

    static String form(java.util.Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return sb.toString();
    }

    static String readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = is.read(b)) > 0) bo.write(b, 0, n);
        is.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    /** 对照 pack.js parseMinimaxTokenGrant：严格校验 token_type/scope/expires_in。 */
    static JSONObject parseGrant(JSONObject payload, String previousRefresh) throws Exception {
        String access = payload.optString("access_token", "").trim();
        if (access.isEmpty()) throw new Exception("MiniMax 令牌响应缺少 access_token");
        String refresh = payload.optString("refresh_token", "").trim();
        if (refresh.isEmpty()) refresh = previousRefresh == null ? "" : previousRefresh;
        if (refresh.isEmpty()) throw new Exception("MiniMax 令牌响应缺少 refresh_token");
        String type = payload.optString("token_type", "").trim();
        if (!"bearer".equalsIgnoreCase(type)) throw new Exception("MiniMax 令牌响应 token_type 不是 Bearer");
        int expires = payload.optInt("expires_in", 0);
        if (expires <= 0) throw new Exception("MiniMax 令牌响应缺少 expires_in");
        String scope = payload.optString("scope", "");
        boolean hasScope = false;
        for (String s : scope.split("\\s+")) if (SCOPE.equals(s)) { hasScope = true; break; }
        if (!hasScope) throw new Exception("MiniMax 令牌响应 scope 不含 " + SCOPE);

        JSONObject cred = new JSONObject();
        cred.put("access_token", access);
        cred.put("refresh_token", refresh);
        cred.put("token_type", "Bearer");
        cred.put("expires_at", String.valueOf(System.currentTimeMillis() + expires * 1000L));
        cred.put("scope", scope);
        cred.put("domain", "account.minimax.cn");
        cred.put("provider", "minimax");
        cred.put("nickname", "MiniMax");
        return cred;
    }

    /** 对照 pack.js refreshMinimaxCredential。 */
    public static JSONObject refresh(String refreshToken) throws Exception {
        java.util.Map<String, String> p = new java.util.LinkedHashMap<String, String>();
        p.put("grant_type", "refresh_token");
        p.put("refresh_token", refreshToken);
        p.put("client_id", CLIENT_ID);
        p.put("scope", SCOPE);
        p.put("audience", AUDIENCE);
        JSONObject t = req(TOKEN_PATH, form(p));
        if (t.optInt("_http") < 200 || t.optInt("_http") >= 300) {
            throw new Exception("MiniMax 续期失败: " + t.optString("error", "HTTP " + t.optInt("_http")));
        }
        return parseGrant(t, refreshToken);
    }

    static JSONObject req(String path, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(ACCOUNT_HOST + path).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setDoOutput(true);
        c.getOutputStream().write(body.getBytes("UTF-8"));
        c.getOutputStream().close();
        int code = c.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
        String txt = is == null ? "" : readAll(is);
        c.disconnect();
        JSONObject o;
        try { o = new JSONObject(txt); }
        catch (Throwable e) { o = new JSONObject(); o.put("_raw", txt); }
        o.put("_http", code);
        return o;
    }

    /** 起设备码登录：拿 user_code + 授权 URL，后台轮询 token。 */
    public static Thread start(final LoginSink sink) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    byte[] rnd = new byte[32];
                    new SecureRandom().nextBytes(rnd);
                    String verifier = b64url(rnd);
                    String challenge = b64url(MessageDigest.getInstance("SHA-256")
                        .digest(verifier.getBytes("US-ASCII")));

                    java.util.Map<String, String> d = new java.util.LinkedHashMap<String, String>();
                    d.put("client_id", CLIENT_ID);
                    d.put("scope", SCOPE);
                    d.put("audience", AUDIENCE);
                    d.put("code_challenge", challenge);
                    d.put("code_challenge_method", "S256");
                    JSONObject auth = req(DEVICE_CODE_PATH, form(d));
                    if (auth.optInt("_http") != 200) {
                        sink.onError("设备码申请失败 HTTP " + auth.optInt("_http") + " "
                            + auth.optString("_raw", "").substring(0, Math.min(120, auth.optString("_raw", "").length())));
                        return;
                    }
                    String deviceCode = auth.optString("device_code", "");
                    String userCode = auth.optString("user_code", "");
                    String url = auth.optString("verification_uri_complete",
                        auth.optString("verification_uri", ""));
                    int expires = auth.optInt("expires_in", 300);
                    int interval = auth.optInt("interval", 5);
                    if (deviceCode.isEmpty() || userCode.isEmpty() || url.isEmpty()) {
                        sink.onError("设备码响应不完整");
                        return;
                    }
                    sink.onState(userCode, url);

                    long deadline = System.currentTimeMillis() + expires * 1000L;
                    int wait = interval * 1000;
                    while (System.currentTimeMillis() < deadline) {
                        Thread.sleep(wait);
                        java.util.Map<String, String> p = new java.util.LinkedHashMap<String, String>();
                        p.put("grant_type", "urn:ietf:params:oauth:grant-type:device_code");
                        p.put("device_code", deviceCode);
                        p.put("client_id", CLIENT_ID);
                        p.put("code_verifier", verifier);
                        JSONObject t;
                        try { t = req(TOKEN_PATH, form(p)); } catch (Throwable e) { continue; }
                        String status = t.optString("status", "");
                        String error = t.optString("error", "");
                        if (!t.optString("access_token", "").isEmpty()) {
                            sink.onToken(parseGrant(t, ""));
                            return;
                        }
                        if ("slow_down".equals(status) || "slow_down".equals(error)) { wait += 5000; continue; }
                        if ("pending".equals(status) || "authorization_pending".equals(error)) continue;
                        if ("denied".equals(status) || "access_denied".equals(status)) { sink.onError("已取消授权"); return; }
                        if ("expired".equals(status) || "expired_token".equals(status)) { sink.onError("设备码已过期"); return; }
                        if (!error.isEmpty()) { sink.onError("授权失败: " + error); return; }
                    }
                    sink.onError("授权超时（5 分钟）");
                } catch (Throwable e) {
                    sink.onError(String.valueOf(e.getMessage()));
                }
            }
        }, "minimax-login");
        th.start();
        return th;
    }
}
