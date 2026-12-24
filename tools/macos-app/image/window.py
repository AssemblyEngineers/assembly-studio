#!/usr/bin/env python3
"""Writes DS_Store, which tells Finder how to show the window of the disk image.

    python3 -m venv build/image-tools
    build/image-tools/bin/pip install ds-store==1.3.4 mac-alias==2.2.4
    build/image-tools/bin/python tools/macos-app/image/window.py

The file is kept in the repository, so package.py needs neither these libraries nor Finder. Run this
again after a change to the positions in background.py or to the names in the image.
"""

import datetime
import pathlib

from ds_store import DSStore
from mac_alias import Alias, TargetInfo, VolumeInfo

from background import APP, FOLDER, H, ROW, W

VOLUME = "Assembly Studio"
FOLDER_NAME, PICTURE = ".background", "background.tiff"
TITLE_BAR = 32


def picture():
    """An alias to the picture by its path. Finder finds it in any image with this volume name."""
    # Finder looks a file up by number and date first, and these match none, so the path decides.
    made = datetime.datetime(2026, 1, 1, tzinfo=datetime.timezone.utc)
    # The zero byte in carbon_path is how Finder writes the last step of that path itself.
    volume = VolumeInfo(VOLUME, made, b"H+", 5, 0, b"\0\0", posix_path=f"/Volumes/{VOLUME}")
    target = TargetInfo(0, PICTURE, 0, 0, made, b"\0\0\0\0", b"\0\0\0\0", folder_name=FOLDER_NAME,
                        carbon_path=f"{VOLUME}:{FOLDER_NAME}:\0{PICTURE}",
                        posix_path=f"/{FOLDER_NAME}/{PICTURE}")
    return Alias(volume=volume, target=target).to_bytes()


def write(path):
    path.unlink(missing_ok=True)
    with DSStore.open(str(path), "w+") as store:
        store["."]["bwsp"] = {
            "ShowStatusBar": False, "ShowPathbar": False, "ShowToolbar": False,
            "ShowTabView": False, "ShowSidebar": False, "ContainerShowSidebar": False,
            "WindowBounds": f"{{{{240, 240}}, {{{W}, {H + TITLE_BAR}}}}}",
        }
        # A bookmark to the picture (pBBk) is left out: from macOS 26.2 Finder shows no picture
        # when one is there and does not resolve.
        store["."]["icvp"] = {
            "viewOptionsVersion": 1, "arrangeBy": "none", "iconSize": 128.0, "textSize": 13.0,
            "labelOnBottom": True, "showIconPreview": True, "showItemInfo": False,
            "gridSpacing": 100.0, "gridOffsetX": 0.0, "gridOffsetY": 0.0,
            "scrollPositionX": 0.0, "scrollPositionY": 0.0,
            "backgroundType": 2, "backgroundImageAlias": picture(),
            "backgroundColorRed": 1.0, "backgroundColorGreen": 1.0, "backgroundColorBlue": 1.0,
        }
        store["."]["vSrn"] = ("long", 1)
        store["."]["icvl"] = ("type", b"icnv")
        store[f"{VOLUME}.app"]["Iloc"] = (APP, ROW)
        store["Applications"]["Iloc"] = (FOLDER, ROW)


if __name__ == "__main__":
    write(pathlib.Path(__file__).with_name("DS_Store"))
