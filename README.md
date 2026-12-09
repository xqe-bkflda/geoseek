# GeoSeek — 寻地

> 一个上传照片、让 AI 自己联网搜地点、最后给出「具体省市 + 置信度」的 Android 玩具 App。
> **纯属无聊做的玩具，准确率比较低，别当真。**

## 这个 App 干什么

1. 选一张照片（可以一次选多张）。
2. AI 反复自己调用工具推理：读画面细节（招牌、车牌、出租车颜色、道路特征）→ 联网搜索 → 查地图 POI / 街景 / 卫星图 → 交叉验证。
3. 输出结构化结论：`place` / `lat` / `lon` / `confidence` / `level` / `summary`，并展示完整推理轨迹和证据链（含街景/卫星截图）。

底层模型走 `xdpool` 渠道池（腾讯 Copilot / WorkBuddy / MiniMax 等），**不需要你自己申请任何 API Key**。App 从本机 dsh 的账号池读取已登录凭据，或在设置页里用设备码/扫码登录Fun新增账号。

## 免责说明（重要）

- **Token 用量会有点多**：一次推理会跑十几轮，每轮都可能带图（原图 + 街景/卫星截图）发给模型，token 消耗明显。账号池里哪个账号积分多就用哪个，别拿主力账号狂跑。
- **不需要 API Key**：凭据来自你自己在设置页登录的渠道账号，App 不内置、不上传任何 token。
- **准确率比较低**：这是玩具，不是测绘工具。AI 经常猜错城市、把相似街景张冠李戴。输出结果仅供参考和娱乐。
- **无聊做的玩具**：作者闲得慌写的，界面是深色琥珀金「精密仪器」风格，别当生产力工具。

## 怎么build

需要 Android SDK（build-tools 29 + 36、platform android-23）、JDK 17+、Node（仅语法检查用）。

```bash
bash build.sh          # 产出 build/GeoSeek.apk
```

`build.sh` 会在本机生成一次性玩具签名密钥 `build/signing.store`（已被 .gitignore 排除）。装到手机：

```bash
adb install -r build/GeoSeek.apk
```

或者用 DSH-Go 的「安装 APK」直接装 `build/GeoSeek.apk`。

## 界面

底部三页：

- **推理**：选图 → 开始推理 → 实时看 AI 思考、工具调用轨迹、证据图片墙 → 结论卡。推理中可切后台（通知栏显示轮数）、可中途插话、可手动结束。
- **历史**：保存最近 20 次推理（原图缩略图、思考、轨迹、结论、图片墙），可单条删除。
- **设置**：渠道登录/账号池管理、积分显示、后台权限（通知 + 忽略电池优化）申请。

## 目录结构

```
src/com/yg/geoseek/    Java 源码：MainActivity、XdPool 推理网关、
                       XdAccounts 账号池、*Login.java 各渠道登录器
assets/ui/             前端：app.js 页面逻辑、agent.js 推理循环、
                       tools.js 工具（搜索/地图/街景/卫星）、prompt.js 提示词
```

## 隐私

- 账号凭据只存本机 App 私有目录 / dsh 账号池，源码和仓库里没有任何 token。
- 测试照片不进仓库（.gitignore 已排除）。
- 推理会把你选的照片发给模型服务商，别选敏感图。

## License

玩具，随便看。
