import errno
import json
import logging
import os
import shutil
import signal
import subprocess
import tempfile
import threading
from collections import deque
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from pathlib import Path

from . import audio
from .config import ACTIVE, MAX_WORKERS, RETRYABLE
from .database import Database, now
from .media import HIDDEN_WINDOW, PROCESS_OPTIONS, MediaError, download_command, error_line, media_error, number, parse_event, video_metadata

logger = logging.getLogger("collector")


@dataclass
class Run:
    process: subprocess.Popen | None = None
    stop: str | None = None
    finished: int = 0
    progress: float = 0
    formats: dict[str, float] = field(default_factory=dict)
    audio_files: list[dict] = field(default_factory=list)


def spawn(command: list[str]) -> subprocess.Popen:
    return subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            start_new_session=os.name != "nt", **PROCESS_OPTIONS)


def terminate(process: subprocess.Popen) -> None:
    if process.poll() is not None:
        return
    if os.name == "nt":
        taskkill = Path(os.environ.get("SystemRoot", r"C:\Windows")) / "System32" / "taskkill.exe"
        try:
            subprocess.run([str(taskkill), "/PID", str(process.pid), "/T", "/F"], timeout=8,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, creationflags=HIDDEN_WINDOW)
        except (subprocess.TimeoutExpired, OSError):
            logger.warning("Process tree termination command failed")
    else:
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
    if process.poll() is None:
        try:
            process.kill()
        except ProcessLookupError:
            pass


