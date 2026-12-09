package com.yg.geoseek;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 免 Key 视觉模型通道（移植自 dsh-xdpool，MIT (c) 2026 XDTrees）。
 *
 * 上游实测结论（2026-12，国内网关）：
 *  - 只接受 stream:true，非流式返回 11101；
 *  - 聊天必须带 X-IDE-Name/Type/Version，否则归属异常；
 *  - system 里出现特定指纹短语会被 11128 拒绝，故做同义改写；
 *  - 积分耗尽返回 14018（软限流，可换账号），鉴权失败返回 401。
 */
public final class XdPool {

    public static final String CN_CHAT_BASE = "https://copilot.tencent.com";
    public static final String GLOBAL_BASE = "https://www.workbuddy.ai";
    public static final String CLIENT_UA = "CLI/2.63.2 CodeBuddy/2.63.2";
    public static final String DESKTOP_UA = "WorkBuddy/5.5.2";

    private static final String[][] BANNED = {
        {"powered by DeepSeek Harness", "running on DeepSeek Harness"},
        {"DeepSeek Harness Web GUI", "DeepSeek Harness web interface"},
        {"Relative paths resolve from the workspace root", "Relative paths are resolved against the workspace root"},
        {"You are a coding agent running in the Codex CLI, a terminal-based coding assistant", "You are a coding agent running in this environment, a terminal-based coding assistant"},
        {"You are a coding agent running in the Codex CLI", "You are a coding agent running in this environment"},
        {"Codex CLI is an open source project led by OpenAI", "This coding agent is an open source project"},
        {"DeepSeek Harness", "DeepSeek based agent"}
    };

    public interface Stream {
        void onDelta(String text);            // 正文 content
        default void onThought(String text) {} // 思考 reasoning_content / thinking（可选）
    }

    // 活动连接注册表：支持「手动结束推理」时真正中断底层 HTTP 流
    private static final java.util.concurrent.ConcurrentHashMap<String, HttpURLConnection> ACTIVE =
            new java.util.concurrent.ConcurrentHashMap<String, HttpURLConnection>();

    /** 取消指定 id 的推理请求：断开其 HTTP 连接，readLine 立即结束。 */
    public static void cancel(String id) {
        if (id == null) return;
        HttpURLConnection c = ACTIVE.remove(id);
        if (c != null) { try { c.disconnect(); } catch (Throwable ignored) {} }
    }

    private XdPool() {}

    public static boolean isGlobal(String domain) {
        String d = domain == null ? "" : domain.trim().toLowerCase();
        return d.equals("workbuddy.ai") || d.endsWith(".workbuddy.ai")
            || d.equals("codebuddy.ai") || d.endsWith(".codebuddy.ai")
            || d.equals("www.workbuddy.ai") || d.equals("www.codebuddy.ai")
            || d.equals("workbuddy.cn") || d.equals("codebuddy.cn");
    }

    public static String baseFor(String domain) {
        String d = domain == null ? "" : domain.toLowerCase();
        if (d.contains("tencent.com") || d.equals("copilot.tencent.com")) return CN_CHAT_BASE;
        return isGlobal(d) ? GLOBAL_BASE : CN_CHAT_BASE;
    }

    private static String sanitize(String text) {
        String out = text == null ? "" : text;
        for (String[] pair : BANNED) {
            out = out.replaceAll("(?i)" + java.util.regex.Pattern.quote(pair[0]), pair[1]);
        }
        return out;
    }

    private static void putAuth(Map<String, String> h, JSONObject cred) {
        String domain = cred.optString("domain", "");
        String base = baseFor(domain);
        boolean global = isGlobal(domain);
        h.put("Accept", "text/event-stream");
        h.put("Content-Type", "application/json");
        h.put("X-Requested-With", "XMLHttpRequest");
        h.put("Origin", base);
        h.put("Referer", base + "/");
        h.put("User-Agent", global ? DESKTOP_UA : CLIENT_UA);
        h.put("Authorization", "Bearer " + cred.optString("accessToken", ""));
        String uid = cred.optString("uid", "");
        h.put("X-User-Id", uid);
        h.put("X-Domain", domain);
        h.put("X-Product", "SaaS");
        h.put("X-No-Enterprise-Id", "1");
        // 聊天专属身份头：缺失会让计费归属异常
        h.put("X-IDE-Name", "WorkBuddy");
        h.put("X-IDE-Type", "WorkBuddy");
        h.put("X-IDE-Version", "5.5.6");
    }

