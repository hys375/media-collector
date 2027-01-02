import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from collector import bili, bili_dns, media

URL = "https://www.bilibili.com/video/BV123"


class BiliTests(unittest.TestCase):
    def test_blocked_host(self):
        with patch.object(bili_dns, "public_answers", return_value=()), patch("socket.getaddrinfo", return_value=[(0, 0, 0, "", ("127.0.0.2", 443))]):
            with self.assertRaisesRegex(media.MediaError, "hosts"):
                bili.login("qr", {})
            with self.assertRaisesRegex(media.MediaError, "hosts"):
                media.validate_url(URL)

    def test_dns_scope(self):
        rows = [(2, 1, 0, "", ("127.0.0.2", 443))]
        with patch.object(bili_dns, "public_answers", return_value=("8.8.8.8",)) as answers:
            self.assertTrue(bili_dns.fallback("api.bilibili.com", 443, rows))
            for host in ("example.com", "bilibili.com.example.net", "127.0.0.2", "evil.bilibili.com"):
                self.assertFalse(bili_dns.fallback(host, 443, rows))
            self.assertFalse(bili_dns.fallback("api.bilibili.com", 80, rows))
            answers.assert_called_once()

    def test_cdn_dns_scope(self):
        host = "cn-hbwh-fx-01-07.bilivideo.com"
        def row(ip):
            return (2, 1, 0, "", (ip, 443))
        rows = [row("127.73.0.47")]
        with patch.object(bili_dns, "public_answers", return_value=("210.42.68.8",)) as answers:
            self.assertEqual(bili_dns.fallback(host, 443, rows), ("210.42.68.8",))
            for other in ("api.bilibili.com", "fakebilivideo.com", host + ".example.org", "x.hdslb.com"):
                self.assertFalse(bili_dns.fallback(other, 443, rows))
            self.assertFalse(bili_dns.fallback(host, 80, rows))
            self.assertFalse(bili_dns.fallback(host, 443, rows + [row("10.0.0.1")]))
            self.assertFalse(bili_dns.fallback(host, 443, [row("127.0.0.1")]))
            answers.assert_called_once()
        with patch.object(bili_dns, "public_answers", return_value=()), patch("socket.getaddrinfo", return_value=rows):
            with self.assertRaisesRegex(media.MediaError, "视频节点"):
                media.validate_url("https://" + host)

    def test_multiline_download_error(self):
        for reason, expected in (("Unsafe media destination", "内网"), ("Bili CDN DNS failed", "视频节点"),
                                 ("Cannot resolve media destination", "域名")):
            lines = ["ERROR: ", "[download] Got error: " + reason + ". Giving up after 2 retries"]
            self.assertIn(expected, str(media.media_error("\n".join(filter(media.error_line, lines)))))

    def test_widescreen_tiers(self):
        rows = [(80, 1920, 886), (64, 1280, 590), (32, 854, 394), (16, 640, 294)]
        formats = [dict(quality=q, width=x, height=y, fps=30, url=URL, acodec="aac", vcodec="avc1")
                   for q, x, y in rows]
        info = {"id":"sample", "extractor_key":"BiliBili", "formats":formats}
        for item in formats:
            self.assertEqual(media.bili_tier(item), media.bili_tier({**item, "quality":None}))
        video = media.normalize_inspection(info, URL)
        self.assertEqual(video["heights"], [1080, 720, 480, 360])
        self.assertEqual(video["qualities"][1]["label"], "1080P · 30 fps")
        self.assertEqual(formats[0]["height"], 886)
        self.assertEqual(media.normalize_inspection({**info,"extractor_key":"Other"}, URL)["heights"],
                         [886,590,394,294])
        self.assertEqual(media.bili_tier({"quality":64, "width":1920, "height":886}), 720)

    def test_tier_selection(self):
        subprocess.run([sys.executable, "-c", """
from collector import media, ytdlp
ytdlp.install_bili()
for tier, expected in ((1080,886),(720,590),(480,394),(360,294),("1080-high",886),("1080-fps",886)):
    opts = {"quiet":True, "simulate":True, "format":media.format_selector(str(tier),True,bili=True)}
    with ytdlp.YoutubeDL(opts) as dl:
        rows = [(80,1920,886),(112,1920,886),(116,1920,886),(64,1280,590),(32,854,394),(16,640,294)]
        formats = [dict(format_id=str(q),quality=q,width=x,height=y,fps=30,url="https://example.org/v.mp4",
                        ext="mp4",vcodec="avc1",acodec="none") for q,x,y in rows]
        formats.append(dict(format_id="audio",ext="m4a",url="https://example.org/a.m4a",acodec="aac",vcodec="none"))
        chosen = dl.process_ie_result(dict(id="v", title="sample",extractor_key="BiliBili",formats=formats),download=False)
        assert chosen["height"] == expected, chosen.get("format_id")
        if expected==886:
            assert chosen["requested_formats"][0]["quality"] == {1080:80,"1080-high":112,"1080-fps":116}[tier]
"""], check=True, timeout=25)

    def test_premium_quality_and_rate(self):
        info = {"id":"test", "extractor_key":"BiliBili", "formats":[
            dict(url=URL, quality=q, height=886, width=1920, vcodec="avc1", acodec="aac", fps=f)
            for q,f in [(80,30),(112,30),(116,60)]]}
        options = {i["value"]:i["label"] for i in media.normalize_inspection(info, URL)["qualities"]}
        self.assertIn("高码率", options["1080-high"])
        self.assertIn("60 fps", options["1080-fps"])
        self.assertIn("30 fps", options["1080"])
        info["formats"][1]["has_drm"] = True
        self.assertNotIn("1080-high", [i["value"] for i in media.normalize_inspection(info,URL)["qualities"]])
        with patch.object(media, "validate_url", return_value=URL):
            task = {"canonical_url":URL, "quality":"1080-high","playlist_url":None}
            cmd, _ = media.download_command(task, Path("."))
            self.assertNotIn("--limit-rate", cmd)
            self.assertIn("[quality=112]", cmd[cmd.index("-f")+1])
            cmd, _ = media.download_command(dict(task,rate_limit_kib=1536), Path("."))
            self.assertEqual(cmd[cmd.index("--limit-rate")+1],"1572864")

    def test_quality(self):
        info = {"id": "abc", "extractor_key": "BiliBili", "bili_access": "充电专属",
                "formats": [{"url": URL, "height": h, "fps": fps, "has_drm": drm, "acodec": "aac"}
                            for h, fps, drm in [(4320, 60, True), (2160, 30, False), (2160, 60, False)]]}
        video = media.normalize_inspection(info, URL)
        self.assertEqual(video["max_fps"], 60)
        self.assertEqual(video["access"], "充电专属")
        self.assertEqual(video["qualities"][1]["label"], "4K · 60 fps")
        with patch.object(media, "validate_url", return_value=URL):
            cmd, _ = media.download_command({"canonical_url": URL, "quality": "best", "playlist_url": None}, Path("."))
        self.assertIn("res,fps,br,quality", cmd)
        self.assertNotIn("SESSDATA", str(cmd))

    @unittest.skipUnless(os.name == "nt", "Windows DPAPI")
    def test_session(self):
        with tempfile.TemporaryDirectory() as d, patch.object(bili, "SESSION", Path(d)/"login"), \
                patch.object(bili, "PENDING", Path(d)/"pending"), patch.object(bili, "request", return_value=({"code":0,"data":{"code":0}}, "test-only%2C000")):
            value = b"test-only%2C000"
            self.assertEqual(bili.login("poll", {"qrcode_key":"example"}), {"success":True})
            self.assertNotIn(value, bili.SESSION.read_bytes())
            self.assertEqual(bili.session(), value.decode())
            self.assertEqual(bili.logout(), {"state":"guest"})
            self.assertFalse(bili.SESSION.exists())

    def test_login_routes(self):
        with patch.object(bili, "request") as request:
            for code in (86101, 86090, 86038):
                request.return_value = ({"code":0, "data":{"code":code, "url":"private"}}, None)
                self.assertEqual(bili.login("poll", {"qrcode_key":"q"}), {"code":code})
            self.assertEqual(request.call_args.args[0], "/x/passport-login/web/qrcode/poll?qrcode_key=q")
            request.return_value = ({"code":0, "data":{"captcha_key":"a", "url":"private"}}, None)
            with patch.object(bili, "_next_sms", 0):
                fields = dict.fromkeys(bili.ROUTES["send"][1], "mock")
                self.assertEqual(bili.login("send", fields), {"captcha_key":"a"})
                with self.assertRaises(media.MediaError):
                    bili.login("send", fields)
            fields = dict.fromkeys(bili.ROUTES["password"][1], "mock")
            with self.assertRaises(media.MediaError):
                bili.login("password", fields)
            with patch.object(bili, "save") as save:
                for action in ("password", "sms"):
                    fields = dict.fromkeys(bili.ROUTES[action][1], "A" * 172)
                    request.return_value = ({"code":0, "data":{"status":1}}, "invalid")
                    with self.assertRaises(media.MediaError):
                        bili.login(action, fields)
                    save.assert_not_called()
                    request.return_value = ({"code":0, "data":{"status":0}}, "mock")
                    self.assertEqual(bili.login(action, fields), {"success":True})
                    save.assert_called_once_with("mock")
                    save.reset_mock()

    def test_extractor(self):
        subprocess.run([sys.executable, "-c", """
from collector import ytdlp as y
from unittest.mock import patch
y.bili.session = lambda: "mock"
with patch.object(y.BiliBiliBangumiIE, "_download_json", return_value={"result":{"episodes":[{"id":1,"badge":"会员"}]}}):
    y.install_bili()
    with y.YoutubeDL({"quiet":True}) as dl:
        ie = y.BiliBiliIE(dl)
        ie.initialize()
        assert ie.is_logged_in
        assert not ie._get_cookies("https://example.com/")
        assert not ie._get_cookies("http://api.bilibili.com/")
        ie._search_json("state=", 'state={"videoData":{"is_upower_exclusive":true}}', "initial state", "1")
        assert ie.bili_access == "充电专属"
        pgc = y.BiliBiliBangumiIE(dl)
        pgc._download_json("https://api.bilibili.com/pgc/view/web/season", "1")
        assert pgc.bili_access == "大会员专享"
        for operation in (lambda: ie.extract_formats({"is_preview":1}),
                          lambda: pgc.report_warning("Only preview format is available")):
            try:
                operation()
            except y.ExtractorError as e:
                assert "bili-preview" in str(e)
            else:
                raise AssertionError("preview accepted")
        streams = ie.extract_formats({"dash":{"video":[{"id":120,"baseUrl":"https://example.com/v","frame_rate":"60000/1001"}]}})
        assert 59.9 < streams[0]["fps"] < 60
"""], check=True, timeout=20)
