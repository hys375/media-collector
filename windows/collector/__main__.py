import argparse
import json
import logging
import os
import socket
import subprocess
import sys
import threading
import time
import webbrowser
from logging.handlers import RotatingFileHandler
from pathlib import Path
from urllib.request import ProxyHandler, build_opener

import uvicorn

from .app import create_app
from .config import BASE_URL, DATABASE, HOST, PORT


def open_home() -> None:
    try:
        if webbrowser.open(BASE_URL, new=2):
            return
    except OSError:
        pass
    if os.name == "nt":
        browser_paths = (
            ("ProgramFiles(x86)", "Microsoft/Edge/Application/msedge.exe"),
            ("ProgramFiles", "Microsoft/Edge/Application/msedge.exe"),
            ("ProgramFiles", "Google/Chrome/Application/chrome.exe"),
            ("LOCALAPPDATA", "Google/Chrome/Application/chrome.exe"),
        )
        for key, relative in browser_paths:
            directory = os.environ.get(key)
            browser = Path(directory) / relative if directory else None
            if browser is not None and browser.is_file():
                try:
                    subprocess.Popen([str(browser), BASE_URL])
                    return
                except OSError:
                    continue
    print(f"请在浏览器中打开 {BASE_URL}", flush=True)


def service_already_running() -> bool:
    opener = build_opener(ProxyHandler({}))
    deadline = time.monotonic() + 4
    while time.monotonic() < deadline:
        try:
            with opener.open(f"{BASE_URL}/api/system/health", timeout=0.5) as response:
                return json.load(response).get("app") == "media-collector"
        except (OSError, ValueError):
            time.sleep(0.15)
    return False


def acquire_instance_lock():
    """Hold a process-scoped lock for the lifetime of this service.

    The OS releases the lock even if the process crashes, so a stale lock file
    can never block the next start. The lock also prevents a second portable
    instance (with a fallback port) from interrupting the first instance's tasks.
    """
    lock_file = DATABASE.parent / "instance.lock"
    lock_file.parent.mkdir(parents=True, exist_ok=True)
    handle = open(lock_file, "a+b")
    try:
        handle.seek(0, os.SEEK_END)
        if handle.tell() == 0:
            handle.write(b"\0")
            handle.flush()
        handle.seek(0)
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        return handle
    except OSError:
        handle.close()
        return None


def release_instance_lock(handle) -> None:
    try:
        handle.seek(0)
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)
        else:
            import fcntl
            fcntl.flock(handle.fileno(), fcntl.LOCK_UN)
    except OSError:
        pass
    finally:
        handle.close()


class LocalServer(uvicorn.Server):
    def __init__(self, config: uvicorn.Config, show_browser: bool, portable: bool):
        super().__init__(config)
        self.show_browser = show_browser
        self.portable = portable

    async def startup(self, sockets=None):
        await super().startup(sockets=sockets)
        if self.started:
            print(f"Media Collector: http://{HOST}:{self.config.port}", flush=True)
            if self.portable:
                print(f"MEDIA_COLLECTOR_PORT={self.config.port}", flush=True)
            if self.show_browser:
                threading.Thread(target=open_home, daemon=True).start()


def main() -> None:
    parser = argparse.ArgumentParser(description="Media Collector")
    parser.add_argument("--desktop", action="store_true", help="Run as a child of the desktop window")
    parser.add_argument("--portable-port", type=int, help="Preferred loopback port for a portable installation")
    args = parser.parse_args()
    desktop, portable = args.desktop, args.portable_port is not None
    if portable and (not desktop or not 1024 <= args.portable_port <= 65535):
        parser.error("--portable-port requires desktop mode and a port from 1024 to 65535")
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as listener:
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            listener.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        try:
            listener.bind((HOST, args.portable_port if portable else PORT))
        except OSError as exc:
            if portable:
                listener.bind((HOST, 0))
            elif service_already_running():
                if not desktop:
                    open_home()
                return
            else:
                raise SystemExit(f"无法启动 Media Collector。请检查端口 {PORT} 是否被其他程序占用。") from exc
        lock = acquire_instance_lock()
        if lock is None:
            raise SystemExit("Media Collector 已在运行，请使用已打开的窗口，或先完全退出后再启动。")
        try:
            run_server(listener, desktop, portable)
        finally:
            release_instance_lock(lock)


def stop_with_desktop(server: LocalServer) -> None:
    try:
        sys.stdin.readline()
    finally:
        server.should_exit = True


def run_server(listener: socket.socket, desktop: bool, portable: bool) -> None:
    DATABASE.parent.mkdir(parents=True, exist_ok=True)
    handler = RotatingFileHandler(DATABASE.parent / "collector.log", maxBytes=1_000_000, backupCount=3, encoding="utf-8")
    handler.setFormatter(logging.Formatter("%(asctime)s %(levelname)s %(message)s"))
    logger = logging.getLogger("collector")
    logger.setLevel(logging.INFO)
    logger.addHandler(handler)
    port = listener.getsockname()[1]
    server = LocalServer(uvicorn.Config(create_app(port=port), host=HOST, port=port, access_log=False),
                         show_browser=not desktop, portable=portable)
    if desktop:
        threading.Thread(target=stop_with_desktop, args=(server,), daemon=True).start()
    server.run(sockets=[listener])


if __name__ == "__main__":
    main()
