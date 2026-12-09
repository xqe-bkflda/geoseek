package com.yg.geoseek;

import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * ZCode / 智谱（bigmodel 国内版、zai 国际版 chat.z.ai）CLI 登录。
 * 协议逐行取自 dsh-xdpool vendor/channel-pack/pack.js（MIT (c) 2026 XDTrees, zcode-login.ts / zcode-auth.ts）：
 *   ZCODE_ORIGIN = https://zcode.z.ai
 *   POST /api/v1/oauth/cli/init    body {"provider":"bigmodel"|"zai"}
 *     headers: Authorization: Bearer <随机 flowSecret(32B hex)>, Content-Type: application/json,
 *              User-Agent: ZCode/3.14.3, HTTP-Referer: https://zcode.z.ai,
 *              X-ZCode-App-Version: 3.14.3, X-Platform: win32
 *     response.data.{flow_id, authorize_url, expires_at, poll_interval_sec, poll_token}
 *   GET  /api/v1/oauth/cli/poll/{flow_id}   headers: 同上（无 Content-Type / X-Platform）
 *     data.code === 0 && data.status === "ready" 表示完成；token/data.user.user_id
 *   凭据：zcode_jwt=data.token, device_mid=随机 UUID(稳定持久化), user_id,
 *         account_label=data.user.name||email||user_id, provider="zcode"
 */
public final class ZcodeLogin {

    static final String ORIGIN = "https://zcode.z.ai";
    static final String INIT_URL = ORIGIN + "/api/v1/oauth/cli/init";
    static final String APP_VERSION = "3.14.3";
    static final long MAX_TIMEOUT_MS = 300000L;

    private ZcodeLogin() {}

