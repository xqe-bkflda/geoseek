package com.yg.geoseek;

import android.util.Base64;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Raccoon（商汤）扫码登录 —— 协议逐行取自 dsh-xdpool vendor/channel-pack/pack.js
 * （MIT (c) 2026 XDTrees，见 raccoon.ts / raccoon-oauth.ts / raccoon-login-page.ts）。
 *
 * 原实现在桌面端起本地 HTTP 服务（RACCOON_LOGIN_PAGE_PATHS:
 *   login=/raccoon/login, poll=/raccoon/poll, smsSend=/raccoon/sms/send,
 *   smsVerify=/raccoon/sms/verify），页面内嵌二维码 + 轮询 + 短信表单。
 * Android 侧省掉本地服务器，直接跑同一套远端协议：
 *
 *  1. qrCode = randomBytes(16).toString("hex")（32 位十六进制）
 *  2. 二维码页 = https://xiaohuanxiong.com/login/mp?code={qrCode}&appname=商汤小熊官网
 *     —— 通过 onState(qrCode, 二维码页URL) 交给 LoginActivity 的 WebView 显示
 *  3. 轮询 POST https://xiaohuanxiong.com/api/web/auth/v1/login_with_qrcode_code
 *     body={"qrcode_code": qrCode}, headers={Content-Type: application/json}
 *  4. envelope.code===0 && data.status:
 *       pending/logging → 继续轮询；canceled → 重新生成二维码；
 *       success → data.access_token / data.refresh_token，expires_at 从 JWT exp 解出
 *  5. 补全信息 GET /api/web/auth/v1/user_info（Authorization: Bearer ...）
 *     → data.id=user_id，data.name=nickname
 *
 * 限制：短信登录路径（send_sms 图形验证码 captcha_param + AES-CFB 加密手机号，
 * 密钥 senseraccoon2023）需要滑块验证交互，后台线程无法完成，本实现只走扫码。
 */
public final class RaccoonLogin {

    static final String API_BASE = "https://xiaohuanxiong.com";
    static final String AUTH_PREFIX = "/api/web/auth/v1";
    static final String QR_PAGE_PATH = "/login/mp";
    static final String APP_NAME = "商汤小熊官网";
    static final String UA = "Raccoon Work/1.0.35 (Windows)";
    static final long LOGIN_TIMEOUT_MS = 5 * 60 * 1000L;

    private RaccoonLogin() {}

    private static String enc(String s) { return HttpUtil.enc(s); }

    private static String randomQrCode() {
        byte[] b = new byte[16];
        new java.security.SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    private static String buildQrUrl(String code) {
        return API_BASE + QR_PAGE_PATH + "?code=" + enc(code) + "&appname=" + enc(APP_NAME);
    }

    /** pack.js decodeJwtExpMs：取 JWT payload 的 exp（秒）转毫秒。 */
    private static String decodeJwtExpMs(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length < 2) return "";
            String payload = parts[1];
            while (payload.length() % 4 != 0) payload += "=";
            byte[] raw = Base64.decode(payload, Base64.URL_SAFE | Base64.NO_WRAP);
            JSONObject o = new JSONObject(new String(raw, "UTF-8"));
            double exp = o.optDouble("exp", 0);
            if (exp > 0) return String.valueOf((long) (exp * 1000L));
        } catch (Throwable ignored) {}
        return "";
    }

    /** pack.js parseEnvelope2：code 数字，0 成功；data 必须是对象。 */
    private static JSONObject envelope(HttpUtil.Res r) throws Exception {
        if (r == null || r.json == null) {
            throw new Exception("Raccoon 响应不是 JSON: " + (r == null ? "" : r.body));
        }
        int code = r.json.optInt("code", r.status >= 400 ? r.status : 0);
        if (code != 0) {
            throw new Exception("Raccoon 失败: "
                    + r.json.optString("message", r.json.optString("details", String.valueOf(code))));
        }
        JSONObject d = r.json.optJSONObject("data");
        return d == null ? new JSONObject() : d;
    }

    private static Map<String, String> jsonHeaders() {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/json");
        h.put("Accept", "application/json");
        h.put("User-Agent", UA);
        return h;
    }

    /** pack.js fetchRaccoonUserInfo → {id, name}。 */
    private static JSONObject userInfo(String token) {
        try {
            Map<String, String> h = new LinkedHashMap<String, String>();
            h.put("Accept", "application/json");
            h.put("Content-Type", "application/json");
            h.put("Authorization", "Bearer " + token);
            h.put("X-Org-Code", "");
            h.put("X-Raccoon-Language", "zh");
            h.put("User-Agent", UA);
            HttpUtil.Res r = HttpUtil.request(API_BASE + AUTH_PREFIX + "/user_info", "GET", h, null, 60000);
            if (r == null || r.json == null || !r.ok) return new JSONObject();
            JSONObject d = envelope(r);
            JSONObject out = new JSONObject();
            String id = d.optString("id", "");
            String name = d.optString("name", "");
            if (!id.isEmpty()) out.put("user_id", id);
            if (!name.isEmpty()) out.put("nickname", name);
            return out;
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    private static void finishLogin(LoginSink sink, JSONObject data) throws Exception {
        String access = data.optString("access_token", "");
        if (access.isEmpty()) return; // 视作 pending
        String refresh = data.optString("refresh_token", "");
        JSONObject cred = new JSONObject();
        cred.put("access_token", access);
        if (!refresh.isEmpty()) cred.put("refresh_token", refresh);
        String exp = decodeJwtExpMs(access);
        if (!exp.isEmpty()) cred.put("expires_at", exp);
        cred.put("domain", "xiaohuanxiong.com");
        cred.put("provider", "raccoon");
        JSONObject info = userInfo(access);
        String uid = info.optString("user_id", "");
        String nick = info.optString("nickname", "");
        if (!uid.isEmpty()) cred.put("user_id", uid);
        if (!nick.isEmpty()) cred.put("nickname", nick);
        sink.onToken(cred);
    }

    /** 起扫码登录：显示二维码页 + 后台轮询 5 分钟。 */
    public static Thread start(final LoginSink sink) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    String qrCode = randomQrCode();
                    sink.onState(qrCode, buildQrUrl(qrCode));
                    long deadline = System.currentTimeMillis() + LOGIN_TIMEOUT_MS;
                    while (System.currentTimeMillis() < deadline) {
                        Thread.sleep(1200);
                        JSONObject body = new JSONObject();
                        body.put("qrcode_code", qrCode);
                        HttpUtil.Res r = HttpUtil.request(
                                API_BASE + AUTH_PREFIX + "/login_with_qrcode_code",
                                "POST", jsonHeaders(), body.toString(), 60000);
                        JSONObject d;
                        try {
                            d = envelope(r);
                        } catch (Throwable e) {
                            sink.onProgress("等待扫码…");
                            continue;
                        }
                        String status = d.optString("status", "pending");
                        if ("success".equals(status)) {
                            finishLogin(sink, d);
                            return;
                        } else if ("canceled".equals(status)) {
                            qrCode = randomQrCode();
                            sink.onState(qrCode, buildQrUrl(qrCode));
                            sink.onProgress("已取消，已换新二维码");
                        } else if ("logging".equals(status)) {
                            sink.onProgress("已扫码，正在登录…");
                        } else {
                            sink.onProgress("等待扫码…");
                        }
                    }
                    sink.onError("登录超时（5 分钟）");
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                }
            }
        }, "raccoon-login");
        th.start();
        return th;
    }
}
