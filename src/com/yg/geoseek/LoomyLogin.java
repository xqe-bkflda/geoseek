package com.yg.geoseek;

import android.util.Base64;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Loomy（讯飞）微信扫码登录 —— 协议逐行取自 dsh-xdpool vendor/channel-pack/pack.js
 * （MIT (c) 2026 XDTrees，见 loomy-wechat.ts / loomy-wechat-login.ts / loomy-oauth.ts /
 * loomy-sign.ts / loomy.ts）。
 *
 * 流程（不碰官方回调页，实测回调 404，改用长轮询直取 wx_code）：
 *  1. state=randomUUID，授权页 https://open.weixin.qq.com/connect/qrconnect?...&state=
 *  2. GET 授权页（UA=WECHAT_UA，Referer=open.weixin.qq.com），从 HTML 正则提取二维码 uuid
 *  3. 二维码图片 = https://open.weixin.qq.com/connect/qrcode/{uuid}
 *     —— 通过 onState(uuid, authUrl) 交给 LoginActivity 的 WebView 打开授权页（页内即二维码）
 *  4. 长轮询 GET https://long.open.weixin.qq.com/connect/l/qrconnect?uuid=&last=&_=
 *     解析 wx_errcode / wx_code：405+code=confirmed；404/405 无 code=scanned（继续轮询）；
 *     403=cancelled；402=expired
 *  5. confirmed → POST {accountBase}/login/thirdAccount/bind/auth（HMAC-SHA1 签名）拿 rcode/bind/nickname
 *  6. bind==1 → POST /login/thirdAccount/bind/skip 拿 session/userid
 *  7. 凭据：access_token=session，user_id=userid，expires_at=now+14天（本地推算，服务端不下发）
 *
 * 限制：bind==0（首次使用）需短信绑手机号，原实现靠本地 HTML 表单交互收集；
 * 本 Android 登录器无法在后台线程收集用户输入，检测到 need_phone 时回调 onError 说明。
 */
public final class LoomyLogin {

    static final String WECHAT_APP_ID = "wx18d60be432287cf8";
    static final String WECHAT_REDIRECT_URI = "https://loomy.xunfei.cn/oauth/wechat/callback";
    static final String WECHAT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    static final String ACCOUNT_BASE = "https://account.xfinfr.com";
    static final String AK_ID = "2thryby66wxi53sk";
    static final String AK_SECRET = "zsak6eadrbawz683wf5r3m2snrwj868r";
    static final String APP_ID = "GM3LOOMY";
    static final String OK_CODE = "000000";
    static final long SESSION_TTL_SEC = 1209600L;
    static final long LOGIN_TIMEOUT_MS = 5 * 60 * 1000L;

    static final Pattern UUID_PATTERN = Pattern.compile("^[A-Za-z0-9_\\-=+/]{6,64}$");
    static final Pattern QR_UUID = Pattern.compile("/connect/qrcode/([A-Za-z0-9_\\-=+/]+)");
    static final Pattern POLL_UUID = Pattern.compile("l/qrconnect\\?uuid=([A-Za-z0-9_\\-=+/]+)");
    static final Pattern ERRCODE = Pattern.compile("wx_errcode\\s*=\\s*(\\d+)");
    static final Pattern WXCODE = Pattern.compile("wx_code\\s*=\\s*'([^']*)'");

    private LoomyLogin() {}

    private static String enc(String s) { return HttpUtil.enc(s); }

    private static String join(String[] parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    private static String utcNow() {
        SimpleDateFormat sdf = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("GMT"));
        return sdf.format(new Date());
    }

