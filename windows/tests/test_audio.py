import base64
import sys
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient
from mutagen import File

from collector.app import create_app
from collector.config import ffmpeg_dir
from collector.database import Database, TASK_COLUMNS
from collector.media import MediaError, normalize_inspection
from collector.ytdlp import require_public
from test_collector import URL, VIDEO, line, mock_command

COVER = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l2kAAAAASUVORK5CYII=")
AUDIO = {**VIDEO, "track": "音频样片", "artist": "原作者", "album": "原专辑", "duration": 0.1,
         "formats": [{"url": URL, "format_id": "audio", "ext": "wav", "acodec": "pcm_s16le",
                      "vcodec": "none", "abr": 1411}]}


def audio_mock_command(task, stage):
    if task["media_type"] == "video":
        return mock_command(task, stage)
    source = stage / "音频样片 - 原作者 - 123.wav"
    progress = line("VC_PROGRESS", "downloading", 25, 100, None, 80, 2, None, "audio")
    event = line("VC_FILE", str(source), None, "123", "视频标题", "上传者", None, URL, 0.1, URL,
                 "BiliBili", "音频样片", "原作者", "原专辑", "pcm_s16le", 1411)
    code = f"""import time, wave, sys
from pathlib import Path
print({progress!r}, flush=True)
if {task['video_title'] == 'Slow'!r}: time.sleep(30)
if {task['video_title'] == 'Fail'!r}: sys.exit(1)
time.sleep(0.3)
with wave.open({str(source)!r}, 'wb') as audio:
    audio.setparams((2, 2, 44100, 0, 'NONE', 'not compressed'))
    audio.writeframes(bytes(17640))
Path({str(source.with_suffix('.png'))!r}).write_bytes({COVER!r})
print({event!r}, flush=True)
"""
    return [sys.executable, "-X", "utf8", "-u", "-c", code], False


