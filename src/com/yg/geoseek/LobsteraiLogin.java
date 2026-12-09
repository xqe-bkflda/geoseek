package com.yg.geoseek;

import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * LobsterAI（有道）本地回调登录 —— 协议逐行取自 dsh-xdpool
 * vendor/channel-pack/pack.js（MIT (c) 2026 XDTrees）：
 *   LOBSTERAI (pack.js:36685) portalBase=https://lobsterai.youdao.com
 *             apiBase=https://lobsterai-server.youdao.com
 *             userAgent=LobsterAI/0.1.0；fallbackClientVersion=2026.9.4
 *   clientVersionApi=https://api-overmind.youdao.com/openapi/get/luna/hardware/lobsterai/prod/update
 *
 * 登录方式：本地 HTTP 回调（localhost 随机端口）+ 授权码换取凭据。
 *  1. 本地起 127.0.0.1:<随机端口> 的 HTTP 服务，路径 /auth/callback（pack.js:36419）
 *  2. 登录 URL = portalBase + /portal#/login?source=electron&redirect_uri=http://127.0.0.1:PORT/auth/callback&state=UUID
 *    （pack.js:45043-45051）
 *  3. 用户在浏览器登录后被重定向到 redirect_uri?code=...&state=...；state 必须一致
 *  4. version 从 clientVersionApi 的 data.value.version 取（失败用 fallback）
 *  5. POST apiBase + /api/auth/exchange（pack.js:36415,45052-45091）
 *     headers: Accept=application/json, Content-Type=application/json, User-Agent=LobsterAI/0.1.0
 *     body: {authCode, firstKeyfrom, latestKeyfrom, uuid, version}
 *     "已登录"判定 = 响应 envelope.code==0 且 data 为对象且 data.accessToken 非空
 *
 * 凭据字段映射（pack.js:36517-36552）：
 *  access_token ← data.accessToken；refresh_token ← data.refreshToken；
 *  expires_at   ← data.expiresIn>0 ? now+expiresIn*1000 : accessToken 的 JWT exp*1000；
 *  user_id      ← data.user.userId（空则 data.user.yid）；uid ← user.id|user.userId|user.yid|sha256(token)[0:16]；
 *  nickname     ← data.user.nickname（服务端下发手机号，归一化为露末 2 位）；
 *  domain       ← apiBase 的 host（本移植定义，pack.js 无 domain 字段）；
 *  provider     = "lobsterai"。
 */
public final class LobsteraiLogin {

    static final String PORTAL_BASE = "https://lobsterai.youdao.com";
    static final String API_BASE = "https://lobsterai-server.youdao.com";
    static final String CLIENT_VERSION_API = "https://api-overmind.youdao.com/openapi/get/luna/hardware/lobsterai/prod/update";
    static final String FALLBACK_VERSION = "2026.9.4";
    static final String UA = "LobsterAI/0.1.0";
    static final String DOMAIN = "lobsterai-server.youdao.com";
    static final String CALLBACK_PATH = "/auth/callback";
    static final String EXCHANGE_PATH = "/api/auth/exchange";
    static final long LOGIN_TIMEOUT_MS = 300000L;   // 5 分钟（任务要求）
    static final int HTTP_TIMEOUT_MS = 30000;

    private LobsteraiLogin() {}

