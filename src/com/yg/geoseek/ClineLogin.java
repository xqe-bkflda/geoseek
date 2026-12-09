package com.yg.geoseek;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cline 官方登录 —— WorkOS 设备码（device code）流程。
 * 协议逐行取自 dsh-xdpool vendor/channel-pack/pack.js（MIT (c) 2026 XDTrees）：
 *   CLINE.workOsBase = https://api.workos.com
 *   CLINE.apiBase    = https://api.cline.bot
 *   workOsClientId   = client_01K3A541FN8TA3EPPHTD2325AR
 *   tokenPrefix      = workos:
 * 流程（无本地回调 server）：
 *  1. POST /user_management/authorize/device (form: client_id) -> device_code/user_code/verification_uri(_complete)
 *  2. 用户打开 verification_uri_complete（带 user_code）授权
 *  3. 轮询 POST /user_management/authenticate (grant_type=device_code) -> access_token/refresh_token
 *  4. POST https://api.cline.bot/api/v1/auth/register 注册 token -> 含 userInfo 的凭据响应
 * 凭据映射对照 pack.js parseClineTokenPayload / buildClineCredential。
 */
public final class ClineLogin {

    static final String WORK_OS_BASE = "https://api.workos.com";
    static final String API_BASE = "https://api.cline.bot";
    static final String WORK_OS_CLIENT_ID = "client_01K3A541FN8TA3EPPHTD2325AR";
    static final String TOKEN_PREFIX = "workos:";
    static final String DEVICE_AUTHORIZATION_PATH = "/user_management/authorize/device";
    static final String DEVICE_AUTHENTICATE_PATH = "/user_management/authenticate";
    static final String REGISTER_PATH = "/api/v1/auth/register";
    static final int DEFAULT_EXPIRES_MS = 300000;   // CLINE_DEVICE_AUTH_EXPIRES_MS
    static final int DEFAULT_INTERVAL_MS = 5000;    // CLINE_DEVICE_AUTH_INTERVAL_MS
    static final int POLL_MAX_FAILURES = 5;
    static final int TIMEOUT = 30000;               // CLINE_HTTP_TIMEOUT_MS
    static final long MAX_WAIT = 5 * 60 * 1000L;    // 轮询总超时 5 分钟

    private ClineLogin() {}

    static Map<String, String> formHeaders() {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/x-www-form-urlencoded");
        return h;
    }

    static Map<String, String> clientHeaders() {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/json");
        h.put("HTTP-Referer", "https://cline.bot");
        h.put("X-Title", "Cline");
        h.put("X-IS-MULTIROOT", "false");
        h.put("X-CLIENT-TYPE", "cline-sdk");
        return h;
    }

    static String enc(String s) { return HttpUtil.enc(s); }

    /** pack.js toMs：秒转毫秒，<=0 或非数字取 fallback。 */
    static long toMs(Object value, long fallback) {
        if (value instanceof Number) {
            double v = ((Number) value).doubleValue();
            if (v > 0 && !Double.isNaN(v) && !Double.isInfinite(v)) return (long) Math.floor(v) * 1000L;
        }
        if (value instanceof String) {
            try {
                long v = Long.parseLong(((String) value).trim());
                if (v > 0) return v * 1000L;
            } catch (Throwable ignored) {}
        }
        return fallback;
    }