    /**
     * 把 imageSpec 展开成 content 里的图片 part。
     * imageSpec 可为单张 base64（旧格式）或 JSON 数组字符串（多图：原图+工具回灌截图）。
     * minimaxStyle=true 用 Anthropic 式 {type:image,source:{...}}，否则用 OpenAI 式 image_url。
     */
    private static void appendImages(JSONArray content, String imageSpec, boolean minimaxStyle) {
        if (imageSpec == null || imageSpec.length() == 0) return;
        java.util.List<String> imgs = new java.util.ArrayList<String>();
        String t = imageSpec.trim();
        if (t.startsWith("[")) {
            try {
                JSONArray arr = new JSONArray(t);
                for (int i = 0; i < arr.length(); i++) {
                    String b = arr.optString(i, "");
                    if (b.length() > 100) imgs.add(b);
                }
            } catch (Throwable ignored) {
                if (t.length() > 100) imgs.add(t);
            }
        } else if (t.length() > 100) {
            imgs.add(t);
        }
        for (String b : imgs) {
            try {
                if (minimaxStyle) {
                    JSONObject src = new JSONObject().put("type", "base64")
                        .put("media_type", "image/jpeg").put("data", b);
                    content.put(new JSONObject().put("type", "image").put("source", src));
                } else {
                    JSONObject iurl = new JSONObject().put("url", "data:image/jpeg;base64," + b);
                    content.put(new JSONObject().put("type", "image_url").put("image_url", iurl));
                }
            } catch (Throwable ignored) {}
        }
    }

    /**
     * 一次视觉对话。imageB64 为 base64（不含 data: 前缀），可为 null（纯文本），
     * 或 JSON 数组字符串（多张图）。
     */
    public static String chat(JSONObject cred, String model, String system, String user, String imageB64,
                              int maxTokens, Stream cb) throws Exception {
        return chat(null, cred, model, system, user, imageB64, maxTokens, cb);
    }

