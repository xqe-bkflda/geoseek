package com.yg.geoseek;

import android.util.Base64;

import org.json.JSONObject;

import java.net.URLEncoder;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Qoder / Qoder(中国版) 设备码登录 —— 协议逐行取自 dsh-xdpool
 * vendor/channel-pack/pack.js（MIT (c) 2026 XDTrees）：
 *   QODER     (pack.js:38516) authBase=https://qoder.com  openApiBase=https://openapi.qoder.sh
 *             clientId=e883ade2-e6e3-4d6d-adf7-f92ceff5fdcb
 *   QODER_CN  (pack.js:38666) authBase=https://qoder.cn   openApiBase=https://openapi.qoder.com.cn
 *             clientId=732aef47-9cf2-46a2-95fe-4cebb5d0d1fa
 *
 * 登录方式：无初始化 POST 请求的设备码 + PKCE 轮询（pack.js:45730-45815）。
 *  1. 本地生成 PKCE verifier/challenge(S256)、nonce(uuid)、machineId(uuid)
 *  2. 登录 URL = authBase + /device/selectAccounts?challenge&challenge_method= S256
 *                &nonce&machine_id&client_id   （pack.js:37736-37744）
 *  3. 用户在该页选账号授权
 *  4. GET openApiBase + /api/v1/deviceToken/poll?nonce&verifier&challenge_method=S256
 *     每 1s 一次，5 分钟超时；404 视为未授权继续；非 2xx 视为服务异常终止
 *     “已登录”判定 = 轮询响应按 parseQoderTokenPayload 解析出的 accessToken 非空
 *  5. 可选 GET openApiBase + /api/v1/userinfo（Bearer token）取 name 作为 nickname
 *
 * 凭据字段映射（pack.js:37771-37808）：
 *  access_token ← token|device_token|access_token；refresh_token ← refresh_token|refreshToken；
 *  expires_at   ← expires_at|expiresAt（number <1e12 视为秒 *1000；string 走 Date.parse）；
 *  user_id      ← user_id|userId；nickname ← user_name|userName 或 userinfo.name；
 *  domain       ← openApiBase 的 host（本移植定义，pack.js 无 domain 字段）。
 */
public final class QoderLogin {

    static final String UA = "qoder/1.0.0";              // userAgentPrefix + "/1.0.0" (pack.js:46054)
    static final String DEVICE_SELECT_PATH = "/device/selectAccounts";
    static final String POLL_PATH = "/api/v1/deviceToken/poll";
    static final String USERINFO_PATH = "/api/v1/userinfo";
    static final String PKCE_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";
    static final long LOGIN_TIMEOUT_MS = 300000L;        // QODER_LOGIN_TIMEOUT_MS (pack.js:37711)
    static final long POLL_INTERVAL_MS = 1000L;          // QODER_POLL_INTERVAL_MS  (pack.js:37712)
    static final int POLL_MAX_FAILURES = 5;              // QODER_POLL_MAX_FAILURES (pack.js:37713)

    private static final class Product {
        final String provider;
        final String authBase;
        final String openApiBase;
        final String clientId;
        final String domain;
        Product(String provider, String authBase, String openApiBase, String clientId, String domain) {
            this.provider = provider;
            this.authBase = authBase;
            this.openApiBase = openApiBase;
            this.clientId = clientId;
            this.domain = domain;
        }
    }

    private QoderLogin() {}

