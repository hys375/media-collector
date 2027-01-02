import ipaddress
import json
import logging
import os
import re
import socket
import subprocess
import sys
from importlib.util import find_spec
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from . import bili_dns
from .config import QUALITIES, ffmpeg_dir

HIDDEN_WINDOW = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
PROCESS_OPTIONS = {"encoding": "utf-8", "errors": "replace", "creationflags": HIDDEN_WINDOW}
logger = logging.getLogger("collector")

INSPECT_TIMEOUT = 32
INSPECT_SOCKET_TIMEOUT = 9
PLAYLIST_TIMEOUT = 6
SHARE_URL_PATTERN = re.compile(r"https?://[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+", re.IGNORECASE)
BVID_PATTERN = re.compile(r"(?<![A-Za-z0-9])[Bb][Vv]([1-9A-HJ-NP-Za-km-z]{10})(?![A-Za-z0-9])")
AVID_PATTERN = re.compile(r"(?<![A-Za-z0-9])[Aa][Vv]([1-9][0-9]{0,14})(?![A-Za-z0-9])")
URL_TRAILING_PUNCTUATION = ".,;:!?)]}>'\""


class MediaError(Exception):
    def __init__(self, message: str, status_code: int = 422):
        super().__init__(message)
        self.status_code = status_code


def video_input_url(value: str) -> str:
    """Extract a video URL from share text, or build one from a bare BV/AV id."""
    text = value.strip()
    found = SHARE_URL_PATTERN.search(text)
    if found:
        return found.group(0).rstrip(URL_TRAILING_PUNCTUATION)
    found = BVID_PATTERN.search(text)
    if found:
        return f"https://www.bilibili.com/video/BV{found.group(1)}"
    found = AVID_PATTERN.search(text)
    if found:
        return f"https://www.bilibili.com/video/av{found.group(1)}"
    raise MediaError("请输入视频分享链接、BV号或AV号。")


def public_ip(address: str) -> bool:
    ip = ipaddress.ip_address(address)
    ip = getattr(ip, "ipv4_mapped", None) or ip
    return ip.is_global and not ip.is_multicast and not ip.is_reserved


def validate_url(url: str, *, resolve_dns: bool = True) -> str:
    url = url.strip()
    try:
        parsed = urlsplit(url)
        host = (parsed.hostname or "").rstrip(".").lower()
        port = parsed.port or (443 if parsed.scheme == "https" else 80)
        if (parsed.scheme not in {"http", "https"} or not host or parsed.username is not None
                or parsed.password is not None or "\\" in url or " " in url
                or any(ord(char) < 32 or ord(char) == 127 for char in url)):
            raise ValueError
    except ValueError:
        raise MediaError("请输入有效的 HTTP 或 HTTPS 视频网址，网址中不能包含登录凭据。") from None
    try:
        ipaddress.ip_address(host)
    except ValueError:
        if "." not in host or host.endswith((".localhost", ".local", ".internal", ".lan", ".home.arpa")):
            raise MediaError("请输入公网视频网址。本机和内网地址无法使用。") from None
        if not resolve_dns:
            return url
        try:
            addresses = socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)
        except (OSError, UnicodeError):
            raise MediaError("无法解析网站域名，请检查网址和网络连接。", 502) from None
        if parsed.scheme == "https" and bili_dns.fallback(host, port, addresses):
            return url
        if addresses and all(public_ip(item[4][0]) for item in addresses):
            return url
        if bili_dns.video_cdn(host):
            raise MediaError("B 站视频节点未解析到公网地址，请检查 DNS 或代理设置后重试。", 502)
        if host in bili_dns.HOSTS:
            raise MediaError("B 站域名无法解析到公网，请检查网络或 hosts 设置。", 502)
    else:
        if public_ip(host):
            return url
    raise MediaError("请输入公网视频网址。本机和内网地址无法使用。")


def safe_link(url) -> str | None:
    if not isinstance(url, str) or len(url) > 4096:
        return None
    try:
        return validate_url(url, resolve_dns=False)
    except MediaError:
        return None


def executable_available() -> bool:
    return find_spec("yt_dlp") is not None