class AudioMetadataTests(unittest.TestCase):
    def test_audio_inspection_and_local_redirect_policy(self):
        audio = normalize_inspection(AUDIO, URL, "audio")
        self.assertEqual(audio["audio"], {"codec": "pcm_s16le", "bitrate": 1411, "format": "wav", "audio_only": True})
        self.assertEqual(audio["video_title"], "音频样片")
        with self.assertRaises(MediaError):
            normalize_inspection({**AUDIO, "formats": [{**AUDIO["formats"][0], "has_drm": True}]}, URL, "audio")
        with self.assertRaisesRegex(Exception, "Unsafe media destination"):
            require_public("http://127.0.0.1:8765/private")
        with self.assertRaisesRegex(Exception, "Unsafe media destination"):
            require_public("file:///C:/private")

    def test_v1_migration_is_idempotent_and_preserves_deletions(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            db = Database(root / "files.db")
            db.initialize()
            video = normalize_inspection(VIDEO, URL)
            task = db.create(URL, video, "720", False)
            file = root / "existing.mp4"
            file.write_bytes(b"old file")
            db.add_file(task["id"], str(file), video, 720)
            db.update(task["id"], status="completed")
            db.save_settings({"download_dir": str(root)})
            with db.connect() as connection:
                connection.execute("DROP TABLE media_items")
                for field in TASK_COLUMNS:
                    connection.execute(f"ALTER TABLE download_tasks DROP COLUMN {field}")
                connection.execute("PRAGMA user_version=0")
            db.initialize()
            db.initialize()
            self.assertEqual(db.get(task["id"])["media_type"], "video")
            self.assertEqual(db.settings()["download_dir"], str(root))
            listing = db.library({}, "", False, 10, 0)
            self.assertEqual(listing["total"], 1)
            self.assertEqual(listing["items"][0]["file_path"], str(file))
            db.delete_media(listing["items"][0]["id"])
            db.initialize()
            self.assertEqual(db.library({}, "", False, 10, 0)["total"], 0)
            self.assertTrue(file.is_file())


@unittest.skipUnless(ffmpeg_dir(), "FFmpeg and ffprobe are required for audio conversion tests")
class AudioApiTests(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.database = root / "test.db"
        self.enterContext(patch("collector.downloads.download_command", side_effect=audio_mock_command))
        self.client = self.enterContext(TestClient(create_app(self.database), base_url="http://127.0.0.1:8765"))
        self.client.put("/api/settings", json={"download_dir":str(root / "video"), "audio_dir":str(root / "audio"),
                                              "default_quality":"best", "max_concurrent":1}).raise_for_status()

    def submit(self, kind="audio", extension="mp3", title=None):
        info = AUDIO if kind == "audio" else VIDEO
        if title:
            info = {**info, "track": title, "title": title}
        with patch("collector.app.inspect_video", return_value=normalize_inspection(info, URL, kind)):
            token = self.client.post("/api/media/inspect", json={"url":URL, "media_type":kind}).raise_for_status().json()["inspection_id"]
        data = {"inspection_id":token, "media_type":kind, "output_format":extension}
        if extension == "mp3":
            data["audio_quality"] = "320"
        return self.client.post("/api/downloads", json=data).raise_for_status().json()

    def wait_for(self, task_id, status):
        for _ in range(180):
            task = self.client.get(f"/api/downloads/{task_id}").raise_for_status().json()
            if task["status"] == status:
                return task
            if task["status"] == "failed":
                self.fail(task["error_message"])
            time.sleep(.05)
        self.fail(f"Task did not reach {status}: {task['status']}")

    def test_both_audio_formats_library_and_metadata(self):
        for extension in ("mp3", "flac", "mp3"):
            task = self.wait_for(self.submit(extension=extension)["id"], "completed")
            path = Path(task["file_path"])
            self.assertEqual(path.suffix, "." + extension)
            self.assertEqual(path.parent.parent.name, "audio")
            self.assertEqual(task["phase"], "metadata")
            self.assertEqual(task["conversion_progress"], 100)
            parsed = File(path)
            self.assertEqual((parsed.info.sample_rate, parsed.info.channels), (44100, 2))
            if extension == "flac":
                self.assertEqual(parsed["title"], ["音频样片"])
                self.assertEqual(parsed["source_url"], [URL])
                self.assertEqual(parsed.pictures[0].data, COVER)
            else:
                self.assertEqual(parsed["TIT2"].text, ["音频样片"])
                self.assertEqual(parsed["WOAS"].url, URL)
                self.assertEqual(parsed.tags.getall("APIC")[0].data, COVER)
                self.assertAlmostEqual(parsed.info.bitrate, 320000, delta=500)
        library = self.client.get("/api/library?media_type=audio&file_format=mp3&q=样片&sort=oldest").json()
        self.assertEqual(library["total"], 2)
        self.assertEqual(library["formats"], ["flac", "mp3"])
        latest = library["items"][1]
        self.assertIn(" (2).mp3", latest["file_path"])
        self.assertEqual(self.client.get(f"/api/library/{latest['id']}/cover").content, COVER)
        media_path, cover_path = Path(latest["file_path"]), Path(latest["thumbnail_path"])
        self.assertTrue(media_path.is_file())
        self.assertTrue(cover_path.is_file())
        self.assertEqual(self.client.delete(f"/api/library/{latest['id']}").status_code, 200)
        self.assertFalse(media_path.exists())
        self.assertFalse(cover_path.exists())
        self.assertEqual(self.client.get(f"/api/library/{latest['id']}/cover").status_code, 404)
        self.assertEqual(self.client.get(f"/api/library/{latest['id']}").status_code, 404)

    def test_shared_queue_cancellation_and_retry_options(self):
        audio = self.submit(title="Slow")
        self.wait_for(audio["id"], "downloading")
        video = self.submit("video", "mp4")
        self.assertEqual(self.client.get(f"/api/downloads/{video['id']}").json()["status"], "queued")
        self.assertEqual(self.client.get("/api/downloads?media_type=audio").json()["total"], 1)
        self.client.post(f"/api/downloads/{audio['id']}/cancel").raise_for_status()
        self.wait_for(audio["id"], "cancelled")
        self.wait_for(video["id"], "completed")
        failed = self.submit(extension="flac", title="Fail")
        self.wait_for(failed["id"], "failed")
        retry = self.client.post(f"/api/downloads/{failed['id']}/retry").raise_for_status().json()
        self.assertEqual((retry["media_type"], retry["output_format"]), ("audio", "flac"))
        self.wait_for(retry["id"], "failed")