    public static Thread start(LoginSink sink, String variant) {
        final Product product;
        if ("qodercn".equalsIgnoreCase(variant)) {
            product = new Product("qodercn", "https://qoder.cn", "https://openapi.qoder.com.cn",
                    "732aef47-9cf2-46a2-95fe-4cebb5d0d1fa", "openapi.qoder.com.cn");
        } else if ("qoder".equalsIgnoreCase(variant)) {
            product = new Product("qoder", "https://qoder.com", "https://openapi.qoder.sh",
                    "e883ade2-e6e3-4d6d-adf7-f92ceff5fdcb", "openapi.qoder.sh");
        } else {
            sink.onError("未知 Qoder 渠道: " + variant);
            return null;
        }

        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    SecureRandom sr = new SecureRandom();
                    int len = 43 + sr.nextInt(86);       // 43..128 (pack.js:37720)
                    StringBuilder vb = new StringBuilder();
                    for (int i = 0; i < len; i++) vb.append(PKCE_ALPHABET.charAt(sr.nextInt(PKCE_ALPHABET.length())));
                    final String verifier = vb.toString();
                    final String challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes("UTF-8")));
                    final String nonce = UUID.randomUUID().toString();
                    final String machineId = UUID.randomUUID().toString();

                    // 登录 URL：参数顺序与 URLSearchParams 一致
                    Map<String, String> aq = new LinkedHashMap<String, String>();
                    aq.put("challenge", challenge);
                    aq.put("challenge_method", "S256");
                    aq.put("nonce", nonce);
                    aq.put("machine_id", machineId);
                    aq.put("client_id", product.clientId);
                    final String loginUrl = product.authBase + DEVICE_SELECT_PATH + "?" + form(aq);
                    sink.onState(nonce, loginUrl);

                    // 轮询 URL
                    Map<String, String> pq = new LinkedHashMap<String, String>();
                    pq.put("nonce", nonce);
                    pq.put("verifier", verifier);
                    pq.put("challenge_method", "S256");
                    String pollUrl = product.openApiBase + POLL_PATH + "?" + form(pq);

                    Map<String, String> headers = new LinkedHashMap<String, String>();
                    headers.put("Accept", "application/json");
                    headers.put("User-Agent", UA);

                    long deadline = System.currentTimeMillis() + LOGIN_TIMEOUT_MS;
                    int failures = 0;
                    while (System.currentTimeMillis() < deadline) {
                        HttpUtil.Res r = HttpUtil.request(pollUrl, "GET", headers, null, 30000);
                        if (r.error != null || r.status == 0) {
                            failures++;
                            if (failures >= POLL_MAX_FAILURES) {
                                sink.onError("无法连接 Qoder 登录服务（连续 " + failures + " 次失败）：" + r.error);
                                return;
                            }
                            Thread.sleep(POLL_INTERVAL_MS);
                            continue;
                        }
                        failures = 0;
                        if (r.status == 404) {                 // 未授权：继续轮询
                            Thread.sleep(POLL_INTERVAL_MS);
                            continue;
                        }
                        if (!r.ok || r.json == null) {         // 非 2xx（404 除外）直接终止
                            sink.onError("登录服务返回异常（HTTP " + r.status + "）");
                            return;
                        }

                        JSONObject p = r.json;
                        String access = firstNonEmpty(p, "token", "device_token", "access_token");
                        if (access.isEmpty()) {                // “已登录”判定：accessToken 非空
                            Thread.sleep(POLL_INTERVAL_MS);
                            continue;
                        }

                        String refresh = firstNonEmpty(p, "refresh_token", "refreshToken");
                        Long expiresMs = readTimestamp(firstPresent(p, "expires_at", "expiresAt"));
                        Long refreshExpiresMs = readTimestamp(firstPresent(p, "refresh_token_expires_at", "refreshTokenExpiresAt"));
                        String uid = firstNonEmpty(p, "user_id", "userId");
                        String nickname = firstNonEmpty(p, "user_name", "userName");

                        if (nickname.isEmpty()) {              // pack.js:37840-37859 fetchQoderUserNickname
                            sink.onProgress("拿到 token，正在取账号…");
                            Map<String, String> ih = new LinkedHashMap<String, String>();
                            ih.put("Accept", "application/json");
                            ih.put("User-Agent", UA);
                            ih.put("Authorization", "Bearer " + access);
                            HttpUtil.Res ir = HttpUtil.request(product.openApiBase + USERINFO_PATH, "GET", ih, null, 30000);
                            if (ir.ok && ir.json != null) {
                                String name = ir.json.optString("name", "").trim();
                                if (!name.isEmpty()) nickname = name;
                            }
                        }

                        JSONObject cred = new JSONObject();
                        cred.put("access_token", access);
                        cred.put("security_oauth_token", access);   // pack.js buildQoderCredential 原生字段
                        if (!refresh.isEmpty()) cred.put("refresh_token", refresh);
                        if (expiresMs != null) {
                            cred.put("expires_at", String.valueOf(expiresMs.longValue()));
                            cred.put("expire_time", expiresMs.longValue());
                        }
                        if (refreshExpiresMs != null) {
                            cred.put("refresh_token_expire_time", refreshExpiresMs.longValue());
                        }
                        cred.put("machine_id", machineId);
                        cred.put("user_id", uid);
                        if (!nickname.isEmpty()) cred.put("nickname", nickname);
                        cred.put("domain", product.domain);
                        cred.put("provider", product.provider);
                        sink.onToken(cred);
                        return;
                    }
                    sink.onError("登录超时（5 分钟）");
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                }
            }
        }, "qoder-login");
        th.start();
        return th;
    }

    static String b64url(byte[] b) {
        return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Throwable t) { return s; }
    }

    static String form(Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return sb.toString();
    }

    static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }

    static Object firstPresent(JSONObject o, String... keys) {
        for (String k : keys) {
            Object v = o.opt(k);
            if (v != null && v != JSONObject.NULL) return v;
        }
        return null;
    }

    /** pack.js:37761-37770 readTimestamp：number(<1e12 视为秒 *1000)；string 走 Date.parse。 */
    static Long readTimestamp(Object v) {
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (d > 0) return Long.valueOf(d < 1e12d ? Math.round(d * 1000d) : Math.round(d));
            return null;
        }
        if (v instanceof String && !((String) v).isEmpty()) {
            String s = ((String) v).trim();
            try {
                java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US);
                iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                return Long.valueOf(iso.parse(s).getTime());
            } catch (Throwable ignored) {}
            try {
                java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
                iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                return Long.valueOf(iso.parse(s).getTime());
            } catch (Throwable ignored) {}
            try {
                return Long.valueOf(java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.US).parse(s).getTime());
            } catch (Throwable ignored) {}
        }
        return null;
    }
}