def base_command() -> list[str]:
    if not executable_available():
        raise MediaError("yt-dlp 尚未安装，请查看设置或 README 中的安装步骤。", 503)
    return [sys.executable, "-X", "utf8", "-m", "collector.ytdlp", "--ignore-config", "--no-plugin-dirs",
            "--no-colors", "--socket-timeout", "15"]


def error_line(line: str) -> bool:
    # yt-dlp can put the reason on a separate line after an empty ERROR: header.
    return line.lstrip().lower().startswith(("error:", "[download] got error:", "[download] error:"))


def media_error(output: str, *, ffmpeg_missing: bool = False) -> MediaError:
    errors = [line.strip() for line in output.splitlines() if error_line(line)]
    message = ("\n".join(errors) or output).lower().replace("’", "'")
    if "bili cdn dns failed" in message:
        return MediaError("B 站视频节点未解析到公网地址，下载已停止。请检查 DNS 或代理设置后重试。", 502)
    if "cannot resolve media destination" in message:
        return MediaError("无法解析媒体服务器域名，请检查网络和 DNS 设置后重试。", 502)
    if "supporter-only" in message or "充电专属" in message:
        return MediaError("充电专属视频，未获取完整内容。请核对登录账号、充电档位和有效期。", 403)
    if "premium members only" in message or "bili-preview" in message:
        return MediaError("大会员专享或仅提供试看，请确认登录及本集观看权限。", 403)
    if "[douyin]" in message and ("fresh cookies" in message or "http error 403" in message):
        return MediaError("抖音拒绝了链接解析。若作品允许保存，请在抖音保存后选择本地视频。", 403)
    if "youtube" in message and any(reason in message for reason in (
            "confirm you're not a bot", "verify you're human", "confirm that you're not a bot")):
        return MediaError("YouTube 要求对此次提取请求进行真人验证，当前无法获取音视频流。", 403)
    rules = (
        (("no space left", "disk full", "errno 28", "winerror 112", "not enough space"), "磁盘空间不足，请释放空间或更换保存目录。", 507),
        (("permission denied", "access is denied", "unable to open", "unable to write", "filename too long"), "无法写入视频文件，请检查保存目录的权限和路径长度。", 500),
        (("drm",), "该视频受 DRM 保护，无法下载。", 422),
        (("sign in", "log in", "login required", "requires login", "private video", "members-only", "发电专属",
          "付费", "登录", "会员"), "该视频需要登录、会员权限或账户验证，当前无法访问。", 403),
        (("geo restricted", "geo-restricted", "your country", "your region", "地区限制"), "该视频在当前地区不可用。", 403),
        (("404", "deleted", "removed", "does not exist", "video unavailable", "视频不存在"), "视频不存在、已删除或暂时不可用。", 404),
        (("unsupported url", "no suitable extractor"), "yt-dlp 暂不支持这个网址。请粘贴视频详情页链接。", 422),
        (("unsafe media destination",), "来源链接跳转到了无法访问的本机、内网或非 HTTP 地址。", 422),
        (("rate limit", "too many requests", "429"), "来源网站限制了请求频率，请稍后再解析。", 429),
        (("timed out", "timeout"), "连接网站超时，请检查网络后重试。", 504),
        (("ffmpeg not", "ffprobe not", "ffmpeg is not", "ffmpeg could not"), "FFmpeg 或 ffprobe 不可用，请在设置中检查安装。", 503),
        (("requested format is not available",), "所选清晰度当前不可用，请重新解析视频。", 422),
        (("403", "412", "429", "blocked", "forbidden"), "来源网站拒绝了请求或触发访问频率限制，请稍后重试。", 502),
        (("connection", "network", "certificate", "getaddrinfo", "winerror 100", "unable to download"), "无法连接来源网站，请检查网络后重试。", 502),
    )
    if ffmpeg_missing and "requested format is not available" in message:
        return MediaError("该视频可能需要合并音视频，请安装 FFmpeg 和 ffprobe 后重试。", 503)
    for phrases, translated, code in rules:
        if any(phrase in message for phrase in phrases):
            return MediaError(translated, code)
    return MediaError("未能获取视频，下载工具未提供可识别的原因。请重新解析链接后重试。")


