package com.yg.geoseek;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

/** Blocking HTTP + image helpers used by the JS bridge. */
public final class Net {

    public static final String UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) "
      + "Chrome/126.0.0.0 Mobile Safari/537.36";

    private Net() {}

    public static String request(String url, String method, JSONObject headers, String body, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod(method == null || method.isEmpty() ? "GET" : method);
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            c.setRequestProperty("Accept", "*/*");
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (headers != null) {
                Iterator<String> it = headers.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = headers.optString(k, "");
                    if ("Host".equalsIgnoreCase(k) || "Content-Length".equalsIgnoreCase(k)) continue;
                    c.setRequestProperty(k, v);
                }
            }
            if (body != null && !body.isEmpty()) {
                c.setDoOutput(true);
                byte[] raw = body.getBytes("UTF-8");
                c.setRequestProperty("Content-Type",
                        c.getRequestProperty("Content-Type") != null ? c.getRequestProperty("Content-Type") : "application/json; charset=utf-8");
                OutputStream os = c.getOutputStream();
                os.write(raw);
                os.flush();
                os.close();
            }
            int code = c.getResponseCode();
            InputStream is;
            try {
                is = c.getInputStream();
            } catch (Throwable t) {
                is = c.getErrorStream();
            }
            if (is == null) {
                JSONObject o = new JSONObject();
                o.put("status", code);
                o.put("body", "");
                o.put("ok", code >= 200 && code < 400);
                return o.toString();
            }
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) is = new GZIPInputStream(is);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            int total = 0;
            while ((r = is.read(buf)) > 0) {
                total += r;
                if (total > 12 * 1024 * 1024) break;
                bo.write(buf, 0, r);
            }
            is.close();
            String text = new String(bo.toByteArray(), "UTF-8");
            JSONObject o = new JSONObject();
            o.put("status", code);
            o.put("ok", code >= 200 && code < 400);
            o.put("body", text);
            return o.toString();
        } catch (Throwable t) {
            try {
                JSONObject o = new JSONObject();
                o.put("status", 0);
                o.put("ok", false);
                o.put("error", String.valueOf(t.getClass().getSimpleName()) + ": " + t.getMessage());
                return o.toString();
            } catch (Throwable ignored) {
                return "{\"ok\":false,\"error\":\"io\"}";
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Download an image and return it as a JPEG data URL scaled to maxSide (0 = keep). */
    public static String imageAsDataUrl(String url, int maxSide, String referer) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "image/webp,image/apng,image/*,*/*;q=0.8");
            if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            if (code < 200 || code >= 400) return "";
            InputStream is = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r, total = 0;
            while ((r = is.read(buf)) > 0) {
                total += r;
                if (total > 10 * 1024 * 1024) break;
                bo.write(buf, 0, r);
            }
            is.close();
            byte[] raw = bo.toByteArray();
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, probe);
            Bitmap bmp;
            if (probe.outWidth <= 0) return "";
            if (maxSide > 0 && Math.max(probe.outWidth, probe.outHeight) > maxSide * 2) {
                int sample = 1;
                while (Math.max(probe.outWidth, probe.outHeight) / (sample * 2) >= maxSide) sample *= 2;
                BitmapFactory.Options op = new BitmapFactory.Options();
                op.inSampleSize = sample;
                bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, op);
            } else {
                bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
            }
            if (bmp == null) return "";
            if (maxSide > 0) {
                int longest = Math.max(bmp.getWidth(), bmp.getHeight());
                if (longest > maxSide) {
                    float s = (float) maxSide / longest;
                    Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(bmp.getWidth() * s)),
                            Math.max(1, Math.round(bmp.getHeight() * s)), true);
                    if (scaled != bmp) bmp.recycle();
                    bmp = scaled;
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out);
            bmp.recycle();
            return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
