package com.yg.geoseek;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * CodeArts（华为云）OAuth 登录 —— 协议逐行取自 dsh-xdpool vendor/channel-pack/pack.js
 * （MIT (c) 2026 XDTrees）：oauth.ts / login.ts / codearts-auth.ts。
 *
 * startLogin 默认走 OAuth（options.flow !== 'ticket'）：
 *  1. ticketId = 32 字节随机 hex；PKCE: codeVerifier=48B base64url, codeChallenge=SHA256(base64url)
 *  2. DPoP: ES256 (P-256) 密钥对，JWK 公钥 x/y
 *  3. 起本地 callback server 127.0.0.1:PORT（PORT >= 10000）
 *  4. loginUrl = https://codearts.huaweicloud.com/portal/authorize?theme=2&locale=zh-cn
 *       &uri_scheme=codearts-agent&client_id=codearts-agent&port=PORT
 *       &code_challenge=...&code_challenge_method=SHA-256&ticket_id=...
 *       &plugin-name=snap_AIIDE&plugin-version=5.2.0
 *  5. 回调两种形态：
 *     a) ?secret=xxx  → GET CREDENTIAL_ENDPOINT?ticket_id=&secret= 轮询取 AK/SK 凭据
 *     b) ?code=xxx    → POST STS /v1/oauth2/tokens (DPoP+PKCE) 换 token
 *  6. 凭据解析见 parseCodeArtsCredential：access_key_id / secret_access_key /
 *     security_token / expires_at / refresh_token / user_name / user_id / domain_id
 *
 * DPoP 的 ES256 JWS 用纯 JDK (KeyPairGenerator EC + SHA256withECDSA) 实现，无第三方库。
 */
public final class CodeartsLogin {

    static final String PORTAL_AUTHORIZE = "https://codearts.huaweicloud.com/portal/authorize";
    static final String CREDENTIAL_ENDPOINT = "https://snap-access.cn-north-4.myhuaweicloud.com/snap-manager/v1/login/ticket";
    static final String STS_TOKEN_ENDPOINT = "https://sts.cn-north-4.myhuaweicloud.com/v1/oauth2/tokens";
    static final String CLIENT_ID = "codearts-agent";
    static final String REDIRECT_PATH = "/oauth/callback";
    static final String GRANT_AUTHORIZATION_CODE = "authorization_code";
    static final String PLUGIN_NAME = "snap_AIIDE";
    static final String PLUGIN_VERSION = "5.2.0";
    static final String OAUTH_THEME = "2";
    static final String OAUTH_LOCALE = "zh-cn";
    static final int MIN_CALLBACK_PORT = 10000;
    static final int TIMEOUT = 30000;
    static final long MAX_WAIT = 5 * 60 * 1000L;

    private CodeartsLogin() {}

    static String enc(String s) { return HttpUtil.enc(s); }