    /** pack.js parseClineTimestamp：数字(<1e12 乘1000) 或字符串 Date.parse。返回毫秒。 */
    static long parseClineTimestamp(Object value) {
        if (value instanceof Number) {
            double v = ((Number) value).doubleValue();
            if (v > 0 && !Double.isNaN(v) && !Double.isInfinite(v)) {
                long l = (long) v;
                return l < 1000000000000L ? Math.round(v * 1000.0) : l;
            }
        }
        if (value instanceof String) {
            String s = ((String) value).trim();
            if (s.length() > 0) {
                try { return Long.parseLong(s); } catch (Throwable ignored) {}
                try {
                    java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US);
                    f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                    return f.parse(s).getTime();
                } catch (Throwable ignored) {}
            }
        }
        return 0;
    }

    static String firstStr(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v != null && v.length() > 0) return v;
        }
        return "";
    }

    /** pack.js buildClineCredential：access_token 加 workos: 前缀。 */
    static String bearer(String accessToken) {
        String t = accessToken == null ? "" : accessToken.trim();
        if (t.length() == 0) return "";
        return t.startsWith(TOKEN_PREFIX) ? t : TOKEN_PREFIX + t;
    }

    /** 起设备码登录：拿 user_code + 授权 URL，后台轮询 token 并注册。 */
    public static Thread start(final LoginSink sink) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    // 1. 申请设备码
                    String body = "client_id=" + enc(WORK_OS_CLIENT_ID);
                    HttpUtil.Res auth = HttpUtil.request(
                        WORK_OS_BASE + DEVICE_AUTHORIZATION_PATH, "POST", formHeaders(), body, TIMEOUT);
                    if (!auth.ok || auth.json == null) {
                        sink.onError("Cline 设备码申请失败 HTTP " + auth.status
                            + (auth.error != null ? " " + auth.error : ""));
                        return;
                    }
                    final String deviceCode = auth.json.optString("device_code", "");
                    String userCode = auth.json.optString("user_code", "");
                    String verificationUri = auth.json.optString("verification_uri", "");
                    String complete = auth.json.optString("verification_uri_complete", "");
                    String loginUrl = complete.length() > 0 ? complete : verificationUri;
                    if (deviceCode.length() == 0 || userCode.length() == 0 || loginUrl.length() == 0) {
                        sink.onError("Cline 设备码响应缺少必要字段");
                        return;
                    }
                    long expiresMs = toMs(auth.json.opt("expires_in"), DEFAULT_EXPIRES_MS);
                    long intervalMs = toMs(auth.json.opt("interval"), DEFAULT_INTERVAL_MS);
                    sink.onState(userCode, loginUrl);

                    // 2. 轮询 WorkOS token
                    long deadline = System.currentTimeMillis() + Math.min(MAX_WAIT, expiresMs);
                    long wait = Math.max(1000L, intervalMs);
                    int failures = 0;
                    String accessToken = "";
                    String refreshToken = "";
                    while (System.currentTimeMillis() <= deadline) {
                        try { Thread.sleep(wait); } catch (InterruptedException ie) { return; }
                        String pbody = "grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code")
                            + "&device_code=" + enc(deviceCode)
                            + "&client_id=" + enc(WORK_OS_CLIENT_ID);
                        HttpUtil.Res tr;
                        try {
                            tr = HttpUtil.request(WORK_OS_BASE + DEVICE_AUTHENTICATE_PATH,
                                "POST", formHeaders(), pbody, TIMEOUT);
                        } catch (Throwable t) { continue; }
                        JSONObject payload = tr.json != null ? tr.json : new JSONObject();
                        if (tr.ok) {
                            accessToken = payload.optString("access_token", "");
                            refreshToken = payload.optString("refresh_token", "");
                            if (accessToken.length() == 0 || refreshToken.length() == 0) {
                                sink.onError("Cline WorkOS token 响应缺少必要字段");
                                return;
                            }
                            failures = 0;
                            break;
                        }
                        failures = 0;
                        String err = payload.optString("error", "");
                        if ("authorization_pending".equals(err)) continue;
                        if ("slow_down".equals(err)) { wait += 1000L; continue; }
                        if ("access_denied".equals(err) || "expired_token".equals(err) || "invalid_grant".equals(err)) {
                            sink.onError("Cline 授权失败: " + payload.optString("error_description", err));
                            return;
                        }
                        if (err.length() > 0) {
                            sink.onError("Cline WorkOS token 轮询失败: " + err);
                            return;
                        }
                        failures++;
                        if (failures >= POLL_MAX_FAILURES) {
                            sink.onError("无法连接 Cline 登录服务（连续 " + failures + " 次失败）");
                            return;
                        }
                    }
                    if (accessToken.length() == 0) {
                        sink.onError("Cline 登录等待超时（5 分钟）");
                        return;
                    }
                    sink.onProgress("拿到 WorkOS token，正在注册 Cline 账号…");

                    // 3. 注册 Cline token
                    JSONObject regBody = new JSONObject();
                    regBody.put("accessToken", accessToken);
                    regBody.put("refreshToken", refreshToken);
                    HttpUtil.Res reg = HttpUtil.request(API_BASE + REGISTER_PATH, "POST",
                        clientHeaders(), regBody.toString(), TIMEOUT);
                    if (!reg.ok || reg.json == null) {
                        sink.onError("Cline token 注册失败 HTTP " + reg.status
                            + (reg.error != null ? " " + reg.error : ""));
                        return;
                    }

                    // 4. parseClineTokenPayload：inner = data ?? envelope
                    JSONObject inner = reg.json.optJSONObject("data");
                    if (inner == null) inner = reg.json;
                    String tok = firstStr(inner, "accessToken", "access_token");
                    String rt = firstStr(inner, "refreshToken", "refresh_token");
                    long exp = parseClineTimestamp(firstObj(inner, "expiresAt", "expires_at", "expire_time"));
                    JSONObject ui = inner.optJSONObject("userInfo");
                    String accountId = "";
                    String email = "";
                    String displayName = "";
                    if (ui != null) {
                        accountId = firstStr(ui, "clineUserId", "accountId");
                        email = firstStr(ui, "email");
                        String first = ui.optString("firstName", "");
                        String last = ui.optString("lastName", "");
                        displayName = (first + " " + last).trim();
                    }
                    if (accountId.length() == 0) accountId = firstStr(inner, "accountId", "account_id");
                    if (email.length() == 0) email = firstStr(inner, "email");
                    if (tok.length() == 0) { sink.onError("Cline 登录响应缺少访问令牌"); return; }

                    // 5. buildClineCredential + 统一字段映射
                    String nickname = email.length() > 0 ? email
                        : (displayName.length() > 0 ? displayName : accountId);
                    JSONObject cred = new JSONObject();
                    cred.put("access_token", bearer(tok));
                    if (rt.length() > 0) cred.put("refresh_token", rt);
                    if (exp > 0) cred.put("expires_at", String.valueOf(exp));
                    cred.put("domain", "api.cline.bot");
                    if (accountId.length() > 0) cred.put("user_id", accountId);
                    if (nickname.length() > 0) cred.put("nickname", nickname);
                    cred.put("provider", "cline");
                    sink.onToken(cred);
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                }
            }
        }, "cline-login");
        th.start();
        return th;
    }

    /** 取对象字段（可能是数字或字符串），返回原始 Object 供时间戳解析。 */
    static Object firstObj(JSONObject o, String... keys) {
        if (o == null) return null;
        for (String k : keys) {
            Object v = o.opt(k);
            if (v != null) return v;
        }
        return null;
    }
}
