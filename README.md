<p align="center">
  <img src="assets/图标/logo.png" width="92" alt="Media Collector 图标">
</p>
<h1 align="center">Media Collector</h1>
<p align="center"><strong>把想保存的视频和音乐，留在本地</strong></p>
<p align="center">Bilibili 优先的本地媒体下载与音轨提取工具 · Windows / Android</p>

想保存一段能正常访问的视频，或者把喜欢的音乐单独带走，往往要在浏览器、命令行和多个转换工具之间来回切换。Media Collector 把这些步骤收进一个窗口、一个应用里：粘贴链接，选择清晰度或音频格式，剩下的解析、下载、合并、转码和整理都在本地完成。

项目提供 Windows 与 Android 两套可独立构建的客户端，每个平台上的视频与音频任务共用同一套队列和媒体资料库。优先验证 Bilibili，同时兼容 YouTube、Vimeo 及其他 yt-dlp 支持的站点。

## 界面预览

<p align="center">
  <img src="assets/截图/Screenshot_2026-12-31-12-28-01-138_app.mediacoll.jpg" width="30%" alt="Media Collector 首页，可选择视频下载或音频提取，输入链接或选择本地视频">
  <img src="assets/截图/Screenshot_2026-12-31-12-28-14-098_app.mediacoll.jpg" width="30%" alt="解析完成后的视频卡片，显示封面、标题、作者、时长和清晰度选择">
  <img src="assets/截图/Screenshot_2026-12-31-12-28-20-699_app.mediacoll.jpg" width="30%" alt="下载任务页面，显示进行中的任务、进度和取消按钮">
</p>
<p align="center">
  <img src="assets/截图/Screenshot_2026-12-31-12-28-56-875_app.mediacoll.jpg" width="30%" alt="音频提取模式，粘贴视频链接后解析出音频信息">
  <img src="assets/截图/Screenshot_2026-12-31-12-29-09-692_app.mediacoll.jpg" width="30%" alt="媒体资料库，可按标题、类型、平台、格式筛选并排序">
</p>
<p align="center"><sub>Android 端：首页、解析结果、下载任务、音频提取与媒体资料库</sub></p>

## 主要功能

| 功能 | 说明 |
| --- | --- |
| 视频下载 | 解析链接后列出来源实际提供的清晰度，保存所选画质。识别到合集时默认只处理当前条目，勾选「下载整个合集」可批量加入队列。 |
| 音频提取 | 保存为 MP3 或 FLAC。MP3 提供高质量 VBR 与 320 kbps 两档；FLAC 保留转码时可用的源采样率和声道。 |
| 本地视频处理 | 抖音等允许「保存本地」的作品，可以先保存到设备，再在首页选择「选择本地视频」：视频模式保存 MP4 副本，音乐模式提取 MP3 或 FLAC。 |
| 任务队列 | 后台下载并显示进度，可取消活动任务，可重试失败、取消或被中断的任务。Windows 关闭窗口后下载继续，Android 通过前台服务在通知栏显示和取消任务。 |
| 媒体资料库 | 搜索标题，按媒体类型、平台或格式筛选并排序；查看来源、编码和文件位置。Windows 可打开目录、重新下载或删除记录，Android 可打开、分享、查看详情或删除文件。 |
| 音频标签与封面 | 下载音频时尽可能写入标题、艺术家、来源和封面等标签，具体字段因平台而异；来源提供标准 JPEG/PNG 封面时会嵌入音频，Windows 还会把封面保存到音频文件旁。 |

## 下载与安装