class DownloadManager:
    def __init__(self, db: Database):
        self.db = db
        self.lock = threading.RLock()
        self.queue = deque()
        self.running: dict[str, Run] = {}
        self.pool = ThreadPoolExecutor(max_workers=MAX_WORKERS, thread_name_prefix="download")
        self.closed = False

    def dispatch(self) -> None:
        with self.lock:
            limit = self.db.settings()["max_concurrent"]
            while not self.closed and self.queue and len(self.running) < limit:
                task_id = self.queue.popleft()
                run = Run()
                self.running[task_id] = run
                self.pool.submit(self.work, task_id, run)

    def create(self, url: str, video: dict, quality: str, playlist: bool, group_id: str | None = None) -> dict:
        with self.lock:
            if self.closed:
                raise MediaError("应用正在关闭，请重新启动后再试。", 503)
            task = self.db.create(url, video, quality, playlist, group_id)
            self.queue.append(task["id"])
            self.dispatch()
            return task

    def require(self, task_id: str, *, files: bool = False) -> dict:
        task = self.db.get(task_id, files)
        if task is None:
            raise MediaError("找不到这条下载任务。", 404)
        return task

    def retry(self, task_id: str, *, again: bool = False) -> dict:
        with self.lock:
            task = self.require(task_id)
            if (task["status"] not in RETRYABLE and not (again and task["status"] == "completed")) or task_id in self.running:
                raise MediaError("只能重试失败、已取消或已中断的任务。", 409)
            return self.create(task["url"], task, task["quality"], bool(task["playlist_url"]), task.get("group_id"))

    def cancel(self, task_id: str) -> dict:
        with self.lock:
            task = self.require(task_id)
            if task_id in self.queue:
                self.queue.remove(task_id)
                self.finish(task_id, "cancelled")
                return self.require(task_id)
            run = self.running.get(task_id)
            if not run or task["status"] not in ACTIVE:
                raise MediaError("这条任务已经结束。", 409)
            run.stop = "cancelled"
            process = run.process
        if process is not None:
            terminate(process)
        return self.require(task_id)

    def delete(self, task_id: str) -> None:
        with self.lock:
            if self.require(task_id)["status"] in ACTIVE or task_id in self.running:
                raise MediaError("请等待任务结束后再删除记录。", 409)
            self.db.delete(task_id)

    def finish(self, task_id: str, status: str, message: str | None = None) -> None:
        values = {"status": status, "completed_at": now(), "error_message": message, "speed": None, "eta": None}
        if status == "completed":
            values["progress"] = 100
        self.db.update(task_id, **values)

    def work(self, task_id: str, run: Run) -> None:
        status, error = "failed", None
        try:
            with self.lock:
                if run.stop:
                    return
                self.db.update(task_id, status="inspecting", started_at=now())
                task = self.require(task_id)
                settings = self.db.settings()
                root = Path(settings["audio_dir" if task["media_type"] == "audio" else "download_dir"])
            target = (root / task["platform"]).resolve()
            if target.parent != root.resolve():
                raise MediaError("平台目录指向了保存目录以外的位置，请检查目录设置。")
            target.mkdir(parents=True, exist_ok=True)
            if shutil.disk_usage(target).free < 16 * 1024 * 1024:
                raise MediaError("磁盘可用空间不足，请释放空间或更换保存目录。", 507)
            with tempfile.TemporaryDirectory(prefix=".vc-", dir=target) as folder:
                stage = Path(folder)
                task["rate_limit_kib"] = settings.get("rate_limit_kib", 0)
                command, ffmpeg_missing = download_command(task, stage)
                errors = deque(maxlen=12)
                process = None
                try:
                    with self.lock:
                        if run.stop:
                            return
                        run.process = process = spawn(command)
                        self.db.update(task_id, status="downloading", phase="download")
                    with process.stdout as output:
                        for line in output:
                            event = parse_event(line)
                            if event:
                                self.apply_event(task, run, stage, *event)
                            elif error_line(line):
                                errors.append(line[:3000])
                    code = process.wait()
                finally:
                    if process is not None and process.poll() is None:
                        terminate(process)
                        process.wait(timeout=10)
                if code:
                    raise media_error("\n".join(errors), ffmpeg_missing=ffmpeg_missing)
                for item in run.audio_files:
                    self.convert_audio(task, run, stage, item)
                if not run.finished:
                    raise MediaError("下载工具没有生成视频文件，请重新解析链接后再试。")
                status = "completed"
        except MediaError as exc:
            error = str(exc)
        except OSError as exc:
            error = ("磁盘空间不足，请释放空间或更换保存目录。" if exc.errno == errno.ENOSPC or
                     getattr(exc, "winerror", None) == 112 else "无法启动下载进程或写入文件，请检查保存目录和依赖。")
            logger.warning("Download I/O error for %s (%s)", task_id, exc.errno)
        except Exception as exc:
            error = "下载过程中遇到内部错误，请重试或查看应用日志。"
            logger.error("Download failed for %s (%s)", task_id, type(exc).__name__)
        finally:
            with self.lock:
                # All output has already been published when status is
                # "completed". A late cancel click must not turn that finished
                # task (and its existing files) into a retryable cancellation.
                if run.stop and status != "completed":
                    status = run.stop
                    error = "程序关闭时任务尚未完成，可以重新下载。" if status == "interrupted" else None
                try:
                    self.finish(task_id, status, error)
                finally:
                    self.running.pop(task_id)
                    self.dispatch()

    def apply_event(self, task: dict, run: Run, stage: Path, kind: str, data: dict) -> None:
        task_id = task["id"]
        with self.lock:
            if run.stop:
                return
            if kind == "VC_PLAN":
                formats = data["requested_formats.:.format_id"]
                run.formats = {key: 0 for key in formats if isinstance(key, str)} if isinstance(formats, list) else {}
            elif kind == "VC_PROCESS":
                if task["media_type"] == "video":
                    self.db.update(task_id, status="processing", phase="conversion", speed=None, eta=None)
            elif kind == "VC_FILE":
                if task["media_type"] == "audio":
                    run.audio_files.append(data)
                else:
                    self.save_file(task, run, stage, data)
            elif data["progress.status"] in {"downloading", "finished"}:
                downloaded = number(data["progress.downloaded_bytes"])
                total = number(data["progress.total_bytes"]) or number(data["progress.total_bytes_estimate"])
                count = (number(data["info.playlist_count"]) or task["playlist_count"]) if task["playlist_url"] else 1
                if data["progress.status"] == "finished":
                    fraction = 1
                else:
                    fraction = min(1, downloaded / total) if total and downloaded is not None else None
                if fraction is not None and count:
                    format_id = data["info.format_id"]
                    if isinstance(format_id, str) and format_id in run.formats:
                        run.formats[format_id] = fraction
                        fraction = sum(run.formats.values()) / len(run.formats)
                    percent = 100 * (run.finished + fraction) / count
                    run.progress = max(run.progress, min(99.9, percent))
                self.db.update(task_id, status="downloading", phase="download", progress=run.progress, downloaded_bytes=downloaded,
                               total_bytes=total, speed=number(data["progress.speed"]), eta=number(data["progress.eta"]))

    def audio_process(self, run: Run, command: list[str], on_line) -> None:
        with self.lock:
            if run.stop:
                raise MediaError("任务已停止。")
            run.process = process = spawn(command)
        try:
            with process.stdout as stream:
                for line in stream:
                    on_line(line.rstrip())
            if process.wait():
                raise MediaError("无法读取或转换音轨，请尝试其他来源或输出格式。")
        finally:
            if process.poll() is None:
                terminate(process)
                process.wait(timeout=10)

    def convert_audio(self, task: dict, run: Run, stage: Path, data: dict) -> None:
        if not isinstance(data.get("filepath"), str):
            return
        original = Path(data["filepath"]).resolve()
        if original.parent != stage or not original.is_file():
            return
        task_id = task["id"]
        self.db.update(task_id, status="processing", phase="conversion", conversion_progress=None, speed=None, eta=None)
        lines = []
        self.audio_process(run, audio.probe_command(original), lines.append)
        probed = json.loads("\n".join(lines))
        stream = next(iter(probed.get("streams", [])), None)
        if not stream:
            raise MediaError("下载的媒体没有可提取的音轨。")
        try:
            duration = number(float(probed.get("format", {}).get("duration", "")))
        except (TypeError, ValueError):
            duration = number(data.get("duration"))
        bitrate = stream.get("bit_rate")
        data = {**data, "title": data.get("track") or data.get("title"),
                "uploader": data.get("artist") or data.get("uploader"),
                "duration": duration or data.get("duration"), "source_codec": stream.get("codec_name") or data.get("acodec"),
                "source_bitrate": int(bitrate) / 1000 if str(bitrate).isdigit() else number(data.get("abr"))}
        output = stage / f".converted-{run.finished}.{task['output_format']}"
        self.db.update(task_id, source_codec=data["source_codec"], source_bitrate=data["source_bitrate"])

        def progress(line: str) -> None:
            key, _, value = line.partition("=")
            if key == "out_time_us" and duration and value.isdigit():
                fraction = min(99.9, int(value) / (10000 * duration))
                self.db.update(task_id, conversion_progress=(100 * run.finished + fraction) / len(run.audio_files))

        self.audio_process(run, audio.convert_command(original, output, task["audio_quality"]), progress)
        self.db.update(task_id, phase="metadata", conversion_progress=100 * (run.finished + 1) / len(run.audio_files))
        cover = audio.cover_for(original)
        video = video_metadata(data, task["canonical_url"])
        video.update(album=data.get("album"), source_codec=data["source_codec"], source_bitrate=data["source_bitrate"])
        if run.stop:
            return
        audio.write_tags(output, video, cover, now())
        with self.lock:
            if not run.stop:
                self.save_file(task, run, stage, {"filepath": str(output)}, video=video, cover=cover,
                               filename=original.with_suffix(output.suffix).name)

    def save_file(self, task: dict, run: Run, stage: Path, data: dict, *, video: dict | None = None,
                  cover: Path | None = None, filename: str | None = None) -> None:
        if not isinstance(data.get("filepath"), str):
            return
        source = Path(data["filepath"]).resolve()
        if source.parent != stage or not source.is_file():
            return
        destination = stage.parent / (filename or source.name)
        desired = destination
        copy_number = 2
        while destination.exists() or (cover and destination.with_name(destination.name + ".cover" + cover.suffix).exists()):
            destination = stage.parent / f"{desired.stem} ({copy_number}){desired.suffix}"
            copy_number += 1
        source.rename(destination)
        video = video or video_metadata(data, task["canonical_url"])
        cover_destination = destination.with_name(destination.name + ".cover" + cover.suffix) if cover else None
        height = number(data.get("height"))
        try:
            if cover_destination:
                cover.rename(cover_destination)
                video["thumbnail_path"] = str(cover_destination)
            self.db.add_file(task["id"], str(destination), video, int(height) if height else None, task["media_type"])
        except Exception:
            if cover_destination and cover_destination.is_file():
                cover_destination.rename(cover)
            destination.rename(source)
            raise
        run.finished += 1

    def shutdown(self) -> None:
        with self.lock:
            self.closed = True
            while self.queue:
                self.finish(self.queue.popleft(), "interrupted", "程序关闭时任务尚未开始，可以重新下载。")
            processes = []
            for run in self.running.values():
                run.stop = run.stop or "interrupted"
                if run.process is not None:
                    processes.append(run.process)
        for process in processes:
            terminate(process)
        self.pool.shutdown(wait=True)