def number(value) -> float | int | None:
    if type(value) is int and 0 <= value < 2**63:
        return value
    if type(value) is float and 0 <= value < 2**63:
        return value
    return None


def video_metadata(info: dict, fallback_url: str) -> dict:
    extractor = str(info.get("extractor_key") or info.get("extractor") or "").lower()
    platform = next((label for prefix, label in (("bili", "Bilibili"), ("youtube", "YouTube"), ("vimeo", "Vimeo"), ("douyin", "Douyin"))
                     if extractor.startswith(prefix)), "Other")
    return {"canonical_url": safe_link(info.get("webpage_url")) or fallback_url,
            "platform": platform, "video_id": str(info.get("id") or "")[:200],
            "video_title": str(info.get("title") or "未命名视频")[:1000],
            "uploader": str(info.get("uploader") or info.get("channel") or "")[:500],
            "thumbnail": safe_link(info.get("thumbnail")), "duration": number(info.get("duration"))}


BILI_TIERS = {16: 360, 32: 480, 64: 720, 74: 720, 80: 1080, 112: 1080, 116: 1080,
              120: 2160, 127: 4320}
BILI_WIDTHS = {640: 360, 852: 480, 854: 480, 1280: 720, 1920: 1080, 2560: 1440, 3840: 2160, 7680: 4320}


def bili_tier(item: dict) -> int:
    # Keep the encoded dimensions intact. QN describes the selectable quality tier.
    qn = item.get("quality")
    if qn in BILI_TIERS:
        return BILI_TIERS[qn]
    width, height = (int(number(item.get(k)) or 0) for k in ("width", "height"))
    short = min(width, height) if width and height else height
    tier = BILI_WIDTHS.get(max(width, height), short)
    return tier if tier * 2 // 3 <= short <= tier else short


BILI_1080 = {112: "1080-high", 116: "1080-fps"}


def bili_option(item: dict) -> str:
    return BILI_1080.get(item.get("quality")) or str(bili_tier(item))


def normalize_inspection(info: dict, requested: str, media_type: str = "video") -> dict:
    playlist = isinstance(info.get("entries"), list)
    video = next((item for item in info["entries"] if isinstance(item, dict) and item.get("formats")), None) if playlist else info
    if video is None or not video.get("id"):
        raise MediaError("没有找到可下载的视频，请粘贴具体的视频详情页网址。")
    formats = [item for item in video.get("formats", []) if item.get("url") and not item.get("has_drm")]
    audio = any(item.get("acodec") not in ("none", None) for item in formats if item.get("vcodec") == "none")
    playable = [item for item in formats if item.get("vcodec") != "none" and (item.get("acodec") != "none" or audio)]
    audio_streams = [item for item in formats if item.get("acodec") not in ("none", None)]
    selected = video if video.get("acodec") not in ("none", None) else next(iter(
        sorted(audio_streams, key=lambda item: (item.get("vcodec") == "none", number(item.get("abr")) or 0), reverse=True)), {})
    audio_track = {"codec": selected.get("acodec"), "bitrate": number(selected.get("abr")) or
                   (number(selected.get("tbr")) if selected.get("vcodec") == "none" else None),
                   "format": selected.get("ext"), "audio_only": selected.get("vcodec") == "none"} if selected else None
    if media_type == "audio" and not audio_track:
        raise MediaError("来源未提供可识别的音轨，无法提取音乐。")
    if (media_type == "video" and not playable) or video.get("is_live"):
        raise MediaError("该视频没有可用的下载格式，录制直播暂不可用。")
    count = number(info.get("playlist_count") or video.get("playlist_count"))
    metadata = video_metadata(video, requested)
    bili = metadata["platform"] == "Bilibili"
    heights = sorted({bili_tier(item) if bili else int(number(item.get("height")) or 0)
                      for item in playable} - {0}, reverse=True)
    fps = {}
    available = {str(h) for h in heights}
    if bili:
        available = {bili_option(item) for item in playable}
        metadata["access"] = video.get("bili_access")
        for item in playable:
            key = bili_option(item)
            fps[key] = max(fps.get(key, 0), number(item.get("fps")) or 0)
        metadata["max_fps"] = max((number(item.get("fps")) or 0 for item in playable
                                   if heights and bili_tier(item) == heights[0]), default=0)

    def quality_label(key, label):
        rate = fps.get(key)
        return f"{label} · {rate:g} fps" if rate else label

    if media_type == "audio":
        metadata.update(video_title=video.get("track") or metadata["video_title"],
                        uploader=video.get("artist") or metadata["uploader"])
    return {**metadata, "url": requested, "heights": heights, "audio": audio_track,
            "album": video.get("album"),
            "qualities": [{"value": key, "label": quality_label(key, label)} for key, label in QUALITIES.items()
                          if key == "best" or key in available],
            "playlist_url": requested if playlist and count != 1 else None,
            "playlist_title": str(info.get("title") or "合集")[:1000] if playlist else None,
            "playlist_count": int(count) if playlist and count else None}


