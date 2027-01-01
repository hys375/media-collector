import json
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

from collector.app import create_app
from collector.database import Database
from collector.media import (EVENT_FIELDS, MediaError, format_selector, inspect_document, inspect_video, media_error,
                             normalize_inspection, parse_event, validate_url, video_input_url)

URL = "https://example.com/watch/123"
VIDEO = {"id": "123", "title": "示例视频", "uploader": "作者", "thumbnail": "https://example.com/cover.jpg",
         "duration": 90, "extractor_key": "BiliBili", "webpage_url": URL,
         "formats": [{"url": URL, "height": 720, "vcodec": "h264", "acodec": "aac"},
                     {"url": URL, "height": 1080, "vcodec": "h264", "acodec": "none", "has_drm": True}]}


def line(kind, *values):
    if kind == "VC_FILE":
        values = (*values, *(None for _ in range(len(EVENT_FIELDS[kind]) - len(values))))
    return kind + "\t" + "\t".join(json.dumps(value) if value is not None else "NA" for value in values)


def mock_command(task, stage):
    path = stage / "Video [123].mp4"
    event = line("VC_FILE", str(path), 720, "123", "示例视频", "作者", None, None, 90, URL, "BiliBili")
    progress = line("VC_PROGRESS", "downloading", 25, 100, None, 80, 2, None, "video")
    steps = [f"print({progress!r}, flush=True)", "time.sleep(0.6)",
             "sys.exit(1)" if task["video_title"] == "Fail" else f"Path({str(path)!r}).write_bytes(b'media')",
             f"print({event!r}, flush=True)"]
    if task["video_title"] == "Split":
        plan = line("VC_PLAN", ["video", "audio"], "video+audio")
        steps.insert(0, f"print({plan!r}, flush=True)")
    if task["playlist_url"]:
        extra = stage / "Second [456].mp4"
        extra_event = line("VC_FILE", str(extra), 720, "456", "第二个视频", "作者", None, None, 60, URL, "BiliBili")
        steps.extend([f"Path({str(extra)!r}).write_bytes(b'second')", f"print({extra_event!r}, flush=True)"])
    if task["video_title"] == "Slow":
        steps.insert(1, "time.sleep(30)")
    code = "import time,sys;from pathlib import Path;" + ";".join(steps)
    return [sys.executable, "-X", "utf8", "-u", "-c", code], False


