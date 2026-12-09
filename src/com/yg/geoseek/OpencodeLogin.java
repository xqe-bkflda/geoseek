package com.yg.geoseek;

import org.json.JSONObject;

/**
 * OpenCode —— 源码核查结论：没有独立的扫码 / OAuth 登录流程。
 *
 * 证据（dsh-xdpool vendor/channel-pack/pack.js，MIT (c) 2026 XDTrees）：
 *  - OPENCODE 常量（约 59854 行）只有 baseUrl=https://opencode.ai/zen、chatPath、
 *    modelsPath、anonymousKey="public"、默认 UA，没有任何登录端点；
 *  - 主分发 startLogin（约 61540–61930 行）有 LOOMY / RACCOON / MINIMAX 等
 *    渠道的 startLogin 调用，唯独没有 opencode 分支；
 *  - handleOpencodeRpc（约 60259 行）只有两个"加账号"入口：
 *      opencode.addAccount —— 调用方粘贴 sk- 开头的 key（在 https://opencode.ai/auth 生成），
 *                             凭据对象为 {api_key, nickname, fingerprint}，refreshable=false；
 *      opencode.addAnonymous —— 直接写入匿名 key "public"，凭据为 {api_key, nickname}；
 *  - ensureDefaultAnonymousSlot（约 60062 行）会自动创建匿名通道。
 *
 * 因此这里提供最小可用实现：不编造登录 URL，直接产出官方匿名通道凭据
 * （api_key = "public"，refreshable=false、无过期时间），并提示付费 key 需在
 * dsh 插件面板用 opencode.addAccount 粘贴。LoginSink 没有输入回调，本登录器
 * 无法接收用户粘贴的 sk- key。
 *
 * 凭据字段：access_token / api_key = "public"，domain = "opencode.ai"，
 * nickname = "匿名通道"，provider = "opencode"；匿名 key 无 refresh_token、
 * 无 expires_at，故不下发这两个字段（避免被误判为已过期）。
 */
public final class OpencodeLogin {

    public static final String ANONYMOUS_KEY = "public";
    public static final String DOMAIN = "opencode.ai";
    public static final String AUTH_PAGE = "https://opencode.ai/auth";

    private OpencodeLogin() {}

    /** 匿名通道凭据，字段与 pack.js opencode.addAnonymous 一致，并兼容 access_token 读法。 */
    public static JSONObject anonymousCredential() {
        JSONObject cred = new JSONObject();
        try {
            cred.put("access_token", ANONYMOUS_KEY);
            cred.put("api_key", ANONYMOUS_KEY);
            cred.put("domain", DOMAIN);
            cred.put("user_id", "");
            cred.put("nickname", "匿名通道");
            cred.put("provider", "opencode");
        } catch (Throwable ignored) {}
        return cred;
    }

    /** 返回一个已完成的线程：立即回调匿名凭据，并说明无独立登录流程。 */
    public static Thread start(final LoginSink sink) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                sink.onProgress("OpenCode 没有独立扫码登录；源码仅有手动 sk- key 与匿名 public key。"
                        + "本次使用匿名通道，付费 key 请到 dsh 插件面板 opencode.addAccount 粘贴（"
                        + AUTH_PAGE + " 生成）");
                sink.onToken(anonymousCredential());
            }
        }, "opencode-login");
        th.start();
        return th;
    }
}