def inspect_document(url: str, *options: str, optional: bool = False) -> dict:
    timeout = PLAYLIST_TIMEOUT if optional else INSPECT_TIMEOUT
    socket_timeout = 3 if optional else INSPECT_SOCKET_TIMEOUT
    command = base_command() + ["--dump-single-json", "--skip-download", "--retries", "0", "--extractor-retries", "0",
                                "--socket-timeout", str(socket_timeout), *options, "--", url]
    try:
        result = subprocess.run(command, stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout, **PROCESS_OPTIONS)
    except subprocess.TimeoutExpired:
        logger.warning("yt-dlp timed out (%s, %ss, %s)", urlsplit(url).hostname, timeout,
                       "playlist lookup" if optional else "video inspection")
        raise MediaError("读取来源网站的视频信息超时，请稍后重试。", 504) from None
    if result.returncode:
        raise media_error(result.stderr)
    try:
        info = json.loads(result.stdout)
    except ValueError:
        raise MediaError("视频工具返回了无法识别的信息，请更新 yt-dlp 后重试。", 502) from None
    if not isinstance(info, dict):
        raise MediaError("视频工具返回了无法识别的信息，请更新 yt-dlp 后重试。", 502)
    return info


def inspect_video(url: str, media_type: str = "video") -> dict:
    url = validate_url(video_input_url(url))
    parsed = urlsplit(url)
    params = parse_qs(parsed.query)
    host = parsed.hostname or ""
    format_options = ("-f", "ba/b") if media_type == "audio" else ()
    youtube_watch = (host == "youtu.be" or host == "youtube.com" or host.endswith(".youtube.com")) and (
        "v" in params or host == "youtu.be") and "list" in params
    bili_part = (host == "bilibili.com" or host.endswith(".bilibili.com")) and (
        parsed.path.startswith("/video/")) and "p" in params
    if youtube_watch or bili_part:
        video = normalize_inspection(inspect_document(url, "--no-playlist", "--playlist-items", "1", *format_options), url, media_type)
        if youtube_watch:
            video.update(playlist_url=url, playlist_title="YouTube 播放列表")
        else:
            collection = parsed._replace(query="", fragment="").geturl()
            try:
                info = inspect_document(collection, "--yes-playlist", "--flat-playlist", "--playlist-items", "1", optional=True)
            except MediaError:
                return video
            if isinstance(info.get("entries"), list) and info.get("playlist_count") != 1:
                video.update(playlist_url=collection, playlist_title=info.get("title") or "Bilibili 分 P",
                             playlist_count=number(info.get("playlist_count")))
        return video
    return normalize_inspection(inspect_document(url, "--yes-playlist", "--playlist-items", "1", *format_options), url, media_type)


def format_selector(quality: str, merge: bool, *, bili: bool = False) -> str:
    if quality not in QUALITIES:
        raise ValueError("Unsupported quality")
    resolution = "" if quality == "best" else f"[height={quality}]"
    if quality in BILI_1080.values() and not bili:
        raise MediaError("该画质仅适用于 B 站视频。")
    if bili and resolution:
        if quality == "1080-high":
            resolution = "[quality=112]"
        elif quality == "1080-fps":
            resolution = "[quality=116]"
        else:
            resolution = f"[bili_tier={quality}]"
            if quality == "1080":
                resolution += "[quality!=?112][quality!=?116]"
    combined = f"b{resolution}"
    return f"bv*{resolution}+ba/{combined}" if merge else combined


