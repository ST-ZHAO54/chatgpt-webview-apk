# ChatGPT WebView Shell (Android APK)

一个干净、极简、零第三方 SDK 依赖的原生 Android WebView 壳应用，直接封装 `https://chatgpt.com`，适用于鸿蒙卓易通（EasyAbroad）容器侧载或无 GMS 环境使用。

## 特性与避坑实现

- **零广告、零统计、零第三方依赖**：仅使用原生 Android Framework API，全部核心逻辑不到 500 行 Java，安装包体积极小，源码完全可审计。
- **绕开 Google 登录 `disallowed_useragent` 拦截**：动态读取当前系统 WebView 的真实 User-Agent，仅移除 `; wv` 和 `Version/x.x` 标识，保留真实 Chromium 内核版本号，兼顾 Google OAuth 与 Cloudflare 指纹一致性。
- **完整 OAuth 弹窗支持**：启用 `setSupportMultipleWindows(true)` 并在独立弹窗 WebView 中承载登录回调；回答中的外部网页链接自动交由系统浏览器打开。
- **持久化存储与防掉登录**：开启 JavaScript、DOM Storage、Database 与第一方/第三方 Cookie，并在页面加载完成、切换后台和退出时主动 `CookieManager.flush()`。
- **完整上传、拍照、语音与下载能力**：
  - 重写 `onShowFileChooser`，支持相册选图、多选文件以及通过内置无依赖 `CacheFileProvider` 直接调用相机拍照上传。
  - 重写 `onPermissionRequest`，动态桥接 Android 麦克风与摄像头运行时权限，支持网页语音输入与对话。
  - 内置 `DownloadManager` 与 `blob:/data:` JS 桥接下载，支持保存 ChatGPT 生成的图片、文档与导出文件。
- **全屏沉浸与安全区适配**：支持浅色/深色系统主题联动、Android 15 Edge-to-Edge 状态栏/手势栏/挖孔屏/输入法键盘安全区自动避让、转屏与多窗不刷新对话、无网络/未开代理时的友好重试页。

## 直接下载 APK

前往本仓库右侧的 **[Releases](../../releases)** 页面下载已签名的最新 `.apk` 文件，通过卓易通侧载安装即可。

> 提示：安装后如在登录页遇到 Google 风控校验，可优先使用 OpenAI 邮箱 + 密码登录；如提示无法连接，请确认卓易通容器内代理已开启后点击“重新加载”。

## 本地重新编译

```bash
chmod +x build-apk.sh
./build-apk.sh
```

编译产物位于 `dist/ChatGPT-WebView-v1.0.0.apk`。本仓库也保留了标准 Gradle 项目结构（`settings.gradle`、`build.gradle`、`app/build.gradle`），可直接用 Android Studio 打开。
