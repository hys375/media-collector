import os
from pathlib import Path

from mutagen.flac import FLAC, Picture
from mutagen.id3 import APIC, ID3, TALB, TDRC, TIT2, TPE1, TXXX, WOAS

from .config import ffmpeg_dir
from .media import MediaError

COVERS = {".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png", ".webp": "image/webp"}


def command(tool: str) -> list[str]:
    directory = ffmpeg_dir()
    if not directory:
        raise MediaError("音乐提取需要 FFmpeg 和 ffprobe。", 503)
    return [str(Path(directory) / (tool + (".exe" if os.name == "nt" else ""))), "-v", "error"]


def probe_command(source: Path) -> list[str]:
    return command("ffprobe") + ["-protocol_whitelist", "file,pipe", "-select_streams", "a:0",
                                 "-show_entries", "stream=codec_name,bit_rate:format=duration", "-of", "json", str(source)]


def convert_command(source: Path, target: Path, quality: str | None, *, local_mp4: bool = False) -> list[str]:
    settings = ["-c:a", "flac"] if target.suffix == ".flac" else [
        "-c:a", "libmp3lame", *(["-b:a", "320k"] if quality == "320" else ["-q:a", "0"])]
    options = ["-f", "mov"] if local_mp4 else []
    return command("ffmpeg") + ["-nostdin", "-n", "-protocol_whitelist", "file,pipe", *options, "-i", str(source),
                                 "-map", "0:a:0", "-map_metadata", "-1", *settings,
                                 "-stats_period", "0.4", "-progress", "pipe:1", str(target)]


def cover_for(source: Path) -> Path | None:
    return next((path for suffix in COVERS if (path := source.with_suffix(suffix)).is_file()
                 and 0 < path.stat().st_size <= 12 * 1024 * 1024), None)


def write_tags(path: Path, video: dict, cover: Path | None, created: str) -> None:
    title, artist, album = (video.get(key) for key in ("video_title", "uploader", "album"))
    url = video["canonical_url"]
    # JPEG and PNG are the broadly supported embedded cover formats.
    image = cover.read_bytes() if cover and cover.suffix.lower() != ".webp" else None
    if path.suffix == ".mp3":
        tags = ID3()
        tags.add(TIT2(encoding=3, text=title))
        if artist:
            tags.add(TPE1(encoding=3, text=artist))
        if album:
            tags.add(TALB(encoding=3, text=album))
        tags.add(TDRC(encoding=3, text=created[:10]))
        tags.add(WOAS(url=url))
        tags.add(TXXX(encoding=3, desc="DOWNLOADED_AT", text=created))
        if image:
            tags.add(APIC(encoding=3, mime=COVERS[cover.suffix.lower()], type=3, desc="Cover", data=image))
    else:
        tags = FLAC(path)
        for key, value in (("title", title), ("artist", artist), ("album", album), ("source_url", url),
                           ("downloaded_at", created)):
            if value:
                tags[key] = value
        if image:
            picture = Picture()
            picture.type = 3
            picture.mime = COVERS[cover.suffix.lower()]
            picture.data = image
            tags.add_picture(picture)
    tags.save(path)
