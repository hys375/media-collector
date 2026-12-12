"""Apply the local app's URL policy to yt-dlp requests and redirects."""

from yt_dlp import YoutubeDL, main
from yt_dlp.networking import _urllib
from yt_dlp.networking.exceptions import TransportError

from .media import MediaError, validate_url


def require_public(url: str) -> None:
    try:
        validate_url(url)
    except MediaError as exc:
        if exc.status_code == 502:
            raise TransportError("Cannot resolve media destination") from None
        raise TransportError("Unsafe media destination") from None


def run() -> None:
    request = _urllib.HTTPHandler.http_request
    redirect = _urllib.RedirectHandler.redirect_request
    build = YoutubeDL.build_request_director

    def public_request(self, req):
        require_public(req.get_full_url())
        return request(self, req)

    def public_redirect(self, req, fp, code, msg, headers, newurl):
        require_public(newurl)
        return redirect(self, req, fp, code, msg, headers, newurl)

    def guarded_director(self, handlers, preferences=None):
        return build(self, [_urllib.UrllibRH])

    _urllib.HTTPHandler.http_request = _urllib.HTTPHandler.https_request = public_request
    _urllib.RedirectHandler.redirect_request = public_redirect
    YoutubeDL.build_request_director = guarded_director
    main()


if __name__ == "__main__":
    run()