class MediaTests(unittest.TestCase):
    def test_youtube_verification_and_private_video_are_distinct(self):
        verification = media_error("ERROR: [youtube] sample: Sign in to confirm you’re not a bot.")
        private = media_error("ERROR: [youtube] sample: Private video. Sign in if granted access.")
        self.assertEqual(verification.status_code, 403)
        self.assertIn("真人验证", str(verification))
        self.assertEqual(private.status_code, 403)
        self.assertIn("会员权限", str(private))

    def test_nonfatal_cookie_warning_does_not_mask_connection_error(self):
        error = media_error("WARNING: [youtube] Cookies were not supplied\nERROR: Connection timed out")
        self.assertEqual(error.status_code, 504)

    def test_url_validation(self):
        for bad in ("file:///C:/video.mp4", "http://localhost./", "http://127.0.0.2/", "http://[::1]/",
                    "http://[::ffff:192.168.0.1]/", "http://172.31.0.2/", "http://100.64.0.3/",
                    "http://10.0.0.5/", "https://user:pw@example.com/", "https://example.com/a\tb"):
            with self.subTest(bad=bad), self.assertRaises(MediaError):
                validate_url(bad)
        with patch("collector.media.socket.getaddrinfo", return_value=[(2, 1, 0, "", ("192.168.0.1", 443))]):
            with self.assertRaises(MediaError):
                validate_url(URL)
        with patch("collector.media.socket.getaddrinfo", side_effect=socket.gaierror):
            with self.assertRaisesRegex(MediaError, "域名"):
                validate_url(URL)
        self.assertEqual(validate_url("https://8.8.8.8/file"), "https://8.8.8.8/file")

    def test_share_text_and_bare_bilibili_ids_are_resolved(self):
        share = "【示例视频-哔哩哔哩】 https://b23.tv/qXuE5y2"
        self.assertEqual(video_input_url(share), "https://b23.tv/qXuE5y2")
        self.assertEqual(video_input_url("分享 https://b23.tv/qXuE5y2。"), "https://b23.tv/qXuE5y2")
        self.assertEqual(video_input_url("BV1GJ411x7h7"), "https://www.bilibili.com/video/BV1GJ411x7h7")
        self.assertEqual(video_input_url("看看这个 BV1GJ411x7h7 有趣"),
                         "https://www.bilibili.com/video/BV1GJ411x7h7")
        self.assertEqual(video_input_url("【分享】av170001"), "https://www.bilibili.com/video/av170001")
        self.assertEqual(video_input_url("https://www.bilibili.com/video/BV1GJ411x7h7?p=2"),
                         "https://www.bilibili.com/video/BV1GJ411x7h7?p=2")
        for bad in ("", "没有视频信息", "BV123", "av0", "ftp://example.com/video"):
            with self.subTest(bad=bad), self.assertRaises(MediaError):
                video_input_url(bad)

    def test_inspect_video_accepts_share_text_and_bare_ids(self):
        with patch("collector.media.validate_url", side_effect=lambda value, **kwargs: value), patch(
                "collector.media.inspect_document", return_value=VIDEO) as inspect:
            shared = inspect_video("【示例视频】 https://b23.tv/qXuE5y2")
            bvid = inspect_video("BV1GJ411x7h7")
            avid = inspect_video("av170001")
        self.assertEqual(shared["url"], "https://b23.tv/qXuE5y2")
        self.assertEqual(bvid["url"], "https://www.bilibili.com/video/BV1GJ411x7h7")
        self.assertEqual(avid["url"], "https://www.bilibili.com/video/av170001")
        self.assertEqual(inspect.call_count, 3)

    def test_inspection_and_formats(self):
        info = normalize_inspection({"title": "合集", "playlist_count": 4, "entries": [VIDEO]}, URL + "?list=42")
        self.assertEqual(info["heights"], [720])
        self.assertEqual(info["platform"], "Bilibili")
        self.assertEqual(info["canonical_url"], URL)
        self.assertEqual(info["playlist_count"], 4)
        self.assertEqual([choice["value"] for choice in info["qualities"]], ["best", "720"])
        self.assertEqual(format_selector("best", True), "bv*+ba/b")
        self.assertEqual(format_selector("1080", True), "bv*[height=1080]+ba/b[height=1080]")
        self.assertEqual(format_selector("480", False), "b[height=480]")
        with self.assertRaises(MediaError):
            normalize_inspection({"id": "123"}, URL)

    def test_structured_progress(self):
        event, data = parse_event(line("VC_PROGRESS", "downloading", 8192, None, 16384, 1024.5, 8, None, "audio"))
        self.assertEqual(event, "VC_PROGRESS")
        self.assertEqual(list(data), list(EVENT_FIELDS[event]))
        self.assertEqual(data["progress.total_bytes_estimate"], 16384)
        self.assertIsNone(data["progress.total_bytes"])
        self.assertIsNone(parse_event("[download] 83.1%"))
        self.assertIsNone(parse_event("VC_PROGRESS\tbad-json"))

    def test_inspection_does_not_inherit_desktop_stdin(self):
        result = subprocess.CompletedProcess([], 0, stdout=json.dumps(VIDEO), stderr="")
        with patch("collector.media.base_command", return_value=["yt-dlp"]), patch("collector.media.subprocess.run", return_value=result) as run:
            self.assertEqual(inspect_document(URL)["id"], "123")
        self.assertEqual(run.call_args.kwargs["stdin"], subprocess.DEVNULL)

    def test_slow_collection_lookup_keeps_selected_video(self):
        url = "https://www.bilibili.com/video/BV123?p=4"
        selected = {**VIDEO, "id": "BV123_p4", "webpage_url": url}
        with patch("collector.media.validate_url", side_effect=lambda value, **kwargs: value), patch(
                "collector.media.inspect_document", side_effect=[selected, MediaError("超时", 504)]) as inspect:
            video = inspect_video(url)
        self.assertEqual(video["video_id"], "BV123_p4")
        self.assertEqual(video["canonical_url"], url)
        self.assertIsNone(video["playlist_url"])
        self.assertTrue(inspect.call_args.kwargs["optional"])