    /** variant: "bigmodel"（默认）或 "zai"（chat.z.ai 国际版）。 */
    public static Thread start(final LoginSink sink, String variant) {
        // 默认变体按 pack.js 的 ZCODE_LOGIN_PROVIDER = "bigmodel"；仅显式传 "zai" 用国际版。
        final String resolved;
        if (variant == null || variant.isEmpty() || "bigmodel".equalsIgnoreCase(variant)) {
            resolved = "bigmodel";
        } else {
            resolved = "zai";
        }
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    String flowSecret = randomHex(32);
                    String body = new JSONObject().put("provider", resolved).toString();
                    Map<String, String> initHeaders = initHeaders(flowSecret);
                    sink.onProgress("正在申请 ZCode 授权流程 (" + resolved + ")");
                    HttpUtil.Res init = HttpUtil.request(INIT_URL, "POST", initHeaders, body, 30000);
                    if (!init.ok) {
                        sink.onError("授权初始化失败 HTTP " + init.status
                            + (init.body == null ? "" : " " + init.body.substring(0, Math.min(200, init.body.length()))));
                        return;
                    }
                    JSONObject data = HttpUtil.data(init);
                    if (data == null) { sink.onError("授权初始化响应缺少 data"); return; }
                    String flowId = data.optString("flow_id", "");
                    String authorizeUrl = data.optString("authorize_url", "");
                    if (flowId.isEmpty()) { sink.onError("授权初始化响应缺少 flow_id"); return; }
                    if (!authorizeUrl.startsWith("https://")) {
                        sink.onError("授权初始化响应缺少合法的 authorize_url");
                        return;
                    }

                    sink.onState(flowId, authorizeUrl);

                    int intervalSec = data.optInt("poll_interval_sec", 2);
                    if (intervalSec < 1) intervalSec = 2;
                    long pollWait = Math.max(1000L, intervalSec * 1000L);
                    long serverExpires = data.optLong("expires_at", 0L);
                    long deadline = System.currentTimeMillis() + MAX_TIMEOUT_MS;
                    if (serverExpires > 0) {
                        long serverDeadline = serverExpires * 1000L - 1000L;
                        long until = Math.max(0L, serverDeadline - System.currentTimeMillis());
                        deadline = Math.min(deadline, System.currentTimeMillis() + until);
                    }

                    String pollUrl = ORIGIN + "/api/v1/oauth/cli/poll/" + HttpUtil.enc(flowId);
                    Map<String, String> pollHeaders = pollHeaders(flowSecret);
                    String lastStatus = "";
                    while (System.currentTimeMillis() < deadline) {
                        Thread.sleep(pollWait);
                        HttpUtil.Res poll = HttpUtil.request(pollUrl, "GET", pollHeaders, null, 20000);
                        int code = poll.json == null ? Integer.MIN_VALUE : poll.json.optInt("code", Integer.MIN_VALUE);
                        JSONObject d = HttpUtil.data(poll);
                        String status = d == null ? "" : d.optString("status", "");

                        if (poll.status >= 400 && poll.status < 500
                            && poll.status != 408 && poll.status != 429) {
                            sink.onError("轮询被拒绝 HTTP " + poll.status
                                + (poll.body == null ? "" : " " + poll.body.substring(0, Math.min(200, poll.body.length()))));
                            return;
                        }
                        if (!poll.ok || code != 0 || d == null) {
                            if (!status.equals(lastStatus)) {
                                lastStatus = status;
                                sink.onProgress("等待授权…(status=" + (status.isEmpty() ? "pending" : status) + ")");
                            }
                            continue;
                        }
                        if ("pending".equals(status)) {
                            if (!status.equals(lastStatus)) {
                                lastStatus = status;
                                sink.onProgress("等待授权…");
                            }
                            continue;
                        }
                        if ("failed".equals(status)) {
                            sink.onError("用户拒绝了授权或授权失败");
                            return;
                        }
                        if (!"ready".equals(status)) {
                            sink.onError("轮询响应状态无法识别: " + status);
                            return;
                        }

                        String jwt = d.optString("token", "");
                        JSONObject user = d.optJSONObject("user");
                        String userId = user == null ? "" : user.optString("user_id", user.optString("id", ""));
                        if (jwt.isEmpty() || userId.isEmpty()) {
                            sink.onError("轮询响应缺少关键字段 (token / user_id)");
                            return;
                        }
                        JSONObject third = resolved.equals("zai") ? d.optJSONObject("zai") : d.optJSONObject("bigmodel");
                        String thirdToken = third == null ? "" : third.optString("access_token", third.optString("accessToken", ""));
                        if (thirdToken.isEmpty()) {
                            JSONObject other = resolved.equals("zai") ? d.optJSONObject("bigmodel") : d.optJSONObject("zai");
                            thirdToken = other == null ? "" : other.optString("access_token", other.optString("accessToken", ""));
                        }
                        if (thirdToken.isEmpty()) {
                            sink.onError("轮询响应缺少第三方 access_token");
                            return;
                        }
                        String label = user == null ? "" : user.optString("name", user.optString("email", ""));
                        if (label.isEmpty()) label = userId;

                        JSONObject cred = new JSONObject();
                        cred.put("zcode_jwt", jwt);
                        cred.put("device_mid", UUID.randomUUID().toString());
                        cred.put("user_id", userId);
                        cred.put("account_label", label);
                        cred.put("account_name", label);
                        String phone = phoneFromUserId(userId);
                        if (phone != null) cred.put("phone", phone);
                        if (resolved.equals("zai")) {
                            cred.put("zai_access_token", thirdToken);
                        } else {
                            cred.put("bigmodel_access_token", thirdToken);
                        }
                        cred.put("provider", "zcode");
                        cred.put("app_version", APP_VERSION);
                        cred.put("source", "plugin");
                        sink.onProgress("ZCode \u6388\u6743\u5b8c\u6210");
                        sink.onToken(cred);
                        return;
                    }
                    sink.onError("登录超时（5 分钟）");
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                }
            }
        }, "zcode-login");
        th.start();
        return th;
    }

    static Map<String, String> initHeaders(String flowSecret) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Authorization", "Bearer " + flowSecret);
        h.put("Content-Type", "application/json");
        h.put("User-Agent", "ZCode/" + APP_VERSION);
        h.put("HTTP-Referer", ORIGIN);
        h.put("X-ZCode-App-Version", APP_VERSION);
        h.put("X-Platform", "win32");
        return h;
    }

    static Map<String, String> pollHeaders(String flowSecret) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Authorization", "Bearer " + flowSecret);
        h.put("User-Agent", "ZCode/" + APP_VERSION);
        h.put("HTTP-Referer", ORIGIN);
        h.put("X-ZCode-App-Version", APP_VERSION);
        return h;
    }

    /** \u5bf9\u7167 pack.js phoneFromUserId\uff1a\u53d6 userId \u524d 11 \u4f4d\uff0c\u5339\u914d\u624b\u673a\u53f7\u624d\u8131\u654f\u3002 */
    static String phoneFromUserId(String userId) {
        if (userId == null || userId.length() < 11) return null;
        String head = userId.substring(0, 11);
        if (!head.matches("1[3-9][0-9]{9}")) return null;
        return head.substring(0, 3) + "****" + head.substring(7);
    }

    static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(b.length * 2);
        final char[] hex = "0123456789abcdef".toCharArray();
        for (byte x : b) {
            sb.append(hex[(x >> 4) & 0xf]);
            sb.append(hex[x & 0xf]);
        }
        return sb.toString();
    }
}
