"""Build the pinned, offline yt-dlp asset from the official PyPI wheels."""

import argparse
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("wheels", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    asset = root / "app/src/main/res/raw/ytdlp"
    asset.parent.mkdir(parents=True, exist_ok=True)
    wheels = ("yt_dlp-2026.12.6-py3-none-any.whl", "certifi-2026.11.20-py3-none-any.whl")
    with ZipFile(asset, "w", ZIP_DEFLATED) as packed:
        packed.writestr("__main__.py", "from yt_dlp import main\nmain()\n")
        for wheel in wheels:
            with ZipFile(args.wheels / wheel) as original:
                for member in original.namelist():
                    if not member.endswith("/"):
                        packed.writestr(member, original.read(member))


if __name__ == "__main__":
    main()
