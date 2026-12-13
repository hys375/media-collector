# Media Collector 2.0

Media Collector 是面向 Windows 10/11 的本地媒体提取工具，提供「视频提取」和「音乐提取」两个入口。它优先支持 Bilibili，通过 yt-dlp 兼容其他来源，使用 FFmpeg 合并或转换音视频，并用 Mutagen 写入音频标签。桌面窗口由 WebView2 提供，视频和音频任务共用一个下载队列和 SQLite 数据库。

## 从源码运行与构建

1. 安装 Python 3.11 或更高版本。在项目目录运行以下命令。已有项目虚拟环境时，可跳过第一行。

   ```powershell
   py -3 -m venv .venv
   .\.venv\Scripts\python.exe -m pip install -r requirements.txt
   ```

2. 从 [FFmpeg 下载页](https://ffmpeg.org/download.html) 进入 Windows 构建下载入口。解压后，把 `ffmpeg.exe` 和 `ffprobe.exe` 放到本项目的 `bin` 目录，或者将两者所在目录加入 Windows `PATH`。
3. 双击 `run.bat` 启动服务，在浏览器打开[本地工作台](http://127.0.0.1:8765)。独立桌面窗口需要 64 位 Windows、.NET Framework 4.8 和 [Microsoft Edge WebView2 Runtime](https://developer.microsoft.com/microsoft-edge/webview2/#download-section)。在项目根目录执行下面的命令编译启动器，构建脚本会通过 NuGet 下载 WebView2 SDK。编译完成后双击生成的 `Media Collector.exe`。

   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File .\launcher\build.ps1
   ```

点窗口右上角的 × 会收起到系统托盘，下载会继续。需要结束桌面版时，在托盘图标上右键选「退出」。如果下载服务由桌面版启动且仍有任务进行，会在退出前确认。

两个入口使用同一个下载服务和数据库，主题分别记在各自的配置中。再次双击 EXE 会恢复已有窗口。

需要重新编译 Windows 启动器时，先从系统托盘退出桌面版，再在 PowerShell 中执行 `.\launcher\build.ps1`。

## 便携包构建

如需在 Windows 11 x64 上构建便携 ZIP，先按上面步骤建立 Python 虚拟环境，并将 `ffmpeg.exe`、`ffprobe.exe` 和来自同一发行包的许可文件（命名为 `FFmpeg-LICENSE.txt`）放入 `bin/`。从项目根目录执行以下命令。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\launcher\portable.ps1
```

加上 `-Lite` 可构建轻量版。轻量版使用系统的 WebView2，完整版随包提供固定版本的 WebView2。两版均附带 Python、yt-dlp、FFmpeg 和 ffprobe。输出 ZIP 到脚本显示的路径。依赖出处和发布说明见 [THIRD_PARTY.md](THIRD_PARTY.md)。

## 使用

1. 首页选择「视频提取」或「音乐提取」，粘贴媒体链接后点击「解析链接」。视频模式提供实际可用的清晰度。音乐模式显示原始音轨的编码、码率和格式（来源提供时）。
2. 视频可选择清晰度并开始下载。音乐可保存为 MP3 或 FLAC，MP3 支持高质量 VBR 和 320 kbps 两档。识别到合集时，默认只处理当前条目，勾选「下载整个合集」可处理其余条目。
3. 「下载任务」支持按媒体类型、状态筛选。音频分为下载、格式转换和标签处理三个阶段。可以取消活动任务，为失败、取消或中断的任务创建重试。刷新界面后后台任务会继续运行。
4. 「媒体资料库」可搜索标题，按媒体类型、平台或格式筛选，并按下载时间排序。点标题可查看来源、编码和文件位置。可以打开目录、重新下载或删除记录。删除记录会保留文件。
5. 「设置」可分别配置视频、音频目录，设置默认格式、清晰度和 MP3 质量，并管理共享并发数（默认 2，可设 1 到 8）。
6. 对抖音里允许保存的作品，可先在抖音使用「保存本地」，再到首页选择「选择本地视频」。视频模式保存 MP4 副本，音乐模式按设置中的默认格式提取 MP3 或 FLAC。两种结果都可在资料库查看。

新视频默认写入 `downloads/video/<平台>/`，音频写入 `downloads/audio/<平台>/`。文件重名时追加编号。音频尽可能写入标题、艺术家、专辑、来源、下载时间和封面。标准 JPEG/PNG 封面会写入音频标签，封面同时保存到媒体文件旁。

原数据库 `data/collector.sqlite3` 会自动增量升级。旧任务和已下载视频的路径会保留，旧视频会出现在媒体资料库。自定义过的视频目录继续使用原路径。服务重启时会把未结束的任务标记为「已中断」。

## 已知限制

- 清晰度取决于来源网站实际提供的视频流。整个合集使用同一清晰度设定，某一条没有所选清晰度时任务会提示失败，已经写入的文件和记录会保留。合集总数未知时，速度和剩余时间对应当前流。
- 分离的音视频需要 FFmpeg 与 ffprobe。其他来源的视频可能保存为 WebM 或 MKV，具体取决于可用格式和编解码器。
- 音频优先选择可用的独立音轨。来源只提供合并流时，工具会下载合并流再提取音轨。MP3 的输出码率不代表原音质量。有损音轨转为 FLAC 不会恢复已经丢失的音质。
- 可用站点及画质随 yt-dlp 和站点变化。站点要求登录、会员资格或特定地区时，应用会显示相应的错误。当前版本仅下载可访问的非 DRM 点播视频。
- 短链接、合集和视频详情信息由来源站点及 yt-dlp 提供。部分链接可能只公开当前分集或缺少作者、时长、封面等元数据。纯播放列表第一项无法解析时，可选择一个可用的视频详情链接。
- 重试会创建新任务。来源站点调整后，可以在项目目录运行 `.\.venv\Scripts\python.exe -m pip install -U yt-dlp`，然后重新启动服务。

## 测试

自动化测试使用临时 SQLite 数据库及模拟下载子进程，涵盖旧库迁移、媒体筛选、重名处理、混合队列、取消、重试及接口验证。安装 FFmpeg 与 ffprobe 时，测试还会把本地样本转换成 MP3 和 FLAC，并检查封面和标签。

```powershell
.\.venv\Scripts\python.exe -m pip install -r requirements-dev.txt
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
```