def structured_template(prefix: str, fields: tuple[str, ...]) -> str:
    return prefix + "\t" + "\t".join(f"%({field})j" for field in fields)


EVENT_FIELDS = {
    "VC_PROGRESS": ("progress.status", "progress.downloaded_bytes", "progress.total_bytes",
                    "progress.total_bytes_estimate", "progress.speed", "progress.eta", "info.playlist_count", "info.format_id"),
    "VC_PLAN": ("requested_formats.:.format_id", "format_id"),
    "VC_FILE": ("filepath", "height", "id", "title", "uploader", "channel", "thumbnail", "duration",
                "webpage_url", "extractor_key", "track", "artist", "album", "acodec", "abr"),
    "VC_PROCESS": ("progress.status",),
}


def parse_event(line: str) -> tuple[str, dict] | None:
    prefix, *values = line.rstrip("\r\n").split("\t")
    fields = EVENT_FIELDS.get(prefix)
    if fields is None or len(values) != len(fields):
        return None
    try:
        return prefix, dict(zip(fields, (None if value == "NA" else json.loads(value) for value in values)))
    except ValueError:
        return None


def download_command(task: dict, staging: Path) -> tuple[list[str], bool]:
    ffmpeg = ffmpeg_dir()
    audio = task.get("media_type") == "audio"
    if audio and not ffmpeg:
        raise MediaError("音乐提取需要 FFmpeg 和 ffprobe，请先检查运行环境。", 503)
    playlist = task["playlist_url"]
    url = validate_url(playlist or task["canonical_url"])
    host = urlsplit(url).hostname or ""
    bili = task.get("platform") == "Bilibili" or host in {"bilibili.com", "b23.tv", "bili2233.cn"} or host.endswith((".bilibili.com", ".b23.tv"))
    command = base_command() + [
        "--yes-playlist" if playlist else "--no-playlist", "--abort-on-error", "--no-simulate",
        "--no-overwrites", "--windows-filenames", "--retries", "2", "--fragment-retries", "2",
        "--match-filter", "!is_live", "--no-cache-dir", "--no-mtime", "--newline", "--progress",
        "--progress-delta", "0.5", "-f", "ba/b" if audio else format_selector(task["quality"], bool(ffmpeg), bili=bili),
        "--downloader-args", "ffmpeg_i:-protocol_whitelist file,pipe,crypto",
        "-P", str(staging), "-o", ("%(track,title).75B - %(artist,uploader,channel|未知创作者).40B - %(id).32B.%(ext)s"
                                   if audio else "%(title).90B [%(id).60B].%(ext)s"),
        "--print", "before_dl:" + structured_template("VC_PLAN", EVENT_FIELDS["VC_PLAN"]),
        "--print", "after_move:" + structured_template("VC_FILE", EVENT_FIELDS["VC_FILE"]),
        "--progress-template", "download:" + structured_template("VC_PROGRESS", EVENT_FIELDS["VC_PROGRESS"]),
        "--progress-template", "postprocess:" + structured_template("VC_PROCESS", EVENT_FIELDS["VC_PROCESS"]),
    ]
    if task.get("rate_limit_kib"):
        command += ["--limit-rate", str(task["rate_limit_kib"] * 1024)]
    if ffmpeg:
        command += ["--ffmpeg-location", ffmpeg]
    if not audio and bili:
        command += ["--format-sort-force", "-S", "res,fps,br,quality"]
        if ffmpeg and task.get("output_format", "mp4") == "mp4":
            command += ["--merge-output-format", "mp4/mkv"]
    elif audio:
        command += ["--write-thumbnail"]
    elif task.get("output_format", "mp4") == "mp4":
        command += ["-S", "res,vcodec:h264,acodec:aac,ext:mp4:m4a"]
        if ffmpeg:
            command += ["--merge-output-format", "mp4/mkv"]
    if not playlist:
        command += ["--playlist-items", "1"]
    return command + ["--", url], not bool(ffmpeg)
