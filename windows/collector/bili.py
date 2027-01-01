"""Bilibili desktop session. Only encrypted passwords are accepted from the application UI."""
import ctypes
import http.client
import json
import re
import socket
from http.cookies import SimpleCookie
from urllib.parse import urlencode
import time
from threading import Lock

from . import bili_dns
from .config import ROOT
from .media import MediaError, public_ip, validate_url

SESSION = ROOT / "data" / "bili.dpapi"
PENDING = SESSION.with_suffix(".pending")
_lock = Lock()
_next_sms = 0.0


class Blob(ctypes.Structure):
    _fields_ = [("size", ctypes.c_uint32), ("data", ctypes.c_void_p)]


def session():
    try:
        raw = SESSION.read_bytes()
    except OSError:
        return None
    buf = ctypes.create_string_buffer(raw)
    source = Blob(len(raw), ctypes.addressof(buf))
    result = Blob()
    if not ctypes.windll.crypt32.CryptUnprotectData(
            ctypes.byref(source), None, None, None, None, 1, ctypes.byref(result)):
        return None
    try:
        value = ctypes.string_at(result.data, result.size).decode("ascii", "replace")
        return value if re.fullmatch(r"[!-:<-~]{1,4096}", value) else None
    finally:
        ctypes.windll.kernel32.LocalFree(ctypes.c_void_p(result.data))


def save(token):
    if not re.fullmatch(r"[!-:<-~]{1,4096}", token):
        raise MediaError("B 站返回了无效会话。", 502)
    raw = token.encode("ascii")
    buf = ctypes.create_string_buffer(raw)
    source = Blob(len(raw), ctypes.addressof(buf))
    result = Blob()
    if not ctypes.windll.crypt32.CryptProtectData(
            ctypes.byref(source), None, None, None, None, 1, ctypes.byref(result)):
        raise MediaError("Windows 无法加密登录会话。", 500)
    try:
        with _lock:
            SESSION.parent.mkdir(parents=True, exist_ok=True)
            PENDING.write_bytes(ctypes.string_at(result.data, result.size))
            PENDING.replace(SESSION)
    finally:
        ctypes.windll.kernel32.LocalFree(ctypes.c_void_p(result.data))


def connect(address, timeout, source_address=None):
    rows = socket.getaddrinfo(*address, type=socket.SOCK_STREAM)
    ips = bili_dns.fallback(*address, rows)
    if not ips and (not rows or not all(public_ip(row[4][0]) for row in rows)):
        raise OSError("Invalid Bilibili endpoint")
    target = (ips[0], 443) if ips else (rows[0][4][0], 443)
    return socket.create_connection(target, timeout, source_address)


def request(path, fields=None, token=None):
    host = "api.bilibili.com" if token else "passport.bilibili.com"
    validate_url("https://" + host + "/")
    conn = http.client.HTTPSConnection(host, timeout=9)
    conn._create_connection = connect
    headers = {"Referer": "https://www.bilibili.com/", "Origin": "https://www.bilibili.com",
               "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"}
    if token:
        headers["Cookie"] = "SESSDATA=" + token
    if fields:
        headers["Content-Type"] = "application/x-www-form-urlencoded"
    try:
        conn.request("POST" if fields else "GET", path, urlencode(fields) if fields else None, headers)
        response = conn.getresponse()
        if response.status != 200:
            raise MediaError(f"B 站接口返回 HTTP {response.status}，请稍后重试。", 502)
        doc = json.loads(response.read(262144))
        if not isinstance(doc, dict):
            raise ValueError()
        cookies = SimpleCookie()
        for value in response.headers.get_all("Set-Cookie", []):
            cookies.load(value)
        return doc, cookies["SESSDATA"].value if "SESSDATA" in cookies else None
    except (OSError, ValueError, http.client.HTTPException):
        raise MediaError("无法连接 B 站账号接口，请检查当前网络后重试。", 502) from None
    finally:
        conn.close()


ROUTES = {
    "qr": ("web/qrcode/generate", ()),
    "poll": ("web/qrcode/poll", ("qrcode_key",)),
    "captcha": ("captcha?source=main_web", ()),
    "key": ("web/key", ()),
    "send": ("web/sms/send", ("cid", "tel", "token", "challenge", "validate", "seccode")),
    "sms": ("web/login/sms", ("cid", "tel", "code", "captcha_key")),
    "password": ("web/login", ("username", "password", "token", "challenge", "validate", "seccode")),
}


def login(action: str, fields: dict[str, str]):
    global _next_sms
    if action not in ROUTES:
        raise MediaError("未知登录操作。")
    endpoint, keys = ROUTES[action]
    if set(fields) != set(keys) or any(not v or len(v) > 4096 for v in fields.values()):
        raise MediaError("登录参数不完整。")
    if action == "password" and not re.fullmatch(r"[A-Za-z0-9+/]{170,1024}={0,2}", fields["password"]):
        raise MediaError("无法提交未加密的密码。")
    if action == "send":
        with _lock:
            if time.monotonic() < _next_sms:
                raise MediaError("请稍后再发送短信。", 429)
            _next_sms = time.monotonic() + 5
    if action == "poll":
        endpoint += "?" + urlencode(fields)
        fields = {}
    elif fields:
        fields = dict(fields, source="main_web")
        if action in ("sms", "password"):
            fields["keep"] = "true" if action == "sms" else "0"
    doc, cookie = request("/x/passport-login/" + endpoint, fields)
    if doc.get("code") != 0:
        raise MediaError(str(doc.get("message") or "B 站拒绝了登录请求。")[:160])
    data = doc.get("data") or {}
    if not isinstance(data, dict):
        raise MediaError("B 站返回数据异常。", 502)
    if action == "poll" and data.get("code") != 0:
        return {"code": data.get("code")}
    if action in ("poll", "sms", "password"):
        if data.get("status", 0) != 0 or not cookie:
            raise MediaError("账号需要额外安全验证或未返回会话，请改用扫码登录。")
        save(cookie)
        return {"success": True}
    if action == "send" and data.get("captcha_key"):
        with _lock:
            _next_sms = time.monotonic() + 60
    allowed = {"qr": ("url", "qrcode_key"), "key": ("key", "hash"),
               "captcha": ("token", "geetest", "type"), "send": ("captcha_key",)}
    return {key: data.get(key) for key in allowed[action]}


def status():
    token = session()
    if not token:
        return {"state": "expired" if SESSION.exists() else "guest"}
    try:
        doc, _ = request("/x/web-interface/nav", token=token)
        data = doc.get("data") or {}
        if doc.get("code") == -101 or data.get("isLogin") is False:
            return {"state": "expired"}
        if data.get("isLogin"):
            return {"state": "active", "name": str(data.get("uname", ""))[:64], "vip": data.get("vipStatus") == 1}
    except (MediaError, AttributeError):
        pass
    return {"state": "offline"}


def logout():
    with _lock:
        PENDING.unlink(missing_ok=True)
        SESSION.unlink(missing_ok=True)
    return {"state": "guest"}
