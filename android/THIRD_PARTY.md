# 第三方依赖

| 组件 | 本项目版本 | 许可与源码 |
| --- | --- | --- |
| Android yt-dlp 集成 | youtubedl-android 0.18.1 | [GPL-3.0，上游源码和构建说明](https://github.com/yausername/youtubedl-android)，[Maven 工件](https://central.sonatype.com/artifact/io.github.junkfood02.youtubedl-android/library/0.18.1) |
| Python 与 QuickJS | 随上述集成库提供，`arm64-v8a` 和 `x86_64` | [Python PSF 许可](https://docs.python.org/3/license.html)，[QuickJS MIT 许可和源码](https://bellard.org/quickjs/) |
| yt-dlp | 2026.12.06 | [Unlicense / 上游源码](https://github.com/yt-dlp/yt-dlp)，[PyPI 对应工件](https://pypi.org/project/yt-dlp/2026.12.6/) |
| certifi | 2026.11.20 | [MPL-2.0 / 上游源码](https://github.com/certifi/python-certifi) |
| FFmpeg / FFprobe | FFmpegKit Audio AAR 8.1.7，内含 FFmpeg n8.1.2 | [LGPL-3.0 和构建源码](https://github.com/ffmpegkit-maintained/ffmpeg)，[FFmpeg 对应发布](https://ffmpeg.org/releases/ffmpeg-8.1.2.tar.xz) |
| smart-exception-java | 0.2.1 | [BSD-3-Clause](https://github.com/tanersener/smart-exception) |
| AndroidX、Compose、Material 3、Room、DataStore | 见 `app/build.gradle.kts` | [Apache-2.0 / AndroidX](https://github.com/androidx/androidx) |
| Kotlin、协程、OkHttp | 见 `app/build.gradle.kts` | [Kotlin 协程 Apache-2.0](https://github.com/Kotlin/kotlinx.coroutines)，[OkHttp Apache-2.0](https://github.com/square/okhttp) |

FFmpegKit Audio 的 AAR 已包含 FFmpeg 和随附编解码器的许可资源。`app/src/main/res/raw/ytdlp` 包含 yt-dlp 和 certifi 官方 wheel 的元数据和许可文件。更新时使用 `tools/bundle_ytdlp.py` 从清单列出的精确 wheel 版本重新打包，避免运行时从网络替换代码。上述依赖均可从公开源码和 Maven 或 PyPI 获取，运行时不需要付费组件。

音视频转换由社区维护的 `dev.ffmpegkit-maintained` 构件提供。youtubedl-android 提供 Python 和 yt-dlp 启动入口。

### B 站登录组件

- [JSEncrypt 3.5.4](https://github.com/travist/jsencrypt) 用于按接口要求加密密码，许可证见 `windows/web/bili/LICENSE.txt`。
- [qrcode-generator 2.0.4](https://github.com/kazuhikoarase/qrcode-generator) 用于在本机生成二维码，MIT 许可，版权归 Kazuhiko Arase 所有。
- 需要人机验证时按需加载极验官方组件。登录表单和验证组件分别运行在隔离的页面中。
