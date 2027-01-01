import os
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
HOST = "127.0.0.1"
PORT = 8765
BASE_URL = f"http://{HOST}:{PORT}"
DATABASE = ROOT / "data" / "collector.sqlite3"
STATIC = ROOT / "web"
DEFAULTS = {"download_dir": str(ROOT / "downloads" / "video"), "audio_dir": str(ROOT / "downloads" / "audio"),
            "default_quality": "best", "default_video_format": "mp4", "default_audio_format": "mp3",
            "default_audio_quality": "vbr", "max_concurrent": 2, "rate_limit_kib": 0}
MAX_WORKERS = 8
QUALITIES = {"best": "最佳可用", "4320": "8K", "2160": "4K", "1440": "1440P", "1080-high": "1080P 高码率（大会员）", "1080-fps": "1080P 高帧率", "1080": "1080P", "720": "720P", "480": "480P", "360": "360P"}
PLATFORMS = ("Bilibili", "YouTube", "Vimeo", "Other")
ACTIVE = ("pending", "inspecting", "queued", "downloading", "processing")
RETRYABLE = ("failed", "cancelled", "interrupted")
TERMINAL = ("completed", *RETRYABLE)


def ffmpeg_dir() -> str | None:
    executable = "ffmpeg.exe" if os.name == "nt" else "ffmpeg"
    probe = "ffprobe.exe" if os.name == "nt" else "ffprobe"
    bundled = ROOT / "bin"
    if (bundled / executable).is_file() and (bundled / probe).is_file():
        return str(bundled)
    path = shutil.which(executable)
    if path and (Path(path).parent / probe).is_file():
        return str(Path(path).parent)
    return None