    static String b64url(byte[] b) {
        return android.util.Base64.encodeToString(b,
            android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
    }

    static byte[] b64urlDecode(String s) {
        return android.util.Base64.decode(s,
            android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
    }

    static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xFF));
        return sb.toString();
    }

    /** pack.js generatePkcePair。 */
    static String[] generatePkce() throws Exception {
        byte[] v = new byte[48];
        new SecureRandom().nextBytes(v);
        String verifier = b64url(v);
        String challenge = b64url(sha256(verifier.getBytes(java.nio.charset.Charset.forName("US-ASCII"))));
        return new String[]{ verifier, challenge };
    }

    static byte[] sha256(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(data);
    }

    /** pack.js buildOAuthLoginUrl。 */
    static String buildLoginUrl(int port, String codeChallenge, String ticketId) {
        StringBuilder q = new StringBuilder();
        q.append("theme=").append(enc(OAUTH_THEME));
        q.append("&locale=").append(enc(OAUTH_LOCALE));
        q.append("&uri_scheme=").append(enc(CLIENT_ID));
        q.append("&client_id=").append(enc(CLIENT_ID));
        q.append("&port=").append(port);
        q.append("&code_challenge=").append(enc(codeChallenge));
        q.append("&code_challenge_method=SHA-256");
        q.append("&ticket_id=").append(enc(ticketId));
        q.append("&plugin-name=").append(enc(PLUGIN_NAME));
        q.append("&plugin-version=").append(enc(PLUGIN_VERSION));
        return PORTAL_AUTHORIZE + "?" + q.toString();
    }

    // ---------- DPoP (ES256) ----------

    static final class Dpop {
        KeyPair pair;
        String privateJwkJson;
        String publicJwkJson;
    }

    /** pack.js generateDpopKeyPair：ES256 P-256 + JWK。 */
    static Dpop generateDpop() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
        KeyPair kp = g.generateKeyPair();
        ECPublicKey pub = (ECPublicKey) kp.getPublic();
        String x = b64url(to32(pub.getW().getAffineX()));
        String y = b64url(to32(pub.getW().getAffineY()));
        Dpop d = new Dpop();
        d.pair = kp;
        d.publicJwkJson = "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"" + x + "\",\"y\":\"" + y + "\"}";
        d.privateJwkJson = "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"" + x + "\",\"y\":\"" + y
            + "\",\"d\":\"" + b64url(to32(((ECPrivateKey) kp.getPrivate()).getS())) + "\"}";
        return d;
    }

    static byte[] to32(java.math.BigInteger v) {
        byte[] raw = v.toByteArray();
        if (raw.length == 32) return raw;
        byte[] out = new byte[32];
        if (raw.length > 32) {
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        }
        return out;
    }

    /** DER 签名 → raw r||s (64 bytes)。 */
    static byte[] derToRaw(byte[] der) {
        int i = 0;
        if (der[i] != 0x30) return new byte[0];
        i++;
        if ((der[i] & 0x80) != 0) i += (der[i] & 0x7F);
        else i++;
        byte[] raw = new byte[64];
        for (int comp = 0; comp < 2; comp++) {
            if (der[i] != 0x02) return new byte[0];
            i++;
            int len = der[i] & 0xFF;
            i++;
            byte[] val = new byte[len];
            System.arraycopy(der, i, val, 0, len);
            i += len;
            int off = comp * 32;
            if (len == 32) System.arraycopy(val, 0, raw, off, 32);
            else if (len == 33) System.arraycopy(val, 1, raw, off, 32);
            else if (len < 32) System.arraycopy(val, 0, raw, off + (32 - len), len);
        }
        return raw;
    }

    /** pack.js signDpopJws。 */
    static String signDpop(Dpop d, String htm, String htu) throws Exception {
        String header = "{\"alg\":\"ES256\",\"typ\":\"dpop+jwt\",\"jwk\":" + d.publicJwkJson + "}";
        JSONObject payload = new JSONObject();
        payload.put("htm", htm);
        payload.put("htu", htu);
        payload.put("iat", System.currentTimeMillis() / 1000L);
        payload.put("jti", randomHex(32));
        String signingInput = b64url(header.getBytes("UTF-8")) + "."
            + b64url(payload.toString().getBytes("UTF-8"));
        java.security.Signature sig = java.security.Signature.getInstance("SHA256withECDSA");
        sig.initSign(d.pair.getPrivate(), new SecureRandom());
        sig.update(signingInput.getBytes("US-ASCII"));
        byte[] raw = derToRaw(sig.sign());
        return signingInput + "." + b64url(raw);
    }

    /** pack.js requestToken / exchangeAuthorizationCode。 */
    static JSONObject requestToken(String code, String verifier, int port, Dpop dpop) throws Exception {
        String body = "client_id=" + enc(CLIENT_ID)
            + "&code=" + enc(code)
            + "&code_verifier=" + enc(verifier)
            + "&grant_type=" + enc(GRANT_AUTHORIZATION_CODE)
            + "&redirect_uri=" + enc("http://127.0.0.1:" + port + REDIRECT_PATH);
        String dpopJws = signDpop(dpop, "POST", STS_TOKEN_ENDPOINT);
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("DPoP", dpopJws);
        h.put("Content-Type", "application/x-www-form-urlencoded");
        return HttpUtil.request(STS_TOKEN_ENDPOINT, "POST", h, body, TIMEOUT).json;
    }

    /** pack.js pollForCredential + parseCredentialResponse。 */
    static JSONObject pollForCredential(String ticketId, String secret, String pluginName, String pluginVersion) {
        String url = CREDENTIAL_ENDPOINT + "?ticket_id=" + enc(ticketId) + "&secret=" + enc(secret);
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Content-Type", "application/json;charset=UTF-8");
        h.put("plugin-name", pluginName);
        h.put("plugin-version", pluginVersion);
        long deadline = System.currentTimeMillis() + MAX_WAIT;
        int attempt = 0;
        while (System.currentTimeMillis() < deadline) {
            if (attempt > 0) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { return null; }
            }
            attempt++;
            HttpUtil.Res r = HttpUtil.request(url, "GET", h, null, TIMEOUT);
            if (!r.ok || r.json == null) continue;
            JSONObject c = parseCredentialResponse(r.json);
            if (c != null) return c;
        }
        return null;
    }

    /** pack.js parseCredentialResponse（两种形态）。返回统一对象或 null。 */
    static JSONObject parseCredentialResponse(JSONObject data) {
        if (data == null) return null;
        try {
            JSONObject cred = data.optJSONObject("credential");
            if (cred != null) {
                String access = cred.optString("access", "");
                String st = firstStr(cred, "securitytoken", "securityToken");
                if (access.length() > 0 && st.length() > 0) {
                    JSONObject out = new JSONObject();
                    out.put("access_key_id", access);
                    out.put("secret_access_key", cred.optString("secret", ""));
                    out.put("security_token", st);
                    out.put("expires_at", firstStr(cred, "expires_at", "expiresAt"));
                    out.put("domain_id", data.optString("domain_id", ""));
                    out.put("user_id", data.optString("user_id", ""));
                    out.put("user_name", data.optString("user_name", ""));
                    return out;
                }
            }
            JSONObject result = data.optJSONObject("result");
            if (result != null) {
                String ak = result.optString("accessKeyId", "");
                String st = result.optString("securityToken", "");
                if (ak.length() > 0 && st.length() > 0) {
                    JSONObject out = new JSONObject();
                    out.put("access_key_id", ak);
                    out.put("secret_access_key", result.optString("secretAccessKey", ""));
                    out.put("security_token", st);
                    out.put("expires_at", firstStr(result, "expiration", "expiresAt"));
                    return out;
                }
            }
        } catch (Throwable t) {}
        return null;
    }

    /** pack.js credentialFromTokenResponse（STS code 分支）。 */
    static JSONObject credentialFromTokenResponse(JSONObject token, String verifier, Dpop dpop) {
        JSONObject out = new JSONObject();
        try {
            JSONObject cred = token.optJSONObject("credentials");
            if (cred == null) cred = new JSONObject();
            out.put("access_key_id", cred.optString("access_key_id", ""));
            out.put("secret_access_key", cred.optString("secret_access_key", ""));
            out.put("security_token", cred.optString("security_token", ""));
            out.put("expires_at", cred.optString("expiration", ""));
            out.put("refresh_token", token.optString("refresh_token", ""));
            out.put("code_verifier", verifier);
            out.put("dpop_private_key_jwk", dpop.privateJwkJson);
        } catch (Throwable t) {}
        return out;
    }

    static String firstStr(JSONObject o, String... keys) {
        if (o == null) return "";
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v != null && v.length() > 0) return v;
        }
        return "";
    }

    /** 把 CODEARTS expires_at（ISO 字符串或毫秒数字串）转成毫秒时间戳字符串。 */
    static String expiresMs(Object raw) {
        if (raw == null) return "";
        String s = String.valueOf(raw);
        if (s.length() == 0) return "";
        if (s.matches("\\d+")) {
            long v = Long.parseLong(s);
            if (v > 1000000000000L) return s;
            return String.valueOf(v * 1000L);
        }
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return String.valueOf(f.parse(s).getTime());
        } catch (Throwable ignored) {}
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            return String.valueOf(f.parse(s).getTime());
        } catch (Throwable ignored) {}
        return "";
    }

    /** 起本地 callback server，端口 >= 10000，返回 {port, query}。 */
    static String[] waitCallback(final ServerSocket server, int port) throws Exception {
        server.setSoTimeout((int) MAX_WAIT);
        Socket sock = null;
        try {
            sock = server.accept();
            BufferedReader reader = new BufferedReader(new InputStreamReader(sock.getInputStream(), "UTF-8"));
            String line = reader.readLine();
            String raw = line == null ? "" : line;
            try {
                OutputStream os = sock.getOutputStream();
                String body = "CodeArts 登录回调已收到。";
                os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                    + body.getBytes("UTF-8").length + "\r\nConnection: close\r\n\r\n" + body).getBytes("UTF-8"));
                os.flush();
            } catch (Throwable ignored) {}
            int q = raw.indexOf('?');
            return new String[]{ String.valueOf(port), q >= 0 ? raw.substring(q + 1) : "" };
        } finally {
            if (sock != null) try { sock.close(); } catch (Throwable ignored) {}
            try { server.close(); } catch (Throwable ignored) {}
        }
    }

    static Map<String, String> parseQuery(String qs) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (qs == null) return map;
        for (String p : qs.split("&")) {
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            map.put(HttpUtil.enc(p.substring(0, eq)).equals(p.substring(0, eq)) ? p.substring(0, eq) : p.substring(0, eq),
                safeDec(p.substring(eq + 1)));
        }
        return map;
    }

    static String safeDec(String s) {
        try { return java.net.URLDecoder.decode(s, "UTF-8"); } catch (Throwable t) { return s; }
    }

    /** 起 OAuth 登录：本地 server + 登录 URL，后台等回调换凭据。 */
    public static Thread start(final LoginSink sink) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    final String ticketId = randomHex(32);
                    final String[] pkce = generatePkce();
                    final Dpop dpop = generateDpop();

                    // 绑定本地 callback 端口（>= 10000）
                    ServerSocket server = null;
                    int port = 0;
                    for (int attempt = 0; attempt < 5 && server == null; attempt++) {
                        int candidate = 10000 + new SecureRandom().nextInt(55536);
                        try {
                            ServerSocket s = new ServerSocket();
                            s.setReuseAddress(true);
                            s.bind(new InetSocketAddress("127.0.0.1", candidate));
                            server = s;
                            port = candidate;
                        } catch (Throwable ignored) {}
                    }
                    if (server == null) { sink.onError("CodeArts 无法绑定本地回调端口"); return; }

                    final String loginUrl = buildLoginUrl(port, pkce[1], ticketId);
                    sink.onState(ticketId, loginUrl);
                    sink.onProgress("等待 CodeArts 授权回调（127.0.0.1:" + port + "）…");

                    String[] cb = waitCallback(server, port);
                    Map<String, String> params = parseQuery(cb[1]);
                    JSONObject credential;
                    String secret = params.get("secret");
                    String code = params.get("code");
                    if (secret != null && secret.length() > 0) {
                        credential = pollForCredential(ticketId, secret, PLUGIN_NAME, PLUGIN_VERSION);
                        if (credential == null) { sink.onError("CodeArts 凭据轮询超时"); return; }
                    } else if (code != null && code.length() > 0) {
                        JSONObject token = requestToken(code, pkce[0], port, dpop);
                        if (token == null || !token.has("credentials")) {
                            sink.onError("CodeArts token 请求失败");
                            return;
                        }
                        credential = credentialFromTokenResponse(token, pkce[0], dpop);
                    } else {
                        sink.onError("CodeArts 回调缺少 code 或 secret");
                        return;
                    }

                    // 统一字段映射（parseCodeArtsCredential 形态）
                    JSONObject out = new JSONObject();
                    String ak = firstStr(credential, "access_key_id");
                    out.put("access_token", ak);
                    if (firstStr(credential, "refresh_token").length() > 0)
                        out.put("refresh_token", credential.optString("refresh_token"));
                    out.put("expires_at", expiresMs(credential.opt("expires_at")));
                    out.put("domain", "codearts.huaweicloud.com");
                    if (firstStr(credential, "user_id").length() > 0)
                        out.put("user_id", credential.optString("user_id"));
                    if (firstStr(credential, "domain_id").length() > 0)
                        out.put("domain_id", credential.optString("domain_id"));
                    out.put("nickname", firstStr(credential, "user_name", "user_id"));
                    out.put("secret_access_key", credential.optString("secret_access_key", ""));
                    out.put("security_token", credential.optString("security_token", ""));
                    out.put("provider", "codearts");
                    sink.onToken(out);
                } catch (Throwable t) {
                    sink.onError(String.valueOf(t.getMessage()));
                }
            }
        }, "codearts-login");
        th.start();
        return th;
    }
}
