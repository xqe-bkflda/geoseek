package com.yg.geoseek;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/** 全渠道统一账号池：accounts.json 位于 App 私有目录，XdAccounts/XdPool 共用。 */
public final class AccountStore {
    private final Context ctx;
    public AccountStore(Context c) { ctx = c; }

    private File file() { return new File(ctx.getFilesDir(), "accounts.json"); }

    public JSONArray load() {
        try {
            File f = file();
            if (!f.isFile()) return new JSONArray();
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            JSONArray a = new JSONObject(new String(bo.toByteArray(), "UTF-8")).optJSONArray("accounts");
            return a == null ? new JSONArray() : a;
        } catch (Throwable t) { return new JSONArray(); }
    }

    private void save(JSONArray arr) {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("accounts", arr);
            FileOutputStream fo = new FileOutputStream(file());
            fo.write(root.toString().getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignored) {}
    }

    /**
     * 覆盖式写入凭据：同 provider + 同 user_id/uid/access_token 视为同一账号，先删后写。
     * provider 取自 credential.provider（无则用传入的 fallback）。
     */
    public void upsert(JSONObject cred, String providerFallback) {
        try {
            String provider = cred.optString("provider", providerFallback);
            String uid = cred.optString("user_id", cred.optString("uid", ""));
            String tk = cred.optString("access_token", cred.optString("accessToken", ""));
            JSONArray out = new JSONArray();
            JSONArray arr = load();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null) continue;
                JSONObject c = a.optJSONObject("credential");
                if (c == null) { out.put(a); continue; }
                String cp = c.optString("provider", "");
                String cu = c.optString("user_id", c.optString("uid", ""));
                String ct = c.optString("access_token", c.optString("accessToken", ""));
                boolean same = cp.equalsIgnoreCase(provider)
                    && ((!uid.isEmpty() && uid.equals(cu)) || (!tk.isEmpty() && tk.equals(ct)));
                if (!same) out.put(a);
            }
            JSONObject row = new JSONObject();
            row.put("id", provider + System.currentTimeMillis());
            row.put("label", cred.optString("nickname", provider));
            cred.put("provider", provider);
            row.put("credential", cred);
            row.put("savedAtMs", System.currentTimeMillis());
            out.put(row);
            save(out);
        } catch (Throwable ignored) {}
    }
}
