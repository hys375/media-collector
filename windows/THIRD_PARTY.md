# 第三方依赖

| 组件 | 用途与上游许可 |
| --- | --- |
| FastAPI 和 Uvicorn | 本地 Web 服务。[FastAPI（MIT）](https://github.com/fastapi/fastapi) · [Uvicorn（BSD-3-Clause）](https://github.com/Kludex/uvicorn) |
| Mutagen | 音频标签和封面。[Mutagen（GPL-2.0-or-later）](https://mutagen.readthedocs.io/en/latest/) |
| yt-dlp | 媒体解析和下载。[yt-dlp 源码和许可](https://github.com/yt-dlp/yt-dlp) |
| FFmpeg 和 ffprobe | 媒体转换及检查。许可依实际构建选项而定。[FFmpeg 许可说明](https://ffmpeg.org/legal.html) · [源码发布](https://ffmpeg.org/releases/) |
| Microsoft Edge WebView2 | 桌面宿主。SDK 构建脚本从 NuGet 获取；完整版内置固定版运行时，安装版复用系统 Evergreen Runtime，并在缺失时运行微软官方 Bootstrapper。[WebView2 SDK](https://www.nuget.org/packages/Microsoft.Web.WebView2) · [运行时分发](https://developer.microsoft.com/microsoft-edge/webview2/) |
| CPython | 运行后端。完整版构建脚本下载官方嵌入式包。[Python 许可](https://docs.python.org/3/license.html) |

启动器沿用原工程的小电视图标，原工程标注的图标来源为 [Simple Icons](https://www.iconarchive.com/show/simple-icons-by-simpleicons-team/bilibili-icon.html)。

Python 依赖版本见 `requirements.txt` 和 `launcher/portable-requirements.txt`。分发完整版时，请按实际打包版本保留对应许可、通知和适用的源码提供材料，并检查运行时分发条款。

### B 站登录组件

- [JSEncrypt 3.5.4](https://github.com/travist/jsencrypt) 用于按接口要求加密密码，许可证见 `windows/web/bili/LICENSE.txt`。
- [qrcode-generator 2.0.4](https://github.com/kazuhikoarase/qrcode-generator) 用于在本机生成二维码，MIT 许可，版权归 Kazuhiko Arase 所有。
- 需要人机验证时按需加载极验官方组件。登录表单和验证组件分别运行在隔离的页面中。
