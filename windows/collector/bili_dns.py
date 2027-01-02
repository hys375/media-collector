"""Process-local HTTPS address fallback. Never changes the Windows resolver."""
import http.client
import ipaddress
import json
import re
import socket
import time
from functools import lru_cache

SYSTEM_LOOKUP = socket.getaddrinfo
LOGIN_HOSTS = ("passport.bilibili.com", "api.bilibili.com", "www.bilibili.com",
               "s1.hdslb.com", "s2.hdslb.com", "i0.hdslb.com", "i1.hdslb.com", "i2.hdslb.com")
HOSTS = {*LOGIN_HOSTS, "bilibili.com", "m.bilibili.com", "b23.tv", "www.b23.tv",
         "space.bilibili.com", "player.bilibili.com", "bangumi.bilibili.com", "bili2233.cn"}
FAKE = ipaddress.ip_network("198.18.0.0/15")


@lru_cache(maxsize=256)
def public_answers(host, minute):
    conn = http.client.HTTPSConnection("dns.alidns.com", timeout=4)
    try:
        conn.request("GET", "/resolve?name=" + host + "&type=A")
        res = conn.getresponse()
        if res.status != 200:
            return ()
        doc = json.loads(res.read(65536))
        answers = []
        for record in doc.get("Answer", []):
            if record.get("type") == 1:
                ip = ipaddress.IPv4Address(record["data"])
                if ip.is_global and not ip.is_reserved and not ip.is_multicast:
                    answers.append(str(ip))
        return tuple(answers)
    except (OSError, ValueError, KeyError, TypeError, AttributeError, http.client.HTTPException):
        return ()
    finally:
        conn.close()


CDN_LOOPBACK = ipaddress.ip_network("127.73.0.0/16")


def video_cdn(host):
    return isinstance(host, str) and bool(re.fullmatch(
        r"(?:[a-z0-9-]{1,63}[.])+bilivideo[.](?:com|cn)", host.lower()))


def fallback(host, port, rows):
    if not isinstance(host, str) or port != 443 or not rows:
        return ()
    host = host.lower()
    if host not in HOSTS and not (host.endswith((".bilivideo.com", ".bilivideo.cn", ".hdslb.com"))
                                  and all(c in "abcdefghijklmnopqrstuvwxyz0123456789.-" for c in host)):
        return ()
    # Only the video CDN gets the extra resolver fallback. Never dial a loopback address.
    cdn = video_cdn(host)
    if not all(r[4][0] == "127.0.0.2" or ipaddress.ip_address(r[4][0]) in FAKE
               or (cdn and ipaddress.ip_address(r[4][0]) in CDN_LOOPBACK) for r in rows):
        return ()
    return public_answers(host, int(time.monotonic() / 60))


def resolve(host, port, *args, **kwargs):
    rows = SYSTEM_LOOKUP(host, port, *args, **kwargs)
    ips = fallback(host, port, rows)
    if not ips:
        return rows
    return [row for ip in ips[:3] for row in SYSTEM_LOOKUP(ip, port, *args, **kwargs)]