class DatabaseTests(unittest.TestCase):
    def test_crud_wal_and_restart(self):
        with tempfile.TemporaryDirectory() as folder:
            db = Database(Path(folder) / "test.db")
            db.initialize()
            with db.connect() as connection:
                self.assertEqual(connection.execute("PRAGMA journal_mode").fetchone()[0], "wal")
            info = normalize_inspection(VIDEO, URL)
            task = db.create(URL, info, "720", False)
            db.update(task["id"], status="downloading", progress=31)
            self.assertEqual(db.list("active", "Bilibili", None, 10, 0)["total"], 1)
            db.add_file(task["id"], "sample.mp4", info, 720)
            db.save_settings({"max_concurrent": 4})
            db.initialize()
            saved = db.get(task["id"], files=True)
            self.assertEqual(saved["status"], "interrupted")
            self.assertEqual(saved["progress"], 31)
            self.assertEqual(saved["files"][0]["height"], 720)
            self.assertEqual(db.settings()["max_concurrent"], 4)
            db.delete(task["id"])
            self.assertIsNone(db.get(task["id"]))

    def test_groups_and_task_deletion_preserve_library(self):
        with tempfile.TemporaryDirectory() as folder:
            db = Database(Path(folder) / "test.db")
            db.initialize()
            info = normalize_inspection(VIDEO, URL)
            group = db.create_group(" 学习 资料 ")
            self.assertEqual(group["name"], "学习 资料")
            with self.assertRaisesRegex(ValueError, "同名"):
                db.create_group("学习 资料")
            task = db.create(URL, info, "720", False, group["id"])
            self.assertEqual(task["group_id"], group["id"])
            self.assertEqual(db.list("all", None, None, 10, 0, None, group["id"])["total"], 1)
            self.assertEqual(db.list("all", None, None, 10, 0, None, None, True)["total"], 0)
            db.add_file(task["id"], "sample.mp4", info, 720)
            media = db.media_item(next(item["id"] for item in db.library({}, "", False, 10, 0)["items"]))
            self.assertEqual(media["group_id"], group["id"])
            db.set_task_group(task["id"], None)
            self.assertIsNone(db.get(task["id"])["group_id"])
            db.set_task_group(task["id"], group["id"])
            renamed = db.rename_group(group["id"], "收藏")
            self.assertEqual(renamed["name"], "收藏")
            db.delete(task["id"])
            self.assertIsNone(db.get(task["id"]))
            kept = db.media_item(media["id"])
            self.assertIsNotNone(kept)
            self.assertIsNone(kept["task_id"])
            self.assertEqual(kept["group_id"], group["id"])
            edited = db.update_media(media["id"], {"title": "新标题", "creator": "新作者"})
            self.assertEqual((edited["title"], edited["creator"]), ("新标题", "新作者"))
            self.assertTrue(db.delete_group(group["id"]))
            self.assertIsNone(db.media_item(media["id"])["group_id"])
            self.assertEqual(db.groups(), [])

    def test_v2_migration_preserves_media_and_removes_cascade(self):
        with tempfile.TemporaryDirectory() as folder:
            db = Database(Path(folder) / "test.db")
            db.initialize()
            info = normalize_inspection(VIDEO, URL)
            task = db.create(URL, info, "720", False)
            db.add_file(task["id"], "sample.mp4", info, 720)
            listing = db.library({}, "", False, 10, 0)
            media_id = listing["items"][0]["id"]
            with db.connect() as connection:
                connection.execute("PRAGMA foreign_keys = OFF")
                connection.executescript('''
                    DROP INDEX IF EXISTS task_group;
                    DROP INDEX IF EXISTS media_group;
                    ALTER TABLE download_tasks DROP COLUMN group_id;
                    CREATE TABLE media_items_v2 (
                        id TEXT PRIMARY KEY, task_id TEXT REFERENCES download_tasks(id) ON DELETE CASCADE,
                        media_type TEXT NOT NULL, platform TEXT, source_url TEXT NOT NULL, source_id TEXT,
                        title TEXT, creator TEXT, album TEXT, duration REAL, thumbnail TEXT, thumbnail_path TEXT,
                        file_path TEXT NOT NULL, file_format TEXT NOT NULL, file_size INTEGER, source_codec TEXT,
                        source_bitrate REAL, created_at TEXT NOT NULL, UNIQUE(task_id, file_path));
                    INSERT INTO media_items_v2 SELECT
                        id, task_id, media_type, platform, source_url, source_id, title, creator, album, duration,
                        thumbnail, thumbnail_path, file_path, file_format, file_size, source_codec,
                        source_bitrate, created_at FROM media_items;
                    DROP TABLE media_items;
                    ALTER TABLE media_items_v2 RENAME TO media_items;
                    CREATE INDEX IF NOT EXISTS media_created ON media_items(created_at);
                    DROP TABLE media_groups;
                    PRAGMA user_version = 2;
                ''')
            db.initialize()
            with db.connect() as connection:
                self.assertEqual(connection.execute("PRAGMA user_version").fetchone()[0], 3)
                foreign_keys = {row["from"]: row["on_delete"]
                                for row in connection.execute("PRAGMA foreign_key_list(media_items)")}
                self.assertEqual(foreign_keys["task_id"], "SET NULL")
                self.assertIn("group_id", {row["name"] for row in connection.execute("PRAGMA table_info(media_items)")})
                self.assertIn("group_id", {row["name"] for row in connection.execute("PRAGMA table_info(download_tasks)")})
            self.assertIsNotNone(db.media_item(media_id))
            db.delete(task["id"])
            kept = db.media_item(media_id)
            self.assertIsNotNone(kept)
            self.assertIsNone(kept["task_id"])


