package com.yg.geoseek;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * TRAE（字节）本地回调登录 —— 协议逐行取自 dsh-xdpool vendor/channel-pack/pack.js
 * （MIT (c) 2026 XDTrees）：trae-oauth.ts / trae.ts / trae-auth.ts。
 *
 *  1. 起本地回调 server（默认 127.0.0.1:18080，占用则回退随机端口）
 *  2. 生成 machineId / deviceId（各 16 字节随机 hex），拼 loginUrl：
 *     https://www.trae.cn/authorization?login_version=1&auth_from=solo&...&auth_callback_url=http://127.0.0.1:PORT/authorize
 *  3. WebView 打开 loginUrl，授权后 TRAE 重定向到 auth_callback_url，
 *     回调 query 携带 userInfo / userJwt / refreshToken / code
 *  4. parseTraeCallbackDetailed 解析回调；若有 refreshToken 则 POST ExchangeToken 换 token
 *  5. POST GetUserInfo 补全 uid/nickname/email
 * 凭据映射对照 pack.js buildTraeCredential。
 *
 * Android 上 java.net.ServerSocket 可监听 127.0.0.1，WebView 的 loopback 与之同源，
 * 故走原生本地回调流程，无需 WebView cookie 提取降级。
 */
public final class TraeLogin {

    static final String CONSOLE_HOST = "https://www.trae.cn";
    static final String OAUTH_HOST = "https://api.trae.com.cn";
    static final String CLIENT_ID = "en1oxy7wnw8j9n";
    static final String IDE_VERSION = "0.1.52";
    static final String PLUGIN_VERSION = "2.3.62834";
    static final String UA = "Trae/0.1.52";
    static final String EXCHANGE_PATH = "/cloudide/api/v3/trae/oauth/ExchangeToken";
    static final String USER_INFO_PATH = "/cloudide/api/v3/trae/GetUserInfo";
    static final int CALLBACK_PORT = 18080;
    static final int TIMEOUT = 30000;
    static final long MAX_WAIT = 5 * 60 * 1000L; // 轮询/等待超时 5 分钟

    private TraeLogin() {}

    static String enc(String s) { return HttpUtil.enc(s); }