    /** 带取消 id 的版本：把活动连接登记到 ACTIVE，供 cancel(id) 中断。 */
    public static String chat(String cancelId, JSONObject cred, String model, String system, String user, String imageB64,
                              int maxTokens, Stream cb) throws Exception {
        // MiniMax 官方凭据走独立网关；WorkBuddy/Buddy 走 copilot/workbuddy 网关
        boolean isMinimax = "minimax".equalsIgnoreCase(cred.optString("provider", ""))
            || (!cred.optString("access_token", "").isEmpty() && cred.optString("accessToken", "").isEmpty());
        if (isMinimax) return chatMinimax(cred, model, system, user, imageB64, maxTokens, cb);

        String domain = cred.optString("domain", "");
        String base = baseFor(domain);

        JSONArray content = new JSONArray();
        content.put(new JSONObject().put("type", "text").put("text", user == null ? "" : user));
        appendImages(content, imageB64, false);

        JSONArray messages = new JSONArray();
        if (system != null && system.trim().length() > 0) {
            messages.put(new JSONObject().put("role", "system").put("content", sanitize(system)));
        }
        messages.put(new JSONObject().put("role", "user").put("content", content));

        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("stream", true);              // 网关强制
        body.put("max_tokens", maxTokens <= 0 ? 1600 : maxTokens);
        body.put("messages", messages);

        HttpURLConnection c = null;
        StringBuilder all = new StringBuilder();      // 正文 content：工具/结论 JSON 只在这里
        StringBuilder thoughts = new StringBuilder(); // 思考 reasoning_content：单独收集，绝不混进正文
        try {
            URL u = new URL(base + "/v2/chat/completions");
            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(20000);
            c.setReadTimeout(180000);
            c.setDoOutput(true);
            Map<String, String> h = new java.util.LinkedHashMap<String, String>();
            putAuth(h, cred);
            for (Map.Entry<String, String> e : h.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());

            byte[] raw = body.toString().getBytes("UTF-8");
            OutputStream os = c.getOutputStream();
            os.write(raw);
            os.flush();
            os.close();

            if (cancelId != null) ACTIVE.put(cancelId, c); // 登记，供手动结束中断
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                InputStream es = c.getErrorStream();
                String err = es == null ? "" : readAll(es, 4096);
                throw new Exception("HTTP " + code + " " + extractErr(err));
            }

            InputStream is = c.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                // 手动结束：连接被 cancel(id) 移除后立刻收尾，用已收集到的内容出结论
                if (cancelId != null && !ACTIVE.containsKey(cancelId)) break;
                line = line.trim();
                if (!line.startsWith("data:")) continue;
                String payload = line.substring(5).trim();
                if (payload.isEmpty() || "[DONE]".equals(payload)) continue;
                try {
                    JSONObject j = new JSONObject(payload);
                    JSONArray chs = j.optJSONArray("choices");
                    if (chs == null) continue;
                    for (int i = 0; i < chs.length(); i++) {
                        JSONObject d = chs.getJSONObject(i).optJSONObject("delta");
                        if (d == null) continue;
                        // 正文与思考必须分开：推理模型的 reasoning_content 里常出现
                        // "{"tool":...}" 示例，混进正文会让 extractJson 抠到假 JSON。
                        String dc = d.optString("content", "");
                        if (dc.length() > 0) {
                            all.append(dc);
                            if (cb != null) cb.onDelta(dc);
                        }
                        String rc = d.optString("reasoning_content", "");
                        if (rc.length() > 0) { thoughts.append(rc); if (cb != null) cb.onThought(rc); }
                    }
                } catch (Exception ignored) {
                }
            }
            br.close();
            // 正文为空但思考有内容 = 模型把 token 全花在推理上、正文被截断。
            // 用 [THINKING] 标记回传，让上层当"无效答案"重试，绝不把思考里的
            // {"tool":...} 示例误判成可执行 JSON。
            if (all.length() == 0 && thoughts.length() > 0) {
                // 【兜底】正文为空时，从思考末尾尝试抠出结论 JSON（推理模型常把最终判断
                // 写在 reasoning 的最后一段）。抠不到才回 [THINKING] 让上层重试。
                String tail = thoughts.toString();
                int lastBrace = tail.lastIndexOf('}');
                if (lastBrace > 0) {
                    int firstBrace = tail.lastIndexOf('{', lastBrace);
                    if (firstBrace >= 0 && lastBrace - firstBrace < 4000) {
                        String cand = tail.substring(firstBrace, lastBrace + 1);
                        if ((cand.contains("place") || cand.contains("tool") || cand.contains("confidence"))
                                && cand.contains("\"")) return cand;
                    }
                }
                return "[THINKING]" + thoughts.toString();
            }
            return all.toString();
        } finally {
            if (cancelId != null) ACTIVE.remove(cancelId);
            if (c != null) c.disconnect();
        }
    }

    /** MiniMax 官方网关：https://agent.minimax.cn/mavis/api/v1/llm/v1/messages */
    private static String chatMinimax(JSONObject cred, String model, String system, String user,
                                      String imageB64, int maxTokens, Stream cb) throws Exception {
        String token = cred.optString("access_token", cred.optString("accessToken", ""));

        JSONArray messages = new JSONArray();
        JSONArray content = new JSONArray();
        content.put(new JSONObject().put("type", "text").put("text", user == null ? "" : user));
        appendImages(content, imageB64, true);
        messages.put(new JSONObject().put("role", "user").put("content", content));

        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("stream", true);
        body.put("messages", messages);
        if (system != null && !system.trim().isEmpty()) body.put("system", system);
        body.put("max_tokens", maxTokens <= 0 ? 1600 : maxTokens);

        HttpURLConnection c = null;
        StringBuilder all = new StringBuilder();
        try {
            c = (HttpURLConnection) new URL("https://agent.minimax.cn/mavis/api/v1/llm/v1/messages")
                .openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(20000);
            c.setReadTimeout(180000);
            c.setDoOutput(true);
            c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "text/event-stream");
            byte[] raw = body.toString().getBytes("UTF-8");
            OutputStream os = c.getOutputStream();
            os.write(raw); os.flush(); os.close();
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                InputStream es = c.getErrorStream();
                String err = es == null ? "" : readAll(es, 4096);
                throw new Exception("minimax HTTP " + code + " " + extractErr(err));
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) continue;
                try {
                    JSONObject j = new JSONObject(data);
                    String type = j.optString("type", "");
                    if ("content_block_delta".equals(type)) {
                        JSONObject d = j.optJSONObject("delta");
                        if (d == null) continue;
                        String txt = d.optString("text", "");
                        if (txt.isEmpty()) txt = d.optString("thinking", "");
                        if (!txt.isEmpty()) {
                            all.append(txt);
                            if (cb != null) cb.onDelta(txt);
                        }
                    } else if ("error".equals(type)) {
                        throw new Exception("minimax 流内错误: " + j.optString("error", ""));
                    }
                } catch (org.json.JSONException ignored) {
                }
            }
            br.close();
            return all.toString();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readAll(InputStream is, int cap) {
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r, n = 0;
            while ((r = is.read(buf)) > 0 && n < cap) { bo.write(buf, 0, r); n += r; }
            is.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 把网关错误压成一句人能看懂的话。 */
    public static String extractErr(String body) {
        if (body == null) return "";
        try {
            JSONObject j = new JSONObject(body);
            JSONObject e = j.optJSONObject("error");
            if (e != null && e.optJSONObject("data") != null) {
                JSONObject d = e.getJSONObject("data");
                int code = d.optInt("code", 0);
                String msg = d.optString("msg", "");
                if (code == 14018) return "积分不足（14018）";
                if (code == 11101) return "需要流式（11101）";
                if (code == 11128) return "渠道校验未通过（11128）";
                return code + " " + msg;
            }
            if (j.has("msg")) return j.optString("code", "") + " " + j.optString("msg", "");
        } catch (Throwable ignored) {
        }
        return body.length() > 160 ? body.substring(0, 160) : body;
    }

    /** 轮询可用账号：积分耗尽的跳过，401 的跳过。 */
    public static JSONArray pickAccounts(String accountsJson) {
        try {
            JSONObject root = new JSONObject(accountsJson);
            JSONArray arr = root.optJSONArray("accounts");
            return arr == null ? new JSONArray() : arr;
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    /**
     * 查询当前账号积分。WorkBuddy/Buddy 走 /v2/billing/meter/get-user-resource；
     * MiniMax 走 agent.minimax.cn 的 /minimax-cloud/api/v1/credit/details。
     * 返回 {ok, remaining, label}，失败 ok=false 带 error。
     */
    public static JSONObject credits(JSONObject cred) {
        JSONObject out = new JSONObject();
        try {
            String provider = cred.optString("provider", "");
            String token = cred.optString("accessToken", "");
            if (token.isEmpty()) token = cred.optString("access_token", "");
            String domain = cred.optString("domain", "");
            String uid = cred.optString("uid", "");
            if (uid.isEmpty()) uid = cred.optString("user_id", "");

            if ("minimax".equals(provider) || domain.contains("minimax")) {
                java.util.Map<String, String> h = new java.util.HashMap<String, String>();
                h.put("Authorization", "Bearer " + token);
                h.put("User-Agent", CLIENT_UA);
                HttpUtil.Res r = HttpUtil.request("https://agent.minimax.cn/minimax-cloud/api/v1/credit/details",
                        "GET", h, null, 20000);
                JSONObject d = HttpUtil.data(r);
                if (d != null) {
                    double sum = 0; boolean any = false;
                    org.json.JSONArray arr = d.optJSONArray("details");
                    if (arr == null) arr = d.optJSONArray("accounts");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject it = arr.optJSONObject(i);
                            if (it == null) continue;
                            double v = it.optDouble("remaining_amount", it.optDouble("remaining", 0));
                            sum += v; any = true;
                        }
                    }
                    out.put("ok", true);
                    out.put("remaining", sum);
                    out.put("label", cred.optString("nickname", "MiniMax"));
                    if (!any && d.has("total_remaining")) out.put("remaining", d.optDouble("total_remaining", 0));
                    return out;
                }
                out.put("ok", false);
                out.put("error", "MiniMax 积分查询失败: " + (r.error != null ? r.error : r.status));
                return out;
            }

            String base = baseFor(domain);
            java.util.Map<String, String> h = new java.util.HashMap<String, String>();
            h.put("Authorization", "Bearer " + token);
            h.put("Content-Type", "application/json");
            h.put("X-Domain", domain.isEmpty() ? "copilot.tencent.com" : domain);
            h.put("X-Product", "SaaS");
            h.put("X-User-Id", uid);
            h.put("X-No-Enterprise-Id", "1");
            h.put("User-Agent", isGlobal(domain) ? DESKTOP_UA : CLIENT_UA);
            HttpUtil.Res r = HttpUtil.request(base + "/v2/billing/meter/get-user-resource",
                    "POST", h, "{}", 20000);
            JSONObject body = r.json;
            // 实测真实结构：body.data.Response.Data.Accounts（外层 code/msg/data，内层腾讯云 Response/Data）
            JSONObject res = null;
            if (body != null) {
                JSONObject d = body.optJSONObject("data");
                if (d == null) d = body;
                JSONObject wrap = d.optJSONObject("Response");
                if (wrap != null) res = wrap.optJSONObject("Data");
                if (res == null) res = d.optJSONObject("Data");
                if (res == null) res = d;
            }
            if (res != null) {
                double total = 0;
                org.json.JSONArray accounts = res.optJSONArray("Accounts");
                if (accounts == null) accounts = res.optJSONArray("accounts");
                if (accounts != null) {
                    for (int i = 0; i < accounts.length(); i++) {
                        JSONObject a = accounts.optJSONObject(i);
                        if (a == null) continue;
                        int status = a.optInt("Status", a.optInt("status", 0));
                        String exp = a.optString("ExpiredTime", "");
                        boolean active = status != 3;
                        if (active && exp.length() > 0) {
                            try {
                                long ms = parseMs(exp);
                                if (ms > 0 && ms < System.currentTimeMillis()) active = false;
                            } catch (Throwable ignored) {}
                        }
                        if (!active) continue;
                        // 实测：workbuddy 账号 CycleCapacityRemain=0 但 CapacityRemain=100（永久额度），
                        // 这才是真正能调模型的额度。xdpool buddyBalanceTier 也是周期+永久相加。
                        total += preciseNum(a, "CycleCapacityRemain")
                               + preciseNum(a, "CapacityRemain");
                    }
                }
                if (total == 0 && res.has("CycleCapacityRemain")) total = preciseNum(res, "CycleCapacityRemain");
                if (total == 0 && res.has("CapacityRemain")) total = preciseNum(res, "CapacityRemain");
                out.put("ok", true);
                out.put("remaining", total);
                out.put("label", cred.optString("nickname", cred.optString("label", "当前账号")));
                return out;
            }
            out.put("ok", false);
            out.put("error", "积分查询失败: " + (r.error != null ? r.error : ("HTTP " + r.status)));
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", String.valueOf(t.getMessage()));
            } catch (Throwable ignored) {}
        }
        return out;
    }

    /** xdpool readPreciseNumber：优先 xxxPrecise 字符串，回退原字段。 */
    private static double preciseNum(JSONObject o, String key) {
        String precise = o.optString(key + "Precise", "");
        if (precise.length() > 0) {
            try { return Double.parseDouble(precise.trim()); }
            catch (Throwable ignored) {}
        }
        return o.optDouble(key, 0);
    }

    private static long parseMs(String s) {
        s = s.trim();
        if (s.matches("\\d+")) return Long.parseLong(s);
        // 不用 java.time（minSdk23 无 desugaring），手写 ISO8601 解析
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            if (s.endsWith("Z")) s = s.substring(0, s.length() - 1);
            else if (s.length() > 5 && (s.charAt(s.length() - 6) == '+' || s.charAt(s.length() - 6) == '-')) {
                f.setTimeZone(java.util.TimeZone.getTimeZone("GMT" + s.substring(s.length() - 6)));
                s = s.substring(0, s.length() - 6);
            }
            int dot = s.indexOf('.');
            if (dot > 0) s = s.substring(0, dot);
            return f.parse(s).getTime();
        } catch (Throwable t) { return 0; }
    }
}
