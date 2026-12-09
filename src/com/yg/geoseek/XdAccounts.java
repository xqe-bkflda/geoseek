package com.yg.geoseek;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;

/**
 * 读取 dsh-xdpool 的账号池（免 Key 视觉模型的凭据来源）。
 *
 * 查找顺序：
 *  1) 应用私有目录 files/accounts.json（用户手动导入，优先级最高）
 *  2) $DSH_HOME/.xdpool/accounts.json（与本机 dsh 共用）
 *  3) /root/.dsh/.xdpool/accounts.json（调试路径）
 *
 * 只读，不写回；任何失败都返回空数组而不是抛错，界面据此降级为手填 Key。
 */
public final class XdAccounts {

    private XdAccounts() {}

    public static File[] candidates(Context ctx) {
        java.util.List<File> out = new java.util.ArrayList<File>();
        // 只认 App 私有目录：登录器把凭据写进这里，不再读取任何外部/公共路径
        try {
            if (ctx != null) out.add(new File(ctx.getFilesDir(), "accounts.json"));
        } catch (Throwable ignored) {}
        return out.toArray(new File[0]);
    }

    /** 返回可用账号数组，可能为空。每个元素保留 credential 原样。 */
    public static JSONArray load(Context ctx) {
        for (File f : candidates(ctx)) {
            try {
                if (f == null || !f.isFile() || f.length() <= 0 || f.length() > 4 * 1024 * 1024) continue;
                String json = read(f);
                JSONArray arr = XdPool.pickAccounts(json);
                if (arr != null && arr.length() > 0) return arr;
            } catch (Throwable ignored) {
            }
        }
        return new JSONArray();
    }

    private static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) bo.write(buf, 0, r);
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
    }

    /** 摘要：只给界面显示渠道与可用性，不外泄 token。 */
    public static String summary(Context ctx) {
        try {
            JSONArray arr = load(ctx);
            JSONArray out = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null) continue;
                JSONObject cred = a.optJSONObject("credential");
                JSONObject row = new JSONObject();
                row.put("label", a.optString("label", "账号" + (i + 1)));
                row.put("domain", cred == null ? "" : cred.optString("domain", ""));
                boolean hasToken = cred != null
                    && (cred.optString("accessToken", "").length() > 20
                        || cred.optString("access_token", "").length() > 20);
                row.put("hasToken", hasToken);
                out.put(row);
            }
            return out.toString();
        } catch (Throwable t) {
            return "[]";
        }
    }
}
