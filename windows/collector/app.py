import logging
import os
import subprocess
import shutil
import tempfile
import time
from collections import OrderedDict
from contextlib import asynccontextmanager
from importlib.metadata import PackageNotFoundError, version
from pathlib import Path
from threading import BoundedSemaphore, Lock
from typing import Annotated, Literal
from uuid import UUID, uuid4

from fastapi import FastAPI, Query, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse
from fastapi.staticfiles import StaticFiles
from starlette.concurrency import run_in_threadpool
from pydantic import BaseModel, ConfigDict, Field

from . import __version__
from .config import ACTIVE, BASE_URL, DATABASE, HOST, MAX_WORKERS, PORT, STATIC, TERMINAL, ffmpeg_dir
from .database import Database
from .downloads import DownloadManager
from .audio import COVERS
from . import bili, local_media
from .media import HIDDEN_WINDOW, PROCESS_OPTIONS, MediaError, inspect_video

Quality = Literal["best", "4320", "2160", "1440", "1080-high", "1080-fps", "1080", "720", "480", "360"]
Platform = Literal["Bilibili", "YouTube", "Vimeo", "Douyin", "Other", "本地视频"]
MediaType = Literal["video", "audio"]
AudioQuality = Literal["vbr", "320"]
logger = logging.getLogger("collector")
MAX_LOCAL_UPLOAD_BYTES = 8 * 1024 ** 3
MAX_INSPECT_JOBS = 4


class Payload(BaseModel):
    model_config = ConfigDict(extra="forbid")


class InspectRequest(Payload):
    url: Annotated[str, Field(min_length=1, max_length=4096)]


class MediaInspectRequest(InspectRequest):
    media_type: MediaType = "video"


class DownloadRequest(Payload):
    inspection_id: UUID
    quality: Quality | None = None
    playlist: Annotated[bool, Field(strict=True)] = False
    media_type: MediaType = "video"
    output_format: Literal["mp4", "auto", "mp3", "flac"] | None = None
    audio_quality: AudioQuality | None = None
    group_id: UUID | None = None


class SettingsRequest(Payload):
    download_dir: Annotated[str, Field(min_length=1, max_length=1024)]
    default_quality: Quality
    rate_limit_kib: Annotated[int, Field(strict=True, ge=0, le=1048576)] | None = None
    max_concurrent: Annotated[int, Field(strict=True, ge=1, le=MAX_WORKERS)]
    audio_dir: Annotated[str, Field(min_length=1, max_length=1024)] | None = None
    default_video_format: Literal["mp4", "auto"] | None = None
    default_audio_format: Literal["mp3", "flac"] | None = None
    default_audio_quality: AudioQuality | None = None


class BulkDeleteRequest(Payload):
    ids: Annotated[list[UUID], Field(min_length=1, max_length=1000)]


class GroupRequest(Payload):
    name: Annotated[str, Field(min_length=1, max_length=40)]


class AssignGroupRequest(Payload):
    group_id: UUID | None = None


class MediaUpdateRequest(Payload):
    title: Annotated[str, Field(min_length=1, max_length=200)] | None = None
    creator: Annotated[str, Field(max_length=200)] | None = None
    group_id: UUID | None = None


class MediaMoveRequest(Payload):
    ids: Annotated[list[UUID], Field(min_length=1, max_length=1000)]
    group_id: UUID | None = None


class TasksMoveRequest(Payload):
    ids: Annotated[list[UUID], Field(min_length=1, max_length=1000)]
    group_id: UUID | None = None


class Inspections:
    def __init__(self):
        self.entries = OrderedDict()
        self.lock = Lock()

    def store(self, video: dict) -> str:
        token = uuid4().hex
        with self.lock:
            self.entries[token] = (time.monotonic() + 900, video)
            if len(self.entries) > 64:
                self.entries.popitem(last=False)
        return token

    def get(self, token: UUID) -> dict:
        with self.lock:
            expiry, video = self.entries.get(token.hex, (0, None))
            if expiry <= time.monotonic():
                self.entries.pop(token.hex, None)
                raise MediaError("解析结果已过期，请重新解析视频链接。", 409)
            return video