    static String dec(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Throwable t) { return s; }
    }

    static String firstStr(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v != null && v.length() > 0) return v;
        }
        return "";
    }

    static String hex16() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    /** pack.js machineTraceId：machineId+deviceId 取末 16 位。 */
    static String machineTraceId(String machineId, String deviceId) {
        String joined = machineId + deviceId;
        if (joined.length() >= 16) return joined.substring(joined.length() - 16);
        StringBuilder sb = new StringBuilder(joined);
        while (sb.length() < 16) sb.insert(0, '0');
        return sb.toString();
    }

    /** pack.js buildTraeLoginURL 的 query 参数。 */
    static String buildLoginUrl(String machineId, String deviceId, String callbackUrl) {
        StringBuilder q = new StringBuilder();
        q.append("login_version=1");
        q.append("&auth_from=solo");
        q.append("&login_channel=native_ide");
        q.append("&plugin_version=").append(enc(PLUGIN_VERSION));
        q.append("&auth_type=local");
        q.append("&client_id=").append(enc(CLIENT_ID));
        q.append("&redirect=0");
        q.append("&login_trace_id=").append(enc(machineTraceId(machineId, deviceId)));
        q.append("&auth_callback_url=").append(enc(callbackUrl));
        q.append("&machine_id=").append(enc(machineId));
        q.append("&device_id=").append(enc(deviceId));
        q.append("&x_device_id=").append(enc(deviceId));
        q.append("&x_machine_id=").append(enc(machineId));
        q.append("&x_device_brand=PC");
        q.append("&x_device_type=PC");
        q.append("&x_os_version=1.0");
        q.append("&x_app_version=").append(enc(IDE_VERSION));
        q.append("&x_app_type=stable");
        return CONSOLE_HOST + "/authorization?" + q.toString();
    }

    static Map<String, String> oauthHeaders() {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json");
        h.put("User-Agent", UA);
        return h;
    }

    /** pack.js parseJsonParam：URL 解码后尝试 JSON.parse。 */
    static JSONObject parseJsonParam(String raw) {
        if (raw == null || raw.length() == 0) return null;
        String[] candidates = new String[]{ raw, dec(raw) };
        for (String c : candidates) {
            if (c.equals(raw) == false || candidates[0].equals(candidates[1]) == false) {
                try {
                    JSONObject o = new JSONObject(c);
                    return o;
                } catch (Throwable ignored) {}
            } else if (c == candidates[0]) {
                try { return new JSONObject(c); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    /** 解析 /authorize?... 的 query。 */
    static Map<String, String> parseQuery(String url) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        int q = url.indexOf('?');
        if (q < 0) return map;
        String[] parts = url.substring(q + 1).split("&");
        for (String p : parts) {
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            map.put(dec(p.substring(0, eq)), dec(p.substring(eq + 1)));
        }
        return map;
    }

    /**
     * pack.js parseTraeCallbackDetailed。
     * 返回回调信息 JSONObject（refreshToken/accessToken/uid/nickname/enterpriseId/authCode），
     * 失败返回 null。
     */
    static JSONObject parseTraeCallback(String rawUrl) {
        Map<String, String> query = parseQuery(rawUrl);
        JSONObject userInfo = parseJsonParam(query.get("userInfo"));
        JSONObject userJwt = parseJsonParam(query.get("userJwt"));
        String refresh = query.containsKey("refreshToken") ? query.get("refreshToken") : "";
        String uid = firstStr(userInfo, "UserID");
        String nicknameRaw = firstStr(userInfo, "ScreenName");
        String enterpriseId = firstStr(userInfo, "TenantID");
        String jwtToken = firstStr(userJwt, "Token");
        String jwtRefresh = firstStr(userJwt, "RefreshToken");
        if (refresh.length() == 0) refresh = jwtRefresh;

        JSONObject authCodeInfo = parseJsonParam(query.get("authCodeInfo"));
        String authCode = "";
        String[] candidates = new String[]{
            query.containsKey("code") ? query.get("code") : "",
            query.containsKey("authCode") ? query.get("authCode") : "",
            firstStr(authCodeInfo, "code", "authCode"),
            query.containsKey("authCodeInfo") ? query.get("authCodeInfo") : ""
        };
        for (String c : candidates) {
            if (c != null && c.trim().length() > 0) { authCode = c.trim(); break; }
        }

        String access = refresh.length() == 0 ? jwtToken : "";
        if (refresh.length() == 0 && access.length() == 0) {
            // 上游返回 PKCE 授权码（code/authCodeInfo），本实现不支持该流程。
            return null;
        }
        JSONObject info = new JSONObject();
        try {
            info.put("refreshToken", refresh);
            info.put("accessToken", access);
            info.put("uid", uid);
            info.put("nickname", fixNickname(nicknameRaw, uid));
            info.put("enterpriseId", enterpriseId);
            if (authCode.length() > 0) info.put("authCode", authCode);
        } catch (Throwable ignored) {}
        return info;
    }

    /** pack.js fixNicknameMojibake 简化版：latin1->utf8 修正 + 中文名兜底。 */
    static String fixNickname(String raw, String uid) {
        if (raw == null || raw.length() == 0) return raw == null ? "" : raw;
        try {
            byte[] b = new byte[raw.length()];
            for (int i = 0; i < raw.length(); i++) b[i] = (byte) raw.charAt(i);
            String fixed = new String(b, "UTF-8");
            if (fixed.length() > 0 && fixed.indexOf('\uFFFD') < 0) {
                boolean ok = true;
                for (int i = 0; i < fixed.length(); i++) if (fixed.charAt(i) < 32) { ok = false; break; }
                if (ok) return fixed;
            }
        } catch (Throwable ignored) {}
        if (!raw.matches(".*[\u4e00-\u9fff].*")) {
            String tail = uid.length() >= 4 ? uid.substring(uid.length() - 4) : uid;
            return "\u7528\u6237" + tail;
        }
        return raw;
    }

    /** pack.js parseTraeExchangeResponse。 */
    static JSONObject parseExchange(JSONObject data) {
        if (data == null) return null;
        JSONObject r = data.optJSONObject("Result");
        if (r == null) r = data.optJSONObject("result");
        if (r == null) return null;
        String access = firstStr(r, "Token", "token", "accessToken");
        if (access.length() == 0) return null;
        JSONObject out = new JSONObject();
        try {
            out.put("accessToken", access);
            out.put("refreshToken", firstStr(r, "RefreshToken", "refreshToken"));
            out.put("tokenExpireAt", numField(r, "TokenExpireAt", "tokenExpireAt"));
            out.put("tokenExpireDuration", numField(r, "TokenExpireDuration", "tokenExpireDuration"));
            out.put("refreshExpireAt", numField(r, "RefreshExpireAt", "refreshExpireAt"));
        } catch (Throwable ignored) {}
        return out;
    }

    /** pack.js parseTraeUserInfoResponse。 */
    static JSONObject parseUserInfo(JSONObject data) {
        if (data == null) return null;
        JSONObject r = data.optJSONObject("Result");
        if (r == null) r = data.optJSONObject("result");
        if (r == null) return null;
        String uid = firstStr(r, "UserID", "userId", "uid");
        if (uid.length() == 0) return null;
        JSONObject out = new JSONObject();
        try {
            out.put("uid", uid);
            String screen = firstStr(r, "ScreenName", "screenName");
            out.put("screenName", screen.length() > 0 ? screen : uid);
            out.put("enterpriseId", firstStr(r, "EnterpriseID", "enterpriseId"));
            out.put("phone", firstStr(r, "NonPlainTextMobile", "nonPlainTextMobile"));
            out.put("email", firstStr(r, "NonPlainTextEmail", "nonPlainTextEmail"));
        } catch (Throwable ignored) {}
        return out;
    }

    static long numField(JSONObject o, String... keys) {
        if (o == null) return 0;
        for (String k : keys) {
            Object v = o.opt(k);
            if (v instanceof Number) return ((Number) v).longValue();
            if (v instanceof String) {
                try { return Long.parseLong(((String) v).trim()); } catch (Throwable ignored) {}
            }
        }
        return 0;
    }

    /**
     * pack.js exchangeTraeCallback：用 refreshToken 换 token，再取 GetUserInfo。
     * 返回 buildTraeCredential 结果。
     */
    static JSONObject exchangeTraeCallback(JSONObject callback, String machineId, String deviceId) throws Exception {
        JSONObject exchange;
        if (callback.optString("refreshToken", "").length() > 0) {
            JSONObject req = new JSONObject();
            req.put("ClientID", CLIENT_ID);
            req.put("RefreshToken", callback.optString("refreshToken"));
            req.put("ClientSecret", "-");
            req.put("UserID", "");
            HttpUtil.Res resp = HttpUtil.request(OAUTH_HOST + EXCHANGE_PATH, "POST",
                oauthHeaders(), req.toString(), TIMEOUT);
            if (!resp.ok) throw new Exception("TRAE ExchangeToken 失败（HTTP " + resp.status + "）");
            exchange = parseExchange(resp.json);
            if (exchange == null) throw new Exception("TRAE ExchangeToken 响应缺少 Token");
        } else {
            exchange = new JSONObject();
            exchange.put("accessToken", callback.optString("accessToken", ""));
            exchange.put("refreshToken", "");
            exchange.put("tokenExpireAt", 0);
            exchange.put("tokenExpireDuration", 0);
        }

        JSONObject userInfo = new JSONObject();
        userInfo.put("uid", callback.optString("uid", ""));
        userInfo.put("screenName", callback.optString("nickname", ""));
        userInfo.put("enterpriseId", callback.optString("enterpriseId", ""));
        userInfo.put("phone", "");
        userInfo.put("email", "");
        try {
            Map<String, String> h = oauthHeaders();
            h.put("X-Cloudide-Token", exchange.optString("accessToken", ""));
            JSONObject body = new JSONObject();
            body.put("ReqSource", "IDE");
            body.put("IDEVersion", IDE_VERSION);
            HttpUtil.Res infoResp = HttpUtil.request(OAUTH_HOST + USER_INFO_PATH, "POST",
                h, body.toString(), TIMEOUT);
            if (infoResp.ok) {
                JSONObject fetched = parseUserInfo(infoResp.json);
                if (fetched != null) {
                    userInfo.put("uid", fetched.optString("uid", ""));
                    if (fetched.optString("screenName", "").length() > 0)
                        userInfo.put("screenName", fetched.optString("screenName"));
                    if (fetched.optString("enterpriseId", "").length() > 0)
                        userInfo.put("enterpriseId", fetched.optString("enterpriseId"));
                    userInfo.put("phone", fetched.optString("phone", ""));
                    userInfo.put("email", fetched.optString("email", ""));
                }
            }
        } catch (Throwable ignored) {}

        String uid = userInfo.optString("uid", "");
        if (uid.length() == 0) throw new Exception("TRAE 未能确定 uid");
        String access = exchange.optString("accessToken", "");
        if (access.length() == 0) throw new Exception("TRAE 换 token 后没有 accessToken");

        // buildTraeCredential
        long expAt = exchange.optLong("tokenExpireAt", 0);
        long expDur = exchange.optLong("tokenExpireDuration", 0);
        String expiresAt;
        if (expAt > 1000000000000L) expiresAt = String.valueOf(expAt);
        else if (expAt > 0) expiresAt = String.valueOf(expAt * 1000L);
        else if (expDur > 0) expiresAt = String.valueOf(System.currentTimeMillis() + expDur * 1000L);
        else expiresAt = jwtExp(access);

        JSONObject cred = new JSONObject();
        cred.put("access_token", access);
        cred.put("refresh_token", exchange.optString("refreshToken", ""));
        cred.put("expires_at", expiresAt);
        cred.put("uid", uid);
        cred.put("nickname", userInfo.optString("screenName", ""));
        if (userInfo.optString("phone", "").length() > 0) cred.put("phone", userInfo.optString("phone"));
        if (userInfo.optString("email", "").length() > 0) cred.put("email", userInfo.optString("email"));
        cred.put("machine_id", machineId);
        cred.put("device_id", deviceId);
        cred.put("enterprise_id", userInfo.optString("enterpriseId", ""));
        return cred;
    }

    /** 从 JWT payload 读 exp（毫秒字符串），失败返回空串。 */
    static String jwtExp(String token) {
        try {
            String[] p = token.split("\\.");
            if (p.length < 2) return "";
            byte[] raw = android.util.Base64.decode(p[1], android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP);
            JSONObject o = new JSONObject(new String(raw, "UTF-8"));
            long exp = o.optLong("exp", 0);
            if (exp > 0) return String.valueOf(exp * 1000L);
        } catch (Throwable ignored) {}
        return "";
    }

    /** 起本地回调 server → 返回 loginUrl 给 WebView → 后台等回调换凭据。 */
    public static Thread start(final LoginSink sink) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    final String machineId = hex16();
                    final String deviceId = hex16();

                    // 先绑定 server 拿到实际端口（可能回退），再拼正确的 loginUrl
                    ServerSocket probe = new ServerSocket();
                    probe.setReuseAddress(true);
                    int actualPort;
                    try {
                        probe.bind(new InetSocketAddress("127.0.0.1", CALLBACK_PORT));
                        actualPort = CALLBACK_PORT;
                    } catch (Throwable t) {
                        probe.close();
                        probe = new ServerSocket();
                        probe.setReuseAddress(true);
                        probe.bind(new InetSocketAddress("127.0.0.1", 0));
                        actualPort = probe.getLocalPort();
                    }
                    final String finalCallbackUrl = "http://127.0.0.1:" + actualPort + "/authorize";
                    final String finalLoginUrl = buildLoginUrl(machineId, deviceId, finalCallbackUrl);
                    final ServerSocket server = probe;
                    server.setSoTimeout((int) MAX_WAIT);

                    sink.onState(machineId + deviceId, finalLoginUrl);
                    sink.onProgress("等待 TRAE 授权回调（127.0.0.1:" + actualPort + "）…");

                    Socket sock = null;
                    String rawUrl = "";
                    try {
                        sock = server.accept();
                        BufferedReader reader = new BufferedReader(new InputStreamReader(sock.getInputStream(), "UTF-8"));
                        String line = reader.readLine();
                        rawUrl = line == null ? "" : line;
                        try {
                            OutputStream os = sock.getOutputStream();
                            String body = "TRAE 登录成功，可以关闭此页面返回。";
                            os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                                + body.getBytes("UTF-8").length + "\r\nConnection: close\r\n\r\n" + body).getBytes("UTF-8"));
                            os.flush();
                        } catch (Throwable ignored) {}
                    } finally {
                        if (sock != null) try { sock.close(); } catch (Throwable ignored) {}
                        try { server.close(); } catch (Throwable ignored) {}
                    }

                    JSONObject callback = parseTraeCallback(rawUrl);
                    if (callback == null) {
                        sink.onError("TRAE 登录回调无效：未携带 refreshToken / userJwt.Token / code");
                        return;
                    }
                    sink.onProgress("收到 TRAE 授权，正在换取凭据…");
                    JSONObject cred = exchangeTraeCallback(callback, machineId, deviceId);

                    // 统一字段映射
                    JSONObject out = new JSONObject();
                    out.put("access_token", cred.optString("access_token", ""));
                    if (cred.optString("refresh_token", "").length() > 0)
                        out.put("refresh_token", cred.optString("refresh_token"));
                    out.put("expires_at", cred.optString("expires_at", ""));
                    out.put("domain", "api.trae.com.cn");
                    if (cred.optString("uid", "").length() > 0) out.put("user_id", cred.optString("uid"));
                    if (cred.optString("nickname", "").length() > 0) out.put("nickname", cred.optString("nickname"));
                    if (cred.optString("email", "").length() > 0) out.put("email", cred.optString("email"));
                    out.put("machine_id", machineId);
                    out.put("device_id", deviceId);
                    out.put("provider", "trae");
                    sink.onToken(out);
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                }
            }
        }, "trae-login");
        th.start();
        return th;
    }
}