    private static String md5Base64(String data) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
        return Base64.encodeToString(md.digest(data.getBytes("UTF-8")), Base64.NO_WRAP);
    }

    private static String hmacSha1Base64(String key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(key.getBytes("UTF-8"), "HmacSHA1"));
        return Base64.encodeToString(mac.doFinal(data.getBytes("UTF-8")), Base64.NO_WRAP);
    }

    private static String match1(String s, Pattern p) {
        if (s == null) return "";
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : "";
    }

    private static boolean validUuid(String s) {
        return s != null && UUID_PATTERN.matcher(s).matches();
    }

    /** pack.js buildLoomyWechatAuthUrl。 */
    private static String buildAuthUrl(String state) {
        return "https://open.weixin.qq.com/connect/qrconnect?appid=" + enc(WECHAT_APP_ID)
                + "&redirect_uri=" + enc(WECHAT_REDIRECT_URI)
                + "&response_type=code&scope=snsapi_login&state=" + enc(state) + "#wechat_redirect";
    }

    /** pack.js extractLoomyWechatUuid。 */
    private static String extractUuid(String html) {
        String u = match1(html, QR_UUID);
        if (validUuid(u)) return u;
        u = match1(html, POLL_UUID);
        return validUuid(u) ? u : "";
    }

    /** pack.js postLoomyAccount + loomyAuthHeaders + buildLoomyAccountBody。 */
    private static HttpUtil.Res accountPost(String path, JSONObject param) throws Exception {
        JSONObject base = new JSONObject();
        base.put("appid", APP_ID);
        base.put("modelid", "Web");
        base.put("version", "1.0.0");
        base.put("devid", "web");
        base.put("ua", "Loomy|Desktop|Electron|macOS");
        base.put("traceid", UUID.randomUUID().toString().replace("-", ""));
        JSONObject body = new JSONObject();
        body.put("base", base);
        body.put("param", param);
        String serialized = body.toString();

        String date = utcNow();
        String nonce = UUID.randomUUID().toString();
        String md5 = md5Base64(serialized);
        // 固定 path 无特殊字符，buildEscapedPath 结果即原样；query 为空。
        String signing = join(new String[]{"POST", path, "", md5, "application/json", date, nonce, "", ""});
        String sig = hmacSha1Base64(AK_SECRET, signing);

        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Authorization", "account " + AK_ID + ":" + sig);
        h.put("Date", date);
        h.put("Nonce", nonce);
        h.put("Content-Type", "application/json");
        h.put("Content-MD5", md5);
        return HttpUtil.request(ACCOUNT_BASE + path, "POST", h, serialized, 60000);
    }

    /** pack.js parseLoomyEnvelope：code==="000000" 才成功，取 data。 */
    private static JSONObject loomyData(HttpUtil.Res r, String what) throws Exception {
        if (r == null || r.json == null) {
            throw new Exception("Loomy " + what + " 响应不是 JSON: " + (r == null ? "" : r.body));
        }
        String code = r.json.optString("code", "");
        if (!OK_CODE.equals(code)) {
            throw new Exception("Loomy " + what + " 失败: "
                    + r.json.optString("desc", r.json.optString("message", code)));
        }
        JSONObject d = r.json.optJSONObject("data");
        return d == null ? new JSONObject() : d;
    }

    /** pack.js handleRequest /wechat/poll 的 confirmed 分支：bind/auth → bind/skip → 凭据。 */
    private static void finishLogin(LoginSink sink, String wechatCode) throws Exception {
        JSONObject p = new JSONObject();
        JSONObject tcode = new JSONObject();
        tcode.put("code", wechatCode);
        p.put("tcode", tcode);
        p.put("type", "wx");
        JSONObject auth = loomyData(accountPost("/login/thirdAccount/bind/auth", p), "微信授权");
        String rcode = auth.optString("rcode", "");
        if (rcode.isEmpty()) { sink.onError("微信授权响应缺少 rcode"); return; }
        int bind = auth.optInt("bind", 0);
        String nickname = auth.optString("nickname", "");

        JSONObject login;
        if (bind == 1) {
            JSONObject sp = new JSONObject();
            sp.put("rcode", rcode);
            sp.put("expire", SESSION_TTL_SEC);
            login = loomyData(accountPost("/login/thirdAccount/bind/skip", sp), "跳过绑定");
        } else {
            sink.onError("首次使用需绑定手机号（短信验证码），Android 登录器未实现交互式绑定；"
                    + "请在桌面端完成首次绑定后再扫码。微信已确认，rcode=" + rcode);
            return;
        }

        String session = login.optString("session", "");
        String userid = login.optString("userid", "");
        if (session.isEmpty() || userid.isEmpty()) { sink.onError("登录响应缺少 session/userid"); return; }

        JSONObject cred = new JSONObject();
        cred.put("access_token", session);
        cred.put("user_id", userid);
        cred.put("userid", userid);
        cred.put("expires_at", String.valueOf(System.currentTimeMillis() + SESSION_TTL_SEC * 1000L));
        cred.put("domain", "account.xfinfr.com");
        cred.put("provider", "loomy");
        if (!nickname.isEmpty()) cred.put("nickname", nickname);
        sink.onToken(cred);
    }

    /** 起微信扫码登录：拿二维码 uuid → onState 交给 WebView → 后台长轮询 5 分钟。 */
    public static Thread start(final LoginSink sink) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    String state = UUID.randomUUID().toString();
                    String authUrl = buildAuthUrl(state);
                    Map<String, String> ph = new LinkedHashMap<String, String>();
                    ph.put("User-Agent", WECHAT_UA);
                    ph.put("Referer", "https://open.weixin.qq.com/");
                    HttpUtil.Res page = HttpUtil.request(authUrl, "GET", ph, null, 30000);
                    String uuid = extractUuid(page == null ? "" : page.body);
                    if (uuid.isEmpty()) {
                        sink.onError("微信授权页未取到二维码 uuid（页面结构可能已变化）");
                        return;
                    }
                    String qrImageUrl = "https://open.weixin.qq.com/connect/qrcode/" + enc(uuid);
                    sink.onProgress("二维码图片: " + qrImageUrl);
                    sink.onState(uuid, authUrl);

                    String referer = buildAuthUrl("");
                    String last = "";
                    long deadline = System.currentTimeMillis() + LOGIN_TIMEOUT_MS;
                    while (System.currentTimeMillis() < deadline) {
                        Thread.sleep(1500);
                        String pollUrl = "https://long.open.weixin.qq.com/connect/l/qrconnect?uuid="
                                + enc(uuid) + (last.isEmpty() ? "" : "&last=" + enc(last))
                                + "&_=" + System.currentTimeMillis();
                        Map<String, String> h = new LinkedHashMap<String, String>();
                        h.put("User-Agent", WECHAT_UA);
                        h.put("Referer", referer);
                        HttpUtil.Res pr = HttpUtil.request(pollUrl, "GET", h, null, 40000);
                        String body = pr == null ? "" : pr.body;
                        String ec = match1(body, ERRCODE);
                        String wc = match1(body, WXCODE);
                        if (!ec.isEmpty()) last = ec;
                        if ("405".equals(ec) && !wc.isEmpty()) {
                            finishLogin(sink, wc);
                            return;
                        } else if ("405".equals(ec) || "404".equals(ec)) {
                            sink.onProgress("已扫码，请在手机上确认");
                        } else if ("403".equals(ec)) {
                            sink.onError("已取消授权");
                            return;
                        } else if ("402".equals(ec)) {
                            sink.onError("二维码已失效，请重试");
                            return;
                        } else {
                            sink.onProgress("等待扫码…");
                        }
                    }
                    sink.onError("登录超时（5 分钟）");
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                }
            }
        }, "loomy-login");
        th.start();
        return th;
    }
}