def system_status(database: Path) -> dict:
    try:
        yt_dlp = version("yt-dlp")
    except PackageNotFoundError:
        yt_dlp = None
    directory = ffmpeg_dir()
    ffmpeg = None
    if directory is not None:
        extension = ".exe" if os.name == "nt" else ""
        try:
            result = subprocess.run([str(Path(directory) / f"ffmpeg{extension}"), "-version"], timeout=5,
                                    capture_output=True, **PROCESS_OPTIONS)
            probe = subprocess.run([str(Path(directory) / f"ffprobe{extension}"), "-version"], timeout=5,
                                   capture_output=True, **PROCESS_OPTIONS)
            if result.returncode == 0 and probe.returncode == 0 and result.stdout:
                ffmpeg = result.stdout.splitlines()[0].split(" Copyright", 1)[0]
        except (OSError, subprocess.TimeoutExpired):
            pass
    return {"version": __version__, "database_path": str(database),
            "yt_dlp": {"available": yt_dlp is not None, "version": yt_dlp},
            "ffmpeg": {"available": ffmpeg is not None, "version": ffmpeg}}


def save_directory(value: str) -> Path:
    value = value.strip()
    path = Path(value)
    if not path.is_absolute() or value.startswith(("\\\\", "//")) or "\x00" in value:
        raise MediaError("请输入本地磁盘上的绝对路径，例如 D:\\Videos。")
    try:
        path = path.resolve()
        if path.is_relative_to(STATIC.resolve()):
            raise MediaError("请选择网页资源目录以外的保存位置。")
        path.mkdir(parents=True, exist_ok=True)
    except (OSError, ValueError):
        raise MediaError("无法创建保存目录，请检查路径和访问权限。") from None
    return path


def open_folder(path: str | None) -> dict:
    if not path or not Path(path).is_file():
        raise MediaError("下载文件已移走或不存在。", 404)
    if os.name != "nt":
        raise MediaError("打开文件夹功能适用于 Windows。", 501)
    try:
        os.startfile(str(Path(path).parent))
    except OSError:
        raise MediaError("无法打开保存目录，请检查文件是否已移动。", 500) from None
    return {"opened": True}