class ApiTests(unittest.TestCase):
    def setUp(self):
        self.folder = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.app = create_app(self.folder / "test.db")
        self.enterContext(patch("collector.downloads.download_command", side_effect=mock_command))
        self.inspection = self.enterContext(patch("collector.app.inspect_video"))
        self.client = self.enterContext(TestClient(self.app, base_url="http://127.0.0.1:8765"))
        settings = {"download_dir": str(self.folder / "output"), "max_concurrent": 1, "default_quality": "best"}
        self.assertEqual(self.client.put("/api/settings", json=settings).status_code, 200)

    def create(self, title="Video"):
        self.inspection.return_value = normalize_inspection({**VIDEO, "title": title}, URL)
        video = self.client.post("/api/videos/inspect", json={"url": URL}).json()
        response = self.client.post("/api/downloads", json={"inspection_id": video["inspection_id"], "quality": "720"})
        self.assertEqual(response.status_code, 201)
        return response.json()["id"]

    def wait_for(self, task_id, condition):
        deadline = time.monotonic() + 9
        while time.monotonic() < deadline:
            task = self.client.get(f"/api/downloads/{task_id}").json()
            if condition(task):
                return task
            time.sleep(0.04)
        self.fail(f"Unexpected task state: {task}")

    def test_sync_and_logout_preserve_local_media(self):
        root = self.folder / "output" / "Bilibili"
        root.mkdir(parents=True, exist_ok=True)
        path = root / "test [BV1GJ411x7h7_p2].mp4"
        path.write_bytes(b"test")
        (root / "unrelated.mp4").write_bytes(b"other")
        self.assertEqual(self.client.post("/api/library/sync").json()["added"], 1)
        row = self.client.get("/api/library").json()["items"][0]
        self.assertEqual(row["source_url"], "https://www.bilibili.com/video/BV1GJ411x7h7?p=2")
        self.client.patch("/api/library/" + row["id"],json={"title":"Renamed"})
        with patch("collector.bili.SESSION", self.folder / "session"), patch("collector.bili.PENDING", self.folder / "pending"):
            self.assertEqual(self.client.post("/api/bili/logout").json(), {"state":"guest"})
        self.assertEqual(self.client.post("/api/library/sync").json()["added"],0)
        result = self.client.get("/api/library").json()
        self.assertEqual(result["total"],1)
        self.assertEqual(result["items"][0]["title"],"Renamed")
        self.assertTrue(path.exists())

    def test_rate_settings(self):
        data = self.client.get("/api/settings").json()
        self.assertEqual(data["rate_limit_kib"],0)
        data.update(rate_limit_kib=512, default_quality="1080-high")
        self.assertEqual(self.client.put("/api/settings",json=data).status_code,200)
        self.assertEqual(self.client.get("/api/settings").json()["rate_limit_kib"],512)
        for rate in (-1, 1048577, True, 1.5):
            self.assertEqual(self.client.put("/api/settings",json=dict(data, rate_limit_kib=rate)).status_code,422)

    def test_progress_completion_and_history(self):
        task_id = self.create()
        progress = self.wait_for(task_id, lambda t: t["progress"] == 25)
        self.assertEqual(progress["speed"], 80)
        task = self.wait_for(task_id, lambda t: t["status"] == "completed")
        self.assertEqual(task["progress"], 100)
        file = Path(task["file_path"])
        self.assertEqual(file.parent.name, "Bilibili")
        self.assertEqual(task["files"][0]["height"], 720)
        history = self.client.get("/api/downloads?scope=history&platform=Bilibili&status=completed").json()
        self.assertEqual(history["total"], 1)
        self.assertEqual(self.client.delete(f"/api/downloads/{task_id}").status_code, 200)
        self.assertTrue(file.exists())

    def test_queue_cancel_and_retry(self):
        slow = self.create("Slow")
        self.wait_for(slow, lambda t: t["progress"] == 25)
        waiting = self.create("Fail")
        self.assertEqual(self.client.get(f"/api/downloads/{waiting}").json()["status"], "queued")
        self.assertEqual(self.client.delete(f"/api/downloads/{slow}").status_code, 409)
        self.assertEqual(self.client.post(f"/api/downloads/{waiting}/cancel").json()["status"], "cancelled")
        self.assertEqual(self.client.post(f"/api/downloads/{slow}/cancel").status_code, 202)
        self.wait_for(slow, lambda t: t["status"] == "cancelled")
        retry = self.client.post(f"/api/downloads/{waiting}/retry")
        self.assertEqual(retry.status_code, 201)
        failed = self.wait_for(retry.json()["id"], lambda t: t["status"] == "failed")
        self.assertTrue(failed["error_message"])

    def test_split_stream_progress(self):
        task_id = self.create("Split")
        progress = self.wait_for(task_id, lambda t: t["progress"] == 12.5)
        self.assertEqual(progress["downloaded_bytes"], 25)
        self.wait_for(task_id, lambda t: t["status"] == "completed")

    def test_playlist_requires_opt_in(self):
        self.inspection.return_value = normalize_inspection({"title": "合集", "playlist_count": 2, "entries": [VIDEO]},
                                                            URL + "?list=42")
        inspected = self.client.post("/api/videos/inspect", json={"url": URL}).json()
        token = inspected["inspection_id"]
        single = self.client.post("/api/downloads", json={"inspection_id": token}).json()
        whole = self.client.post("/api/downloads", json={"inspection_id": token, "playlist": True}).json()
        single_result = self.wait_for(single["id"], lambda t: t["status"] == "completed")
        whole_result = self.wait_for(whole["id"], lambda t: t["status"] == "completed")
        self.assertIsNone(single_result["playlist_url"])
        self.assertEqual(len(single_result["files"]), 1)
        self.assertEqual(whole_result["playlist_url"], URL + "?list=42")
        self.assertEqual([file["video_id"] for file in whole_result["files"]], ["123", "456"])

    def test_batch_delete_library_and_tasks(self):
        first = self.create("One")
        second = self.create("Two")
        for task_id in (first, second):
            self.wait_for(task_id, lambda task: task["status"] == "completed")
        page = self.client.get("/api/library?limit=10").json()
        self.assertEqual(page["total"], 2)
        media, files = page["items"], [Path(item["file_path"]) for item in page["items"]]
        missing = "00000000000040008000000000000000"
        library = self.client.post("/api/library/batch-delete", json={"ids": [media[0]["id"], missing]})
        self.assertEqual(library.status_code, 200)
        self.assertEqual(library.json()["deleted"], 1)
        self.assertEqual([item["id"] for item in library.json()["failed"]], [missing])
        self.assertEqual(self.client.get("/api/library?limit=10").json()["total"], 1)
        self.assertFalse(files[0].exists())
        self.assertTrue(files[1].exists())

        active = self.create("Slow")
        self.wait_for(active, lambda task: task["progress"] == 25)
        response = self.client.post("/api/downloads/batch-delete",
                                    json={"ids": [first, second, missing, first, active]})
        self.assertEqual(response.status_code, 200)
        result = response.json()
        self.assertEqual(result["deleted"], 2)
        self.assertEqual(result["deleted_ids"], [first, second])
        self.assertEqual([item["id"] for item in result["failed"]], [missing, active])
        remaining = self.client.get("/api/library?limit=10").json()
        self.assertEqual(remaining["total"], 1)
        self.assertIsNone(remaining["items"][0]["task_id"])
        for task_id in (first, second):
            self.assertEqual(self.client.get(f"/api/downloads/{task_id}").status_code, 404)
        self.assertTrue(files[1].exists())
        self.assertEqual(self.client.post("/api/downloads/batch-delete", json={"ids": []}).status_code, 422)
        self.assertEqual(self.client.post("/api/library/batch-delete", json={"ids": []}).status_code, 422)
        self.assertEqual(self.client.post(f"/api/downloads/{active}/cancel").status_code, 202)
        self.wait_for(active, lambda task: task["status"] == "cancelled")

    def test_library_delete_keeps_record_when_local_file_cannot_be_removed(self):
        task = self.create("Locked")
        self.wait_for(task, lambda item: item["status"] == "completed")
        media = self.client.get("/api/library?limit=10").json()["items"][0]
        path = Path(media["file_path"])
        original_unlink = Path.unlink

        def locked(target, *args, **kwargs):
            if target == path:
                raise PermissionError("file is in use")
            return original_unlink(target, *args, **kwargs)

        with patch.object(Path, "unlink", locked):
            response = self.client.delete(f"/api/library/{media['id']}")
            batch = self.client.post("/api/library/batch-delete", json={"ids": [media["id"]]})
        self.assertEqual(response.status_code, 409)
        self.assertIn("媒体记录已保留", response.json()["detail"])
        self.assertEqual(batch.status_code, 200)
        self.assertEqual(batch.json()["deleted"], 0)
        self.assertEqual([item["id"] for item in batch.json()["failed"]], [media["id"]])
        self.assertTrue(path.is_file())
        self.assertEqual(self.client.get(f"/api/library/{media['id']}").status_code, 200)

        self.assertEqual(self.client.delete(f"/api/library/{media['id']}").status_code, 200)
        self.assertFalse(path.exists())
        self.assertEqual(self.client.get(f"/api/library/{media['id']}").status_code, 404)

    def test_group_crud_assignment_edit_and_move(self):
        group = self.client.post("/api/groups", json={"name": "课程"}).json()
        other = self.client.post("/api/groups", json={"name": "收藏"}).json()
        self.assertEqual(self.client.post("/api/groups", json={"name": "课程"}).status_code, 409)
        self.assertEqual(self.client.post("/api/groups", json={"name": " "}).status_code, 422)
        self.assertEqual(self.client.patch(f"/api/groups/{group['id']}", json={"name": "学习"}).json()["name"], "学习")
        self.assertEqual(self.client.patch(f"/api/groups/{other['id']}", json={"name": "学习"}).status_code, 409)
        self.inspection.return_value = normalize_inspection(VIDEO, URL)
        token = self.client.post("/api/videos/inspect", json={"url": URL}).json()["inspection_id"]
        task = self.client.post("/api/downloads", json={"inspection_id": token, "quality": "720",
                                                       "group_id": group["id"]}).json()
        self.assertEqual(task["group_id"], group["id"])
        missing_group = "00000000000040008000000000000000"
        self.assertEqual(self.client.post("/api/downloads", json={"inspection_id": token, "quality": "720",
                                                                 "group_id": missing_group}).status_code, 404)
        self.wait_for(task["id"], lambda item: item["status"] == "completed")
        page = self.client.get(f"/api/library?group_id={group['id']}").json()
        self.assertEqual(page["total"], 1)
        media_id = page["items"][0]["id"]
        self.assertEqual(page["items"][0]["group_id"], group["id"])
        self.assertEqual(self.client.get("/api/library?ungrouped=true").json()["total"], 0)
        edited = self.client.patch(f"/api/library/{media_id}", json={"title": "改名", "creator": "作者2",
                                                                    "group_id": other["id"]}).json()
        self.assertEqual((edited["title"], edited["creator"], edited["group_id"]),
                         ("改名", "作者2", other["id"]))
        moved = self.client.post("/api/library/move-group", json={"ids": [media_id], "group_id": group["id"]})
        self.assertEqual(moved.json()["updated"], 1)
        moved = self.client.post("/api/downloads/move-group", json={"ids": [task["id"]], "group_id": other["id"]})
        self.assertEqual(moved.json()["updated"], 1)
        self.assertEqual(self.client.get(f"/api/downloads/{task['id']}").json()["group_id"], other["id"])
        self.assertEqual(self.client.patch(f"/api/library/{media_id}", json={"title": "  "}).status_code, 422)
        self.assertTrue(self.client.delete(f"/api/groups/{group['id']}").json()["deleted"])
        self.assertIsNone(self.client.get(f"/api/library/{media_id}").json()["group_id"])
        self.assertEqual(self.client.get("/api/library?ungrouped=true").json()["total"], 1)
        self.assertEqual(self.client.delete(f"/api/groups/{group['id']}").status_code, 404)

    def test_validation(self):
        self.assertEqual(self.client.post("/api/videos/inspect", json={"url": ""}).status_code, 422)
        self.assertEqual(self.client.post("/api/downloads", json={"inspection_id": "invalid"}).status_code, 422)
        self.assertEqual(self.client.get("/api/downloads?status=made-up").status_code, 422)
        self.assertEqual(self.client.get("/api/settings", headers={"Host": "example.net"}).status_code, 403)
        self.assertEqual(self.client.put("/api/settings", json={}, headers={"Origin": "https://example.net"}).status_code, 403)
        self.inspection.return_value = normalize_inspection(VIDEO, URL)
        video = self.client.post("/api/videos/inspect", json={"url": URL}).json()
        token = video["inspection_id"]
        for values in ({"quality": "1080"}, {"playlist": True}, {"args": "--help"}):
            response = self.client.post("/api/downloads", json={"inspection_id": token, **values})
            self.assertEqual(response.status_code, 422)


if __name__ == "__main__":
    unittest.main()
