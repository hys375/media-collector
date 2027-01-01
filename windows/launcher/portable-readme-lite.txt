Media Collector 1.4.2 便携版（不带 WebView2）· Windows x64

1. 把 ZIP 压缩包完整解压到本机可写的文件夹，例如桌面。
2. 本版需要系统已安装 Microsoft Edge WebView2 Runtime，启动时不会联网安装。若提示缺少 WebView2，请先安装：
   https://developer.microsoft.com/microsoft-edge/webview2/
   安装完成后重新启动 Media Collector。
3. 进入解压得到的 Media Collector 文件夹，双击粉色小电视图标的 Media Collector.exe。
4. 在首页选择「视频提取」或「音乐提取」，粘贴链接后解析。解析和下载需要联网。

本便携版附带 Python、yt-dlp、FFmpeg 和 ffprobe，不内置 WebView2 Runtime，体积比完整版小。
安装版（Setup）同样使用系统 WebView2；完整版 ZIP 额外内置固定版 WebView2，无需另行安装。
视频默认保存在 downloads\video，音频默认保存在 downloads\audio，可在设置里修改。
本版首次启动会创建自己的设置、下载记录和界面配置。需要完全退出时，右键任务栏托盘中的粉色图标，选择「退出」。
网站的登录、地区或验证要求仍适用。仅下载你有权保存的内容。

运行组件与许可
Python 3.14.11: https://www.python.org/downloads/release/python-31411/
Microsoft WebView2: https://developer.microsoft.com/microsoft-edge/webview2/
FFmpeg 9.1 Windows Essentials: https://www.gyan.dev/ffmpeg/builds/
FFmpeg 9.1 源代码: https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz
各组件的许可文件在对应的 runtime、launcher\runtime、bin 以及 Python 包的 .dist-info 目录中。