def create_app(database: Path = DATABASE, port: int = PORT) -> FastAPI:
    db = Database(database)
    inspections = Inspections()
    inspect_slots = BoundedSemaphore(MAX_INSPECT_JOBS)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        db.initialize()
        await run_in_threadpool(db.sync_library)
        app.state.downloads = DownloadManager(db)
        try:
            yield
        finally:
            app.state.downloads.shutdown()

    app = FastAPI(title="Media Collector", version=__version__, lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None)

    @app.middleware("http")
    async def local_requests(request: Request, call_next):
        host = request.headers.get("host", "").lower()
        if host not in {HOST, f"{HOST}:{port}", "localhost", f"localhost:{port}"}:
            return JSONResponse({"detail": "请通过本地地址访问 Media Collector。"}, 403)
        origin = request.headers.get("origin")
        if request.method not in ("GET", "HEAD", "OPTIONS") and (
                (origin and origin != f"http://{host}") or request.headers.get("sec-fetch-site") == "cross-site"):
            return JSONResponse({"detail": "跨站请求已拒绝。"}, 403)
        response = await call_next(request)
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["Content-Security-Policy"] = ("default-src 'self'; img-src 'self' http: https:; "
                                                        "object-src 'none'; base-uri 'none'; frame-ancestors 'none'")
        if request.url.path == "/assets/bili/index.html":
            response.headers["Content-Security-Policy"] = (
                "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'self'; form-action 'none'")
        if request.url.path == "/assets/bili/check.html":
            response.headers["Content-Security-Policy"] = (
                "default-src 'none'; script-src 'self' https://*.geetest.com https://*.geevisit.com; "
                "style-src 'unsafe-inline' https://*.geetest.com https://*.geevisit.com; "
                "img-src data: blob: https://*.geetest.com https://*.geevisit.com; "
                "connect-src https://*.geetest.com https://*.geevisit.com; frame-ancestors 'self'; base-uri 'none'")
        if request.url.path.startswith("/api/"):
            response.headers["Cache-Control"] = "no-store"
        return response

    @app.exception_handler(MediaError)
    async def media_exception(request: Request, exc: MediaError):
        return JSONResponse({"detail": str(exc)}, status_code=exc.status_code)

    @app.exception_handler(RequestValidationError)
    async def invalid_request(request: Request, exc: RequestValidationError):
        fields = [".".join(map(str, error["loc"][1:])) for error in exc.errors()]
        return JSONResponse({"detail": "请求参数缺失或格式有误。", "fields": fields}, status_code=422)

    @app.exception_handler(Exception)
    async def internal_error(request: Request, exc: Exception):
        logger.error("Request failed (%s)", type(exc).__name__)
        return JSONResponse({"detail": "本地服务遇到内部错误，请重试或查看应用日志。"}, status_code=500)

    @app.get("/", include_in_schema=False)
    def index():
        return FileResponse(STATIC / "index.html")

    app.mount("/assets", StaticFiles(directory=STATIC, check_dir=False), name="assets")

    def group_hex(group_id: UUID | None) -> str | None:
        if group_id is None:
            return None
        if db.group(group_id.hex) is None:
            raise MediaError("所选分组不存在。", 404)
        return group_id.hex

    def require_group(group_id: UUID) -> dict:
        group = db.group(group_id.hex)
        if group is None:
            raise MediaError("找不到这个分组。", 404)
        return group

    @app.get("/api/groups")
    def list_groups():
        return {"items": db.groups()}

    @app.post("/api/groups", status_code=201)
    def create_group(payload: GroupRequest):
        try:
            group = db.create_group(payload.name)
        except ValueError as exc:
            raise MediaError(str(exc), 409 if "已存在" in str(exc) else 422) from None
        return {**group, "task_count": 0, "media_count": 0}

    @app.patch("/api/groups/{group_id}")
    def rename_group(group_id: UUID, payload: GroupRequest):
        try:
            group = db.rename_group(group_id.hex, payload.name)
        except ValueError as exc:
            raise MediaError(str(exc), 409 if "已存在" in str(exc) else 422) from None
        if group is None:
            raise MediaError("找不到这个分组。", 404)
        counts = next((item for item in db.groups() if item["id"] == group_id.hex), {})
        return {**group, "task_count": counts.get("task_count", 0), "media_count": counts.get("media_count", 0)}

    @app.delete("/api/groups/{group_id}")
    def delete_group(group_id: UUID):
        if not db.delete_group(group_id.hex):
            raise MediaError("找不到这个分组。", 404)
        return {"deleted": True}

    @app.post("/api/bili/login/{action}")
    def login(action: str, fields: dict[str, str], request: Request):
        if request.headers.get("x-collector-login") != "1":
            raise MediaError("请从下载器登录。", 403)
        return bili.login(action, fields)

    app.get("/api/bili/status")(bili.status)
    app.post("/api/bili/logout")(bili.logout)

    @app.post("/api/videos/inspect")
    def inspect(payload: InspectRequest):
        with inspect_slots:
            video = inspect_video(payload.url)
        return {**video, "inspection_id": inspections.store(video)}

    @app.post("/api/media/inspect")
    def inspect_media(payload: MediaInspectRequest):
        with inspect_slots:
            video = inspect_video(payload.url, payload.media_type)
        return {**video, "inspection_id": inspections.store(video)}

    @app.post("/api/local-media", status_code=201)
    async def import_media(request: Request, name: Annotated[str, Query(min_length=1, max_length=260)],
                           output: Literal["mp4", "mp3", "flac"], group_id: UUID | None = None):
        if request.headers.get("content-type") != "application/octet-stream":
            raise MediaError("请选择要处理的本地视频。", 415)
        settings = db.settings()
        root = Path(settings["download_dir" if output == "mp4" else "audio_dir"]).resolve()
        destination = (root / "本地视频").resolve()
        if destination.parent != root:
            raise MediaError("本地视频目录指向了保存目录以外的位置。")
        destination.mkdir(parents=True, exist_ok=True)
        length = request.headers.get("content-length", "")
        if length.isdecimal():
            if int(length) > MAX_LOCAL_UPLOAD_BYTES:
                raise MediaError("本地视频文件不能超过 8 GB。", 413)
            if int(length) >= shutil.disk_usage(destination).free:
                raise MediaError("磁盘剩余空间不足以处理这个视频。", 507)
        with tempfile.TemporaryDirectory(prefix=".vc-local-", dir=destination) as folder:
            source = Path(folder) / "source.mp4"
            try:
                written = 0
                with source.open("wb") as file:
                    async for chunk in request.stream():
                        if chunk:
                            written += len(chunk)
                            if written > MAX_LOCAL_UPLOAD_BYTES:
                                raise MediaError("本地视频文件不能超过 8 GB。", 413)
                            if written % (16 * 1024 * 1024) < len(chunk) and shutil.disk_usage(destination).free < 64 * 1024 * 1024:
                                raise MediaError("磁盘剩余空间不足以处理这个视频。", 507)
                            await run_in_threadpool(file.write, chunk)
                try:
                    return await run_in_threadpool(local_media.save, source, name, output, destination, db,
                                                   settings["default_audio_quality"], group_hex(group_id))
                except ValueError as exc:
                    raise MediaError(str(exc), 409) from None
            except OSError as exc:
                if exc.errno == 28 or getattr(exc, "winerror", None) == 112:
                    raise MediaError("磁盘剩余空间不足以处理这个视频。", 507) from None
                raise MediaError("无法读取视频或写入保存目录。", 500) from None

    @app.post("/api/downloads", status_code=201)
    def create_download(payload: DownloadRequest, request: Request):
        video = inspections.get(payload.inspection_id)
        settings = db.settings()
        options = {"media_type": payload.media_type}
        if payload.media_type == "audio":
            track = video.get("audio")
            if not track:
                raise MediaError("该来源没有可提取的音轨，请重新解析。")
            output = payload.output_format or settings["default_audio_format"]
            if output not in {"mp3", "flac"} or payload.quality:
                raise MediaError("音乐提取支持 MP3 或 FLAC，请选择音频格式。")
            if not ffmpeg_dir():
                raise MediaError("音乐提取需要 FFmpeg 和 ffprobe。", 503)
            options.update(output_format=output, source_codec=track["codec"], source_bitrate=track["bitrate"],
                           audio_quality=(payload.audio_quality or settings["default_audio_quality"]) if output == "mp3" else None)
            quality = "best"
        else:
            options["output_format"] = payload.output_format or settings["default_video_format"]
            if options["output_format"] not in {"mp4", "auto"} or payload.audio_quality:
                raise MediaError("视频提取支持 MP4 优先或自动格式。")
            available = {choice["value"] for choice in video["qualities"]}
            default = settings["default_quality"]
            fallback = "1080" if default.startswith("1080") and "1080" in available else "best"
            quality = payload.quality or (default if default in available else fallback)
            if quality not in available:
                raise MediaError("该视频未提供所选清晰度，请从解析结果中选择。")
        if payload.playlist and not video["playlist_url"]:
            raise MediaError("这条链接的解析结果没有可下载的合集。")
        try:
            return request.app.state.downloads.create(
                video["url"], {**video, **options}, quality, payload.playlist, group_hex(payload.group_id))
        except ValueError as exc:
            raise MediaError(str(exc), 409) from None

    @app.get("/api/downloads")
    def list_downloads(scope: Literal["all", "active", "history"] = "all", platform: Platform | None = None,
                       status: str | None = None, limit: Annotated[int, Query(ge=1, le=100)] = 30,
                       offset: Annotated[int, Query(ge=0, le=10_000_000)] = 0, media_type: MediaType | None = None,
                       group_id: UUID | None = None, ungrouped: bool = False):
        if status is not None and status not in (*ACTIVE, *TERMINAL, "waiting"):
            raise MediaError("任务状态筛选值无效。")
        result = db.list(scope, platform, status, limit, offset, media_type,
                         group_id.hex if group_id else None, ungrouped)
        result["counts"] = {"active": db.list("active", None, None, 1, 0)["total"],
                            "completed": db.list("history", None, "completed", 1, 0)["total"]}
        return result

    @app.get("/api/downloads/{task_id}")
    def get_download(task_id: UUID, request: Request):
        return request.app.state.downloads.require(task_id.hex, files=True)

    @app.post("/api/downloads/{task_id}/cancel", status_code=202)
    def cancel_download(task_id: UUID, request: Request):
        return request.app.state.downloads.cancel(task_id.hex)

    @app.post("/api/downloads/{task_id}/retry", status_code=201)
    def retry_download(task_id: UUID, request: Request):
        return request.app.state.downloads.retry(task_id.hex)

    @app.post("/api/downloads/batch-delete")
    def delete_downloads(payload: BulkDeleteRequest, request: Request):
        deleted, failed = [], []
        for item_id in dict.fromkeys(payload.ids):
            try:
                request.app.state.downloads.delete(item_id.hex)
                deleted.append(item_id.hex)
            except MediaError as exc:
                failed.append({"id": item_id.hex, "detail": str(exc)})
        return {"deleted": len(deleted), "deleted_ids": deleted, "failed": failed}

    @app.post("/api/downloads/move-group")
    def move_downloads(payload: TasksMoveRequest):
        group_id = group_hex(payload.group_id)
        changed = []
        for item_id in dict.fromkeys(payload.ids):
            if db.set_task_group(item_id.hex, group_id) is None:
                continue
            changed.append(item_id.hex)
        return {"updated": len(changed), "updated_ids": changed}

    @app.patch("/api/downloads/{task_id}/group")
    def update_download_group(task_id: UUID, payload: AssignGroupRequest):
        task = db.set_task_group(task_id.hex, group_hex(payload.group_id))
        if task is None:
            raise MediaError("找不到这条下载任务。", 404)
        return task

    @app.delete("/api/downloads/{task_id}")
    def delete_download(task_id: UUID, request: Request):
        request.app.state.downloads.delete(task_id.hex)
        return {"deleted": True}

    @app.post("/api/downloads/{task_id}/open-folder")
    def open_download_folder(task_id: UUID, request: Request):
        return open_folder(request.app.state.downloads.require(task_id.hex)["file_path"])

    @app.post("/api/library/sync")
    def sync_library(request: Request):
        # Do not scan between the final rename and registration of a download.
        with request.app.state.downloads.lock:
            return {"added": db.sync_library()}

    @app.get("/api/library")
    def library(media_type: MediaType | None = None, platform: Platform | None = None,
                file_format: Annotated[str | None, Query(pattern=r"^[a-z0-9]{1,12}$")] = None,
                q: Annotated[str, Query(max_length=150)] = "", sort: Literal["newest", "oldest"] = "newest",
                limit: Annotated[int, Query(ge=1, le=100)] = 20,
                offset: Annotated[int, Query(ge=0, le=10_000_000)] = 0,
                group_id: UUID | None = None, ungrouped: bool = False):
        return db.library({"media_type": media_type, "platform": platform, "file_format": file_format,
                           "group_id": group_id.hex if group_id else None, "ungrouped": ungrouped},
                          q.strip(), sort == "oldest", limit, offset)

    def require_media(item_id: UUID) -> dict:
        media = db.media_item(item_id.hex)
        if not media:
            raise MediaError("找不到这条媒体记录。", 404)
        return media

    def delete_media_record(item_id: str) -> bool:
        """删除资料库记录及其本地文件；文件无法删除时保留记录。"""
        media = db.media_item(item_id)
        if not media:
            return False
        original = Path(media["file_path"])
        cover = None
        if media["thumbnail_path"]:
            candidate = Path(media["thumbnail_path"])
            sidecars = {name + ".cover" + candidate.suffix
                        for name in (original.name, original.stem)}
            if (candidate.name in sidecars
                    and candidate.resolve().parent == original.resolve().parent):
                cover = candidate
        if original.exists():
            if not original.is_file():
                raise MediaError("本地文件路径不是普通文件，媒体记录已保留。", 409)
            try:
                original.unlink()
            except OSError:
                raise MediaError(
                    "无法删除本地文件，媒体记录已保留。请检查文件是否被占用或程序是否有权限。",
                    409,
                ) from None
        if not db.delete_media(item_id):
            return False
        if cover is not None:
            try:
                if cover.is_file():
                    cover.unlink()
            except OSError:
                pass
        return True

    @app.patch("/api/library/{item_id}")
    def update_media(item_id: UUID, payload: MediaUpdateRequest):
        fields = payload.model_dump(exclude_unset=True)
        if "title" in fields:
            fields["title"] = str(fields["title"] or "").strip()
            if not fields["title"]:
                raise MediaError("标题不能为空。", 422)
        if "creator" in fields:
            fields["creator"] = str(fields["creator"] or "").strip()
        if "group_id" in fields:
            fields["group_id"] = group_hex(fields["group_id"])
        try:
            media = db.update_media(item_id.hex, fields)
        except ValueError as exc:
            raise MediaError(str(exc), 409) from None
        if media is None:
            raise MediaError("找不到这条媒体记录。", 404)
        return media

    @app.post("/api/library/move-group")
    def move_media_group(payload: MediaMoveRequest):
        target = group_hex(payload.group_id)
        updated = []
        for item_id in dict.fromkeys(payload.ids):
            if db.update_media(item_id.hex, {"group_id": target}) is not None:
                updated.append(item_id.hex)
        return {"updated": len(updated), "updated_ids": updated}

    @app.get("/api/library/{item_id}")
    def get_media(item_id: UUID):
        return require_media(item_id)

    @app.get("/api/library/{item_id}/cover")
    def get_cover(item_id: UUID):
        media = require_media(item_id)
        if media["thumbnail_path"]:
            path = Path(media["thumbnail_path"])
            original = Path(media["file_path"])
            mime = COVERS.get(path.suffix.lower())
            sidecars = {name + ".cover" + path.suffix for name in (original.name, original.stem)}
            if mime and path.name in sidecars and path.resolve().parent == original.resolve().parent and path.is_file():
                return FileResponse(path, media_type=mime)
        raise MediaError("找不到封面文件。", 404)

    @app.post("/api/library/{item_id}/open-folder")
    def open_media_folder(item_id: UUID):
        return open_folder(require_media(item_id)["file_path"])

    @app.post("/api/library/{item_id}/redownload", status_code=201)
    def redownload_media(item_id: UUID, request: Request):
        media = require_media(item_id)
        manager = request.app.state.downloads
        task = db.get(media["task_id"]) if media["task_id"] else None
        url = media["source_url"] or (task["url"] if task else "")
        if url.startswith("local:"):
            raise MediaError("请重新选择本地源视频。")
        if not url:
            raise MediaError("这条媒体记录缺少来源链接。", 422)
        if task:
            quality = task["quality"]
            options = {key: task.get(key) for key in ("media_type", "output_format", "audio_quality",
                                                       "source_codec", "source_bitrate")}
        else:
            quality = "best"
            media_type = media["media_type"]
            output_format = media["file_format"] or ("mp3" if media_type == "audio" else "mp4")
            if media_type == "audio":
                output_format = output_format if output_format in {"mp3", "flac"} else "mp3"
            else:
                output_format = "mp4" if output_format == "mp4" else "auto"
            options = {"media_type": media_type, "output_format": output_format, "audio_quality": None,
                       "source_codec": media["source_codec"], "source_bitrate": media["source_bitrate"]}
        video = {**(task or {}), "canonical_url": url, "video_id": media["source_id"],
                 "video_title": media["title"], "uploader": media["creator"], "thumbnail": media["thumbnail"],
                 "duration": media["duration"], **options}
        try:
            return manager.create(url, video, quality, False, group_hex(UUID(media["group_id"])) if media["group_id"] else None)
        except ValueError as exc:
            raise MediaError(str(exc), 409) from None

    @app.post("/api/library/batch-delete")
    def delete_library(payload: BulkDeleteRequest):
        deleted, failed = [], []
        for item_id in dict.fromkeys(payload.ids):
            try:
                if not delete_media_record(item_id.hex):
                    raise MediaError("找不到这条媒体记录。", 404)
                deleted.append(item_id.hex)
            except MediaError as exc:
                failed.append({"id": item_id.hex, "detail": str(exc)})
        return {"deleted": len(deleted), "deleted_ids": deleted, "failed": failed}

    @app.delete("/api/library/{item_id}")
    def delete_media(item_id: UUID):
        if not delete_media_record(item_id.hex):
            raise MediaError("找不到这条媒体记录。", 404)
        return {"deleted": True}

    @app.get("/api/settings")
    def get_settings():
        return db.settings()

    @app.put("/api/settings")
    def update_settings(payload: SettingsRequest, request: Request):
        values = payload.model_dump(exclude_none=True)
        values["download_dir"] = str(save_directory(payload.download_dir))
        if payload.audio_dir is not None:
            values["audio_dir"] = str(save_directory(payload.audio_dir))
        db.save_settings(values)
        request.app.state.downloads.dispatch()
        return db.settings()

    @app.get("/api/system/status")
    def status():
        return system_status(database)

    @app.get("/api/system/health")
    def health():
        return {"app": "media-collector", "version": __version__}

    return app


app = create_app()
