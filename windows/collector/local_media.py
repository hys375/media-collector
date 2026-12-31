import json
import os
import re
import subprocess
from pathlib import Path

from . import audio
from .database import Database
from .media import MediaError, PROCESS_OPTIONS, number


def title_for(name: str) -> str:
    leaf = name.replace("\\", "/").rsplit("/", 1)[-1]
    title = re.sub(r'[\x00-\x1f<>:"/\\|?*]', "_", Path(leaf).stem)[:100].strip(" .")
    if not title:
        return "本地视频"
    reserved = getattr(Path(title), "is_reserved", None)
    # Path.is_reserved was added in Python 3.13. Keep source runs on 3.12
    # consistent with the bundled 3.14 runtime.
    is_reserved = reserved() if callable(reserved) else title.split(".", 1)[0].upper() in {
        "CON", "PRN", "AUX", "NUL", *(f"COM{i}" for i in range(1, 10)), *(f"LPT{i}" for i in range(1, 10))}
    if is_reserved:
        return f"_{title}"
    return title


def probe(source: Path) -> dict:
    command = audio.command("ffprobe") + ["-protocol_whitelist", "file,pipe", "-f", "mov", "-show_streams",
                                           "-show_format", "-of", "json", str(source)]
    try:
        result = subprocess.run(command, stdin=subprocess.DEVNULL, capture_output=True, timeout=20, **PROCESS_OPTIONS)
        media = json.loads(result.stdout) if result.returncode == 0 else {}
    except (subprocess.TimeoutExpired, ValueError):
        media = {}
    if not any(stream.get("codec_type") == "video" for stream in media.get("streams", [])):
        raise MediaError("请选择有效的 MP4 视频。")
    return media


def publish(source: Path, folder: Path, name: str) -> Path:
    desired = folder / name
    candidate = desired
    suffix = 2
    while True:
        try:
            if os.name == "nt":
                source.rename(candidate)
            else:
                os.link(source, candidate)
            return candidate
        except FileExistsError:
            candidate = desired.with_name(f"{desired.stem} ({suffix}){desired.suffix}")
            suffix += 1


def save(source: Path, name: str, output_format: str, destination: Path, db: Database, quality: str,
         group_id: str | None = None) -> dict:
    title = title_for(name)
    media = probe(source)
    try:
        duration = number(float(media.get("format", {}).get("duration", "")))
    except (TypeError, ValueError):
        duration = None
    info = {"platform": "本地视频", "video_title": title, "duration": duration}
    media_type = "video" if output_format == "mp4" else "audio"
    output = source
    if media_type == "audio":
        track = next((stream for stream in media["streams"] if stream.get("codec_type") == "audio"), None)
        if track is None:
            raise MediaError("所选视频没有音轨。")
        rate = track.get("bit_rate")
        info.update(source_codec=track.get("codec_name"), source_bitrate=int(rate) / 1000 if str(rate).isdigit() else None)
        output = source.with_name(f"converted.{output_format}")
        try:
            result = subprocess.run(audio.convert_command(source, output, quality, local_mp4=True),
                                    stdin=subprocess.DEVNULL, capture_output=True, timeout=600, **PROCESS_OPTIONS)
        except subprocess.TimeoutExpired:
            raise MediaError("提取本地视频的音轨超时。", 504) from None
        if result.returncode or not output.is_file():
            raise MediaError("无法转换所选视频的音轨。")
    saved = publish(output, destination, title + "." + output_format)
    try:
        task_id = db.record_local(info, saved, media_type, group_id)
    except Exception:
        saved.unlink(missing_ok=True)
        raise
    return {"task_id": task_id, "file_name": saved.name}