成品发布在 [Releases](https://github.com/hys375/media-collector/releases)，请选择对应系统的版本。

| 平台 | 版本 | 系统要求 | 安装方式 |
| --- | --- | --- | --- |
| Windows | 1.3.6 | Windows 10/11 x64 | 下载 Setup 安装包按中文向导安装，或下载完整版 ZIP 完整解压后运行 `Media Collector.exe` |
| Android | 1.3.6 | Android 10 或更新版本，支持 `arm64-v8a` 与 `x86_64` | 下载 APK，在设备上打开安装 |

- **Windows**：成品包含两个版本。`Media Collector 1.3.6 - Windows Setup.exe` 是安装版，使用简体中文安装向导，默认按当前用户安装到 `%LOCALAPPDATA%\Programs\Media Collector`，无需管理员权限。它复用系统已有的 Microsoft Edge WebView2 Runtime；未检测到时会尝试联网下载并安装，因此首次安装需要网络。`Media Collector 1.3.6 - Windows 完整版 x64.zip` 是完整版，已内含 Python 运行时、WebView2 Fixed Runtime、FFmpeg 与 yt-dlp，无需另装 WebView2，完整解压到可写的本地目录后即可离线运行。两个版本都可以从开始菜单（或解压目录）或可选的桌面快捷方式启动。点窗口右上角的 × 会收起到系统托盘，下载不会中断；需要彻底退出时，在托盘图标上右键选择「退出」。如果仍在下载，退出前会再次确认。
- **Android**：若系统提示来源权限，请在提示中允许当前文件管理器安装应用。Android 13 及以上首次下载时会询问通知权限，允许后可以在通知栏查看任务进度或取消下载。安装其他密钥签名的同包名 APK 前，需要先卸载旧版本。

## 使用

1. 打开应用，在首页选择「视频下载 / 视频提取」或「音频提取 / 音乐提取」。
2. 粘贴媒体链接并点击「解析链接」。Android 也可以在其他应用的分享菜单中把链接发送给 Media Collector。解析完成后，视频模式会显示封面、标题、作者、时长和可选清晰度；音乐模式会显示原始音轨的编码、码率和格式（来源提供时）。
3. 选择清晰度或 MP3、FLAC 及 MP3 音质，再点击下载。识别到合集时，可按需勾选「下载整个合集」。
4. 在「下载任务」查看进度、取消任务，或对失败和中止的任务点击重试。Windows 刷新界面不会影响后台任务，Android 可在通知栏或任务页查看。
5. 在「媒体资料库」搜索、筛选和管理文件。Windows 删除记录时会保留磁盘上的文件；Android 会提示是否删除手机中的文件，也可以打开、分享或查看详情。
6. 在「设置」中调整默认清晰度、音频格式、MP3 音质、保存目录与同时下载数。Android 还支持配置 `http://主机:端口` 或 `socks5://主机:端口` 代理，留空则直连；Windows 可切换浅色或深色主题。



## 许可与致谢

本项目为非官方本地工具，与哔哩哔哩、抖音、YouTube 等平台没有关联，仅供学习与测试。请仅保存自己有权下载的内容，并遵守来源站点的使用条款和当地法律。项目采用 [GNU GPL v3](LICENSE) 许可。

- [yt-dlp](https://github.com/yt-dlp/yt-dlp) 提供链接解析与媒体下载，FastAPI 与 Uvicorn 提供 Windows 本地服务，WebView2 提供 Windows 桌面窗口。
- [FFmpeg](https://ffmpeg.org/) 与 ffprobe 负责音视频合并、转码和环境探测，[Mutagen](https://github.com/quodlibet/mutagen) 负责 Windows 端音频标签写入。
- Android 端基于 Kotlin、Jetpack Compose、Material 3、Room、DataStore、OkHttp 以及 youtubedl-android、FFmpegKit 等开源项目实现。
- 各依赖的具体版本、许可和源码来源见 [Windows 第三方说明](windows/THIRD_PARTY.md) 与 [Android 第三方说明](android/THIRD_PARTY.md)。

问题与建议请通过 [Issues](https://github.com/hys375/media-collector/issues) 反馈，成品下载请前往 [Releases](https://github.com/hys375/media-collector/releases)。
