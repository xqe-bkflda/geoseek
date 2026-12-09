package com.yg.geoseek;

import org.json.JSONObject;

/** 所有渠道登录器共用的回调。onState 可能是 state / device_code / 二维码内容，authUrl 是可打开的授权页。 */
public interface LoginSink {
    void onState(String code, String authUrl);
    void onToken(JSONObject credential);
    void onError(String message);
    void onProgress(String note);
}
