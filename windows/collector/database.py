from __future__ import annotations

import json
import re
import sqlite3
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path
from uuid import uuid4

from .config import ACTIVE, DEFAULTS, PLATFORMS, ROOT


def now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


VIDEO_FIELDS = ("canonical_url", "platform", "video_id", "video_title", "uploader", "thumbnail", "duration")
TASK_FIELDS = (*VIDEO_FIELDS, "status", "progress", "downloaded_bytes", "total_bytes", "speed", "eta",
               "file_path", "error_message", "started_at", "completed_at", "finished_files", "phase",
               "conversion_progress", "source_codec", "source_bitrate", "group_id")
MEDIA_OPTIONS = ("media_type", "output_format", "audio_quality", "source_codec", "source_bitrate")
TASK_COLUMNS = {"media_type": "TEXT NOT NULL DEFAULT 'video'", "output_format": "TEXT NOT NULL DEFAULT 'mp4'",
                "audio_quality": "TEXT", "source_codec": "TEXT", "source_bitrate": "REAL", "phase": "TEXT",
                "conversion_progress": "REAL"}
MAX_GROUP_NAME = 40


def file_size(path: str) -> int | None:
    try:
        return Path(path).stat().st_size
    except OSError:
        return None


class Database:
    def __init__(self, path: Path):
        self.path = path

    @contextmanager
    def connect(self):
        connection = sqlite3.connect(self.path, timeout=10)
        connection.row_factory = sqlite3.Row
        connection.execute("PRAGMA foreign_keys = ON")
        try:
            with connection:
                yield connection
        finally:
            connection.close()

    def initialize(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with self.connect() as db:
            db.execute("PRAGMA journal_mode = WAL")
            db.executescript('''
                CREATE TABLE IF NOT EXISTS media_groups (
                    id TEXT PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE,
                    created_at TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS download_tasks (
                    id TEXT PRIMARY KEY, url TEXT NOT NULL, canonical_url TEXT NOT NULL,
                    platform TEXT NOT NULL, video_id TEXT, video_title TEXT, uploader TEXT,
                    thumbnail TEXT, duration REAL, quality TEXT NOT NULL, status TEXT NOT NULL,
                    progress REAL NOT NULL DEFAULT 0, downloaded_bytes INTEGER, total_bytes INTEGER,
                    speed REAL, eta REAL, file_path TEXT, error_message TEXT,
                    created_at TEXT NOT NULL, started_at TEXT, completed_at TEXT,
                    playlist_url TEXT, playlist_title TEXT, playlist_count INTEGER,
                    finished_files INTEGER NOT NULL DEFAULT 0, media_type TEXT NOT NULL DEFAULT 'video',
                    output_format TEXT NOT NULL DEFAULT 'mp4', audio_quality TEXT, source_codec TEXT,
                    source_bitrate REAL, phase TEXT, conversion_progress REAL,
                    group_id TEXT REFERENCES media_groups(id) ON DELETE SET NULL
                );
                CREATE INDEX IF NOT EXISTS task_status_created ON download_tasks(status, created_at DESC);
                CREATE TABLE IF NOT EXISTS app_settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS download_files (
                    task_id TEXT NOT NULL REFERENCES download_tasks(id) ON DELETE CASCADE,
                    file_path TEXT NOT NULL, canonical_url TEXT, platform TEXT, video_id TEXT,
                    video_title TEXT, uploader TEXT, thumbnail TEXT, duration REAL, height INTEGER,
                    created_at TEXT NOT NULL, PRIMARY KEY (task_id, file_path)
                );
                CREATE TABLE IF NOT EXISTS media_items (
                    id TEXT PRIMARY KEY, task_id TEXT REFERENCES download_tasks(id) ON DELETE SET NULL,
                    media_type TEXT NOT NULL, platform TEXT, source_url TEXT NOT NULL, source_id TEXT,
                    title TEXT, creator TEXT, album TEXT, duration REAL, thumbnail TEXT, thumbnail_path TEXT,
                    file_path TEXT NOT NULL, file_format TEXT NOT NULL, file_size INTEGER, source_codec TEXT,
                    source_bitrate REAL, created_at TEXT NOT NULL,
                    group_id TEXT REFERENCES media_groups(id) ON DELETE SET NULL,
                    UNIQUE(task_id, file_path)
                );
                CREATE INDEX IF NOT EXISTS media_created ON media_items(created_at);
            ''')
            db.execute("BEGIN IMMEDIATE")
            self.migrate(db)
            db.executemany("INSERT OR IGNORE INTO app_settings VALUES (?, ?)",
                           [(key, json.dumps(value)) for key, value in DEFAULTS.items()])
            placeholders = ",".join("?" for _ in ACTIVE)
            db.execute(f"""UPDATE download_tasks SET status='interrupted', speed=NULL, eta=NULL,
                        error_message=?, completed_at=? WHERE status IN ({placeholders})""",
                       ("程序退出时任务尚未完成，可以重新下载。", now(), *ACTIVE))

    def migrate(self, db: sqlite3.Connection) -> None:
        version = db.execute("PRAGMA user_version").fetchone()[0]
        if version < 2:
            columns = {row["name"] for row in db.execute("PRAGMA table_info(download_tasks)")}
            for field, definition in TASK_COLUMNS.items():
                if field not in columns:
                    db.execute(f"ALTER TABLE download_tasks ADD COLUMN {field} {definition}")
            previous = db.execute("SELECT value FROM app_settings WHERE key='download_dir'").fetchone()
            if previous and json.loads(previous["value"]) == str(ROOT / "downloads"):
                db.execute("UPDATE app_settings SET value=? WHERE key='download_dir'", (json.dumps(DEFAULTS["download_dir"]),))
            for row in db.execute('''SELECT d.*, COALESCE(d.canonical_url, t.url) AS source_url
                                     FROM download_files d JOIN download_tasks t ON t.id=d.task_id
                                     UNION ALL
                                     SELECT t.id, t.file_path, t.canonical_url, t.platform, t.video_id, t.video_title,
                                            t.uploader, t.thumbnail, t.duration, NULL, COALESCE(t.completed_at,t.created_at), t.url
                                     FROM download_tasks t WHERE t.status='completed' AND t.file_path IS NOT NULL
                                     AND NOT EXISTS (SELECT 1 FROM download_files d WHERE d.task_id=t.id)'''):
                self.insert_media(db, row["task_id"], dict(row), row["file_path"], "video", row["created_at"])
            version = 2
        if version < 3:
            db.execute('''CREATE TABLE IF NOT EXISTS media_groups (
                id TEXT PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE,
                created_at TEXT NOT NULL)''')
            columns = {row["name"] for row in db.execute("PRAGMA table_info(download_tasks)")}
            if "group_id" not in columns:
                db.execute("ALTER TABLE download_tasks ADD COLUMN group_id TEXT REFERENCES media_groups(id) ON DELETE SET NULL")
            media_columns = {row["name"] for row in db.execute("PRAGMA table_info(media_items)")}
            foreign_keys = {row["from"]: (row["on_delete"] or "").upper()
                            for row in db.execute("PRAGMA foreign_key_list(media_items)")}
            if foreign_keys.get("task_id") != "SET NULL" or "group_id" not in media_columns:
                # SQLite cannot alter a foreign key in place. Rebuild the table so
                # removing a task preserves its library entries and only clears task_id.
                db.execute('''CREATE TABLE media_items_v3 (
                    id TEXT PRIMARY KEY, task_id TEXT REFERENCES download_tasks(id) ON DELETE SET NULL,
                    media_type TEXT NOT NULL, platform TEXT, source_url TEXT NOT NULL, source_id TEXT,
                    title TEXT, creator TEXT, album TEXT, duration REAL, thumbnail TEXT, thumbnail_path TEXT,
                    file_path TEXT NOT NULL, file_format TEXT NOT NULL, file_size INTEGER, source_codec TEXT,
                    source_bitrate REAL, created_at TEXT NOT NULL,
                    group_id TEXT REFERENCES media_groups(id) ON DELETE SET NULL,
                    UNIQUE(task_id, file_path))''')
                base = ("id", "task_id", "media_type", "platform", "source_url", "source_id", "title", "creator",
                        "album", "duration", "thumbnail", "thumbnail_path", "file_path", "file_format", "file_size",
                        "source_codec", "source_bitrate", "created_at")
                group_column = "group_id" if "group_id" in media_columns else "NULL"
                db.execute(f'''INSERT INTO media_items_v3 ({",".join(base)}, group_id)
                               SELECT {",".join(base)}, {group_column} FROM media_items''')
                db.execute("DROP TABLE media_items")
                db.execute("ALTER TABLE media_items_v3 RENAME TO media_items")
                db.execute("CREATE INDEX IF NOT EXISTS media_created ON media_items(created_at)")
            db.execute("CREATE INDEX IF NOT EXISTS task_group ON download_tasks(group_id)")
            db.execute("CREATE INDEX IF NOT EXISTS media_group ON media_items(group_id)")
            version = 3
        db.execute(f"PRAGMA user_version = {version}")

    def settings(self) -> dict:
        with self.connect() as db:
            return {row["key"]: json.loads(row["value"]) for row in db.execute("SELECT * FROM app_settings")}

    def save_settings(self, values: dict) -> None:
        with self.connect() as db:
            db.executemany("UPDATE app_settings SET value=? WHERE key=?",
                           [(json.dumps(value), key) for key, value in values.items()])

    def create(self, url: str, video: dict, quality: str, playlist: bool, group_id: str | None = None) -> dict:
        fields = ("id", "url", *VIDEO_FIELDS, "quality", "status", "created_at",
                  "playlist_url", "playlist_title", "playlist_count", *MEDIA_OPTIONS, "group_id")
        task = dict(zip(fields, (uuid4().hex, url, *(video.get(key) for key in VIDEO_FIELDS),
                                 quality, "queued", now(), video.get("playlist_url") if playlist else None,
                                 video.get("playlist_title") if playlist else None,
                                 video.get("playlist_count") if playlist else None,
                                 video.get("media_type", "video"), video.get("output_format", "mp4"),
                                 *(video.get(key) for key in MEDIA_OPTIONS[2:]), group_id)))
        with self.connect() as db:
            self.require_group_id(db, group_id)
            db.execute(f"INSERT INTO download_tasks ({','.join(fields)}) VALUES ({','.join('?' for _ in fields)})",
                       tuple(task.values()))
        return self.get(task["id"])

    def get(self, task_id: str, files: bool = False) -> dict | None:
        with self.connect() as db:
            row = db.execute("SELECT * FROM download_tasks WHERE id=?", (task_id,)).fetchone()
            if row is None:
                return None
            task = dict(row)
            if files:
                task["files"] = [dict(item) for item in db.execute(
                    "SELECT * FROM download_files WHERE task_id=? ORDER BY rowid", (task_id,))]
            return task

    def list(self, scope: str, platform: str | None, status: str | None, limit: int, offset: int,
             media_type: str | None = None, group_id: str | None = None, ungrouped: bool = False) -> dict:
        conditions, args = [], []
        if scope != "all":
            operator = "IN" if scope == "active" else "NOT IN"
            conditions.append(f"status {operator} ({','.join('?' for _ in ACTIVE)})")
            args.extend(ACTIVE)
        if status == "waiting":
            conditions.append("status IN ('pending','inspecting','queued')")
            status = None
        for key, value in (("platform", platform), ("status", status), ("media_type", media_type)):
            if value is not None:
                conditions.append(f"{key}=?")
                args.append(value)
        if ungrouped:
            conditions.append("group_id IS NULL")
        elif group_id is not None:
            conditions.append("group_id=?")
            args.append(group_id)
        where = "WHERE " + " AND ".join(conditions) if conditions else ""
        with self.connect() as db:
            db.execute("BEGIN")
            total = db.execute(f"SELECT COUNT(*) FROM download_tasks {where}", args).fetchone()[0]
            rows = db.execute(f"SELECT * FROM download_tasks {where} ORDER BY rowid DESC LIMIT ? OFFSET ?",
                              (*args, limit, offset))
            return {"items": [dict(row) for row in rows], "total": total}

    def update(self, task_id: str, **fields) -> None:
        if set(fields).difference(TASK_FIELDS):
            raise ValueError("Unknown download task fields")
        assignments = ",".join(f"{key}=?" for key in fields)
        with self.connect() as db:
            db.execute(f"UPDATE download_tasks SET {assignments} WHERE id=?", (*fields.values(), task_id))

    def add_file(self, task_id: str, path: str, video: dict, height: int | None, media_type: str = "video") -> None:
        with self.connect() as db:
            db.execute('''INSERT INTO download_files
                       (task_id,file_path,canonical_url,platform,video_id,video_title,uploader,thumbnail,
                        duration,height,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)''',
                       (task_id, path, *(video.get(key) for key in VIDEO_FIELDS), height, now()))
            db.execute("""UPDATE download_tasks SET file_path=COALESCE(file_path, ?),
                        finished_files=finished_files+1 WHERE id=?""", (path, task_id))
            row = db.execute("SELECT group_id FROM download_tasks WHERE id=?", (task_id,)).fetchone()
            self.insert_media(db, task_id, video, path, media_type, now(), row["group_id"] if row else None)

    def record_local(self, video: dict, path: Path, media_type: str, group_id: str | None = None) -> str:
        task_id, timestamp = uuid4().hex, now()
        reference = f"local:{task_id}"
        video = {**video, "canonical_url": reference}
        with self.connect() as db:
            self.require_group_id(db, group_id)
            db.execute('''INSERT INTO download_tasks
                (id,url,canonical_url,platform,video_title,duration,quality,status,progress,created_at,started_at,
                completed_at,file_path,finished_files,media_type,output_format,source_codec,source_bitrate,group_id)
                VALUES (?,?,?,?,?,?,'best','completed',100,?,?,?,?,1,?,?,?,?)''',
                (task_id, reference, reference, video["platform"], video["video_title"], video.get("duration"),
                 timestamp, timestamp, timestamp, str(path), media_type, path.suffix[1:],
                 video.get("source_codec"), video.get("source_bitrate"), group_id))
            db.execute('''INSERT INTO download_files
                (task_id,file_path,canonical_url,platform,video_title,duration,created_at) VALUES (?,?,?,?,?,?,?)''',
                (task_id, str(path), reference, video["platform"], video["video_title"], video.get("duration"), timestamp))
            self.insert_media(db, task_id, video, str(path), media_type, timestamp, group_id)
        return task_id

    def insert_media(self, db: sqlite3.Connection, task_id: str | None, video: dict, path: str,
                     media_type: str, created: str, group_id: str | None = None) -> None:
        db.execute('''INSERT OR IGNORE INTO media_items
            (id,task_id,media_type,platform,source_url,source_id,title,creator,album,duration,thumbnail,
             thumbnail_path,file_path,file_format,file_size,source_codec,source_bitrate,created_at,group_id)
             VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)''',
                   (uuid4().hex, task_id, media_type, video.get("platform"),
                    video.get("canonical_url") or video.get("source_url") or "", video.get("video_id"),
                    video.get("video_title"), video.get("uploader"), video.get("album"), video.get("duration"),
                    video.get("thumbnail"), video.get("thumbnail_path"), path, Path(path).suffix[1:].lower(),
                    file_size(path), video.get("source_codec"), video.get("source_bitrate"), created, group_id))

    def sync_library(self) -> int:
        """Restore missing entries from managed output folders. Never remove or overwrite records."""
        settings = self.settings()
        candidates = {}
        for kind, key, extensions in (("video", "download_dir", {".mp4", ".mkv", ".webm", ".flv", ".mov"}),
                                      ("audio", "audio_dir", {".flac", ".mp3"})):
            root = Path(settings[key])
            for platform in (*PLATFORMS, "本地视频"):
                folder = root / platform
                try:
                    if not folder.is_dir() or folder.resolve().parent != root.resolve():
                        continue
                    for path in folder.iterdir():
                        if path.suffix.lower() not in extensions or path.is_symlink() or not path.is_file():
                            continue
                        stat = path.stat()
                        if stat.st_size:
                            candidates[path.resolve()] = (kind, platform, stat.st_mtime)
                except (OSError, RuntimeError):
                    continue
        if not candidates:
            return 0
        added = 0
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            indexed = {Path(r[0]) for r in db.execute("SELECT file_path FROM media_items")}
            history = {Path(r["file_path"]): dict(r) for r in db.execute("""
                SELECT d.*, t.group_id, t.source_codec, t.source_bitrate FROM download_files d
                JOIN download_tasks t ON d.task_id=t.id ORDER BY d.created_at""")}
            for path, (kind, platform, modified) in candidates.items():
                if path in indexed or not path.is_file():
                    continue
                record = history.get(path)
                if record is None:
                    # Only adopt app-style names. A leftover file is not evidence that
                    # it belongs to any particular task, group or account.
                    pattern = (r"(.+) \[([\w.-]+)\](?: \(\d+\))?" if kind == "video"
                               else r"(.+) - ([\w.-]+)(?: \(\d+\))?")
                    match = re.fullmatch(pattern, path.stem)
                    if not match or platform == "本地视频":
                        continue
                    title, source_id = match.groups()
                    source = "local:" + uuid4().hex
                    bv = re.fullmatch(r"(BV[0-9a-zA-Z]{10})(?:_p([1-9]\d*))?", source_id)
                    if platform == "Bilibili" and bv:
                        source = "https://www.bilibili.com/video/" + bv[1] + ("?p=" + bv[2] if bv[2] else "")
                    record = {"video_title": title, "video_id": source_id, "platform": platform,
                              "canonical_url": source, "created_at": datetime.fromtimestamp(
                                  modified, timezone.utc).isoformat(timespec="seconds")}
                self.insert_media(db, record.get("task_id"), record, str(path), kind,
                                  record["created_at"], record.get("group_id"))
                added += 1
        return added

    def library(self, filters: dict, query: str, ascending: bool, limit: int, offset: int) -> dict:
        terms, args = [], []
        for key in ("media_type", "platform", "file_format"):
            if filters.get(key):
                terms.append(f"{key}=?")
                args.append(filters[key])
        if filters.get("ungrouped"):
            terms.append("group_id IS NULL")
        elif filters.get("group_id"):
            terms.append("group_id=?")
            args.append(filters["group_id"])
        if query:
            terms.append("instr(lower(title), lower(?)) > 0")
            args.append(query)
        where = "WHERE " + " AND ".join(terms) if terms else ""
        order = "ASC" if ascending else "DESC"
        with self.connect() as db:
            db.execute("BEGIN")
            total = db.execute(f"SELECT COUNT(*) FROM media_items {where}", args).fetchone()[0]
            rows = db.execute(f"SELECT * FROM media_items {where} ORDER BY created_at {order}, rowid {order} LIMIT ? OFFSET ?",
                              (*args, limit, offset))
            formats = [row[0] for row in db.execute("SELECT DISTINCT file_format FROM media_items WHERE file_format != '' ORDER BY 1")]
            return {"items": [dict(row) for row in rows], "total": total, "formats": formats}

    def media_item(self, item_id: str) -> dict | None:
        with self.connect() as db:
            row = db.execute("SELECT * FROM media_items WHERE id=?", (item_id,)).fetchone()
            return dict(row) if row else None

    def delete_media(self, item_id: str) -> bool:
        with self.connect() as db:
            return db.execute("DELETE FROM media_items WHERE id=?", (item_id,)).rowcount > 0

    def delete(self, task_id: str) -> None:
        with self.connect() as db:
            db.execute("DELETE FROM download_tasks WHERE id=?", (task_id,))

    @staticmethod
    def clean_group_name(name: str) -> str:
        name = " ".join(str(name).split())
        if not name:
            raise ValueError("分组名称不能为空。")
        if len(name) > MAX_GROUP_NAME:
            raise ValueError(f"分组名称不能超过 {MAX_GROUP_NAME} 个字符。")
        if any(ord(char) < 32 for char in name):
            raise ValueError("分组名称包含无效字符。")
        return name

    @staticmethod
    def require_group_id(db: sqlite3.Connection, group_id: str | None) -> None:
        if group_id is not None and db.execute("SELECT 1 FROM media_groups WHERE id=?", (group_id,)).fetchone() is None:
            raise ValueError("所选分组不存在。")

    def groups(self) -> list[dict]:
        with self.connect() as db:
            rows = db.execute('''SELECT g.*,
                (SELECT COUNT(*) FROM download_tasks t WHERE t.group_id=g.id) AS task_count,
                (SELECT COUNT(*) FROM media_items m WHERE m.group_id=g.id) AS media_count
                FROM media_groups g ORDER BY g.name COLLATE NOCASE, g.rowid''').fetchall()
            return [dict(row) for row in rows]

    def group(self, group_id: str) -> dict | None:
        with self.connect() as db:
            row = db.execute("SELECT * FROM media_groups WHERE id=?", (group_id,)).fetchone()
            return dict(row) if row else None

    def create_group(self, name: str) -> dict:
        name = self.clean_group_name(name)
        group_id, timestamp = uuid4().hex, now()
        with self.connect() as db:
            if db.execute("SELECT 1 FROM media_groups WHERE name=? COLLATE NOCASE", (name,)).fetchone():
                raise ValueError("已存在同名分组。")
            db.execute("INSERT INTO media_groups (id,name,created_at) VALUES (?,?,?)", (group_id, name, timestamp))
        return {"id": group_id, "name": name, "created_at": timestamp}

    def rename_group(self, group_id: str, name: str) -> dict | None:
        name = self.clean_group_name(name)
        with self.connect() as db:
            if db.execute("SELECT 1 FROM media_groups WHERE id=?", (group_id,)).fetchone() is None:
                return None
            if db.execute("SELECT 1 FROM media_groups WHERE name=? COLLATE NOCASE AND id<>?", (name, group_id)).fetchone():
                raise ValueError("已存在同名分组。")
            db.execute("UPDATE media_groups SET name=? WHERE id=?", (name, group_id))
        return self.group(group_id)

    def delete_group(self, group_id: str) -> bool:
        with self.connect() as db:
            if db.execute("SELECT 1 FROM media_groups WHERE id=?", (group_id,)).fetchone() is None:
                return False
            db.execute("UPDATE download_tasks SET group_id=NULL WHERE group_id=?", (group_id,))
            db.execute("UPDATE media_items SET group_id=NULL WHERE group_id=?", (group_id,))
            db.execute("DELETE FROM media_groups WHERE id=?", (group_id,))
            return True

    def set_task_group(self, task_id: str, group_id: str | None) -> dict | None:
        with self.connect() as db:
            if db.execute("SELECT 1 FROM download_tasks WHERE id=?", (task_id,)).fetchone() is None:
                return None
            self.require_group_id(db, group_id)
            db.execute("UPDATE download_tasks SET group_id=? WHERE id=?", (group_id, task_id))
        return self.get(task_id)

    def update_media(self, item_id: str, fields: dict) -> dict | None:
        allowed = {"title", "creator", "group_id"}
        if set(fields).difference(allowed):
            raise ValueError("Unknown media fields")
        if not fields:
            return self.media_item(item_id)
        assignments = ",".join(f"{key}=?" for key in fields)
        with self.connect() as db:
            if db.execute("SELECT 1 FROM media_items WHERE id=?", (item_id,)).fetchone() is None:
                return None
            self.require_group_id(db, fields.get("group_id"))
            db.execute(f"UPDATE media_items SET {assignments} WHERE id=?", (*fields.values(), item_id))
        return self.media_item(item_id)
