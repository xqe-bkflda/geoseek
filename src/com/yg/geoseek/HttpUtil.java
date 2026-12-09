package com.yg.geoseek;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/** 渠道登录器共用 HTTP 工具：统一返回 {status, body, json, ok}。 */
public final class HttpUtil {
    private HttpUtil() {}

    public static final class Res {
        public int status;
        public String body;
        public JSONObject json;
        public boolean ok;
        public String error;
    }

    public static Res request(String url, String method, Map<String, String> headers, String body, int timeout) {
        Res r = new Res();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(timeout > 0 ? timeout : 20000);
            c.setReadTimeout(timeout > 0 ? timeout : 30000);
            c.setInstanceFollowRedirects(true);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    if ("Host".equalsIgnoreCase(e.getKey()) || "Content-Length".equalsIgnoreCase(e.getKey())) continue;
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            if (body != null && !body.isEmpty()) {
                c.setDoOutput(true);
                byte[] raw = body.getBytes("UTF-8");
                OutputStream os = c.getOutputStream();
                os.write(raw); os.flush(); os.close();
            }
            r.status = c.getResponseCode();
            InputStream is = r.status >= 200 && r.status < 300 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (is != null) {
                byte[] b = new byte[8192]; int n;
                while ((n = is.read(b)) > 0 && bo.size() < 2 * 1024 * 1024) bo.write(b, 0, n);
                is.close();
            }
            r.body = new String(bo.toByteArray(), "UTF-8");
            r.ok = r.status >= 200 && r.status < 300;
            try { r.json = new JSONObject(r.body); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            r.error = String.valueOf(t.getMessage());
            r.status = 0;
        } finally {
            if (c != null) c.disconnect();
        }
        return r;
    }

    public static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Throwable t) { return s; }
    }

    /** 取响应里的 data 对象，multiple 层兼容 {code,data:{...}}。 */
    public static JSONObject data(Res r) {
        if (r == null || r.json == null) return null;
        JSONObject d = r.json.optJSONObject("data");
        return d != null ? d : r.json;
    }
}
