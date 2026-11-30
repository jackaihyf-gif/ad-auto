# 红果快跳 · 本地优化版

基于上游 main 的 Android 试用版，首页可一键启动本地 DNS 过滤并打开红果免费短剧，也可选用无障碍自动跳过。安装包使用独立包名，可以和上游版同时安装。使用时只开启一个版本的无障碍服务。

- [手机安装与使用](手机使用说明.md)
- [下载试用 APK](https://github.com/jackaihyf-gif/ad-auto/releases/tag/hongguo-v1.2.16-1)
- [上游项目和原版说明](https://github.com/clarithromycine/ad-auto/tree/d8d0d14e4b77cc036941aeb38c505df199ca0399)

## 本地构建

使用 JDK 17、Android SDK Platform 34、Build Tools 34.0.0、NDK 28.2.13676358、Go 1.26.4 和 Python 3。设置 ANDROID_HOME，使用独立 NDK 时设置 ANDROID_NDK_HOME。首次构建会按 dnsengine/go.mod 下载固定版本的依赖并生成四种 ABI 的本地 DNS 库。在 Windows 项目根目录运行以下命令。

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

输出位于 `app/build/outputs/apk/debug/`。项目路径包含中文时，可追加参数 `"-Pandroid.overridePathCheck=true"`。未提供本机签名配置时，`assembleRelease` 产出未签名的 release APK，需以自己的密钥签名后才能安装。

## 网络过滤

系统仅将红果 UID 的虚拟 DNS 地址路由到本地 VPN。Go 组件用 gVisor 接收 UDP/TCP 53，按域名与子域匹配。命中返回 NXDOMAIN，其余问题转给当前网络。Android 10 起使用系统 DNS API，Android 8–9 读取当前网络的 DNS 服务器。应用内显示本次启动的查询和拦截次数。

规则来自 [home-dns-adblock](https://github.com/abclq/home-dns-adblock)，随 APK 固定分发。此次使用实测的 1,019 条完整规则，原件 SHA-256 为 `2de281f86a2c977dec3169d59ae2c2764311f184426038d10a4941d0b0d823f3`。规则授权见 app/src/main/assets，DNS 组件及其运行依赖的授权随 APK 打包。