    public static Thread start(final LoginSink sink) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                ServerSocket server = null;
                try {
                    // 本地回调服务器：127.0.0.1 随机端口
                    server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                    final int port = server.getLocalPort();

                    String uuid = UUID.randomUUID().toString();
                    final String firstKeyfrom = String.valueOf(System.currentTimeMillis());
                    final String state = UUID.randomUUID().toString();
                    String redirectUri = "http://127.0.0.1:" + port + CALLBACK_PATH;

                    Map<String, String> q = new LinkedHashMap<String, String>();
                    q.put("source", "electron");
                    q.put("redirect_uri", redirectUri);
                    q.put("state", state);
                    String loginUrl = PORTAL_BASE + "/portal#/login?" + form(q);
                    sink.onState(state, loginUrl);

                    // 解析 clientVersion（pack.js:36610-36649）
                    String version = resolveClientVersion();

                    // 等回调：code + state
                    server.setSoTimeout(2000);
                    String code = null;
                    long deadline = System.currentTimeMillis() + LOGIN_TIMEOUT_MS;
                    while (code == null && System.currentTimeMillis() < deadline) {
                        Socket sock = null;
                        try {
                            sock = server.accept();
                            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), "UTF-8"));
                            String requestLine = in.readLine();
                            if (requestLine == null) { sock.close(); continue; }
                            // GET /auth/callback?code=...&state=... HTTP/1.1
                            String path = requestLine.split(" ")[1];
                            Map<String, String> params = parseQuery(path);
                            String gotCode = params.get("code");
                            String gotState = params.get("state");
                            if (gotCode != null && !gotCode.isEmpty() && state.equals(gotState)) {
                                code = gotCode;
                                String html = "<html><body><h2>\u767B\u5F55\u6210\u529F\uFF0C\u53EF\u4EE5\u5173\u95ED\u6B64\u7A97\u53E3\u4E86</h2></body></html>";
                                byte[] raw = html.getBytes("UTF-8");
                                OutputStream os = sock.getOutputStream();
                                os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + raw.length + "\r\nConnection: close\r\n\r\n").getBytes("ASCII"));
                                os.write(raw);
                                os.flush();
                            } else {
                                byte[] raw = "\u767B\u5F55\u56DE\u8C03\u53C2\u6570\u65E0\u6548".getBytes("UTF-8");
                                OutputStream os = sock.getOutputStream();
                                os.write(("HTTP/1.1 400 Bad Request\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " + raw.length + "\r\nConnection: close\r\n\r\n").getBytes("ASCII"));
                                os.write(raw);
                                os.flush();
                            }
                            sock.close();
                        } catch (java.net.SocketTimeoutException e) {
                            if (sock != null) try { sock.close(); } catch (Throwable ignored) {}
                        } catch (Throwable ignored) {
                            if (sock != null) try { sock.close(); } catch (Throwable ignored2) {}
                        }
                    }
                    if (code == null) {
                        sink.onError("登录超时（5 分钟，未收到本地回调）");
                        return;
                    }

                    sink.onProgress("收到授权码，正在换取凭据…");
                    String latestKeyfrom = String.valueOf(System.currentTimeMillis());

                    // POST /api/auth/exchange（pack.js:45052-45091）
                    JSONObject body = new JSONObject();
                    body.put("authCode", code);
                    body.put("firstKeyfrom", firstKeyfrom);
                    body.put("latestKeyfrom", latestKeyfrom);
                    body.put("uuid", uuid);
                    body.put("version", version);

                    Map<String, String> headers = new LinkedHashMap<String, String>();
                    headers.put("Accept", "application/json");
                    headers.put("Content-Type", "application/json");
                    headers.put("User-Agent", UA);

                    HttpUtil.Res res = HttpUtil.request(API_BASE + EXCHANGE_PATH, "POST", headers, body.toString(), HTTP_TIMEOUT_MS);
                    if (res.error != null || res.status == 0 || res.json == null) {
                        sink.onError("LobsterAI exchange 网络失败：" + res.error);
                        return;
                    }

                    // parseLobsteraiEnvelope（pack.js:36458-36477）
                    int envCode = optInt(res.json, "code", -1);
                    JSONObject data = res.json.optJSONObject("data");
                    if (envCode != 0 || data == null) {
                        String msg = firstNonEmpty(res.json, "msg", "message");
                        sink.onError("LobsterAI exchange 失败：" + (msg.isEmpty() ? ("code=" + envCode) : msg));
                        return;
                    }

                    // parseLobsteraiTokenPayload + buildLobsteraiCredential（pack.js:36517-36552）
                    JSONObject user = data.optJSONObject("user");
                    if (user == null) user = new JSONObject();
                    String access = firstNonEmpty(data, "accessToken");
                    if (access.isEmpty()) {
                        sink.onError("LobsterAI exchange 响应缺少 accessToken");
                        return;
                    }
                    String refresh = firstNonEmpty(data, "refreshToken");
                    Object expIn = data.opt("expiresIn");
                    long expiresMs = 0L;
                    if (expIn instanceof Number && ((Number) expIn).longValue() > 0) {
                        expiresMs = System.currentTimeMillis() + ((Number) expIn).longValue() * 1000L;
                    } else {
                        Long jwtExp = jwtExpiresAtMs(access);
                        if (jwtExp != null) expiresMs = jwtExp.longValue();
                    }

                    String userId = firstNonEmpty(user, "id");
                    String accountUserId = firstNonEmpty(user, "userId");
                    String yid = firstNonEmpty(user, "yid");
                    String uid = !userId.isEmpty() ? userId : (!accountUserId.isEmpty() ? accountUserId : (!yid.isEmpty() ? yid : sha256Hex(access).substring(0, 16)));
                    String finalUserId = !accountUserId.isEmpty() ? accountUserId : yid;
                    String nickname = maskPhoneTail(firstNonEmpty(user, "nickname"), 2);

                    JSONObject cred = new JSONObject();
                    cred.put("access_token", access);
                    cred.put("refresh_token", refresh);
                    cred.put("expires_at", String.valueOf(expiresMs));
                    cred.put("uid", uid);
                    cred.put("user_id", finalUserId);
                    cred.put("nickname", nickname);
                    cred.put("uuid", uuid);
                    cred.put("first_keyfrom", firstKeyfrom);
                    cred.put("latest_keyfrom", latestKeyfrom);
                    cred.put("domain", DOMAIN);
                    cred.put("provider", "lobsterai");
                    sink.onToken(cred);
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                } finally {
                    if (server != null) try { server.close(); } catch (Throwable ignored) {}
                }
            }
        }, "lobsterai-login");
        th.start();
        return th;
    }

    /** GET clientVersionApi → data.value.version；失败回落 fallback（pack.js:36625-36649）。 */
    static String resolveClientVersion() {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Accept", "application/json");
        h.put("User-Agent", UA);
        HttpUtil.Res r = HttpUtil.request(CLIENT_VERSION_API, "GET", h, null, HTTP_TIMEOUT_MS);
        if (r.ok && r.json != null) {
            JSONObject outer = r.json.optJSONObject("data");
            if (outer != null) {
                JSONObject value = outer.optJSONObject("value");
                if (value != null) {
                    String v = value.optString("version", "").trim();
                    if (!v.isEmpty()) return v;
                }
            }
        }
        return FALLBACK_VERSION;
    }

    /** JS Date 风格的 JWT exp 解析（pack.js:34251-34261）。 */
    static Long jwtExpiresAtMs(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length < 2) return null;
            byte[] raw = Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_PADDING);
            JSONObject payload = new JSONObject(new String(raw, "UTF-8"));
            Object exp = payload.opt("exp");
            if (exp instanceof Number) return Long.valueOf(((Number) exp).longValue() * 1000L);
        } catch (Throwable ignored) {}
        return null;
    }

    static String sha256Hex(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"));
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(hex[(b >> 4) & 0xF]).append(hex[b & 0xF]);
        }
        return sb.toString();
    }

    /** maskLobsteraiPhoneTail（pack.js:36423-36440）：手机号归一化为露末 2 位。 */
    static String maskPhoneTail(String value, int visibleTail) {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return trimmed;
        if (trimmed.matches("1[0-9]{10}")) {
            return rebuild(trimmed.substring(0, 3), trimmed.length(), trimmed.substring(trimmed.length() - visibleTail), trimmed);
        }
        if (trimmed.matches("[0-9]{3}\\*+[0-9]+")) {
            int starEnd = trimmed.indexOf('*');
            while (starEnd < trimmed.length() && trimmed.charAt(starEnd) == '*') starEnd++;
            String prefix = trimmed.substring(0, 3);
            String suffix = trimmed.substring(starEnd);
            return rebuild(prefix, trimmed.length(), suffix.substring(Math.max(0, suffix.length() - visibleTail)), trimmed);
        }
        return trimmed;
    }

    static String rebuild(String prefix, int totalLength, String tail, String original) {
        int stars = totalLength - prefix.length() - tail.length();
        if (stars < 0) return original;
        StringBuilder sb = new StringBuilder(prefix);
        for (int i = 0; i < stars; i++) sb.append('*');
        return sb.append(tail).toString();
    }

    static String form(Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
        }
        return sb.toString();
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Throwable t) { return s; }
    }

    static Map<String, String> parseQuery(String path) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        int q = path.indexOf('?');
        if (q < 0) return out;
        String query = path.substring(q + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    out.put(java.net.URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
                            java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                } catch (Throwable ignored) {}
            }
        }
        return out;
    }

    static int optInt(JSONObject o, String key, int fallback) {
        Object v = o.opt(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); } catch (Throwable ignored) {}
        }
        return fallback;
    }

    static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v != null && !v.isEmpty()) return v;
        }
        return "";
    }
}
