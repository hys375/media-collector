# Media Collector Android 1.3.5

Media Collector 是 Android 原生的媒体下载和音频提取应用。解析、下载、合并、转码和文件管理都在手机上完成。APK 自带 Python、yt-dlp、FFmpeg 和 FFprobe。联网仅用于访问来源站点、媒体流和封面。

## 安装与使用

1. 根据下文构建 APK，再将 `app/build/outputs/apk/debug/app-debug.apk` 传到 Android 手机，在文件管理器中点开并安装。
2. 如果 Android 提示来源权限，可在系统提示中给当前文件管理器授权安装。应用需要 Android 10 或更新版本，APK 包含 `arm64-v8a` 和 `x86_64`。
3. 打开 Media Collector，在首页选择「视频下载」或「音频提取」，粘贴 B 站视频链接并解析。也可以从其他应用的系统分享菜单把链接发给 Media Collector。
4. 选清晰度或 MP3、FLAC，再点击下载。Android 13 及以上首次下载时会询问通知权限，允许后可在通知栏查看任务和取消下载。
5. 文件默认保存在公共下载目录 `Download/MediaCollector/Video/<平台>/` 或 `Download/MediaCollector/Audio/<平台>/`。设置里可以通过 Android 的目录选择器改位置。下载完成后也可从资料库打开、分享或删除文件。
6. 在「设置 → 设备与布局」可查看设备识别和当前布局。平板和足够宽的大屏窗口会自动启用适配，宽屏显示侧边导航，内容按窗口宽度分栏。分屏缩窄时自动切换为紧凑布局。
7. 在页面内容区向左或向右拖动，可在「首页」「任务」「资料库」「设置」之间切换。页面会随手指同步移动，松手后停在整页。也可以点击底部导航直接切页，宽屏平板使用左侧导航。
8. 抖音允许保存的作品可先点「保存本地」。然后在首页点「选择本地视频」，选择 MP4，再保存副本或提取 MP3、FLAC。文件会进入任务列表和资料库。

这是 Android Gradle Plugin 自动签名的 Debug APK。如果同包名的应用由其他密钥签名，Android 会拒绝覆盖安装。正式发布时需要用自己的发布密钥签名。

## 构建

使用 JDK 17 或 21、Android SDK Platform 37.0、Build Tools 36.0.0。用 Android Studio 打开本目录并配置本地 SDK。当前实现使用 Gradle 9.4.1、Android Gradle Plugin 9.2.0、Kotlin 2.2.10、KSP 2.3.4，`minSdk=29`、`targetSdk=37`。原生媒体库通过 Maven 获取预编译包，因此构建应用时无需安装 NDK。

```powershell
.\gradlew.bat assembleDebug
```

生成文件在 `app/build/outputs/apk/debug/app-debug.apk`。运行 `assembleRelease` 可生成未配置正式签名的发布构建。构建依赖网络，装好 APK 的手机无需安装构建工具。

项目使用 Kotlin、Compose 和 Material 3。Room 保存任务、媒体和下载偏好，DataStore 保存首页模式，MediaStore 和 SAF 负责文件发布。下载使用 Android `dataSync` 前台服务和协程，默认允许两个并行任务。下载中断后会保存任务状态，点「重试」可尽可能复用已下载的分段。最长后台运行时间和厂商省电策略由 Android 管理。

## 格式和站点

- Bilibili 是优先验证入口。首页仅显示来源实际提供的清晰度。合集由用户手动勾选后加入队列。
- MP3 提供高质量 VBR 和 320 kbps。FLAC 保留转码时可用的源采样率和声道，有损音源不会因转成 FLAC 恢复音质。
- YouTube 和其他 yt-dlp 站点属于兼容入口。能否获得公开可下载媒体流取决于网络、来源格式和站点访问要求。应用不会读取其他 App 的 Cookie，也不会绕过登录、付费墙或 DRM。
- 设置支持手动配置 `http://主机:端口` 或 `socks5://主机:端口`。代理为空时使用设备网络直连。在 Android 17 上使用局域网代理时，可在设置中主动授权。

依赖版本、许可和源码来源见 [第三方依赖](THIRD_PARTY.md)。仓库随附由 Python 源文件及 CA 数据组成的 yt-dlp 资源，保留了上游元数据和许可。需要重新生成时，从工程根目录下载与脚本一致的 wheel，再运行打包脚本。

```powershell
py -3 -m pip download --only-binary=:all: --no-deps --dest tools/wheels yt-dlp==2026.12.6 certifi==2026.11.20
py -3 tools/bundle_ytdlp.py tools/wheels
```
