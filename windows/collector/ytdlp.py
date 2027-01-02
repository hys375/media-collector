"""Apply the local app's URL policy to yt-dlp requests and redirects."""

import socket
from fractions import Fraction
from urllib.parse import urlsplit
from yt_dlp.extractor.bilibili import BiliBiliIE, BiliBiliBangumiIE, BilibiliBaseIE
from yt_dlp.utils import ExtractorError
from yt_dlp import YoutubeDL, main
from yt_dlp.networking import RequestDirector, _urllib
from yt_dlp.networking.exceptions import TransportError

from . import bili, bili_dns
from .media import MediaError, bili_tier, validate_url


def require_public(url: str) -> None:
    try:
        validate_url(url)
    except MediaError as exc:
        if exc.status_code == 502 and bili_dns.video_cdn(urlsplit(url).hostname):
            raise TransportError("Bili CDN DNS failed") from None
        if exc.status_code == 502:
            raise TransportError("Cannot resolve media destination") from None
        raise TransportError("Unsafe media destination") from None


def install_bili():
    # This module runs once in each isolated yt-dlp subprocess.
    initialize = BilibiliBaseIE._real_initialize
    search = BiliBiliIE._search_json
    download = BiliBiliBangumiIE._download_json
    warning = BilibiliBaseIE.report_warning
    formats = BilibiliBaseIE.extract_formats

    process_video = YoutubeDL.process_video_result

    def with_tiers(self, info, *args, **kwargs):
        if str(info.get("extractor_key") or info.get("extractor") or "").lower().startswith("bili"):
            for fmt in info.get("formats") or []:
                if fmt.get("vcodec") != "none":
                    fmt["bili_tier"] = bili_tier(fmt)
        return process_video(self, info, *args, **kwargs)

    YoutubeDL.process_video_result = with_tiers

    def login(self):
        token = bili.session()
        if token:
            self._set_cookie(".bilibili.com", "SESSDATA", token, secure=True)
        return initialize(self)

    def initial(self, *args, **kwargs):
        result = search(self, *args, **kwargs)
        if isinstance(result, dict):
            data = result.get("videoData") or result.get("videoInfo") or {}
            if isinstance(data, dict) and data.get("is_upower_exclusive"):
                self.bili_access = "充电专属"
        return result

    def season(self, url, video_id, *args, **kwargs):
        doc = download(self, url, video_id, *args, **kwargs)
        if isinstance(url, str) and urlsplit(url).path == "/pgc/view/web/season" and doc:
            info = doc.get("result") or {}
            groups = [info, *(info.get("section") or [])]
            for group in groups:
                for ep in group.get("episodes") or []:
                    if str(ep.get("id")) == str(video_id):
                        badge = str(ep.get("badge") or "")
                        if "会员" in badge or ep.get("status") == 13:
                            self.bili_access = "大会员专享"
        return doc

    def report(self, message, *args, **kwargs):
        if "only preview format" in message.lower() or "only the preview" in message.lower():
            raise ExtractorError("bili-preview " + message, expected=True)
        return warning(self, message, *args, **kwargs)

    def checked_formats(self, info):
        if info and (info.get("is_preview") in (1, "1") or info.get("isPreview") is True
                     or any("试看" in str(x) for x in info.get("accept_description") or [])):
            raise ExtractorError("bili-preview " + getattr(self, "bili_access", ""), expected=True)
        # Some DASH representations use "60000/1001" instead of a decimal.
        for item in ((info or {}).get("dash") or {}).get("video") or []:
            rate = item.get("frameRate") or item.get("frame_rate")
            if isinstance(rate, str) and "/" in rate and len(rate) < 32:
                try:
                    item["frameRate"] = float(Fraction(rate))
                except (ValueError, ZeroDivisionError, OverflowError):
                    pass
        return formats(self, info)

    def annotate(extract):
        def wrapped(self, url):
            self.bili_access = None
            result = extract(self, url)
            if self.bili_access and isinstance(result, dict):
                result["bili_access"] = self.bili_access
            return result
        return wrapped

    BilibiliBaseIE._real_initialize = login
    BilibiliBaseIE.report_warning = report
    BilibiliBaseIE.extract_formats = checked_formats
    BiliBiliIE._search_json = initial
    BiliBiliBangumiIE._download_json = season
    for cls in (BiliBiliIE, BiliBiliBangumiIE):
        cls._real_extract = annotate(cls._real_extract)


def run() -> None:
    install_bili()
    socket.getaddrinfo = bili_dns.resolve
    request = _urllib.HTTPHandler.http_request
    redirect = _urllib.RedirectHandler.redirect_request
    send = RequestDirector.send
    build = YoutubeDL.build_request_director

    def public_request(self, req):
        require_public(req.get_full_url())
        return request(self, req)

    def public_redirect(self, req, fp, code, msg, headers, newurl):
        require_public(newurl)
        return redirect(self, req, fp, code, msg, headers, newurl)

    def public_send(self, req):
        # Request handlers also include FTP/data/file adapters. Guard every
        # request at the director so those schemes can never bypass the URL policy.
        require_public(req.url)
        return send(self, req)

    select_proxy = _urllib.select_proxy

    def scoped_proxy(url, proxies):
        parsed = urlsplit(url)
        if parsed.scheme == "https" and (parsed.hostname in bili_dns.HOSTS or bili_dns.video_cdn(parsed.hostname)):
            rows = bili_dns.SYSTEM_LOOKUP(parsed.hostname, parsed.port or 443, type=socket.SOCK_STREAM)
            if bili_dns.fallback(parsed.hostname, parsed.port or 443, rows):
                return None
        return select_proxy(url, proxies)

    _urllib.select_proxy = scoped_proxy

    def guarded_director(self, handlers, preferences=None):
        return build(self, [_urllib.UrllibRH])

    _urllib.HTTPHandler.http_request = _urllib.HTTPHandler.https_request = public_request
    _urllib.RedirectHandler.redirect_request = public_redirect
    RequestDirector.send = public_send
    YoutubeDL.build_request_director = guarded_director
    main()


if __name__ == "__main__":
    run()
