# 红果快跳 · 本地优化版

基于上游 main 的 Android 试用版，仅处理红果免费短剧。安装包使用独立包名，可以和上游版同时安装。使用时只开启一个版本的无障碍服务。

- [手机安装与使用](手机使用说明.md)
- [下载试用 APK](https://github.com/jackaihyf-gif/ad-auto/releases/tag/hongguo-v1.2.15-1)
- [上游项目和原版说明](https://github.com/clarithromycine/ad-auto/tree/d8d0d14e4b77cc036941aeb38c505df199ca0399)

## 本地构建

使用 JDK 17、Android SDK Platform 34 和 Build Tools 34.0.0。在 Windows 项目根目录运行以下命令。

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

输出位于 `app/build/outputs/apk/debug/`。项目路径包含中文时，可追加参数 `"-Pandroid.overridePathCheck=true"`。未提供本机签名配置时，`assembleRelease` 产出未签名的 release APK，需以自己的密钥签名后才能安装。
