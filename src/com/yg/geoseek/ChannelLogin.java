package com.yg.geoseek;

/**
 * 全渠道登录分发器：把 app.js 传来的 channel id 映射到对应的 xdpool 协议登录器。
 * 所有渠道共用 LoginSink 回调，凭据统一落到 AccountStore。
 */
public final class ChannelLogin {
    private ChannelLogin() {}

    /** 渠道清单，供 UI 与分发共用。 */
    public static final String[][] CHANNELS = {
        { "personal",   "WorkBuddy 个人版" },
        { "ide",        "CodeBuddy IDE" },
        { "workbuddy",  "WorkBuddy 国际版" },
        { "codearts",   "CodeArts (华为)" },
        { "lobsterai",  "LobsterAI (有道)" },
        { "qoder",      "Qoder 国际版" },
        { "qodercn",    "Qoder 中国版" },
        { "trae",       "TRAE (字节)" },
        { "cline",      "Cline" },
        { "loomy",      "Loomy (讯飞)" },
        { "raccoon",    "Raccoon (商汤)" },
        { "minimax",    "MiniMax" },
        { "zcode",      "ZCode (智谱)" },
        { "zai",        "Z.ai 国际版" },
        { "gemini",     "Gemini Code Assist" },
        { "opencode",   "OpenCode" }
    };

    /** buddy 三兄弟的 platform 参数。 */
    private static String buddyPlatform(String ch, String platform) {
        if (platform != null && !platform.isEmpty()
                && !"personal".equals(platform) && !"desktop".equals(platform)) return platform;
        if ("ide".equals(ch)) return "ide";
        if ("workbuddy".equals(ch)) return "workbuddy-ai";
        return "personal";
    }

    /** 启动指定渠道的登录；返回工作线程，失败返回 null。 */
    public static Thread start(String channel, String platform, LoginSink sink) {
        String ch = channel == null ? "" : channel.trim().toLowerCase();
        try {
            if ("buddy".equals(ch) || "personal".equals(ch) || "ide".equals(ch)
                    || "workbuddy".equals(ch) || "codebuddy".equals(ch)) {
                return BuddyLogin.start(sink, buddyPlatform(ch, platform));
            }
            if ("minimax".equals(ch)) return MinimaxLogin.start(sink);
            if ("qoder".equals(ch)) return QoderLogin.start(sink, "qoder");
            if ("qodercn".equals(ch)) return QoderLogin.start(sink, "qodercn");
            if ("lobsterai".equals(ch)) return LobsteraiLogin.start(sink);
            if ("trae".equals(ch)) return TraeLogin.start(sink);
            if ("cline".equals(ch)) return ClineLogin.start(sink);
            if ("codearts".equals(ch)) return CodeartsLogin.start(sink);
            if ("loomy".equals(ch)) return LoomyLogin.start(sink);
            if ("raccoon".equals(ch)) return RaccoonLogin.start(sink);
            if ("zcode".equals(ch)) return ZcodeLogin.start(sink, "bigmodel");
            if ("zai".equals(ch)) return ZcodeLogin.start(sink, "zai");
            if ("gemini".equals(ch)) return GeminiLogin.start(sink);
            if ("opencode".equals(ch)) return OpencodeLogin.start(sink);
        } catch (Throwable t) {
            sink.onError("启动登录失败: " + String.valueOf(t.getMessage()));
        }
        sink.onError("未知渠道: " + ch);
        return null;
    }

    /** 该渠道是否需要 WebView 打开授权页（由登录器 onState 决定，这里仅作提示）。 */
    public static boolean needsWebView(String channel) {
        return true; // 所有渠道的授权页都在 WebView 内打开
    }
}
