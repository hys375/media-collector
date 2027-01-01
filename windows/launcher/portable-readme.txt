Media Collector 1.4.2 完整版 · Windows x64

1. 把 ZIP 压缩包完整解压到本机可写的文件夹，例如桌面。
2. 进入解压得到的 Media Collector 文件夹，双击粉色小电视图标的 Media Collector.exe。
3. 在首页选择「视频提取」或「音乐提取」，粘贴链接后解析。解析和下载需要联网。
4. 抖音允许保存的作品可先在抖音使用「保存本地」，再用首页的「选择本地视频」保存 MP4 副本或提取音轨。

请保留程序旁边的所有文件和文件夹。完整版附带 Python、yt-dlp、FFmpeg、ffprobe 和固定版 WebView2 Runtime，无需另外安装 WebView2，解压后即可离线运行。
安装版（Setup）使用系统已有的 WebView2 Runtime，安装时缺失会自动联网安装；完整版不依赖系统 WebView2。
视频默认保存在 downloads\video，音频默认保存在 downloads\audio，可在设置里修改。
本版首次启动会创建自己的设置、下载记录和界面配置。需要完全退出时，右键任务栏托盘中的粉色图标，选择「退出」。
网站的登录、地区或验证要求仍适用。仅下载你有权保存的内容。

运行组件与许可
Python 3.14.11: https://www.python.org/downloads/release/python-31411/
Microsoft WebView2: https://developer.microsoft.com/microsoft-edge/webview2/
FFmpeg 9.1 Windows Essentials: https://www.gyan.dev/ffmpeg/builds/
FFmpeg 9.1 源代码: https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz
各组件的许可文件在对应的 runtime、launcher\runtime、bin 以及 Python 包的 .dist-info 目录中。
